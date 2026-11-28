# Reproducible fresh-environment bootstrap

The historical migrations omit manually created collaboration objects. This
directory contains the exact public schema, original migration records and
platform bindings recovered read-only from the app's actual Supabase project.
`provenance.json` records the schema checksum. No user rows, object names, API
keys, passwords, or tokens are included.

`public-schema.sql` is checksummed live evidence and is never edited. Pending
local migrations are layered on top in version order, so a restore matches the
post-push target: for example, the snapshot still contains the unused legacy
tables and views that `20260927200000_drop_unused_legacy_schema` removes, and a
full bootstrap applies that drop in the same transaction (`--baseline-only`
keeps the live shape).

Use a **fresh local Supabase stack with no app migrations applied**. Start it
from a separate empty Supabase working directory, not this repository's broken
historical chain. The platform must already provide `auth`, `storage`, and its
standard roles. Then, from this repository:

```sh
# Review the exact SQL first; this does not connect to a database.
python3 supabase/bootstrap/bootstrap.py --emit-sql /tmp/clearlist-bootstrap.sql

# Set the local connection in your shell; do not commit credentials.
# CLEARLIST_BOOTSTRAP_DATABASE_URL must use localhost / 127.0.0.1 / ::1.
python3 supabase/bootstrap/bootstrap.py --apply-local
```

`--emit-sql` writes the pending migrations into that script, including
`create extension if not exists pg_cron` from
`20261128180000_clearlist_api_usage_retention.sql`. A plain Postgres
bootstrap therefore needs `pg_cron` installed and listed in
`shared_preload_libraries`. The embedded test replaces that one statement
with a stand-in so PGlite can still apply the schedule.

The restore runs in a single transaction with `ON_ERROR_STOP`: schema,
recorded auth trigger, realtime publication membership, original history, and
pending local migrations either all commit or all roll back. It refuses a
destination with public tables/views/sequences, auth users, storage objects,
or nonempty migration history. `--baseline-only` omits pending patches.
Application extensions are installed in their recorded schema. The tool does
not recreate the Supabase platform, Vault, provider settings, Edge secrets,
or hosted services.

**Do not use this to repair or overwrite a live project's migration history.**
The script refuses remote URLs. An operator setting up an empty hosted staging
project may review the emitted SQL and its safety gates separately; that is an
explicit administrative operation outside this local helper.

Verification: `node --test supabase/tests/bootstrap.test.mjs` executes the emitted
SQL in embedded PostgreSQL, checks every recovered migration record, verifies
the auth trigger and four realtime publication entries, checks that the legacy
tables/views are gone while every app table remains, and proves a second
restore is rejected without losing data. Auth/storage in that test are minimal
platform stand-ins; `full-schema.test.mjs` executes real recovered app RLS,
triggers and invite/deletion functions. This is not a full hosted restore drill
or a test of realtime message delivery.
