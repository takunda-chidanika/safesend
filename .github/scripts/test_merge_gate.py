import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parent))
from merge_gate import Refused, approve, auto  # noqa: E402

SHA = "a" * 40
LOW, HIGH = "README.md", "docker-compose.yml"


class FakeGitHub:
    def __init__(self, path=LOW, ci="success", behind=0, labels=(), draft=False, head_repo="me/safesend"):
        self.pr = {"number": 4, "state": "open", "draft": draft, "changed_files": 1,
                   "labels": [{"name": n} for n in labels],
                   "head": {"sha": SHA, "ref": "feat/a", "repo": {"full_name": head_repo}},
                   "base": {"ref": "main", "repo": {"full_name": "me/safesend"}}}
        self.files = [{"filename": path, "status": "modified", "patch": "+x", "changes": 1}]
        self.ci, self.behind, self.merged, self.states = ci, behind, None, []

    def __call__(self, method, path, body=None, pages=False):
        if method == "PUT":
            self.merged = body["sha"]
        elif method == "POST":
            self.states.append(body["state"])
        elif "/files" in path:
            return self.files
        elif path.startswith("pulls?"):
            return [self.pr]
        elif path.startswith("pulls/"):
            return self.pr
        elif "check-runs" in path:
            return {"check_runs": [{"conclusion": self.ci, "app": {"slug": "github-actions"}}] if self.ci else []}
        elif path.startswith("compare/"):
            return {"behind_by": self.behind}


@patch.dict(os.environ, {"REPO": "me/safesend"})
class MergeGate(unittest.TestCase):
    def test_low_merges_the_exact_commit(self):
        api = FakeGitHub()
        auto(api, "me", "feat/a", SHA)
        self.assertEqual((api.merged, api.states), (SHA, ["success"]))

    def test_high_waits(self):
        for api in (FakeGitHub(HIGH), FakeGitHub(LOW, labels=["risk:high"])):
            auto(api, "me", "feat/a", SHA)
            self.assertEqual((api.merged, api.states), (None, ["pending"]))

    def test_low_is_refused(self):
        for options in ({"ci": "failure"}, {"ci": None}, {"behind": 1}, {"draft": True}):
            api = FakeGitHub(**options)
            with self.assertRaises(Refused):
                auto(api, "me", "feat/a", SHA)
            self.assertIsNone(api.merged, options)

    def test_old_commit_and_forks_are_ignored(self):
        for api, sha in ((FakeGitHub(), "b" * 40), (FakeGitHub(head_repo="you/safesend"), SHA)):
            auto(api, "me", "feat/a", sha)
            self.assertIsNone(api.merged)

    def test_owner_approves_high(self):
        api = FakeGitHub(HIGH)
        approve(api, "me", "4", SHA[:7], "me")
        self.assertEqual((api.merged, api.states), (SHA, ["success"]))

    def test_approval_is_refused(self):
        cases = [({}, SHA, "bot"), ({}, "b" * 7, "me"), ({}, "aaa", "me"), ({"ci": "failure"}, SHA, "me"), ({"behind": 2}, SHA, "me")]
        for options, sha, person in cases:
            api = FakeGitHub(HIGH, **options)
            with self.assertRaises(Refused):
                approve(api, "me", "4", sha, person)
            self.assertIsNone(api.merged)


if __name__ == "__main__":
    unittest.main()
