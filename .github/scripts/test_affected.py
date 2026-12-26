import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from affected import JAVA, affected  # noqa: E402

ALL = {"java": JAVA, "fraud": True, "web": True, "platform": True}


class Affected(unittest.TestCase):
    def test_one_service(self):
        self.assertEqual(affected(["wallet-service/pom.xml"]), {"java": ["wallet-service"], "fraud": False, "web": False, "platform": False})
        self.assertEqual(affected(["web/src/a.ts", "fraud-service/app/a.py"]), {"java": [], "fraud": True, "web": True, "platform": False})

    def test_documents_build_nothing(self):
        self.assertEqual(affected(["README.md", "legal/TERMS_OF_USE.md", "LICENSE"]), {"java": [], "fraud": False, "web": False, "platform": False})

    def test_shared_unknown_or_empty_builds_everything(self):
        for paths in (["contracts/a.json"], ["infra/check_events.py"], [".env.example"], [".github/workflows/ci.yml"], ["docker-compose.yml"], ["new/a.txt"], []):
            self.assertEqual(affected(paths), ALL, paths)


if __name__ == "__main__":
    unittest.main()
