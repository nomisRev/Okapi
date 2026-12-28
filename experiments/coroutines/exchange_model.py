"""Bounded interleavings of two first registrars, a collector and close.
Run with python3 -B experiments/coroutines/exchange_model.py.
"""
from collections import deque
from typing import NamedTuple


class State(NamedTuple):
    gate: str = "empty"
    lock: str = ""
    upload: str = "load"
    stream: str = "load"
    collector: str = "load"
    close: str = "exchange"
    snapshot: tuple = ()


def moves(s, fault):
    # Independent resource owners. Tracking can be published by only one CAS.
    for name in ("upload", "stream", "collector"):
        pc = getattr(s, name)
        if name == "collector" and s.stream not in ("registered", "rejected"):
            continue
        def step(value, **changes):
            return s._replace(**{name: value}, **changes)
        label = f"{name}.{pc}"
        if pc == "load":
            yield label, step({"empty": "publish", "tracking": "lock", "closed": "rejected"}[s.gate])
        elif pc == "publish":
            if s.gate == "empty":
                yield label, step("lock", gate="tracking")
            else:
                yield label, step("rejected" if s.gate == "closed" else "lock")
        elif pc == "lock" and not s.lock:
            yield label, step("check", lock=name)
        elif pc == "check":
            if s.gate == "closed" and fault != "no recheck":
                yield label, step("rejected", lock="")
            else:
                # Close may run between accepting and writing under the lock.
                yield label, step("write")
        elif pc == "write":
            yield label, step("registered", lock="")
        elif pc == "lock" and s.lock and fault == "abandon waiter" and name != "collector":
            yield f"{name}.cancel", step("lost")

    if s.close == "exchange":
        if fault == "split close" and s.gate == "empty":
            yield "close.sawEmpty", s._replace(close="skip")
        else:
            wait = s.gate == "tracking" and fault != "no barrier"
            yield "close.exchange", s._replace(gate="closed", close="barrier" if wait else "read")
    elif s.close == "skip":
        yield "close.skip", s._replace(gate="closed", close="done", snapshot=(False, False, False))
    elif s.close == "barrier" and not s.lock:
        yield "close.barrier", s._replace(close="read")
    elif s.close == "read":
        yield "close.snapshot", s._replace(close="done", snapshot=registered(s))


def registered(s):
    return tuple(pc == "registered" for pc in (s.upload, s.stream, s.collector))


def explore(fault=None):
    todo = deque([(State(), [])])
    seen = set()
    outcomes = set()
    while todo:
        s, history = todo.popleft()
        if s in seen:
            continue
        seen.add(s)
        steps = list(moves(s, fault))
        if not steps:
            complete = all(pc in ("registered", "rejected") for pc in (s.upload, s.stream, s.collector))
            if not complete or s.snapshot != registered(s) or (s.snapshot[2] and not s.snapshot[1]):
                return history
            outcomes.add(s.snapshot)
        for label, nxt in steps:
            todo.append((nxt, history + [label]))
    # Upload accepted or rejected, crossed with stream rejected, unread or collected.
    assert len(outcomes) == 6
    print(len(seen), "states,", len(outcomes), "valid outcomes")
    return None


if __name__ == "__main__":
    violation = explore()
    assert violation is None, violation
    for fault in ("split close", "no recheck", "no barrier", "abandon waiter"):
        history = explore(fault)
        assert history is not None, fault
        print(fault, "->", " ".join(history))
