"""Bounded model of the exchange entry stack. Run without python -O."""
from collections import deque
from typing import NamedTuple


# Two uploads, one stream, one collector. A phase is either "load", the head the CAS
# expects (a tuple), or the final decision. Snapshot None means open.
class State(NamedTuple):
    head: tuple = ()
    phase: tuple = ("load",) * 4
    accepted: tuple = ()
    snapshot: tuple | None = None


def moves(s, fault):
    if s.snapshot is None:
        yield "close", s._replace(snapshot=s.head)
    for i, pc in enumerate(s.phase):
        if i == 3 and s.phase[2] not in ("in", "out"):
            continue

        def update(value, **changes):
            return s._replace(phase=s.phase[:i] + (value,) + s.phase[i + 1:], **changes)

        if pc == "load":
            yield f"{i}.load", update(s.head if s.snapshot is None else "out")
        elif isinstance(pc, tuple):
            if fault == "abandon":
                yield f"{i}.cancel", update("lost")
            if fault == "store" or (s.snapshot is None and (fault == "overwrite" or pc == s.head)):
                yield f"{i}.publish", update("in", head=(i,) + pc, accepted=s.accepted + (i,))
            else:
                yield f"{i}.retry", update("load")


def valid(s, fault):
    if "lost" in s.phase or s.snapshot is None:
        return False
    # Close scans newest first. It sees a started job before the corresponding body.
    uploads = []
    started = False
    action = "reject"
    for entry in s.snapshot:
        if entry == 3:
            started = True
        elif entry == 2:
            action = "join" if started else "discard"
        elif fault == "reverse":
            uploads.append(entry)
        else:
            uploads.insert(0, entry)
    expected = "join" if 3 in s.accepted else "discard" if 2 in s.accepted else "reject"
    return (s.snapshot[::-1] == s.accepted and action == expected
            and uploads == [i for i in s.accepted if i < 2]
            and (3 not in s.accepted or 2 in s.accepted))


def explore(fault=None):
    seen = set()
    todo = deque([(State(), [])])
    outcomes = set()
    while todo:
        s, path = todo.popleft()
        if s in seen:
            continue
        seen.add(s)
        steps = list(moves(s, fault))
        if not steps:
            if not valid(s, fault):
                return path
            outcomes.add(s.accepted)
        for label, nxt in steps:
            todo.append((nxt, path + [label]))
    assert len(outcomes) == 35
    print(len(seen), "states,", len(outcomes), "ordered outcomes")


if __name__ == "__main__":
    violation = explore()
    assert violation is None, violation
    for bug in ("store", "overwrite", "abandon", "reverse"):
        path = explore(bug)
        assert path is not None, bug
        print(bug, "->", " ".join(path))
