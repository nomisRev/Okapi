"""Deterministic JWKS read schedules, in seconds. Run python3 simulate.py from any directory."""
from dataclasses import dataclass
from math import ceil
from statistics import median


@dataclass(frozen=True)
class Policy:
    name: str
    reserve: bool = False
    split: bool = False
    gap: int = 0
    after_miss: bool = False
    protect_expiry: bool = False


CURRENT = Policy("4.11")
PROTECT = Policy("protect expiry", protect_expiry=True)
POLICIES = (
    CURRENT, Policy("reserve one", reserve=True), Policy("split 9+1", split=True),
    Policy("gap 5", gap=5), Policy("gap 30", gap=30), Policy("gap 60", gap=60),
    Policy("reserve + gap 5", reserve=True, gap=5),
    Policy("gap 60 after miss", gap=60, after_miss=True),
    PROTECT,
)


class Budget:
    """Token bucket with the same refill anchor as Jwks.State.again."""
    def __init__(self, capacity, period):
        self.capacity = self.left = capacity
        self.period = period
        self.since = 0

    def take(self, now, floor=0):
        restored = min(self.capacity, self.left + (now - self.since) // self.period)
        if restored <= floor:
            return False
        if restored == self.capacity:
            self.since = now
        else:
            self.since += (restored - self.left) * self.period
        self.left = restored - 1
        return True


class Verifier:
    """One verifier with one complete, cacheable document and distinct named keys."""
    def __init__(self, policy, *, strict=False, offline=range(0), retry=60):
        self.policy = policy
        self.normal = Budget(9, 75) if policy.split else Budget(10, retry)
        self.scheduled = Budget(1, 300) if policy.split else None
        self.refresh, self.limit = (15, 15) if strict else (300, 900)
        self.offline = offline
        self.validated = None
        self.miss_read = False
        self.failed = None
        self.keys = ""
        self.reads = []

    def allow(self, t, due):
        if self.failed is not None and t - self.failed < 1:
            return False
        pace = not self.policy.after_miss or self.miss_read
        if pace and self.validated is not None and not due and t - self.validated < self.policy.gap:
            return False
        if due and self.scheduled and self.scheduled.take(t):
            return True
        protected = self.policy.reserve and self.validated is not None and not due
        if self.policy.protect_expiry and self.validated is not None:
            # With one read left, would spending it leave no refill by hard expiry?
            bucket = self.normal
            refill = t + bucket.period - (t - bucket.since) % bucket.period
            protected = t < self.validated + self.limit < refill
        return self.normal.take(t, floor=1 if protected else 0)

    def verify(self, t, kid, published):
        due = self.validated is not None and t - self.validated >= self.refresh
        fresh_read = False
        if (kid not in self.keys or due) and self.allow(t, due):
            self.reads.append(t)
            if t in self.offline:
                self.failed = t
            else:
                self.miss_read = self.validated is not None and not due and kid not in published
                self.keys, self.validated, self.failed = published, t, None
                fresh_read = True
        if self.validated is None or t - self.validated >= self.limit:
            return "KeysUnavailable"
        if kid in self.keys:
            return "Accepted"
        return "UnknownKey" if fresh_read else "KeysUnavailable"


def continuous(policy, seconds, *, strict=False, retry=60):
    v = Verifier(policy, strict=strict, retry=retry)
    assert v.verify(0, "A", "A") == "Accepted"
    blocked = []
    for t in range(1, seconds):
        v.verify(t, "X", "A")
        if v.verify(t, "A", "A") == "KeysUnavailable":
            blocked.append(t)
    return v.reads, blocked


def rotation(policy, publish, *, traffic, offline=range(0), retire=False, one_miss=False):
    """Report the first second B works, how long A was accepted after removal and the read trace."""
    v = Verifier(policy, offline=offline)
    assert v.verify(0, "A", "A") == "Accepted"
    last_old = None
    for t in range(1, max(publish, offline.stop) + 1000):
        doc = "A" if t < publish else ("B" if retire else "AB")
        if traffic or (one_miss and t == 1):
            v.verify(t, "X", doc)
        if t < publish:
            continue
        if retire and v.verify(t, "A", doc) == "Accepted":
            assert t - v.validated < 900
            last_old = t
        if v.verify(t, "B", doc) == "Accepted":
            return t, (last_old + 1 - publish if last_old is not None else 0), v.reads
    raise AssertionError("B did not become available")


def baseline():
    """Expected times also asserted by RefreshProbe.kt against the real HTTP adapter."""
    base = CURRENT
    reads, blocked = continuous(base, 61, strict=True)
    assert reads == list(range(10)) + [60] and blocked == list(range(24, 60))
    t, _, reads = rotation(base, 10, traffic=True)
    assert t == 60 and reads == list(range(10)) + [60]
    t, old, reads = rotation(base, 8, traffic=True, offline=range(8, 907), retire=True)
    assert (t, old) == (960, 899) and reads == list(range(10)) + list(range(60, 961, 60))


def stats(values):
    ordered = sorted(values)
    return f"{median(ordered):g}/{ordered[ceil(.95 * len(ordered)) - 1]}/{ordered[-1]}"


def sensitivity():
    print("\n| Recovery near expiry | At 900 | At 907 | At 908 | All 900–959 |")
    print("|---|---:|---:|---:|---:|")
    for policy in (CURRENT, PROTECT):
        delays = [rotation(policy, 8, traffic=True, offline=range(8, t), retire=True)[0] - t
                  for t in range(900, 960)]
        print(f"| {policy.name} | {delays[0]} | {delays[7]} | {delays[8]} | {stats(delays)} |")

    print("\n| Strict 15s lifetime | Refill interval | GETs 20m | Known key unavailable |")
    print("|---|---:|---:|---:|")
    for policy, retry in [(CURRENT, 60), (CURRENT, 15), (Policy("gap 15", gap=15), 15)]:
        reads, blocked = continuous(policy, 1200, strict=True, retry=retry)
        print(f"| {policy.name} | {retry} | {len(reads)} | {len(blocked)} |")


def compare(policy):
    reads, blocked = continuous(policy, 1200)
    assert not blocked
    assert len(reads) <= 29
    # In steady state each successful read would install B, whoever asked for the read.
    steady = [rotation(policy, t, traffic=True)[0] - t for t in range(900, 1200)]
    early = [rotation(policy, t, traffic=False)[0] - t for t in range(1, 61)]
    after_one = rotation(policy, 2, traffic=False, one_miss=True)[0] - 2
    recover = [rotation(policy, 8, traffic=True, offline=range(8, t))[0] - t for t in range(250, 370)]
    available, old, _ = rotation(policy, 8, traffic=True, offline=range(8, 907), retire=True)
    _, strict_blocked = continuous(policy, 1200, strict=True)
    print(f"| {policy.name} | {sum(t < 10 for t in reads)} | {len(reads)} | {stats(early)} | {after_one} | "
          f"{stats(steady)} | {stats(recover)} | {old} | {available-907} | {len(strict_blocked)} |")


if __name__ == "__main__":
    baseline()
    print("| Policy | GETs 10s | GETs 20m | Quiet | After one | Busy | Recovery | Old accepted | Delay after 907 | Strict unavailable |")
    print("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for policy in POLICIES:
        compare(policy)
    sensitivity()
