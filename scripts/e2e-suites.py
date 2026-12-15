#!/usr/bin/env python3
"""Read the device-test assignments for local runs and GitHub CI."""

import argparse
from dataclasses import dataclass, field
import json
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = Path("scripts/e2e-suites.txt")
TESTS = Path("app/src/androidTest")
SHARDS = ("library", "reader-chrome", "notes-pictures", "search-selection-access-polish", "persistence-style")
ACCEPTANCE = "AcceptanceTest"


@dataclass
class Suite:
    path: Path
    name: str
    visual: bool
    methods: list = field(default_factory=list)


def discover_suites():
    # Device tests are top-level JUnit classes. Read annotations separately from declarations
    # so a file can contain several classes, and a class can mix visual and functional tests.
    declaration = re.compile(
        r"^\s*(?:@[\w.]+(?:\([^)]*\))?\s*)*"
        r"(?:(?:public|internal|private|open|abstract)\s+)*(class|fun)\s+(\w+)"
    )
    suites = {}
    for source in sorted((ROOT / TESTS).rglob("*.kt")):
        code = re.sub(r"/\*.*?\*/|//[^\n]*", "", source.read_text(), flags=re.S)
        package = re.search(r"^package\s+([\w.]+)", code, re.M)
        if not package:
            continue
        annotations = set()
        suite = None
        for line in code.splitlines():
            annotations.update(re.findall(r"@(?:\w+\.)*(Test|VisualReview)\b", line))
            match = declaration.match(line)
            if not match:
                continue
            kind, name = match.groups()
            if kind == "class" and not line[0].isspace():
                suite = Suite(source.relative_to(ROOT), f"{package[1]}.{name}", "VisualReview" in annotations)
                if name in suites:
                    raise ValueError(f"{suite.path}: duplicate device-test class name {name}")
                suites[name] = suite
            elif kind == "fun" and suite and "Test" in annotations:
                suite.methods.append((name, "VisualReview" in annotations))
            annotations.clear()
    return {name: suite for name, suite in suites.items() if suite.methods}


def load_plan():
    suites = discover_suites()
    assignments, features, errors = {}, {}, []
    for line_no, line in enumerate((ROOT / MANIFEST).read_text().splitlines(), 1):
        fields = line.split(maxsplit=2)
        if not fields or fields[0].startswith("#"):
            continue
        key = fields[0]
        if re.fullmatch(r"f\d\d", key):
            if len(fields) != 3 or fields[1] not in ("1", "2"):
                errors.append(f"{MANIFEST}:{line_no}: assign {key} to acceptance part 1 or 2 and give it a report label.")
            elif key in features:
                errors.append(f"{MANIFEST}:{line_no}: {key} is assigned more than once. Keep one acceptance part.")
            else:
                features[key] = fields[1:]
            continue
        if len(fields) != 2 or fields[1] not in (*SHARDS, "visual"):
            errors.append(f"{MANIFEST}:{line_no}: expected <ClassName> <shard> (shards: {', '.join(SHARDS)}, visual).")
        elif key in assignments:
            errors.append(f"{MANIFEST}:{line_no}: {key} is assigned more than once. Keep one shard.")
        else:
            assignments[key] = fields[1]

    for name, shard in assignments.items():
        suite = suites.get(name)
        if not suite or name == ACCEPTANCE:
            errors.append(f"{MANIFEST}: {name} has no device-test class for this entry. Remove or correct the line.")
        elif shard == "visual" and not suite.visual and not all(visual for _, visual in suite.methods):
            errors.append(f"{suite.path}: {suite.name} has functional tests. Assign it to a functional shard.")

    for name, suite in suites.items():
        if name != ACCEPTANCE and name not in assignments and not suite.visual:
            errors.append(
                f'{suite.path} has @Test methods but {suite.name} is not in {MANIFEST}. '
                f'Add the line "{name} <shard>" (shards: {", ".join(SHARDS)}), or annotate the class @VisualReview.'
            )

    if "f02" not in features or "f15" not in features or features["f02"][0] != features["f15"][0]:
        errors.append(f"{MANIFEST}: f02 and f15 require the same acceptance part for the process-kill run.")
    if ACCEPTANCE not in suites:
        raise ValueError(f"{TESTS}: no {ACCEPTANCE} class with @Test methods.")
    methods = {}
    for method, _ in suites[ACCEPTANCE].methods:
        match = re.match(r"(f\d\d)_", method)
        if not match or match[1] not in features:
            errors.append(f"{suites[ACCEPTANCE].path}: {method} is in no acceptance part. Assign its fNN ID in {MANIFEST}.")
        elif match[1] in methods:
            errors.append(f"{suites[ACCEPTANCE].path}: {method} shares feature ID {match[1]} with {methods[match[1]]}.")
        else:
            methods[match[1]] = method
    for feature in features.keys() - methods.keys():
        errors.append(f"{MANIFEST}: {feature} has no @Test method in {ACCEPTANCE}.")
    for part in ("1", "2"):
        if not any(assigned == part for assigned, _ in features.values()):
            errors.append(f"{MANIFEST}: acceptance part {part} has no methods.")
    for shard in SHARDS:
        if shard not in assignments.values():
            errors.append(f"{MANIFEST}: {shard} has no classes.")
    if errors:
        raise ValueError("\n".join(errors))
    return suites, assignments, features, methods


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("check", "matrix", "classes", "visual", "acceptance", "paths"))
    parser.add_argument("scope", nargs="?")
    args = parser.parse_args()
    suites, assignments, features, methods = load_plan()
    if args.command == "matrix":
        print(json.dumps({"include": [{"name": name} for name in (*SHARDS, "acceptance-1", "acceptance-2")]}))
    elif args.command == "classes":
        if args.scope not in (*SHARDS, "all", "full"):
            parser.error("classes requires a functional shard, all, or full")
        print(",".join(suites[name].name for name, shard in assignments.items()
                       if args.scope == shard or args.scope == "full" or (args.scope == "all" and shard != "visual")))
    elif args.command == "visual":
        selected = []
        for name, shard in assignments.items():
            suite = suites[name]
            if shard == "visual":
                selected.append(suite.name)
            else:
                selected.extend(f"{suite.name}#{method}" for method, visual in suite.methods if visual)
        print(",".join(selected))
    elif args.command == "acceptance":
        for feature, (part, label) in sorted(features.items()):
            print(feature, part, f"{suites[ACCEPTANCE].name}#{methods[feature]}", label, sep="\t")
    elif args.command == "paths":
        for name, suite in suites.items():
            if name in assignments or name == ACCEPTANCE:
                print(suite.path, suite.name, sep="\t")


if __name__ == "__main__":
    try:
        main()
    except ValueError as error:
        sys.exit(str(error))
