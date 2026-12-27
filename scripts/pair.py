"""Authorize Agenda in the Mac browser. Only the phone exchanges the code."""

import base64
import hashlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from pathlib import Path
import secrets
import subprocess
import sys
from tempfile import TemporaryDirectory
import time
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import build_opener, HTTPRedirectHandler, Request


ISSUER = "https://mcp.notion.com"
RESOURCE = ISSUER + "/mcp"
LOOPBACK = "127.0.0.1"


class PairingError(Exception):
    """Safe to show in Terminal. Never include a URL, QR payload or server error body."""


class NoRedirects(HTTPRedirectHandler):
    def redirect_request(self, *args):
        raise PairingError("Unexpected redirect during Notion registration.")


def register(redirect):
    # A new, public native client is bound to this one local callback. The phone
    # retains its client ID alongside the rotating grant after the exchange.
    body = {
        "client_name": "Agenda for Light Phone",
        "redirect_uris": [redirect],
        "grant_types": ["authorization_code", "refresh_token"],
        "response_types": ["code"],
        "token_endpoint_auth_method": "none",
        "scope": "default",
    }
    request = Request(ISSUER + "/register", data=json.dumps(body).encode(), headers={
        "Accept": "application/json", "Content-Type": "application/json",
        "User-Agent": "Agenda-LightPhone/0.1",
    })
    with build_opener(NoRedirects()).open(request, timeout=20) as response:
        registration = json.loads(response.read(65536))
    client = registration.get("client_id")
    if (not isinstance(client, str) or not client.strip()
            or registration.get("token_endpoint_auth_method", "none") != "none"):
        raise PairingError("Notion did not register a public client. Try again.")
    return client


def authorization_url(client, redirect, state, verifier):
    digest = hashlib.sha256(verifier.encode("ascii")).digest()
    challenge = base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")
    return ISSUER + "/authorize?" + urlencode({
        "client_id": client, "redirect_uri": redirect, "response_type": "code",
        "resource": RESOURCE, "scope": "default", "prompt": "consent",
        "code_challenge_method": "S256", "code_challenge": challenge, "state": state,
    })


def parse_callback(path, state):
    """Ignore unrelated requests. Only a matching callback can end sign-in."""
    if not path.startswith("/callback?"):
        return None
    try:
        params = parse_qs(urlsplit(path).query, keep_blank_values=True, max_num_fields=16)
    except ValueError:
        return None
    if (params.get("state") != [state]
            or ("iss" in params and params["iss"] != [ISSUER])):
        return None
    codes = params.get("code", [])
    if "error" in params or len(codes) != 1 or not codes[0].strip():
        return ""
    return codes[0]


class Callback(BaseHTTPRequestHandler):
    timeout = 2

    def log_message(self, *args):
        # The default logger would print the authorization code.
        pass

    def do_GET(self):
        if self.headers.get_all("Host") != [f"{LOOPBACK}:{self.server.server_port}"]:
            self.send_error(400)
            return
        if self.server.code is None:
            code = parse_callback(self.path, self.server.state)
            if code is None:
                self.send_error(400)
                return
            self.server.code = code
            # Remove the code from the address bar before showing instructions.
            self.server.deadline = time.monotonic() + 2
            self.send_response(303)
            self.send_header("Location", "/done")
            body = b""
        elif self.path == "/done":
            self.server.deadline = 0
            self.send_response(200)
            body = (b"Scan the code in the Agenda window on this Mac. You can close this tab."
                    if self.server.code else b"Sign-in canceled. You can close this tab.")
        else:
            self.send_error(404)
            return
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def authorize():
    with HTTPServer((LOOPBACK, 0), Callback) as server:
        port = server.server_port
        redirect = f"http://{LOOPBACK}:{port}/callback"
        client = register(redirect)
        verifier = secrets.token_urlsafe(32)
        server.state = secrets.token_urlsafe(32)
        server.code = None
        server.deadline = time.monotonic() + 600
        url = authorization_url(client, redirect, server.state, verifier)
        if subprocess.run(["/usr/bin/open", url], stderr=subprocess.DEVNULL).returncode:
            raise PairingError("Could not open your browser.")
        while time.monotonic() < server.deadline:
            server.timeout = max(0, server.deadline - time.monotonic())
            server.handle_request()
        if server.code is None:
            raise PairingError("Sign-in timed out. Run pair.command to try again.")
        if not server.code:
            raise PairingError("Sign-in canceled.")
        return json.dumps({
            "v": 1, "client": client, "code": server.code, "verifier": verifier, "port": port,
        }, separators=(",", ":")).encode("ascii")


def main():
    print("Agenda for Light Phone\n"
          "Notion can grant read and write access across your workspace.\n"
          "Agenda only reads your calendar. Review the permissions before approving.\n"
          "Turn off screen sharing and open the scanner in Agenda on your phone.")
    with TemporaryDirectory(prefix="agenda-") as folder:
        # Build first so the code is ready to scan immediately after consent.
        display = Path(folder) / "Agenda"
        subprocess.run(["/usr/bin/swiftc", "-module-cache-path", Path(folder) / "cache",
                        Path(__file__).with_suffix(".swift"), "-o", display], check=True)
        print("Choose your workspace in the browser. Keep this window open.")
        # Pass the one-time credential only via an anonymous pipe.
        subprocess.run([display], input=authorize(), check=True)


if __name__ == "__main__":
    try:
        main()
    except PairingError as error:
        sys.exit(str(error))
    except KeyboardInterrupt:
        sys.exit("Canceled.")
    except subprocess.CalledProcessError:
        sys.exit("Could not display the code. Check your Xcode Command Line Tools and retry.")
    except (OSError, ValueError, AttributeError):
        sys.exit("Could not connect to Notion. Check your internet connection and retry.")
