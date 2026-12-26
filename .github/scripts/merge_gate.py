#!/usr/bin/env python3
"""Merges low-risk pull requests after CI. High risk merges only when the owner approves an exact commit."""
import argparse
import json
import os
import re
import subprocess
import sys

from classify_risk import POLICY, classify

MAIN = "main"


class Refused(Exception):
    """The pull request must not merge."""


def github(method: str, path: str, body: dict | None = None, pages: bool = False):
    command = ["gh", "api", "-X", method, f"repos/{os.environ['REPO']}/{path}"]
    command += ["--paginate", "--slurp"] if pages else []
    command += ["--input", "-"] if body is not None else []
    result = subprocess.run(command, input=json.dumps(body) if body is not None else None,
                            check=True, stdout=subprocess.PIPE, text=True)
    data = json.loads(result.stdout or "null")
    return [item for page in data for item in page] if pages else data


def set_status(api, sha: str, state: str, text: str) -> None:
    api("POST", f"statuses/{sha}", {"state": state, "context": "risk-gate", "description": text[:140],
                                    "target_url": os.environ.get("GATE_URL", "")})


def risk_of(api, pr: dict) -> dict:
    files = api("GET", f"pulls/{pr['number']}/files?per_page=100", pages=True)
    labels = [label["name"] for label in pr["labels"]]
    return classify(files, labels, json.loads(POLICY.read_text()), pr["changed_files"])


def check_mergeable(api, pr: dict) -> None:
    if pr["state"] != "open" or pr["draft"]:
        raise Refused("The pull request is closed or a draft.")
    if pr["base"]["ref"] != MAIN:
        raise Refused(f"The pull request does not target {MAIN}.")
    if (pr["head"]["repo"] or {}).get("full_name") != pr["base"]["repo"]["full_name"]:
        raise Refused("The pull request comes from a fork.")
    sha = pr["head"]["sha"]
    runs = api("GET", f"commits/{sha}/check-runs?check_name=ci&filter=latest")["check_runs"]
    runs = [run for run in runs if run["app"]["slug"] == "github-actions"]
    if not runs or any(run["conclusion"] != "success" for run in runs):
        raise Refused("CI has not passed on this commit.")
    if api("GET", f"compare/{MAIN}...{sha}")["behind_by"] != 0:
        raise Refused("The branch is behind main. Merge main into it and push again.")


def merge(api, pr: dict) -> None:
    # Sending the commit makes GitHub refuse if anything was pushed in between.
    api("PUT", f"pulls/{pr['number']}/merge", {"sha": pr["head"]["sha"], "merge_method": "squash"})


def auto(api, owner: str, branch: str, sha: str) -> str:
    found = [pr for pr in api("GET", f"pulls?state=open&base={MAIN}&per_page=100", pages=True)
             if pr["head"]["ref"] == branch and (pr["head"]["repo"] or {}).get("full_name") == os.environ["REPO"]]
    if not found:
        return "No open pull request for this branch."
    pr = api("GET", f"pulls/{found[0]['number']}")
    if pr["head"]["sha"] != sha:
        return "A newer commit exists. Its own CI run will decide."
    result = risk_of(api, pr)
    if result["risk"] != "LOW":
        set_status(api, sha, "pending", "High risk: waiting for human approval")
        return f"HIGH risk. Waiting for {owner}.\n" + "\n".join(f"- {reason}" for reason in result["reasons"])
    try:
        check_mergeable(api, pr)
    except Refused as refusal:
        set_status(api, sha, "failure", str(refusal))
        raise
    set_status(api, sha, "success", "Low risk")
    merge(api, pr)
    return f"LOW risk. Merged #{pr['number']}."


def approve(api, owner: str, number: str, sha: str, person: str) -> str:
    if person.lower() != owner.lower():
        raise Refused("Only the repository owner can approve.")
    if not number.isdigit() or not re.fullmatch(r"[0-9a-f]{7,40}", sha):
        raise Refused("Give a pull request number and at least 7 characters of the commit.")
    pr = api("GET", f"pulls/{number}")
    if not pr["head"]["sha"].startswith(sha):
        raise Refused("That is not the latest commit. Review the new changes first.")
    check_mergeable(api, pr)
    set_status(api, pr["head"]["sha"], "success", f"Approved by {person}")
    merge(api, pr)
    return f"Approved by {person} at {pr['head']['sha'][:7]}. Merged #{number}."


def main() -> int:
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="mode", required=True)
    for mode, options in (("auto", ["--branch", "--sha"]), ("approve", ["--pr", "--sha", "--person"])):
        command = commands.add_parser(mode)
        for option in options:
            command.add_argument(option, required=True)
    args = parser.parse_args()
    owner = os.environ["OWNER"]
    try:
        if args.mode == "auto":
            message, code = auto(github, owner, args.branch, args.sha), 0
        else:
            message, code = approve(github, owner, args.pr, args.sha, args.person), 0
    except Refused as refusal:
        message, code = f"Not merged: {refusal}", 1
    print(message)
    if summary := os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(summary, "a", encoding="utf-8") as file:
            file.write(message + "\n")
    return code


if __name__ == "__main__":
    sys.exit(main())
