"""Mail4All desktop core logic. Stdlib only.

OAuth Desktop client + loopback redirect + PKCE, Gmail REST read-only,
token storage encrypted with Windows DPAPI (honest fallback elsewhere).
No credentials are bundled; Guren fills local config himself.
"""
from __future__ import annotations

import base64
import hashlib
import html
import json
import os
import re
import secrets
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from html.parser import HTMLParser
from pathlib import Path

SCOPE = "https://www.googleapis.com/auth/gmail.readonly"
AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
TOKEN_URL = "https://oauth2.googleapis.com/token"
GMAIL_API = "https://gmail.googleapis.com/gmail/v1/users/me"
PAGE_SIZE = 15


class SessionExpired(Exception):
    """Refresh token rejected; user must log in again (incl. 7-day Testing expiry)."""


class ConfigMissing(Exception):
    pass


# ---------- PKCE / OAuth URL / callback ----------

def pkce_pair() -> tuple[str, str]:
    verifier = secrets.token_urlsafe(64)[:96]
    digest = hashlib.sha256(verifier.encode("ascii")).digest()
    challenge = base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")
    return verifier, challenge


def new_state() -> str:
    return secrets.token_urlsafe(32)


def build_auth_url(client_id: str, redirect_uri: str, state: str, challenge: str) -> str:
    params = {
        "client_id": client_id,
        "redirect_uri": redirect_uri,
        "response_type": "code",
        "scope": SCOPE,
        "access_type": "offline",
        "prompt": "consent select_account",
        "state": state,
        "code_challenge": challenge,
        "code_challenge_method": "S256",
    }
    return AUTH_URL + "?" + urllib.parse.urlencode(params)


def parse_callback(query: str, expected_state: str) -> str:
    """Return auth code or raise ValueError. Query is the raw query string."""
    params = urllib.parse.parse_qs(query)
    if params.get("state", [""])[0] != expected_state:
        raise ValueError("state tidak cocok; login dibatalkan demi keamanan")
    if "error" in params:
        raise ValueError(f"Google menolak login: {params['error'][0]}")
    code = params.get("code", [""])[0]
    if not code:
        raise ValueError("callback tanpa code")
    return code


# ---------- Config (local only, gitignored) ----------

def load_config(config_path: Path) -> tuple[str, str]:
    cid = os.environ.get("MAIL4ALL_CLIENT_ID", "").strip()
    secret = os.environ.get("MAIL4ALL_CLIENT_SECRET", "").strip()
    if cid and secret:
        return cid, secret
    if config_path.exists():
        data = json.loads(config_path.read_text(encoding="utf-8"))
        cid = str(data.get("client_id", "")).strip()
        secret = str(data.get("client_secret", "")).strip()
        if cid and secret:
            return cid, secret
    raise ConfigMissing(
        "Client ID/Secret belum diisi. Ikuti PANDUAN-DESKTOP.md: buat OAuth "
        "client tipe Desktop, lalu isi config.local.json sendiri. Jangan "
        "kirim kredensial itu ke chat/siapa pun."
    )


# ---------- Token storage: DPAPI on Windows, honest fallback elsewhere ----------

def _dpapi(data: bytes, protect: bool) -> bytes:
    import ctypes
    from ctypes import wintypes

    class Blob(ctypes.Structure):
        _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]

    buf = ctypes.create_string_buffer(data, len(data))
    blob_in = Blob(len(data), ctypes.cast(buf, ctypes.POINTER(ctypes.c_char)))
    blob_out = Blob()
    crypt32 = ctypes.windll.crypt32  # type: ignore[attr-defined]
    fn = crypt32.CryptProtectData if protect else crypt32.CryptUnprotectData
    if not fn(ctypes.byref(blob_in), None, None, None, None, 0, ctypes.byref(blob_out)):
        raise OSError("DPAPI gagal")
    try:
        return ctypes.string_at(blob_out.pbData, blob_out.cbData)
    finally:
        ctypes.windll.kernel32.LocalFree(blob_out.pbData)  # type: ignore[attr-defined]


class TokenStore:
    """Accounts keyed by email. On Windows the file is DPAPI-encrypted for the
    current user; on other OS it is base64 with 0600 permissions and
    `encrypted` is False so the UI can warn honestly."""

    def __init__(self, path: Path):
        self.path = path
        self.encrypted = sys.platform == "win32"
        self.accounts: dict[str, dict] = {}
        self._load()

    def _load(self) -> None:
        if not self.path.exists():
            return
        raw = base64.b64decode(self.path.read_bytes())
        plain = _dpapi(raw, protect=False) if self.encrypted else raw
        self.accounts = json.loads(plain.decode("utf-8"))

    def _save(self) -> None:
        plain = json.dumps(self.accounts).encode("utf-8")
        blob = _dpapi(plain, protect=True) if self.encrypted else plain
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.path.write_bytes(base64.b64encode(blob))
        if not self.encrypted:
            try:
                os.chmod(self.path, 0o600)
            except OSError:
                pass

    def put(self, email: str, tokens: dict) -> None:
        self.accounts[email] = tokens
        self._save()

    def remove(self, email: str) -> None:
        self.accounts.pop(email, None)
        self._save()

    def emails(self) -> list[str]:
        return sorted(self.accounts)


# ---------- Message parsing ----------

@dataclass
class Mail:
    account: str
    msg_id: str
    subject: str
    sender: str
    snippet: str
    internal_date_ms: int
    body_text: str = ""


class _TextExtractor(HTMLParser):
    def __init__(self) -> None:
        super().__init__()
        self.parts: list[str] = []
        self._skip = 0

    def handle_starttag(self, tag, attrs):
        if tag in ("script", "style"):
            self._skip += 1
        elif tag in ("br", "p", "div", "tr", "li"):
            self.parts.append("\n")
        # img and everything else: ignored, tracking pixels never loaded

    def handle_endtag(self, tag):
        if tag in ("script", "style") and self._skip:
            self._skip -= 1

    def handle_data(self, data):
        if not self._skip:
            self.parts.append(data)


def html_to_text(markup: str) -> str:
    parser = _TextExtractor()
    parser.feed(markup)
    text = html.unescape("".join(parser.parts))
    return re.sub(r"\n{3,}", "\n\n", text).strip()


def _b64url_decode(data: str) -> str:
    padded = data + "=" * (-len(data) % 4)
    return base64.urlsafe_b64decode(padded).decode("utf-8", errors="replace")


def extract_body(payload: dict) -> str:
    """Prefer text/plain anywhere in the MIME tree; else stripped text/html."""
    plain: list[str] = []
    rich: list[str] = []

    def walk(part: dict) -> None:
        mime = part.get("mimeType", "")
        data = part.get("body", {}).get("data", "")
        if data and mime == "text/plain":
            plain.append(_b64url_decode(data))
        elif data and mime == "text/html":
            rich.append(html_to_text(_b64url_decode(data)))
        for child in part.get("parts", []) or []:
            walk(child)

    walk(payload)
    if plain:
        return "\n".join(p.strip() for p in plain).strip()
    return "\n".join(rich).strip()


def parse_message(account: str, raw: dict) -> Mail:
    headers = {
        h.get("name", "").lower(): h.get("value", "")
        for h in raw.get("payload", {}).get("headers", [])
    }
    return Mail(
        account=account,
        msg_id=raw.get("id", ""),
        subject=headers.get("subject", "(tanpa subjek)"),
        sender=headers.get("from", ""),
        snippet=raw.get("snippet", ""),
        internal_date_ms=int(raw.get("internalDate", 0)),
        body_text=extract_body(raw.get("payload", {})),
    )


_CODE_RE = re.compile(r"(?<![0-9A-Za-z])(\d{4,8})(?![0-9A-Za-z])")


def detect_codes(text: str) -> list[str]:
    seen: list[str] = []
    for match in _CODE_RE.finditer(text):
        code = match.group(1)
        if code not in seen:
            seen.append(code)
    return seen


def merge_inbox(per_account: list[list[Mail]]) -> list[Mail]:
    merged = [mail for mails in per_account for mail in mails]
    return sorted(merged, key=lambda m: m.internal_date_ms, reverse=True)


# ---------- Gmail client ----------

def _http_json(url: str, data: dict | None = None, token: str = "") -> dict:
    headers = {"Accept": "application/json"}
    body = None
    if data is not None:
        body = urllib.parse.urlencode(data).encode()
        headers["Content-Type"] = "application/x-www-form-urlencoded"
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, data=body, headers=headers)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


@dataclass
class GmailClient:
    email: str
    store: TokenStore
    client_id: str
    client_secret: str
    _page_token: str = field(default="", repr=False)

    @property
    def _tokens(self) -> dict:
        return self.store.accounts[self.email]

    def _refresh(self) -> None:
        refresh_token = self._tokens.get("refresh_token", "")
        if not refresh_token:
            raise SessionExpired(self._expired_msg())
        try:
            data = _http_json(TOKEN_URL, {
                "client_id": self.client_id,
                "client_secret": self.client_secret,
                "refresh_token": refresh_token,
                "grant_type": "refresh_token",
            })
        except urllib.error.HTTPError as exc:
            if exc.code in (400, 401):
                raise SessionExpired(self._expired_msg()) from exc
            raise
        tokens = dict(self._tokens)
        tokens["access_token"] = data["access_token"]
        tokens["expires_at"] = time.time() + int(data.get("expires_in", 3600))
        self.store.put(self.email, tokens)

    def _expired_msg(self) -> str:
        return (
            f"Sesi {self.email} sudah mati. Di mode Testing Google, refresh "
            "token kedaluwarsa setelah 7 hari; itu batas Google, bukan bug. "
            "Hapus sesi akun ini lalu tambah akun lagi untuk login ulang."
        )

    def _get(self, path: str, params: dict | None = None) -> dict:
        if time.time() >= float(self._tokens.get("expires_at", 0)) - 60:
            self._refresh()
        url = GMAIL_API + path
        if params:
            url += "?" + urllib.parse.urlencode(params)
        try:
            return _http_json(url, token=self._tokens["access_token"])
        except urllib.error.HTTPError as exc:
            if exc.code != 401:
                raise
            self._refresh()
            return _http_json(url, token=self._tokens["access_token"])

    def list_page(self, query: str = "", reset: bool = True) -> list[Mail]:
        if reset:
            self._page_token = ""
        params: dict = {"maxResults": PAGE_SIZE}
        if query:
            params["q"] = query
        if self._page_token:
            params["pageToken"] = self._page_token
        data = self._get("/messages", params)
        self._page_token = data.get("nextPageToken", "")
        mails = []
        for ref in data.get("messages", []):
            raw = self._get(f"/messages/{ref['id']}", {"format": "full"})
            mails.append(parse_message(self.email, raw))
        return mails

    @property
    def has_more(self) -> bool:
        return bool(self._page_token)


def exchange_code(client_id: str, client_secret: str, code: str,
                  verifier: str, redirect_uri: str) -> dict:
    data = _http_json(TOKEN_URL, {
        "client_id": client_id,
        "client_secret": client_secret,
        "code": code,
        "code_verifier": verifier,
        "grant_type": "authorization_code",
        "redirect_uri": redirect_uri,
    })
    if "refresh_token" not in data:
        raise SessionExpired(
            "Google tidak memberi refresh token. Cabut akses aplikasi di "
            "myaccount.google.com/connections lalu login lagi."
        )
    profile = _http_json(f"{GMAIL_API}/profile", token=data["access_token"])
    return {
        "email": profile["emailAddress"],
        "access_token": data["access_token"],
        "refresh_token": data["refresh_token"],
        "expires_at": time.time() + int(data.get("expires_in", 3600)),
    }


# ---------- Demo/mock client (no credentials) ----------

class DemoClient:
    def __init__(self, email: str):
        self.email = email
        self._page = 0
        now = int(time.time() * 1000)
        self._all = [
            Mail(email, f"demo-{i}", f"[Demo] Pesan {i} untuk {email}",
                 "demo@example.com", f"Cuplikan demo {i}. Kode kamu {100000 + i}.",
                 now - i * 3_600_000,
                 f"Halo,\n\nIni email demo {i}. Kode verifikasi kamu: {100000 + i}\n"
                 "Berlaku 10 menit. Jangan bagikan ke siapa pun.\n")
            for i in range(1, 21)
        ]

    def list_page(self, query: str = "", reset: bool = True) -> list[Mail]:
        if reset:
            self._page = 0
        items = [m for m in self._all
                 if not query or query.lower() in (m.subject + m.body_text).lower()]
        start = self._page * PAGE_SIZE
        self._page += 1
        return items[start:start + PAGE_SIZE]

    @property
    def has_more(self) -> bool:
        return self._page * PAGE_SIZE < len(self._all)
