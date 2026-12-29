import json
import io
import threading
import unittest
import urllib.error
import urllib.parse
import urllib.request
from types import SimpleNamespace
from unittest.mock import patch

from server import Bridge, FlowError, FlowStore, challenge_for, google_token


class FlowTests(unittest.TestCase):
    def setUp(self):
        self.now = 0
        self.flows = FlowStore(clock=lambda: self.now)
        self.verifier = "v" * 43

    def start(self):
        return self.flows.start(challenge_for(self.verifier), "s" * 43)

    def test_round_trip_and_replay_rejected(self):
        state = self.start()
        app_state, ticket = self.flows.complete(state, "google-code")
        self.assertEqual(app_state, "s" * 43)
        self.assertEqual(self.flows.exchange(ticket, self.verifier), "google-code")
        with self.assertRaises(FlowError):
            self.flows.exchange(ticket, self.verifier)
        with self.assertRaises(FlowError):
            self.flows.complete(state, "another-code")

    def test_wrong_verifier_cannot_consume_ticket(self):
        _, ticket = self.flows.complete(self.start(), "code")
        with self.assertRaises(FlowError):
            self.flows.exchange(ticket, "x" * 43)
        self.assertEqual(self.flows.exchange(ticket, self.verifier), "code")

    def test_claimed_ticket_cannot_exchange_concurrently_and_can_retry(self):
        _, ticket = self.flows.complete(self.start(), "code")
        self.assertEqual(self.flows.begin_exchange(ticket, self.verifier), "code")
        with self.assertRaises(FlowError):
            self.flows.begin_exchange(ticket, self.verifier)
        self.flows.finish_exchange(ticket, retryable=True)
        self.assertEqual(self.flows.begin_exchange(ticket, self.verifier), "code")
        self.flows.finish_exchange(ticket)
        with self.assertRaises(FlowError):
            self.flows.begin_exchange(ticket, self.verifier)

    def test_retryable_restore_keeps_original_expiry(self):
        _, ticket = self.flows.complete(self.start(), "code")
        self.flows.begin_exchange(ticket, self.verifier)
        self.now = 601
        self.flows.finish_exchange(ticket, retryable=True)
        with self.assertRaises(FlowError):
            self.flows.begin_exchange(ticket, self.verifier)

    def test_non_retryable_finish_consumes_ticket(self):
        _, ticket = self.flows.complete(self.start(), "code")
        self.flows.begin_exchange(ticket, self.verifier)
        self.flows.finish_exchange(ticket, retryable=False)
        with self.assertRaises(FlowError):
            self.flows.begin_exchange(ticket, self.verifier)

    def test_expired_state_and_ticket(self):
        state = self.start()
        self.now = 601
        with self.assertRaises(FlowError):
            self.flows.complete(state, "code")
        _, ticket = self.flows.complete(self.start(), "code")
        self.now = 1202
        with self.assertRaises(FlowError):
            self.flows.exchange(ticket, self.verifier)

    def test_cancelled_flow_has_no_ticket(self):
        app_state, ticket = self.flows.complete(self.start(), "", error=True)
        self.assertEqual(app_state, "s" * 43)
        self.assertIsNone(ticket)

    def test_bad_challenge_rejected(self):
        with self.assertRaises(FlowError):
            self.flows.start("bad", "s" * 43)


class HttpTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        config = SimpleNamespace(client_id="test-client", client_secret="test-secret",
                                 redirect_uri="https://mail.example.com/oauth/callback")
        cls.server = Bridge(("127.0.0.1", 0), config)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = "http://127.0.0.1:" + str(cls.server.server_port)

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join()

    def post(self, path, value):
        request = urllib.request.Request(self.base + path, data=json.dumps(value).encode(),
                                         headers={"Content-Type": "application/json"})
        return urllib.request.urlopen(request)

    def test_callback_exchange_and_refresh_contract(self):
        verifier = "v" * 43
        state = self.server.flows.start(challenge_for(verifier), "s" * 43)
        with urllib.request.urlopen(self.base + "/oauth/callback?" + urllib.parse.urlencode({"state": state, "code": "google-code"})) as response:
            body = response.read().decode()
            self.assertEqual(response.headers["Cache-Control"], "no-store")
            self.assertNotIn("google-code", body)
        ticket = next(iter(self.server.flows.tickets))
        with patch("server.google_token", return_value={"access_token": "test-access", "refresh_token": "test-refresh", "expires_in": 3600}) as exchange:
            with self.post("/auth/exchange", {"ticket": ticket, "verifier": verifier}) as response:
                result = json.load(response)
            self.assertEqual(result["refresh_token"], "test-refresh")
            self.assertEqual(exchange.call_args.args[1]["code"], "google-code")
        with patch("server.google_token", return_value={"access_token": "new-access", "expires_in": 3600}) as refresh:
            with self.post("/auth/refresh", {"refresh_token": "test-refresh"}) as response:
                self.assertEqual(json.load(response)["access_token"], "new-access")
            self.assertEqual(refresh.call_args.args[1]["grant_type"], "refresh_token")

    def test_invalid_exchange_rejected(self):
        with self.assertRaises(urllib.error.HTTPError) as result:
            self.post("/auth/exchange", {"ticket": "invented", "verifier": "v" * 43})
        self.assertEqual(result.exception.code, 400)


    def make_ticket(self):
        verifier = "v" * 43
        state = self.server.flows.start(challenge_for(verifier), "s" * 43)
        _, ticket = self.server.flows.complete(state, "google-code")
        return ticket, verifier

    def test_exchange_retries_same_ticket_after_retryable_upstream_failure(self):
        for status in (429, 502, 503):
            with self.subTest(status=status):
                ticket, verifier = self.make_ticket()
                token = {"access_token": "test-access", "refresh_token": "test-refresh", "expires_in": 3600}
                with patch("server.google_token", side_effect=[FlowError("retryable", status), token]) as exchange:
                    with self.assertRaises(urllib.error.HTTPError) as error:
                        self.post("/auth/exchange", {"ticket": ticket, "verifier": verifier})
                    self.assertEqual(error.exception.code, status)
                    with self.post("/auth/exchange", {"ticket": ticket, "verifier": verifier}) as response:
                        self.assertEqual(json.load(response), token)
                    self.assertEqual(exchange.call_count, 2)
                with self.assertRaises(urllib.error.HTTPError) as replay:
                    self.post("/auth/exchange", {"ticket": ticket, "verifier": verifier})
                self.assertEqual(replay.exception.code, 400)

    def test_exchange_does_not_restore_ticket_after_rejection(self):
        ticket, verifier = self.make_ticket()
        with patch("server.google_token", side_effect=FlowError("rejected", 400)) as exchange:
            for _ in range(2):
                with self.assertRaises(urllib.error.HTTPError) as error:
                    self.post("/auth/exchange", {"ticket": ticket, "verifier": verifier})
                self.assertEqual(error.exception.code, 400)
            self.assertEqual(exchange.call_count, 1)

    def test_upstream_status_is_preserved_by_http_endpoint(self):
        for status in (429, 502, 503):
            with self.subTest(status=status), patch("server.google_token", side_effect=FlowError("retryable", status)):
                with self.assertRaises(urllib.error.HTTPError) as error:
                    self.post("/auth/refresh", {"refresh_token": "test-refresh"})
                self.assertEqual(error.exception.code, status)


class GoogleTokenTests(unittest.TestCase):
    def setUp(self):
        self.config = SimpleNamespace(client_id="test-client", client_secret="test-secret",
                                      redirect_uri="https://mail.example.com/oauth/callback")

    def token(self):
        return google_token(self.config, {"grant_type": "refresh_token", "refresh_token": "test-refresh"})

    def test_valid_response_only_returns_expected_fields(self):
        with patch("server.urllib.request.urlopen", return_value=io.BytesIO(json.dumps({
            "access_token": "test-access", "expires_in": 3600, "id_token": "must-not-return"
        }).encode())):
            self.assertEqual(self.token(), {"access_token": "test-access", "expires_in": 3600})

    def test_temporary_upstream_error_does_not_require_relogin(self):
        with patch("server.urllib.request.urlopen", side_effect=urllib.error.HTTPError(
                "https://example.test", 503, "unavailable", {}, None)):
            with self.assertRaises(FlowError) as error:
                self.token()
        self.assertEqual(error.exception.status, 503)

    def test_invalid_client_is_service_configuration_error(self):
        response = io.BytesIO(b'{"error":"invalid_client"}')
        with patch("server.urllib.request.urlopen", side_effect=urllib.error.HTTPError(
                "https://example.test", 400, "invalid", {}, response)):
            with self.assertRaises(FlowError) as error:
                self.token()
        self.assertEqual(error.exception.status, 502)

    def test_malformed_success_payloads_are_rejected(self):
        for value in ([], {"access_token": ""}, {"access_token": "ok", "expires_in": "bad"},
                      {"access_token": "ok", "expires_in": -1}, {"access_token": "ok", "refresh_token": []}):
            with self.subTest(value=value), patch("server.urllib.request.urlopen", return_value=io.BytesIO(json.dumps(value).encode())):
                with self.assertRaises(FlowError) as error:
                    self.token()
                self.assertEqual(error.exception.status, 502)

    def test_http401_invalid_client_is_configuration_error(self):
        response = io.BytesIO(b'{"error":"invalid_client"}')
        with patch("server.urllib.request.urlopen", side_effect=urllib.error.HTTPError(
                "https://example.test", 401, "invalid", {}, response)):
            with self.assertRaises(FlowError) as error:
                self.token()
        self.assertEqual(error.exception.status, 502)

    def test_malformed_upstream_json_is_bad_gateway(self):
        with patch("server.urllib.request.urlopen", return_value=io.BytesIO(b"<html>bad gateway</html>")):
            with self.assertRaises(FlowError) as error:
                self.token()
        self.assertEqual(error.exception.status, 502)

    def test_network_failure_is_retryable(self):
        with patch("server.urllib.request.urlopen", side_effect=urllib.error.URLError("offline")):
            with self.assertRaises(FlowError) as error:
                self.token()
        self.assertEqual(error.exception.status, 503)



if __name__ == "__main__":
    unittest.main()
