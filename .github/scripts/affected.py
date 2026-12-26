#!/usr/bin/env python3
"""Prints which parts of the monorepo CI must build. Unknown paths build everything.

Usage: git diff --name-only BASE HEAD | affected.py
"""
import json
import sys

JAVA = ["gateway", "wallet-service", "case-service"]
OTHER = ["fraud-service", "web"]
NO_BUILD_FOLDERS = {"documentation", "legal", "policies", ".claude"}
NO_BUILD_FILES = {"LICENSE", ".gitignore"}


def affected(paths: list[str]) -> dict:
    services = set()
    for path in paths:
        top, _, rest = path.partition("/")
        if rest and top in JAVA + OTHER:
            services.add(top)
        elif (rest and top in NO_BUILD_FOLDERS) or (not rest and (top in NO_BUILD_FILES or top.endswith(".md"))):
            continue
        else:
            services.update(JAVA + OTHER)
    if not paths:
        services.update(JAVA + OTHER)
    return {"java": [name for name in JAVA if name in services], **{name.split("-")[0]: name in services for name in OTHER}}


if __name__ == "__main__":
    for key, value in affected(sys.stdin.read().splitlines()).items():
        print(f"{key}={json.dumps(value)}")
