#!/usr/bin/env python3
"""Fake OAuth2 provider and Claude API for local testing. Approves every login. Never expose it.

GET  /authorize, POST /token   the OAuth2 provider (PKCE, one-time refresh tokens)
POST /v1/messages              the Claude API; add "stream": true for a slow stream
POST /v1/messages/count_tokens, GET /v1/models[/<id>]
GET  /revoke[?all=1]           reject current access tokens (all=1: refresh tokens too)
GET  /config?token_down=1      make /token fail; token_down=0 repairs it
GET  /config?drop=1            cut streams off halfway; drop=0 repairs it
GET  /stats                    number of token calls
"""
import base64
import hashlib
import json
import secrets
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qsl, urlencode, urlparse

TOKEN_SECONDS = 3600
lock = threading.Lock()
codes, access_tokens, refresh_tokens = {}, set(), set()
config = {"token_down": "0", "drop": "0"}
stats = {"token_calls": 0}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def reply(self, status, body, **headers):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        for name, value in headers.items():
            self.send_header(name, value)
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        url = urlparse(self.path)
        query = dict(parse_qsl(url.query))
        if url.path == "/authorize":
            code = secrets.token_hex(8)
            codes[code] = query
            answer = urlencode({"code": code, "state": query["state"]})
            self.reply(302, {}, Location=query["redirect_uri"] + "?" + answer)
        elif url.path == "/revoke":
            access_tokens.clear()
            if query.get("all") == "1":
                refresh_tokens.clear()
            self.reply(200, {})
        elif url.path == "/config":
            config.update(query)
            self.reply(200, config)
        elif url.path == "/stats":
            self.reply(200, stats)
        elif url.path == "/v1/models" or url.path.startswith("/v1/models/"):
            self.models(url.path.removeprefix("/v1/models").lstrip("/"))
        else:
            self.reply(404, {})

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        path = urlparse(self.path).path
        if path == "/token":
            self.token(dict(parse_qsl(body.decode())))
        elif path == "/v1/messages":
            self.messages(body)
        elif path == "/v1/messages/count_tokens":
            if self.has_valid_token():
                self.reply(200, {"input_tokens": 42})
        else:
            self.reply(404, {})

    def token(self, form):
        with lock:
            stats["token_calls"] += 1
            if config["token_down"] == "1":
                return self.reply(500, {"error": "server_error"})
            if not self.grant_is_valid(form):
                return self.reply(400, {"error": "invalid_grant"})
            access, refresh = secrets.token_hex(16), secrets.token_hex(16)
            access_tokens.add(access)
            refresh_tokens.add(refresh)
        self.reply(200, {"access_token": access, "refresh_token": refresh,
                         "token_type": "Bearer", "expires_in": TOKEN_SECONDS})

    @staticmethod
    def grant_is_valid(form):
        if form.get("grant_type") == "refresh_token":
            token = form.get("refresh_token")
            if token not in refresh_tokens:
                return False
            refresh_tokens.remove(token)
            return True
        login = codes.pop(form.get("code"), None)
        digest = hashlib.sha256(form.get("code_verifier", "").encode()).digest()
        challenge = base64.urlsafe_b64encode(digest).decode().rstrip("=")
        return (login is not None and challenge == login.get("code_challenge")
                and form.get("redirect_uri") == login.get("redirect_uri"))

    def error(self, status, kind, message):
        self.reply(status, {"type": "error", "error": {"type": kind, "message": message}})

    def has_valid_token(self):
        if self.headers.get("Authorization", "").removeprefix("Bearer ") in access_tokens:
            return True
        self.error(401, "authentication_error", "Invalid token")
        return False

    def models(self, model_id):
        if not self.has_valid_token():
            return
        model = {"type": "model", "id": "fake-model", "display_name": "Fake model"}
        if not model_id:
            self.reply(200, {"data": [model], "has_more": False, "first_id": "fake-model", "last_id": "fake-model"})
        elif model_id == model["id"]:
            self.reply(200, model)
        else:
            self.error(404, "not_found_error", "No such model")

    def messages(self, body):
        if not self.has_valid_token():
            return
        try:
            request = json.loads(body)
            valid = all(isinstance(block, dict) for block in request.get("system", []))
        except (ValueError, AttributeError):
            valid = False
        if not valid:
            return self.error(400, "invalid_request_error", "Invalid request body")
        if not request.get("stream"):
            return self.reply(200, {"type": "message", "role": "assistant",
                                    "content": [{"type": "text", "text": "Hello from the fake server"}]})
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Transfer-Encoding", "chunked")
        self.end_headers()
        for number in range(4):
            if number == 2 and config["drop"] == "1":
                self.close_connection = True
                return
            event = f"event: ping\ndata: {number}\n\n".encode()
            self.wfile.write(b"%x\r\n%s\r\n" % (len(event), event))
            self.wfile.flush()
            time.sleep(0.2)
        self.wfile.write(b"0\r\n\r\n")


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 9911
    print(f"Fake server on http://127.0.0.1:{port}", flush=True)
    ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()
