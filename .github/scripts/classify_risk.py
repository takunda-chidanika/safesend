#!/usr/bin/env python3
"""Classifies a change as LOW or HIGH. Anything not clearly low is HIGH.

  classify_risk.py --files files.json --labels '["risk:high"]' --expected-count 3
  classify_risk.py --local origin/main
"""
import argparse
import json
import re
import subprocess
from pathlib import Path

POLICY = Path(__file__).resolve().parents[1] / "risk-policy.json"


def glob_to_regex(pattern: str) -> re.Pattern:
    out, i = "", 0
    while i < len(pattern):
        if pattern.startswith("**/", i):
            out, i = out + "(?:.*/)?", i + 3
        elif pattern.startswith("**", i):
            out, i = out + ".*", i + 2
        elif pattern[i] == "*":
            out, i = out + "[^/]*", i + 1
        else:
            out, i = out + re.escape(pattern[i]), i + 1
    return re.compile(out)


def matches(path: str, patterns: list[str]) -> bool:
    return any(glob_to_regex(p).fullmatch(path) for p in patterns)


def file_reasons(file: dict, policy: dict) -> list[str]:
    path, status = file["filename"], file["status"]
    if status not in ("added", "modified"):
        return [f"{path}: {status} files need a human"]
    if matches(path, policy["always_high"]):
        return [f"{path}: protected path"]
    low = matches(path, policy["low"]) or (status == "added" and matches(path, policy["low_only_when_added"]))
    if not low:
        return [f"{path}: not on the low-risk list"]
    if file.get("patch") is None:
        return [f"{path}: content could not be inspected"]
    added = [line[1:] for line in file["patch"].splitlines() if line.startswith("+")]
    return [
        f"{path}: contains {pattern}"
        for pattern in policy["high_when_added_text_matches"]
        if any(re.search(pattern, line) for line in added)
    ]


def classify(files: list[dict], labels: list[str], policy: dict, expected_count: int | None = None) -> dict:
    reasons = []
    if not files:
        reasons.append("no changed files were found")
    if expected_count is not None and expected_count != len(files):
        reasons.append(f"only {len(files)} of {expected_count} changed files could be read")
    if "risk:high" in labels:
        reasons.append("a reviewer raised the risk")
    lines = sum(f.get("changes", 0) for f in files)
    if lines > policy["max_changed_lines_for_low"]:
        reasons.append(f"{lines} changed lines is too many for low risk")
    for file in files:
        reasons += file_reasons(file, policy)
    return {"risk": "HIGH" if reasons else "LOW", "reasons": reasons, "files": len(files), "changed_lines": lines}


def git(*args: str) -> str:
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout


def local_files(base: str) -> list[dict]:
    names = {"A": "added", "M": "modified", "D": "removed"}
    fields = git("diff", "--no-renames", "--name-status", "-z", f"{base}...HEAD").split("\0")[:-1]
    files = []
    for code, path in zip(fields[::2], fields[1::2]):
        diff = git("diff", "--no-renames", f"{base}...HEAD", "--", f":(literal){path}")
        body = diff.partition("\n@@")
        hunk = body[1] + body[2]
        patch = None if "\nBinary files " in diff else hunk
        changes = sum(1 for line in hunk.splitlines() if line[:1] in ("+", "-"))
        files.append({"filename": path, "status": names.get(code, "changed"), "patch": patch, "changes": changes})
    return files


def main() -> None:
    parser = argparse.ArgumentParser()
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--files", help="JSON list from the GitHub pull request files API")
    source.add_argument("--local", metavar="BASE", help="compare HEAD with a local base")
    parser.add_argument("--labels", default="[]")
    parser.add_argument("--expected-count", type=int)
    args = parser.parse_args()
    files = local_files(args.local) if args.local else json.loads(Path(args.files).read_text())
    policy = json.loads(POLICY.read_text())
    print(json.dumps(classify(files, json.loads(args.labels), policy, args.expected_count), indent=2))


if __name__ == "__main__":
    main()
