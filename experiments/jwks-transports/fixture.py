"""A single trusted issuer, with the same in-process coordinator for WIT and HTTP."""
from contextlib import contextmanager
import json
from math import ceil
from pathlib import Path
import sys
from threading import Condition
from time import monotonic, perf_counter_ns

HERE = Path(__file__).resolve().parent
OUT = HERE.parents[1] / "build/phase415"
sys.path.insert(0, str(HERE.parent / "jwks-host-cache"))
from probe import Coordinator, Issuer, sample, serve


class Slot:
    def __init__(self, generation, fault=None, now=monotonic, wait=False):
        self.lock = Condition()
        self.wait = wait
        self.generation, self.fault, self.now = generation, fault, now
        self.serial = self.revision = self.deadline = 0
        self.value = None
        self.calls = []

    def execute(self, message):
        command = json.loads(message)
        op = command["op"]
        with self.lock:
            self.calls.append(op)
            observed = command["generation"], command["revision"]
            if self.wait and op in ("Refresh", "JoinOnly") and observed == (self.generation, self.revision):
                # Only the external HTTP worker can park here. Never block a synchronous WIT import.
                remaining = self.deadline - self.now()
                if remaining > 0:
                    self.lock.wait(timeout=min(.5, remaining))
            now = self.now()
            active = now < self.deadline
            same = observed == (self.generation, self.revision)

            def reply(outcome, **fields):
                return dict(outcome=outcome, generation=self.generation, revision=self.revision, **fields)

            if op == "commit":
                if self.fault == "expired" or not same or not active or self.serial != command["ticket"]:
                    return reply("lost")
                self.value = command["value"]
                self.deadline = 0
                self.revision += 1
                self.lock.notify_all()
                if self.fault == "ambiguous":
                    return reply("unknown")
                return reply("committed", ticket=self.serial)
            assert op in ("read", "Refresh", "IfIdle", "JoinOnly")
            if op == "read" or not same or (active and op == "IfIdle") or (not active and op == "JoinOnly"):
                return reply("current", value=self.value)
            if active:
                return reply("busy")
            self.deadline = now + 1.5
            self.serial += 1
            return reply("owner", ticket=self.serial)


def check_fencing():
    clock = [0]
    slot = Slot(7, now=lambda: clock[0])

    def call(op, ticket=0, generation=7):
        return slot.execute(json.dumps(dict(op=op, revision=0, generation=generation, ticket=ticket, value="ok")))

    assert call("JoinOnly")["outcome"] == "current"
    first = call("Refresh")["ticket"]
    assert call("JoinOnly")["outcome"] == "busy"
    assert call("IfIdle")["outcome"] == "current"
    clock[0] = 2
    assert call("commit", first)["outcome"] == "lost"
    second = call("IfIdle")["ticket"]
    assert first != second and call("commit", first)["outcome"] == "lost"
    assert call("commit", second, generation=6)["outcome"] == "lost"
    assert call("commit", second)["outcome"] == "committed"
    assert call("Refresh")["value"] == "ok"


@contextmanager
def hosts():
    with serve(Issuer) as issuer, serve(Coordinator) as store:
        issuer.reads, issuer.metadata = [], {}
        issuer.tag, issuer.delay = '"a"', 0
        yield issuer, store


def check_rotation(request, issuer, a, b, shared):
    issuer.delay = 0
    assert request(a["RS256"]) == 200
    assert request(a["otherAudience"]) == 401
    assert request(a["otherScope"]) == 403
    if shared:
        before = len(issuer.reads)
        assert request(a["unknownKid"]) == 401
        assert issuer.reads[before:] == [("/jwks.json", '"a"', False)]
    issuer.tag, issuer.body = '"b"', {"keys": b["keys"]}
    assert request(b["RS256"]) == 200
    if shared:
        assert issuer.reads[-1] == ("/jwks.json", '"a"', False)
    assert request(a["ES256"]) == 401
    if shared:
        assert issuer.reads[-1] == ("/jwks.json", '"b"', False)


def measure(label, count, request, issuer, store, uncached):
    reads, calls = len(issuer.reads), len(store.slot.calls)
    times = []
    for _ in range(count):
        start = perf_counter_ns()
        status = request()
        times.append((perf_counter_ns() - start) / 1e6)
        assert status == 200, (label, status)
    times.sort()
    delta = len(issuer.reads) - reads
    assert delta == (count if uncached else 0), (label, delta)
    assert all(path == "/jwks.json" and not auth for path, _, auth in issuer.reads)
    print(label, f"n={count} p50={times[(count - 1) // 2]:.3f} p95={times[ceil(.95 * count)-1]:.3f} ms",
          "issuer", delta, "coordinator", len(store.slot.calls) - calls, flush=True)
