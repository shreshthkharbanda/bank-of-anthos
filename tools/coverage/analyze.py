#!/usr/bin/env python3
# Copyright 2026 Google LLC
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

"""Aggregate measured test coverage into compliance buckets.

Inputs, all produced by the unit-tests workflow:
  - coverage.py JSON reports for the Python services (line + branch level)
  - JaCoCo XML reports for the Java services (method-level LINE/BRANCH counters)

Coverage is attributed per function (Python, via AST) or per method (Java, via
JaCoCo) and each unit is mapped to a compliance bucket by classify.json, so the
critical/non-critical split is measured rather than estimated.
"""

import argparse
import ast
import csv
import json
import os
import sys
import xml.etree.ElementTree as ET

TOOL_DIR = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(TOOL_DIR))

# service -> source directory, relative to the repository root
PY_SERVICES = {
    "userservice": "src/accounts/userservice",
    "contacts": "src/accounts/contacts",
    "frontend": "src/frontend",
    "loadgenerator": "src/loadgenerator",
}
# service -> JaCoCo XML report, relative to the repository root
JAVA_SERVICES = {
    "ledgerwriter": "src/ledger/ledgerwriter/target/site/jacoco/jacoco.xml",
    "balancereader": "src/ledger/balancereader/target/site/jacoco/jacoco.xml",
    "transactionhistory": "src/ledger/transactionhistory/target/site/jacoco/jacoco.xml",
    "ledgermonolith": "src/ledgermonolith/target/site/jacoco/jacoco.xml",
}
BUCKETS = ["CC-AUTH", "CC-MONEY", "CC-LEDGER", "CC-PII", "NC"]


def python_unit_map(path):
    """Map line number -> qualified name of the innermost enclosing function.

    Lines outside any function are attributed to '<module>'.
    """
    with open(path, encoding="utf-8") as handle:
        tree = ast.parse(handle.read())
    mapping = {}

    def walk(node, prefix):
        for child in ast.iter_child_nodes(node):
            if isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef)):
                name = f"{prefix}{child.name}"
                start = min([child.lineno] + [d.lineno for d in child.decorator_list])
                for line in range(start, child.end_lineno + 1):
                    mapping[line] = name
                walk(child, name + ".")
            elif isinstance(child, ast.ClassDef):
                walk(child, f"{prefix}{child.name}.")
            else:
                walk(child, prefix)

    walk(tree, "")
    return mapping


def aggregate_python_file(filedata, unit_map):
    """unit -> [lines covered, lines total, branches covered, branches total]."""
    agg = {}

    def counts_for(line):
        return agg.setdefault(unit_map.get(line, "<module>"), [0, 0, 0, 0])

    executed = set(filedata["executed_lines"])
    for line in executed | set(filedata["missing_lines"]):
        counts = counts_for(line)
        counts[1] += 1
        if line in executed:
            counts[0] += 1
    for branch in filedata.get("executed_branches", []):
        counts = counts_for(branch[0])
        counts[2] += 1
        counts[3] += 1
    for branch in filedata.get("missing_branches", []):
        counts_for(branch[0])[3] += 1
    return agg


def collect_python(service, source_dir, report_path, config, rows):
    """Append one row per Python function in a coverage.py JSON report."""
    with open(report_path, encoding="utf-8") as handle:
        coverage = json.load(handle)
    for filename, filedata in coverage["files"].items():
        relpath = os.path.normpath(os.path.join(source_dir, filename))
        file_config = config.get(relpath, {"default": "NC", "units": {}})
        agg = aggregate_python_file(
            filedata, python_unit_map(os.path.join(REPO, relpath)))
        for unit, counts in sorted(agg.items()):
            bucket = file_config.get("units", {}).get(unit, file_config["default"])
            rows.append([service, "python", relpath, unit, bucket] + counts)


def jacoco_counters(node):
    """Map JaCoCo counter type -> (missed, covered)."""
    return {c.get("type"): (int(c.get("missed")), int(c.get("covered")))
            for c in node.findall("counter")}


def collect_java_class(service, cls, class_config, rows):
    """Append one row per method of a JaCoCo <class> element."""
    name = cls.get("name").split("/")[-1]
    for method in cls.findall("method"):
        counters = jacoco_counters(method)
        missed_lines, covered_lines = counters.get("LINE", (0, 0))
        missed_br, covered_br = counters.get("BRANCH", (0, 0))
        unit = method.get("name")
        bucket = class_config.get("units", {}).get(unit, class_config["default"])
        rows.append([service, "java", name, unit, bucket,
                     covered_lines, covered_lines + missed_lines,
                     covered_br, covered_br + missed_br])


def collect_java(service, report_path, config, rows):
    """Append one row per Java method in a JaCoCo XML report."""
    root = ET.parse(report_path).getroot()
    for cls in root.iter("class"):
        name = cls.get("name").split("/")[-1]
        class_config = config.get(name)
        if class_config is None:
            raise SystemExit(
                f"unclassified java class: {service} {name} -- add it to classify.json")
        collect_java_class(service, cls, class_config, rows)


def warn_unmatched(config, rows, out):
    """Flag classify.json keys that no measured unit matched (renamed or stale)."""
    seen = {(row[2], row[3]) for row in rows}
    for relpath, file_config in config["python"].items():
        for unit in file_config.get("units", {}):
            if (relpath, unit) not in seen:
                print(f"WARNING: unmatched python unit key {relpath}::{unit}", file=out)
    for name, class_config in config["java"].items():
        for unit in class_config.get("units", {}):
            if not any(cls == name and unit == measured for cls, measured in seen):
                print(f"WARNING: unmatched java unit key {name}::{unit}", file=out)


def summarize(rows, predicate):
    """Sum lines/branches covered and total over the rows matching predicate."""
    totals = [0, 0, 0, 0]
    for row in rows:
        if predicate(row):
            for index, source in enumerate(range(5, 9)):
                totals[index] += row[source]
    return totals


def pct(covered, total):
    """Format a percentage, or 'n/a' for an empty denominator."""
    return f"{100.0 * covered / total:.1f}%" if total else "n/a"


def report(rows, out):
    """Print the bucket, domain, service and largest-gap tables."""
    def line(label, predicate):
        lines_cov, lines_tot, br_cov, br_tot = summarize(rows, predicate)
        print(f"{label:24s} lines {lines_cov:5d}/{lines_tot:5d} = {pct(lines_cov, lines_tot):>6s}"
              f"   branches {br_cov:4d}/{br_tot:4d} = {pct(br_cov, br_tot):>6s}", file=out)

    print("=== OVERALL ===", file=out)
    line("compliance-critical", lambda r: r[4].startswith("CC"))
    line("non-critical", lambda r: r[4] == "NC")
    line("ALL", lambda r: True)

    print("\n=== BY COMPLIANCE DOMAIN ===", file=out)
    for bucket in BUCKETS:
        line(bucket, lambda r, b=bucket: r[4] == b)

    print("\n=== BY SERVICE (lines) ===", file=out)
    print(f"{'service':20s} {'critical':>16s} {'non-critical':>16s} {'total':>16s}", file=out)
    for service in sorted({row[0] for row in rows}):
        cells = []
        for predicate in [lambda r: r[4].startswith("CC"), lambda r: r[4] == "NC", lambda r: True]:
            covered, total, _, _ = summarize(
                rows, lambda r, p=predicate, s=service: r[0] == s and p(r))
            cells.append(f"{covered}/{total} {pct(covered, total)}")
        print(f"{service:20s} {cells[0]:>16s} {cells[1]:>16s} {cells[2]:>16s}", file=out)

    print("\n=== LARGEST UNCOVERED COMPLIANCE-CRITICAL UNITS (by missed lines) ===", file=out)
    critical = [r for r in rows if r[4].startswith("CC") and r[6] - r[5] > 0]
    critical.sort(key=lambda r: r[5] - r[6])
    for row in critical[:25]:
        print(f"{row[6] - row[5]:4d} missed  {row[4]:10s} {row[0]}/{row[2]}::{row[3]}"
              f"  ({row[5]}/{row[6]} covered)", file=out)


def check_gates(rows, gates, out):
    """Report services whose coverage fell below its recorded minimum.

    Returns the list of failures. A gated service with no measured lines is a
    failure too: a report that vanished must not read as a pass.
    """
    failures = []
    measured = {row[0] for row in rows}
    for service, minimums in sorted(gates["services"].items()):
        if service not in measured:
            failures.append(f"{service}: no coverage report")
            continue
        for label, predicate in (("critical", lambda r: r[4].startswith("CC")),
                                 ("total", lambda r: True)):
            minimum = minimums.get(label)
            if minimum is None:
                continue
            covered, total, _, _ = summarize(
                rows, lambda r, p=predicate, s=service: r[0] == s and p(r))
            actual = 100.0 * covered / total if total else 0.0
            status = "ok" if actual >= minimum else "FAIL"
            print(f"{status:4s} {service:20s} {label:8s} {covered:4d}/{total:4d} ="
                  f" {actual:5.1f}%  (minimum {minimum:.1f}%)", file=out)
            if status == "FAIL":
                failures.append(f"{service} {label} coverage {actual:.1f}%"
                                f" is below the {minimum:.1f}% minimum")
    return failures


def enforce_gates(rows, gates_path, summary_path):
    """Print the gate table and exit non-zero when any minimum is missed."""
    with open(gates_path, encoding="utf-8") as handle:
        gates = json.load(handle)
    print("\n=== COVERAGE GATES ===")
    failures = check_gates(rows, gates, sys.stdout)
    if summary_path:
        with open(summary_path, "a", encoding="utf-8") as handle:
            print("\n### Coverage gates\n\n```", file=handle)
            check_gates(rows, gates, handle)
            print("```", file=handle)
    if failures:
        raise SystemExit("coverage gate failed:\n  " + "\n  ".join(failures))


def main():
    """Aggregate every available report and print the compliance tables."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--coverage-dir", default=os.path.join(REPO, "coverage-out"),
                        help="directory holding cov_<service>.json coverage.py reports and, "
                             "optionally, jacoco_<service>.xml reports collected from "
                             "another job")
    parser.add_argument("--classify", default=os.path.join(TOOL_DIR, "classify.json"),
                        help="compliance bucket mapping")
    parser.add_argument("--csv", default=None,
                        help="write the per-unit rows to this CSV path")
    parser.add_argument("--summary", default=None,
                        help="append the summary tables to this file as well as stdout")
    parser.add_argument("--gates", default=None,
                        help="enforce the per-service minimums in this JSON file, "
                             "exiting non-zero when coverage drops below them")
    args = parser.parse_args()

    with open(args.classify, encoding="utf-8") as handle:
        config = json.load(handle)

    rows = []
    missing_reports = []
    for service, source_dir in PY_SERVICES.items():
        path = os.path.join(args.coverage_dir, f"cov_{service}.json")
        if os.path.exists(path):
            collect_python(service, source_dir, path, config["python"], rows)
        else:
            missing_reports.append(f"{service} ({path})")
    for service, relpath in JAVA_SERVICES.items():
        collected = os.path.join(args.coverage_dir, f"jacoco_{service}.xml")
        path = collected if os.path.exists(collected) else os.path.join(REPO, relpath)
        if os.path.exists(path):
            collect_java(service, path, config["java"], rows)
        else:
            missing_reports.append(f"{service} ({relpath})")

    if not rows:
        raise SystemExit("no coverage reports found -- run the test suites first")
    if missing_reports:
        # A service with no report is silently absent from the denominator, which
        # would overstate coverage, so make it loud instead.
        print("WARNING: no coverage report for " + ", ".join(missing_reports), file=sys.stderr)
    warn_unmatched(config, rows, sys.stderr)

    if args.csv:
        with open(args.csv, "w", newline="", encoding="utf-8") as handle:
            writer = csv.writer(handle)
            writer.writerow(["service", "language", "file_or_class", "unit", "bucket",
                             "lines_covered", "lines_total", "branches_covered",
                             "branches_total"])
            writer.writerows(rows)

    report(rows, sys.stdout)
    if args.summary:
        with open(args.summary, "a", encoding="utf-8") as handle:
            print("```", file=handle)
            report(rows, handle)
            print("```", file=handle)

    if args.gates:
        enforce_gates(rows, args.gates, args.summary)


if __name__ == "__main__":
    main()
