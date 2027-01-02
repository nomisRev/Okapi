"""Check both halves of every WebSocket conversation, including the closing handshake."""
import argparse
from collections import Counter
import json
from pathlib import Path


def coalesced_pongs(path):
    # RFC 6455, 5.5.3 permits answering only the most recent pending Ping.
    # Require the last payload and an ordered subset of the ten distinct replies.
    received = json.loads(path.read_text())["received"]
    expected = iter([["pong", f"payload-{i}"] for i in range(10)])
    return received and received[-1] == ["pong", "payload-9"] and all(pong in expected for pong in received)


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("reports", type=Path)
parser.add_argument("--strict", action="store_true", help="reject known failures too")
args = parser.parse_args()
known = {
    ("jdk", "7.7.8"): ("OK", "UNCLEAN"),
    ("okhttp", "7.1.5"): ("OK", "UNCLEAN"),
    ("okhttp", "7.5.1"): ("FAILED", "WRONG CODE"),
}
for case in Path(__file__).with_name("okhttp-utf8.txt").read_text().splitlines():
    known["okhttp", case] = ("FAILED", "FAILED")

expected = None
failures = []
for mode, agents in [("fuzzingclient", {"netty-server"}), ("fuzzingserver", {"netty", "jdk", "okhttp"})]:
    report = json.loads((args.reports / mode / "index.json").read_text())
    if report.keys() != agents:
        raise SystemExit(f"Wrong agents in {mode}: {list(report)}")
    for agent, rows in report.items():
        if len(rows) != 246 or (expected is not None and rows.keys() != expected):
            raise SystemExit(f"Incomplete or inconsistent Autobahn cases for {agent}: {len(rows)}")
        expected = rows.keys()
        outcomes = Counter()
        for case, row in rows.items():
            pair = row["behavior"], row["behaviorClose"]
            outcomes[pair] += 1
            if pair in {("OK", "OK"), ("NON-STRICT", "OK")}:
                continue
            if case in {"7.1.6", "7.13.1", "7.13.2"} and pair == ("INFORMATIONAL", "INFORMATIONAL"):
                continue
            if not args.strict and agent == "jdk" and case == "2.10" and pair == ("FAILED", "OK"):
                if coalesced_pongs(args.reports / mode / "jdk_case_2_10.json"):
                    print("jdk 2.10 combined pending Ping replies (RFC 6455, 5.5.3)")
                    continue
            if args.strict or known.get((agent, case)) != pair:
                failures.append(f"{agent} {case} {pair} {row['reportfile']}")
        print(agent, dict(outcomes))
if failures:
    raise SystemExit("\n".join(failures))
