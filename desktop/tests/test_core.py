import base64
import hashlib
import sys
import tempfile
import unittest
from pathlib import Path
from urllib.parse import parse_qs, urlparse

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import core  # noqa: E402


def b64(text):
    return base64.urlsafe_b64encode(text.encode()).decode().rstrip("=")


class PkceTest(unittest.TestCase):
    def test_challenge_is_s256_of_verifier(self):
        verifier, challenge = core.pkce_pair()
        expected = base64.urlsafe_b64encode(
            hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
        self.assertEqual(challenge, expected)
        self.assertGreaterEqual(len(verifier), 43)

    def test_auth_url_params(self):
        url = core.build_auth_url("cid", "http://127.0.0.1:1234/callback",
                                  "st", "chal")
        q = parse_qs(urlparse(url).query)
        self.assertEqual(q["scope"], [core.SCOPE])
        self.assertEqual(q["access_type"], ["offline"])
        self.assertEqual(q["prompt"], ["consent select_account"])
        self.assertEqual(q["code_challenge_method"], ["S256"])
        self.assertEqual(q["redirect_uri"], ["http://127.0.0.1:1234/callback"])

    def test_callback_state_and_error(self):
        self.assertEqual(core.parse_callback("code=abc&state=s1", "s1"), "abc")
        with self.assertRaises(ValueError):
            core.parse_callback("code=abc&state=wrong", "s1")
        with self.assertRaises(ValueError):
            core.parse_callback("error=access_denied&state=s1", "s1")
        with self.assertRaises(ValueError):
            core.parse_callback("state=s1", "s1")


class ParseTest(unittest.TestCase):
    def test_plain_preferred_over_html(self):
        payload = {"mimeType": "multipart/alternative", "parts": [
            {"mimeType": "text/html", "body": {"data": b64("<p>html</p>")}},
            {"mimeType": "text/plain", "body": {"data": b64("teks polos")}},
        ]}
        self.assertEqual(core.extract_body(payload), "teks polos")

    def test_html_stripped_no_script_no_img(self):
        markup = ('<p>Halo <b>dunia</b></p><script>alert(1)</script>'
                  '<img src="https://tracker.example/p.gif"><p>Kode 123456</p>')
        text = core.html_to_text(markup)
        self.assertIn("Halo dunia", text)
        self.assertIn("Kode 123456", text)
        self.assertNotIn("alert", text)
        self.assertNotIn("tracker", text)

    def test_parse_message_headers(self):
        raw = {"id": "m1", "snippet": "snip", "internalDate": "1700000000000",
               "payload": {"mimeType": "text/plain",
                           "headers": [{"name": "Subject", "value": "Judul"},
                                       {"name": "From", "value": "a@b.c"}],
                           "body": {"data": b64("isi")}}}
        mail = core.parse_message("me@x.y", raw)
        self.assertEqual((mail.subject, mail.sender, mail.body_text),
                         ("Judul", "a@b.c", "isi"))
        self.assertEqual(mail.internal_date_ms, 1700000000000)


class CodeDetectTest(unittest.TestCase):
    def test_detect_4_to_8_digits(self):
        self.assertEqual(core.detect_codes("kode 1234 dan 12345678"),
                         ["1234", "12345678"])

    def test_rejects_longer_and_alphanumeric(self):
        self.assertEqual(core.detect_codes("123456789 abc123456 123"), [])

    def test_dedupe_order(self):
        self.assertEqual(core.detect_codes("111111 lalu 222222 lalu 111111"),
                         ["111111", "222222"])


class MergeTest(unittest.TestCase):
    def test_merge_sorted_desc(self):
        a = [core.Mail("a", "1", "s", "f", "", 100),
             core.Mail("a", "2", "s", "f", "", 300)]
        b = [core.Mail("b", "3", "s", "f", "", 200)]
        self.assertEqual([m.msg_id for m in core.merge_inbox([a, b])],
                         ["2", "3", "1"])


class TokenStoreTest(unittest.TestCase):
    def test_roundtrip_and_remove(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "tokens.bin"
            store = core.TokenStore(path)
            store.put("a@b.c", {"refresh_token": "r1", "access_token": "t",
                                 "expires_at": 9999999999})
            store.put("d@e.f", {"refresh_token": "r2"})
            reloaded = core.TokenStore(path)
            self.assertEqual(reloaded.emails(), ["a@b.c", "d@e.f"])
            self.assertEqual(reloaded.accounts["a@b.c"]["refresh_token"], "r1")
            if sys.platform != "win32":
                self.assertFalse(reloaded.encrypted)
                self.assertEqual(path.stat().st_mode & 0o777, 0o600)
            reloaded.remove("a@b.c")
            self.assertEqual(core.TokenStore(path).emails(), ["d@e.f"])


class DemoTest(unittest.TestCase):
    def test_demo_pagination_and_search(self):
        client = core.DemoClient("demo@example.com")
        page1 = client.list_page(reset=True)
        self.assertEqual(len(page1), core.PAGE_SIZE)
        self.assertTrue(client.has_more)
        page2 = client.list_page(reset=False)
        self.assertEqual(len(page2), 5)
        self.assertFalse(client.has_more)
        hits = client.list_page("pesan 3 ", reset=True)
        self.assertTrue(all("3" in m.subject for m in hits))

    def test_demo_codes_detectable(self):
        mail = core.DemoClient("d@e.f").list_page(reset=True)[0]
        self.assertEqual(core.detect_codes(mail.body_text), ["100001"])


class ConfigTest(unittest.TestCase):
    def test_missing_config_message(self):
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(core.ConfigMissing):
                core.load_config(Path(tmp) / "nope.json")


if __name__ == "__main__":
    unittest.main()
