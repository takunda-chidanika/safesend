from pathlib import Path

import asyncpg

MIGRATIONS = Path(__file__).parent / "migrations"
# Any fixed number works, as long as every fraud service uses the same one.
_LOCK = 7_201_001


async def migrate(database: asyncpg.Pool) -> None:
    """Applies the SQL files that this database has not seen, in the order of their names."""
    # The lock belongs to the connection, so everything runs on this one. The pool frees it if we fail.
    async with database.acquire() as connection:
        await connection.execute("SELECT pg_advisory_lock($1)", _LOCK)
        await connection.execute(
            "CREATE TABLE IF NOT EXISTS schema_migrations (version text PRIMARY KEY, applied_at timestamptz NOT NULL)")
        applied = {row["version"] for row in await connection.fetch("SELECT version FROM schema_migrations")}
        for file in sorted(MIGRATIONS.glob("*.sql")):
            if file.stem not in applied:
                async with connection.transaction():
                    await connection.execute(file.read_text(encoding="utf-8"))
                    await connection.execute("INSERT INTO schema_migrations VALUES ($1, now())", file.stem)
        await connection.execute("SELECT pg_advisory_unlock($1)", _LOCK)
