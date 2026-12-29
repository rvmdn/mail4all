"""Mail4All OAuth bridge. Run behind an HTTPS reverse proxy.
No passwords, refresh tokens, or Gmail messages are persisted on this service.
"""
import base64
import hashlib
import hmac
import html
import json
import os
import re
import secrets
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import defaultdict, deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

GOOGLE_AUTH = "https://accounts.google.com/o/oauth2/v2/auth"
GOOGLE_TOKEN = "https://oauth2.googleapis.com/token"
SCOPE = "https://www.googleapis.com/auth/gmail.readonly"
APP_CALLBACK = "com.mail4all.app://oauth"
TTL = 600
MAX_FLOWS = 10000
TOKEN_PATTERN = re.compile(r"^[A-Za-z0-9_-]{43}$")
VERIFIER_PATTERN = re.compile(r"^[A-Za-z0-9._~-]{43,128}$")


class FlowError(Exception):
    def __init__(self, message, status=400):
        super().__init__(message)
        self.status = status


def challenge_for(verifier):
    return base64.urlsafe_b64encode(hashlib.sha256(verifier.encode("ascii")).digest()).rstrip(b"=").decode("ascii")


class FlowStore:
    """Process-local, expiring, one-use login flows. Use one worker process."""
    def __init__(self, clock=time.monotonic):
        self.states = {}
        self.tickets = {}
        self.claimed = {}
        self.lock = threading.Lock()
        self.clock = clock

    def _prune(self):
        now = self.clock()
        for bucket in (self.states, self.tickets, self.claimed):
            for key in list(bucket):
                if bucket[key]["expires"] <= now:
                    del bucket[key]

    def start(self, challenge, app_state):
        if not TOKEN_PATTERN.fullmatch(challenge) or not TOKEN_PATTERN.fullmatch(app_state):
            raise FlowError("Invalid login parameters")
        with self.lock:
            self._prune()
            if len(self.states) + len(self.tickets) + len(self.claimed) >= MAX_FLOWS:
                raise FlowError("Login capacity reached; try later")
            state = secrets.token_urlsafe(32)
            self.states[state] = dict(challenge=challenge, app_state=app_state, expires=self.clock() + TTL)
            return state

    def complete(self, state, code, error=False):
        with self.lock:
            self._prune()
            flow = self.states.pop(state, None)
            if flow is None:
                raise FlowError("Login expired or already used")
            if error:
                return flow["app_state"], None
            if not code or len(code) > 8192:
                raise FlowError("Missing authorization code")
            ticket = secrets.token_urlsafe(32)
            flow.update(code=code, expires=self.clock() + TTL)
            self.tickets[ticket] = flow
            return flow["app_state"], ticket

    def begin_exchange(self, ticket, verifier):
        """Claim a ticket for one in-flight exchange.

        The caller must call finish_exchange(). A claimed ticket cannot be
        claimed again concurrently, and a wrong verifier does not consume it.
        """
        if not VERIFIER_PATTERN.fullmatch(verifier):
            raise FlowError("Invalid verifier")
        with self.lock:
            self._prune()
            flow = self.tickets.get(ticket)
            if flow is None:
                raise FlowError("Login expired or already used")
            if not hmac.compare_digest(flow["challenge"], challenge_for(verifier)):
                raise FlowError("Invalid verifier")
            del self.tickets[ticket]
            self.claimed[ticket] = flow
            return flow["code"]

    def finish_exchange(self, ticket, retryable=False):
        """Consume a claimed ticket, or restore it after a retryable failure.

        Restoring keeps the original expiry; it never extends the TTL.
        """
        with self.lock:
            flow = self.claimed.pop(ticket, None)
            if flow is None:
                return
            if retryable and flow["expires"] > self.clock() and ticket not in self.tickets:
                self.tickets[ticket] = flow

    def exchange(self, ticket, verifier):
        code = self.begin_exchange(ticket, verifier)
        self.finish_exchange(ticket)
        return code


class Config:
    def __init__(self):
        self.client_id = os.environ.get("GOOGLE_CLIENT_ID", "")
        self.client_secret = os.environ.get("GOOGLE_CLIENT_SECRET", "")
        self.public_url = os.environ.get("PUBLIC_BASE_URL", "").rstrip("/")
        parsed = urllib.parse.urlsplit(self.public_url)
        if not self.client_id or not self.client_secret:
            raise ValueError("Set GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET")
        if parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password or parsed.path or parsed.query or parsed.fragment:
            raise ValueError("PUBLIC_BASE_URL must be an HTTPS origin without a path")
        self.redirect_uri = self.public_url + "/oauth/callback"


def google_token(config, fields):
    fields.update(client_id=config.client_id, client_secret=config.client_secret)
    request = urllib.request.Request(GOOGLE_TOKEN, data=urllib.parse.urlencode(fields).encode("ascii"),
                                     headers={"Content-Type": "application/x-www-form-urlencoded", "Accept": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            raw = response.read(65537)
            if len(raw) > 65536:
                raise FlowError("Invalid Google response", 502)
            value = json.loads(raw)
    except urllib.error.HTTPError as error:
        # Never send Google's response body, credentials, or codes to logs.
        if error.code == 429:
            raise FlowError("Google rate limit reached. Retry later.", 429) from error
        if error.code >= 500:
            raise FlowError("Google is temporarily unavailable. Retry later.", 503) from error
        if error.code in (400, 401):
            try:
                reason = json.loads(error.read(65536)).get("error")
            except (ValueError, AttributeError):
                reason = None
            if reason in ("invalid_client", "unauthorized_client"):
                raise FlowError("OAuth service configuration is invalid.", 502) from error
        raise FlowError("Google rejected authorization. Sign in again.") from error
    except ValueError as error:
        raise FlowError("Invalid Google JSON response", 502) from error
    except (urllib.error.URLError, TimeoutError) as error:
        raise FlowError("Google is unavailable. Retry later.", 503) from error
    if not isinstance(value, dict) or not isinstance(value.get("access_token"), str) or not value["access_token"]:
        raise FlowError("Invalid Google token response", 502)
    expires = value.get("expires_in", 3600)
    if type(expires) is not int or not 1 <= expires <= 86400:
        raise FlowError("Invalid Google token lifetime", 502)
    if "refresh_token" in value and (not isinstance(value["refresh_token"], str) or not value["refresh_token"]):
        raise FlowError("Invalid Google refresh token", 502)
    safe = {key: value[key] for key in ("access_token", "refresh_token", "expires_in", "token_type") if key in value}
    return safe


class Bridge(ThreadingHTTPServer):
    daemon_threads = True
    def __init__(self, address, config, flows=None):
        super().__init__(address, Handler)
        self.config = config
        self.flows = flows or FlowStore()
        self.rates = defaultdict(deque)
        self.rate_lock = threading.Lock()

    def allowed(self, ip):
        now = time.monotonic()
        with self.rate_lock:
            # Bound memory and requests. Rate key is socket IP; do not trust arbitrary forwarded headers.
            for key in list(self.rates):
                if not self.rates[key] or self.rates[key][-1] < now - 60:
                    del self.rates[key]
            if ip not in self.rates and len(self.rates) >= 10000:
                return False
            bucket = self.rates[ip]
            while bucket and bucket[0] < now - 60:
                bucket.popleft()
            if len(bucket) >= 240:
                return False
            bucket.append(now)
            return True


class Handler(BaseHTTPRequestHandler):
    server_version = "Mail4All"

    def setup(self):
        super().setup()
        self.connection.settimeout(20)
    def log_message(self, fmt, *args):
        pass  # Default logger includes OAuth codes and state in callback URLs.

    def send(self, status, payload, content_type="application/json; charset=utf-8"):
        raw = json.dumps(payload).encode("utf-8") if isinstance(payload, dict) else payload.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Pragma", "no-cache")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'; base-uri 'none'")
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        if not self.server.allowed(self.client_address[0]):
            return self.send(429, {"error": "Too many requests"})
        url = urllib.parse.urlsplit(self.path)
        params = urllib.parse.parse_qs(url.query)
        get = lambda key: params.get(key, [""])[0]
        config = self.server.config
        try:
            if url.path == "/health":
                return self.send(200, {"status": "ok", "service": "Mail4All OAuth"})
            if url.path == "/auth/start":
                state = self.server.flows.start(get("challenge"), get("app_state"))
                args = dict(client_id=config.client_id, redirect_uri=config.redirect_uri, response_type="code",
                            scope=SCOPE, access_type="offline", prompt="consent select_account", state=state)
                self.send_response(302)
                self.send_header("Location", GOOGLE_AUTH + "?" + urllib.parse.urlencode(args))
                self.send_header("Cache-Control", "no-store")
                self.send_header("Referrer-Policy", "no-referrer")
                self.end_headers()
                return
            if url.path == "/oauth/callback":
                app_state, ticket = self.server.flows.complete(get("state"), get("code"), bool(get("error")))
                args = {"state": app_state}
                args.update({"ticket": ticket} if ticket else {"error": "access_denied"})
                link = APP_CALLBACK + "?" + urllib.parse.urlencode(args)
                # Explicit tap works with browsers that block automatic app redirects.
                page = '<!doctype html><html lang="id"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Mail4All</title><h1>Mail4All</h1><p>Langkah Google selesai. Kembali ke aplikasi untuk melanjutkan.</p><p><a href="' + html.escape(link, quote=True) + '">Kembali ke Mail4All</a></p></html>'
                return self.send(200, page, "text/html; charset=utf-8")
            return self.send(404, {"error": "Not found"})
        except FlowError as error:
            return self.send(error.status, {"error": str(error)})

    def do_POST(self):
        if not self.server.allowed(self.client_address[0]):
            return self.send(429, {"error": "Too many requests"})
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 16384 or self.headers.get_content_type() != "application/json":
                return self.send(400, {"error": "Expected bounded JSON body"})
            data = json.loads(self.rfile.read(length))
            if not isinstance(data, dict):
                return self.send(400, {"error": "Expected JSON object"})
            if self.path == "/auth/exchange":
                ticket, verifier = data.get("ticket"), data.get("verifier")
                if not isinstance(ticket, str) or not isinstance(verifier, str):
                    raise FlowError("Missing login parameters")
                code = self.server.flows.begin_exchange(ticket, verifier)
                try:
                    token = google_token(self.server.config, dict(grant_type="authorization_code", code=code,
                                                                  redirect_uri=self.server.config.redirect_uri))
                except FlowError as error:
                    # Temporary Google/configuration failures must not force a
                    # fresh browser login while the ticket is still valid.
                    self.server.flows.finish_exchange(ticket, retryable=error.status in (429, 502, 503))
                    raise
                except Exception:
                    self.server.flows.finish_exchange(ticket, retryable=True)
                    raise
                self.server.flows.finish_exchange(ticket)
                return self.send(200, token)
            if self.path == "/auth/refresh":
                token = data.get("refresh_token")
                if not isinstance(token, str) or not 1 <= len(token) <= 8192:
                    raise FlowError("Invalid refresh token")
                return self.send(200, google_token(self.server.config, dict(grant_type="refresh_token", refresh_token=token)))
            return self.send(404, {"error": "Not found"})
        except (ValueError, UnicodeDecodeError):
            return self.send(400, {"error": "Invalid JSON"})
        except FlowError as error:
            return self.send(error.status, {"error": str(error)})


def main():
    config = Config()
    address = (os.environ.get("BIND", "127.0.0.1"), int(os.environ.get("PORT", "8080")))
    print("Mail4All OAuth listening on %s:%s; use an HTTPS reverse proxy." % address)
    Bridge(address, config).serve_forever()


if __name__ == "__main__":
    main()
