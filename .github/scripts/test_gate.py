"""Tests for the risk classifier and the agent guard. Run: python3 -m unittest discover -s .github/scripts -p 'test_*.py'"""
import json
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / ".github/scripts"), str(ROOT / ".claude/hooks")]
from classify_risk import POLICY, classify  # noqa: E402
from guard import command_problem, file_problem  # noqa: E402

RULES = json.loads(POLICY.read_text())
J = "src/main/java/com/safesend"


def risk(path, status="modified", patch="@@\n+ok", changes=1, labels=(), count=None):
    file = {"filename": path, "status": status, "patch": patch, "changes": changes}
    return classify([file], list(labels), RULES, count)["risk"]


class Classifier(unittest.TestCase):
    def test_low(self):
        for path in ("README.md", "SAFESEND_PROJECT_BRIEF.md", "CONTRIBUTING.md", "THIRD_PARTY_NOTICES.md",
                     "documentation/architecture.md", "documentation/adr/001.md", "web/src/app/features/send/send.ts",
                     f"case-service/{J}/cases/service/query/OpenCases.java"):
            self.assertEqual(risk(path), "LOW", path)
        self.assertEqual(risk("wallet-service/src/test/java/A.java", "added"), "LOW")

    def test_high(self):
        for path in (f"wallet-service/{J}/wallet/domain/Transfer.java", "infra/keycloak/realm.json", "contracts/a.json",
                     "docker-compose.yml", "web/package.json", "web/src/app/core/auth.ts", ".github/workflows/ci.yml",
                     ".claude/settings.json", "CLAUDE.md", "LICENSE", "SECURITY.md", "SETUP.md",
                     "legal/PRIVACY_NOTICE.md", "policies/security.md", "documentation/templates/ArchitectureTest.java", "new-folder/file.txt",
                     "fraud-service/app/domain/rules.py", "wallet-service/src/test/java/A.java",
                     "wallet-service/src/main/resources/db/migration/V2__x.sql"):
            self.assertEqual(risk(path), "HIGH", path)

    def test_low_path_becomes_high(self):
        page = "web/src/app/features/a.ts"
        self.assertEqual(risk(page, labels=["risk:high"]), "HIGH")
        self.assertEqual(risk(page, status="removed"), "HIGH")
        self.assertEqual(risk(page, status="renamed"), "HIGH")
        self.assertEqual(risk(page, changes=401), "HIGH")
        self.assertEqual(risk(page, patch=None), "HIGH")
        self.assertEqual(risk(page, patch="@@\n+localStorage.setItem(1)"), "HIGH")
        self.assertEqual(risk(page, count=2), "HIGH")
        self.assertEqual(classify([], [], RULES)["risk"], "HIGH")

    def test_one_high_file_makes_everything_high(self):
        files = [{"filename": p, "status": "modified", "patch": "+x", "changes": 1} for p in ("README.md", "docker-compose.yml")]
        self.assertEqual(classify(files, [], RULES)["risk"], "HIGH")


class Guard(unittest.TestCase):
    def test_blocked(self):
        for command in ("gh pr merge 4 --squash", "gh pr merge 4 --auto --squash", "gh pr review 4 --approve",
                        "gh api repos/a/b/actions/runs/1/pending_deployments -X POST", "git push origin main",
                        "git push origin HEAD:main", "git push --force origin feat/a", "git push -f", "cat .env",
                        "source ./.env", "gh pr edit 4 --remove-label risk:high", "git commit --no-verify -m x",
                        "cd a && gh pr merge 4", "gh workflow run merge-gate.yml", "echo x > .claude/settings.json", "bash scripts/setup_github.sh",
                        "git push origin refs/heads/main"):
            self.assertIsNotNone(command_problem(command, "feat/a"), command)
        self.assertIsNotNone(command_problem("git push", "main"))
        self.assertIsNotNone(command_problem("git commit -m x", "main"))

    def test_allowed(self):
        for command in ("gh pr create --label risk:high --title x", "git push -u origin feat/a",
                        "git push -u origin feat/main-screen", "git pull origin main", "./mvnw -B verify", "cat .env.example",
                        "docker compose up -d", "git commit -m 'Add environment check'"):
            self.assertIsNone(command_problem(command, "feat/a"), command)
        self.assertIsNone(command_problem("git switch -c feat/a", "main"))

    def test_files(self):
        self.assertIsNotNone(file_problem("Read", ".env", ROOT))
        self.assertIsNotNone(file_problem("Write", str(ROOT / "web/../.claude/settings.json"), ROOT))
        self.assertIsNotNone(file_problem("Edit", ".github/risk-policy.json", ROOT))
        self.assertIsNone(file_problem("Read", ".claude/settings.json", ROOT))
        self.assertIsNone(file_problem("Write", "web/src/a.ts", ROOT))


if __name__ == "__main__":
    unittest.main()
