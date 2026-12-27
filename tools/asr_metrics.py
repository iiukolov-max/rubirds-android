"""Summarize paired Android ASR results against a labeled corpus manifest."""
import argparse
from collections import defaultdict
import json
from pathlib import Path
import re
from statistics import median

def tokens(text):
    return re.findall(r"\w+", text.lower().replace("ё", "е"))

def edit_distance(reference, actual):
    row = list(range(len(actual) + 1))
    for i, expected in enumerate(reference, 1):
        next_row = [i]
        for j, recognized in enumerate(actual, 1):
            next_row.append(min(row[j] + 1, next_row[-1] + 1, row[j - 1] + (expected != recognized)))
        row = next_row
    return row[-1]

def summary(records, manifest):
    groups = defaultdict(list)
    for record in records:
        key = (record["engine"], manifest[record["sample"]].get("condition", "unknown"))
        groups[key].append(record)
    result = []
    for (engine, condition), rows in sorted(groups.items()):
        edits = words = false_no_speech = false_speech = 0
        scored_rows = exact_rows = same_species = same_count = multi_rows = multi_correct = 0
        decode = []
        partial = []
        for record in rows:
            expected = manifest[record["sample"]]
            ref = tokens(expected.get("reference", ""))
            if ref:
                edits += edit_distance(ref, tokens(record["transcript"]))
                words += len(ref)
                decode.append(record["decode_ms"])
                if record.get("first_partial_cpu_ms") is not None:
                    partial.append(record["first_partial_cpu_ms"])
            actual = [(x["code"], x["count"]) for x in record["observations"]]
            labels = expected.get("observations")
            if expected.get("kind") in {"digital silence", "no speech"}:
                false_no_speech += len(actual)
            elif (labels == [] or expected.get("kind") == "general speech") and actual:
                false_speech += len(actual)
            if labels:
                target = [(x["code"], x["count"]) for x in labels]
                scored_rows += 1
                exact_rows += actual == target
                same_species += [x[0] for x in actual] == [x[0] for x in target]
                same_count += [x[1] for x in actual] == [x[1] for x in target]
                if len(target) > 1:
                    multi_rows += 1
                    multi_correct += actual == target
        result.append(dict(engine=engine, condition=condition, samples=len(rows), reference_words=words,
                           word_errors=edits, wer=edits / words if words else None,
                           cold_ms=rows[0]["cold_ms"], median_decode_ms=median(decode) if decode else None,
                           median_first_partial_ms=median(partial) if partial else None,
                           false_observations_no_speech=false_no_speech, false_observations_speech=false_speech,
                           labeled_phrases=scored_rows, exact_observation_phrases=exact_rows,
                           correct_species_phrases=same_species, correct_count_phrases=same_count,
                           multispecies_phrases=multi_rows, exact_multispecies_phrases=multi_correct))
    return result

if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("manifest", type=Path)
    cli.add_argument("results", type=Path)
    args = cli.parse_args()
    manifest = json.loads(args.manifest.read_text(encoding="utf-8-sig"))
    records = [json.loads(line) for line in args.results.read_text(encoding="utf-8-sig").splitlines()]
    by_engine = defaultdict(list)
    for row in records:
        by_engine[row["engine"]].append(row["sample"])
    if len(by_engine) != 2 or any(sorted(samples) != sorted(manifest) for samples in by_engine.values()):
        cli.error("Both engines must contain one result per item in the manifest.")
    print(json.dumps(summary(records, manifest), ensure_ascii=False, indent=2))

