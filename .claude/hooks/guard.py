#!/usr/bin/env python3
"""Blocks agent actions that would skip the human step. Exit code 2 blocks the call.

This catches mistakes, not determined attempts: text matching can never catch
every command. A GitHub ruleset plus a limited token is the stronger protection.
"""
import json
import os
import re
import subprocess
import sys
from pathlib import Path

ENV_FILE = re.compile(r"(?<![\w.-])\.env(?!\.example)(?![\w-])")
BLOCKED = [
    (r"\bgh\s+pr\s+(merge|review)\b", "Agents never approve or merge. The merge gate on GitHub does that."),
    (r"\bgh\s+api\b|api\.github\.com", "Direct GitHub API calls are reserved for the human."),
    (r"\bgh\s+(auth|secret|variable|ruleset|repo\s+(edit|delete)|workflow|label)\b", "Repository settings are reserved for the human."),
    (r"\bgh\s+run\s+(rerun|cancel|delete)\b", "Workflow runs are reserved for the human."),
    (r"--remove-label", "Agents cannot lower the risk."),
    (r"\bgit\b[^;&|\n]*\s--no-verify\b", "Do not skip checks."),
    (r"\bgit\s+push\b[^;&|\n]*(\s--force\S*|\s-f\b|\s--mirror|\s--all|\s\+\S)", "No force or bulk pushes."),
    (r"\bgit\s+push\b[^;&|\n]*(\s|:|/)main(\s|$|[;&|])", "Push a branch, never main."),
    (r"\bsetup_github\.sh\b", "Only the human runs the GitHub setup."),
    (r"(>|\btee\b|\bsed\s+-i|\brm\b|\bmv\b|\bcp\b)[^;&|\n]*\.(claude|github)/", "Agents cannot change their own rules."),
]


def command_problem(command: str, branch: str) -> str | None:
    for pattern, reason in BLOCKED:
        if re.search(pattern, command):
            return reason
    if branch == "main" and re.search(r"\bgit\s+(push|commit)\b", command):
        return "You are on main. Create a branch first."
    if ENV_FILE.search(command):
        return "Secrets in .env are not for agents."
    return None


def file_problem(tool: str, file_path: str, root: Path) -> str | None:
    path = Path(os.path.realpath(root / file_path))
    if path.name == ".env":
        return "Secrets in .env are not for agents."
    if tool == "Read":
        return None
    for folder in (".claude", ".github"):
        if path.is_relative_to(Path(os.path.realpath(root / folder))):
            return "Agents cannot change their own rules. Describe the change for the human."
    return None


def current_branch(cwd: str) -> str:
    result = subprocess.run(["git", "branch", "--show-current"], cwd=cwd, capture_output=True, text=True, timeout=5)
    return result.stdout.strip()


def main() -> int:
    try:
        event = json.load(sys.stdin)
        tool, data = event["tool_name"], event["tool_input"]
        cwd = event.get("cwd") or os.getcwd()
        root = Path(os.environ.get("CLAUDE_PROJECT_DIR", cwd))
        if tool == "Bash":
            problem = command_problem(data["command"], current_branch(cwd))
        else:
            problem = file_problem(tool, data["file_path"], root)
    except Exception as error:  # a broken guard must block, not allow
        problem = f"The guard could not check this call: {error!r}"
    if problem:
        print(f"Blocked: {problem}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
