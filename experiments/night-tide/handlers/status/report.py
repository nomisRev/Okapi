"""Condense JMH output into CSV. Preserve fork means so bimodal measurements stay visible."""
import csv
import json
from pathlib import Path
from statistics import mean
import sys


def report(inputs, output):
    rows = csv.writer(output, lineterminator="\n")
    rows.writerow(["build", "benchmark", "ns/op", "error_99.9", "B/op", "ns/op by fork", "B/op by fork"])
    for path in inputs:
        for record in json.loads(path.read_text()):
            latency = record["primaryMetric"]
            allocation = record["secondaryMetrics"]["gc.alloc.rate.norm"]
            assert latency["scoreUnit"] == "ns/op" and allocation["scoreUnit"] == "B/op"
            rows.writerow([path.stem, record["benchmark"].split(".")[-1],
                           round(latency["score"], 3), round(latency["scoreError"], 3),
                           round(allocation["score"], 3),
                           *(" ".join(f"{mean(fork):.3f}" for fork in metric["rawData"])
                             for metric in (latency, allocation))])


if __name__ == "__main__":
    report([Path(arg) for arg in sys.argv[1:]], sys.stdout)
