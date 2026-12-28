"""One trusted in-memory slot, scoped to one test issuer. Opaque bytes plus a revision."""
from http.server import BaseHTTPRequestHandler
from threading import Condition
from time import monotonic


class Slot:
    def __init__(self, now=monotonic):
        self.now = now
        self.changed = Condition()
        self.revision = self.serial = 0
        self.owner = self.payload = None
        self.deadline = 0
        self.time = 0  # Guest test clock, separate from the lease clock.
        self.calls = []
        self.reject = None

    def execute(self, command):
        line, _, body = command.partition("\n")
        op, _, arg = line.partition(" ")
        with self.changed:
            self.calls.append(op)
            if self.reject == op:
                raise RuntimeError("store offline")
            if op == "read":
                return self.reply(payload=self.payload)
            if op == "finish":
                if self.owner != int(arg) or self.now() >= self.deadline:
                    return self.reply(accepted=False)
                self.payload = body
                self.owner = None
                self.revision += 1
                self.changed.notify_all()
                return self.reply(accepted=True)
            assert op in ("claim", "try", "join")
            while self.revision == int(arg):
                remaining = self.deadline - self.now()
                if self.owner is None or remaining <= 0:
                    if op == "join":
                        return self.reply()
                    self.serial += 1
                    self.owner = self.serial
                    self.deadline = self.now() + 1.5
                    return self.reply(lease=self.owner)
                if op == "try":
                    return self.reply()
                self.changed.wait(remaining)
            return self.reply(payload=self.payload)

    def reply(self, **fields):
        return dict(time=self.time, revision=self.revision, **fields)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def answer(self, status, body=b"", headers=None):
        # No synthetic Date. The key clock starts at the Unix epoch.
        self.send_response_only(status)
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        if status != 304:
            self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class Coordinator(Handler):
    def do_POST(self):
        import json
        if self.path != "/slot" or "Authorization" in self.headers:
            return self.answer(400)
        size = int(self.headers["Content-Length"])
        message = self.rfile.read(size).decode()
        try:
            result = self.server.slot.execute(message)
            self.answer(200, json.dumps(result).encode(), {"Content-Type": "text/plain"})
        except RuntimeError:
            self.answer(503)


def check_fencing():
    clock = [0]
    slot = Slot(lambda: clock[0])
    old = slot.execute("claim 0")["lease"]
    assert "lease" not in slot.execute("try 0")
    clock[0] += 2
    new = slot.execute("claim 0")["lease"]
    assert new != old and slot.execute(f"finish {new}\ncurrent")["accepted"]
    assert not slot.execute(f"finish {old}\nlate")["accepted"]
    assert slot.execute("claim 0")["payload"] == "current"
    assert slot.execute("read")["revision"] == 1
