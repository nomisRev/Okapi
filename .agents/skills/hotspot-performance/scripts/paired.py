"""Compare balanced forks from typed-http CSVs. Lower is better for each metric."""
import argparse
import csv
import math
from collections import defaultdict
from statistics import median


def summarize(stream, base, candidate, filters):
    reader = csv.DictReader(stream)
    fields = reader.fieldnames or []
    if not fields or len(fields) != len(set(fields)):
        raise ValueError("missing or duplicate column names")

    def column(*names):
        found = [name for name in names if name in fields]
        if len(found) != 1:
            raise ValueError(f"expected exactly one of {names}")
        return found[0]

    arm = column("client", "build")
    pair = column("fork", "pair")
    metrics = [name for name in ("wall_ns", "cpu_ns", "bytes") if name in fields]
    if not metrics or base == candidate:
        raise ValueError("need a metric and two distinct variants")
    dimensions = [name for name in fields if name not in [arm, pair, *metrics]]
    groups = defaultdict(lambda: defaultdict(dict))
    for row in reader:
        if None in row or None in row.values():
            raise ValueError(f"malformed row at line {reader.line_num}")
        if row[arm] not in (base, candidate) or any(row.get(k) != v for k, v in filters.items()):
            continue
        key = tuple(row[d] for d in dimensions)
        arms = groups[key][row[pair]]
        if not row[pair].strip() or row[arm] in arms:
            raise ValueError(f"empty or duplicate pair identifier at line {reader.line_num}")
        arms[row[arm]] = row

    if not groups:
        raise ValueError("no matching rows")
    output = []
    for key, pairs in sorted(groups.items()):
        label = " ".join(f"{d}={v}" for d, v in zip(dimensions, key))
        for number, arms in pairs.items():
            if len(arms) != 2:
                raise ValueError(f"{label} {pair}={number} is unpaired. Select a shared case or campaign.")
        for metric in metrics:
            rows = [(arms[base][metric], arms[candidate][metric]) for arms in pairs.values()]
            if metric == "cpu_ns" and all(a == b == "" for a, b in rows):
                continue
            if any(not x or not math.isfinite(float(x)) for row in rows for x in row):
                raise ValueError(f"{label} missing or nonfinite {metric}")
            left, right = zip(*[(float(a), float(b)) for a, b in rows])
            delta = [b - a for a, b in zip(left, right)]
            wins = sum(d < 0 for d in delta)
            output.append(f"{label} {metric} {base}={stats(left)} {candidate}={stats(right)} "
                          f"paired_delta={median(delta):+.1f} wins={wins}/{len(delta)} ties={delta.count(0)}")
    if not output:
        raise ValueError("no measurements")
    return output


def stats(values):
    return f"{median(values):.1f}[{min(values):.1f},{max(values):.1f}]"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", type=argparse.FileType("r", encoding="utf-8"), help="CSV file or - for stdin")
    parser.add_argument("base")
    parser.add_argument("candidate")
    parser.add_argument("--case")
    parser.add_argument("--campaign")
    args = parser.parse_args()
    filters = {k: v for k, v in vars(args).items() if k in ("case", "campaign") and v is not None}
    try:
        for line in summarize(args.file, args.base, args.candidate, filters):
            print(line)
    except (ValueError, csv.Error) as error:
        parser.error(str(error))
