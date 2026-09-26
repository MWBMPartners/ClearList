#!/usr/bin/env python3
"""Build or apply the verified snapshot to an EMPTY LOCAL Supabase database.

This is not a production migration or history-repair tool. --emit-sql is also
used by integration tests. --apply-local refuses non-loopback database hosts.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parent


def literal(value):
    return "'" + value.replace("'", "''") + "'"


def identifier(value):
    return '"' + value.replace('"', '""') + '"'


def build_sql(include_pending=True):
    schema = (ROOT / "public-schema.sql").read_text()
    provenance = json.loads((ROOT / "provenance.json").read_text())
    if hashlib.sha256(schema.encode()).hexdigest() != provenance["schema_sha256"]:
        raise ValueError("Schema snapshot checksum does not match its provenance")
    history = json.loads((ROOT / "migration-history.json").read_text())
    if len(history) != provenance["historical_migrations"]:
        raise ValueError("Historical migration count does not match provenance")
    bindings = json.loads((ROOT / "platform-bindings.json").read_text())
    sql = ["""
-- Safety gates run inside the same transaction as the restore.
DO $$ BEGIN
  IF to_regclass('auth.users') IS NULL OR to_regclass('storage.objects') IS NULL THEN
    RAISE EXCEPTION 'Start a fresh local Supabase stack before bootstrapping';
  END IF;
  IF EXISTS (SELECT 1 FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
    WHERE n.nspname='public' AND c.relkind IN ('r','p','v','m','S')) THEN
    RAISE EXCEPTION 'Refusing bootstrap: public schema is not empty';
  END IF;
  IF EXISTS (SELECT 1 FROM auth.users) OR EXISTS (SELECT 1 FROM storage.objects) THEN
    RAISE EXCEPTION 'Refusing bootstrap: destination already has users or objects';
  END IF;
  IF to_regclass('supabase_migrations.schema_migrations') IS NOT NULL THEN
    IF EXISTS (SELECT 1 FROM supabase_migrations.schema_migrations) THEN
      RAISE EXCEPTION 'Refusing bootstrap: migration history is not empty';
    END IF;
  END IF;
END $$;
CREATE SCHEMA IF NOT EXISTS extensions;
"""]
    # App dependencies only. Other recorded extensions (Vault/statistics) are
    # provided by the local Supabase platform, not reconstructed by this tool.
    for extension in bindings:
        if extension["kind"] == "extension" and extension["detail"]["name"] in ("pgcrypto", "pg_trgm", "uuid-ossp"):
            detail = extension["detail"]
            sql.append(f'CREATE EXTENSION IF NOT EXISTS {identifier(detail["name"])} WITH SCHEMA {identifier(detail["schema"])};')
    sql.append("GRANT USAGE ON SCHEMA extensions TO anon, authenticated, service_role;")
    sql.append(schema)
    sql.append("SET search_path = public, extensions; SET row_security = on;")
    for binding in bindings:
        detail = binding["detail"]
        if binding["kind"] == "trigger":
            sql.append(detail["definition"] + ";")
        elif binding["kind"] == "publication":
            publication = identifier(detail["pubname"])
            table = identifier(detail["schemaname"]) + "." + identifier(detail["tablename"])
            sql.append(f"DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_publication WHERE pubname={literal(detail['pubname'])}) THEN CREATE PUBLICATION {publication}; END IF; END $$;")
            columns = ", ".join(identifier(column) for column in detail["attnames"])
            if detail["rowfilter"] is not None:
                raise ValueError("Unexpected publication row filter; review manually")
            sql.append(f"ALTER PUBLICATION {publication} ADD TABLE {table} ({columns});")
    sql.append("CREATE SCHEMA IF NOT EXISTS supabase_migrations; CREATE TABLE IF NOT EXISTS supabase_migrations.schema_migrations(version text PRIMARY KEY, statements text[], name text);")
    versions = {row["version"] for row in history}
    for row in history:
        statements = ",".join(literal(statement) for statement in row["statements"])
        sql.append(f"INSERT INTO supabase_migrations.schema_migrations(version,statements,name) VALUES({literal(row['version'])},ARRAY[{statements}]::text[],{literal(row['name'])});")
    if include_pending:
        for path in sorted((ROOT.parent / "migrations").glob("*.sql")):
            version, name = path.stem.split("_", 1)
            if version in versions:
                continue
            statement = path.read_text()
            sql.extend([statement, f"INSERT INTO supabase_migrations.schema_migrations(version,statements,name) VALUES({literal(version)},ARRAY[{literal(statement)}],{literal(name)});"])
    return "\n".join(sql)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--emit-sql", type=Path)
    mode.add_argument("--apply-local", action="store_true")
    parser.add_argument("--baseline-only", action="store_true", help="Leave pending local migrations unapplied")
    args = parser.parse_args()
    sql = build_sql(not args.baseline_only)
    if args.emit_sql:
        args.emit_sql.write_text(sql)
        print("Wrote guarded bootstrap SQL; execute as one transaction.")
        return
    url = os.environ.get("CLEARLIST_BOOTSTRAP_DATABASE_URL", "")
    parsed = urlsplit(url)
    if parsed.scheme not in ("postgres", "postgresql") or parsed.hostname not in ("localhost", "127.0.0.1", "::1") or parsed.query or parsed.fragment:
        parser.error("Set CLEARLIST_BOOTSTRAP_DATABASE_URL to a loopback PostgreSQL URL without query parameters")
    with tempfile.TemporaryDirectory(prefix="clearlist-bootstrap-") as directory:
        path = Path(directory) / "restore.sql"
        path.write_text(sql)
        env = {**os.environ, "PGDATABASE": url}
        result = subprocess.run(["psql", "--no-psqlrc", "--set=ON_ERROR_STOP=1", "--single-transaction", "--file", str(path)], env=env, capture_output=True, text=True)
        if result.returncode:
            print("Bootstrap failed and rolled back. " + result.stderr.replace(url, "[database URL]")[-1500:])
            raise SystemExit(result.returncode)
    print("Local bootstrap completed atomically, including authoritative migration history.")


if __name__ == "__main__":
    main()
