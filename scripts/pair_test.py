"""Offline checks. Run with python3 -B scripts/pair_test.py from the Agenda directory."""

from contextlib import redirect_stderr
from io import BytesIO, StringIO
import json
import unittest
from unittest.mock import MagicMock, patch
from urllib.parse import parse_qs, urlsplit

import pair


class PairingTest(unittest.TestCase):
    def test_pkce_rfc7636(self):
        verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        url = pair.authorization_url("client", "http://127.0.0.1:4242/callback", "state", verifier)
        params = parse_qs(urlsplit(url).query)
        self.assertEqual(params["code_challenge"], ["E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"])
        self.assertEqual(params["code_challenge_method"], ["S256"])
        self.assertEqual(params["resource"], ["https://mcp.notion.com/mcp"])
        self.assertNotIn(verifier, url)

    def test_callback(self):
        good = "/callback?state=ok&code=a%2Bb%2Fc%3D"
        self.assertEqual(pair.parse_callback(good, "ok"), "a+b/c=")
        self.assertEqual(pair.parse_callback(good + "&iss=https://mcp.notion.com", "ok"), "a+b/c=")
        self.assertIsNone(pair.parse_callback(good, "wrong"))
        self.assertIsNone(pair.parse_callback(good + "&state=other", "ok"))
        self.assertIsNone(pair.parse_callback(good + "&iss=https://other.example", "ok"))
        self.assertIsNone(pair.parse_callback("/done?state=ok&code=a", "ok"))
        self.assertFalse(pair.parse_callback(good + "&code=other", "ok"))
        self.assertFalse(pair.parse_callback(good + "&error=denied", "ok"))

    @patch.object(pair, "build_opener")
    @patch.object(pair, "HTTPServer")
    @patch.object(pair.subprocess, "run")
    def test_end_to_end_in_memory(self, launch, http, opener):
        opener.return_value.open.return_value = BytesIO(b'{"client_id":"id"}')
        launch.return_value.returncode = 0
        server = http.return_value.__enter__.return_value
        server.server_port = 55374

        def send(path, host="127.0.0.1:55374"):
            client = MagicMock()
            request = f"GET {path} HTTP/1.1\r\nHost: {host}\r\n\r\n"
            client.makefile.return_value = BytesIO(request.encode())
            output = BytesIO()
            client.sendall.side_effect = output.write
            pair.Callback(client, ("127.0.0.1", 1234), server)
            self.assertNotIn(b"private-code", output.getvalue())
            return output.getvalue()

        def callback():
            url = f"/callback?state={server.state}&code=private-code"
            self.assertIn(b"400", send(url, "other.example"))
            self.assertIsNone(server.code)
            self.assertIn(b"Location: /done", send(url))
            self.assertIn(b"Cache-Control: no-store", send("/done"))

        server.handle_request.side_effect = callback
        with redirect_stderr(StringIO()) as log:
            qr = json.loads(pair.authorize())
        self.assertEqual(log.getvalue(), "")
        http.assert_called_once_with(("127.0.0.1", 0), pair.Callback)
        request = opener.return_value.open.call_args.args[0]
        self.assertEqual(request.full_url, "https://mcp.notion.com/register")
        redirect = "http://127.0.0.1:55374/callback"
        self.assertEqual(json.loads(request.data)["redirect_uris"], [redirect])
        self.assertEqual(launch.call_args.args[0][1],
                         pair.authorization_url("id", redirect, server.state, qr["verifier"]))
        self.assertEqual(len(qr.pop("verifier")), 43)
        self.assertEqual(qr, dict(v=1, client="id", code="private-code", port=55374))


if __name__ == "__main__":
    unittest.main()
