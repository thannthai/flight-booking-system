#!/usr/bin/env python3
"""Build or check the data dictionary against an isolated PostgreSQL 17 catalog."""

import argparse
import difflib
import json
from pathlib import Path
import re
import subprocess
import sys
import time


ROOT = Path(__file__).resolve().parent.parent
MIGRATIONS = ROOT / "backend/src/main/resources/db/migration"
DICTIONARY = ROOT / "docs/03a-data-dictionary.md"
NOTES = Path(__file__).with_name("data-dictionary-notes.json")
IMAGE = "postgres:17-alpine"

CATALOG_QUERY = """
SELECT json_build_object(
    'table', t.relname,
    'columns', (
        SELECT json_agg(json_build_object(
            'name', col.column_name,
            'type', format_type(a.atttypid, a.atttypmod),
            'nullable', col.is_nullable,
            'default', col.column_default,
            'identity', col.identity_generation,
            'rules', ARRAY(
                SELECT c.conname FROM pg_constraint c
                WHERE c.conrelid = t.oid AND a.attnum = ANY(c.conkey)
                UNION
                SELECT i.indexname FROM pg_indexes i
                JOIN pg_class ix ON ix.relname = i.indexname AND ix.relnamespace = t.relnamespace
                JOIN pg_index pi ON pi.indexrelid = ix.oid
                WHERE i.schemaname = 'public' AND i.tablename = t.relname
                AND (a.attnum = ANY(pi.indkey) OR EXISTS (
                    SELECT 1 FROM pg_depend dep
                    WHERE dep.classid = 'pg_class'::regclass AND dep.objid = ix.oid
                    AND dep.refclassid = 'pg_class'::regclass AND dep.refobjid = t.oid
                    AND dep.refobjsubid = a.attnum
                ))
                AND NOT EXISTS (
                    SELECT 1 FROM pg_constraint c
                    WHERE c.conrelid = t.oid AND c.conindid = ix.oid
                )
                ORDER BY 1
            )
        ) ORDER BY col.ordinal_position)
        FROM information_schema.columns col
        JOIN pg_attribute a ON a.attrelid = t.oid AND a.attname = col.column_name
        WHERE col.table_schema = 'public' AND col.table_name = t.relname
    ),
    'constraints', (
        SELECT json_object_agg(c.conname, pg_get_constraintdef(c.oid) ORDER BY c.conname)
        FROM pg_constraint c WHERE c.conrelid = t.oid
    ),
    'indexes', (
        SELECT json_object_agg(i.indexname, i.indexdef ORDER BY i.indexname)
        FROM pg_indexes i WHERE i.schemaname = 'public' AND i.tablename = t.relname
    )
)
FROM pg_class t
JOIN pg_namespace n ON n.oid = t.relnamespace
WHERE n.nspname = 'public' AND t.relkind IN ('r', 'p')
ORDER BY t.relname COLLATE "C";
"""

HEADER = """# Flight Booking System — Data Dictionary

[Database Design](03-database-design.md) · [Flyway migrations](../backend/src/main/resources/db/migration/)

The SQL metadata below comes from PostgreSQL 17 after applying the repository's versioned SQL migrations to an empty database. Nullability and defaults describe the database, including fields that the application requires for new writes but the schema leaves nullable. Identity columns are marked explicitly. PostgreSQL creates backing indexes for primary and unique constraints. Standalone index definitions include their expressions and predicates.

The dictionary covers the application tables in the `public` schema. Flyway manages its own history table. The standalone `payment_order_code_seq` appears under the `payments.order_code` default.

To regenerate or check the dictionary, run these commands from the repository root with Python 3 and Docker. The generator starts a temporary PostgreSQL 17 container without a network or published ports and removes it and its anonymous volume afterward. It applies the SQL files in numeric order through `psql`. The business descriptions live in [data-dictionary-notes.json](../scripts/data-dictionary-notes.json).

```sh
python3 scripts/gen-data-dictionary.py
python3 scripts/gen-data-dictionary.py --check
```"""


def docker(*args, **kwargs):
    return subprocess.run(["docker", *args], text=True, check=True, **kwargs)


def migration_version(path):
    return int(re.fullmatch(r"V(\d+)__.+\.sql", path.name)[1])


def read_catalog():
    migrations = sorted(MIGRATIONS.glob("V*__*.sql"), key=migration_version)
    if not migrations:
        raise ValueError("No versioned SQL migrations found")
    container = docker(
        "run", "-d", "--network", "none", "-e", "POSTGRES_HOST_AUTH_METHOD=trust",
        IMAGE, capture_output=True,
    ).stdout.strip()
    try:
        deadline = time.monotonic() + 60
        while True:
            # TCP readiness skips the entrypoint's temporary socket-only server.
            ready = subprocess.run(
                ["docker", "exec", container, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"],
                stdout=subprocess.DEVNULL,
            )
            if ready.returncode == 0:
                break
            if time.monotonic() >= deadline:
                docker("logs", container)
                raise TimeoutError("PostgreSQL did not become ready within 60 seconds")
            time.sleep(1)

        psql = (
            "exec", "-i", container, "psql", "-X", "-U", "postgres", "-d", "postgres",
            "-v", "ON_ERROR_STOP=1", "-q", "-A", "-t",
        )
        for path in migrations:
            docker(*psql, "--single-transaction", "-f", "-", input=path.read_text(),
                   stdout=subprocess.DEVNULL)
        result = docker(*psql, input=CATALOG_QUERY, capture_output=True)
        return [json.loads(line) for line in result.stdout.splitlines()]
    finally:
        docker("rm", "-f", "-v", container, stdout=subprocess.DEVNULL)


def code(value):
    escaped = value.replace("|", r"\|")
    return f"`{escaped}`"


def render(catalog, notes):
    if {row["table"] for row in catalog} != set(notes):
        raise ValueError("Business notes must cover exactly the application tables")

    sections = [HEADER]
    for row in catalog:
        table = row["table"]
        table_notes = notes[table]
        meanings = table_notes["columns"]
        shared = {
            "id": "Generated row identifier used by foreign keys and application lookups.",
            "created_at": "When the application record was created.",
            "updated_at": "When the application record was last updated, if recorded.",
        }
        column_names = {col["name"] for col in row["columns"]}
        if set(meanings) != column_names - set(shared):
            raise ValueError(f"{table}: missing or stale column notes {sorted(set(meanings) ^ (column_names - set(shared)))}")

        lines = [
            f"## `{table}`", "", table_notes["purpose"], "",
            "| Column | PostgreSQL type | Nullable | Database default | Keys, constraints and indexes | Business meaning |",
            "| --- | --- | --- | --- | --- | --- |",
        ]
        for col in row["columns"]:
            name = col["name"]
            default = col["default"]
            if col["identity"]:
                default = f"GENERATED {col['identity']} AS IDENTITY"
            attributes = [
                code(name), code(col["type"]), col["nullable"].title(),
                code(default) if default is not None else "—",
                ", ".join(map(code, col["rules"])) or "—",
                meanings.get(name, shared.get(name)),
            ]
            lines.append("| " + " | ".join(attributes) + " |")

        rules = row["constraints"] | row["indexes"]
        descriptions = table_notes.get("rules", {})
        if set(descriptions) - set(rules):
            raise ValueError(f"{table}: stale rule notes {sorted(set(descriptions) - set(rules))}")
        lines.extend(["", "**Constraints and indexes**", ""])
        for name, definition in sorted(rules.items()):
            # Primary/unique constraints share a name with their backing index.
            definition = row["constraints"].get(name, definition)
            note = f" {descriptions[name]}" if name in descriptions else ""
            lines.append(f"- {code(name)} — {code(definition)}.{note}")
        sections.append("\n".join(lines))
    return "\n\n".join(sections) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Compare the generated dictionary without writing it")
    args = parser.parse_args()
    catalog = read_catalog()
    expected = render(catalog, json.loads(NOTES.read_text()))
    report = f"{len(catalog)} tables, {sum(len(row['columns']) for row in catalog)} columns"
    if args.check:
        current = DICTIONARY.read_text()
        if current != expected:
            sys.stderr.writelines(difflib.unified_diff(
                current.splitlines(keepends=True), expected.splitlines(keepends=True),
                fromfile=str(DICTIONARY.relative_to(ROOT)), tofile="generated",
            ))
            return 1
        print(f"Data dictionary is current ({report}).")
    else:
        DICTIONARY.write_text(expected)
        print(f"Generated {DICTIONARY.relative_to(ROOT)} ({report}).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
