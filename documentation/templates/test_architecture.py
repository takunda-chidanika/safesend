"""Copy to fraud-service/tests/test_architecture.py. Run with pytest."""
import ast
from pathlib import Path

APP = Path(__file__).resolve().parents[1] / "app"
ADAPTERS = {"controller", "repository", "messaging", "client", "config", "exception"}
FRAMEWORKS = {"fastapi", "starlette", "pydantic", "sqlalchemy", "psycopg", "asyncpg", "aiokafka", "confluent_kafka", "httpx"}
FORBIDDEN = {
    "enums": ADAPTERS | {"service", "domain"},
    "domain": ADAPTERS | {"service"},
    "service": ADAPTERS,
    "controller": {"repository", "client"},
    "messaging": {"repository", "client"},
    "repository": {"controller", "messaging"},
    "client": {"controller", "messaging"},
}


def imported_modules(path: Path) -> set[str]:
    package = ("app", *path.relative_to(APP).parent.parts)
    found = set()
    for node in ast.walk(ast.parse(path.read_text(encoding="utf-8"))):
        if isinstance(node, ast.Import):
            found |= {alias.name for alias in node.names}
        elif isinstance(node, ast.ImportFrom):
            base = package[: len(package) - node.level + 1] if node.level else ()
            prefix = ".".join([*base, *([node.module] if node.module else [])])
            found |= {f"{prefix}.{alias.name}" for alias in node.names}
    return found


def violations() -> list[str]:
    problems = []
    for path in sorted(APP.rglob("*.py")):
        layer = path.relative_to(APP).parts[0]
        for module in sorted(imported_modules(path)):
            parts = module.split(".")
            crosses = parts[0] == "app" and len(parts) > 1 and parts[1] in FORBIDDEN.get(layer, set())
            # As in the Java services: callers use the interface in service/, and only main.py knows the class behind it.
            hidden = parts[:3] == ["app", "service", "impl"] and path != APP / "main.py" and path.parent != APP / "service" / "impl"
            if crosses or hidden or (layer in {"domain", "enums"} and parts[0] in FRAMEWORKS):
                problems.append(f"{path.relative_to(APP)} must not import {module}")
    return problems


def test_layers_point_towards_domain():
    assert APP.is_dir(), f"{APP} not found"
    assert violations() == []
