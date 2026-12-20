// Smart Inbox deploy scripts (supabase/scripts/inbox-{preflight,deploy}.sh, inbox-flags.sql, inbox-cron.sql; batch S2-16).
// The shell scripts run in a throwaway git checkout against a STUB `supabase` on PATH that only records its arguments:
// nothing here can reach a real project. The SQL files run on PGlite through the inbox fixture.
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { chmodSync, cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { queueFixture } from "./inbox-fixture.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = join(HERE, "..", "..");
const SCRIPTS = join(REPO, "supabase", "scripts");
const REF = "testprojectref0";
const DIGEST = "DIGESTLEAK0123456789";
const CANARY = "sk-ant-CANARY-DO-NOT-PRINT";
const DROP = "20260927200000_drop_unused_legacy_schema.sql";

/** A fake `supabase` binary: records its arguments (one line each call) and prints canned, non-secret-free-on-purpose output. */
function stubBin(dir) {
  const bin = join(dir, "bin");
  mkdirSync(bin, { recursive: true });
  const log = join(dir, "supabase.log");
  writeFileSync(join(bin, "supabase"), `#!/usr/bin/env bash
echo "$*" >> "${log}"
case "$*" in
  *--version*) echo "2.75.0" ;;
  *"projects list"*) echo "  LINKED | ORG | REFERENCE ID | NAME"; echo "  ● | org | ${REF} | clearlist" ;;
  *"migration list"*)
    echo "   Local          | Remote         | Time (UTC)"
    echo "  ----------------|----------------|-------------"
    echo "   20261217120000 | 20261217120000 | 2026-12-17"
    echo "   20261218100000 |                | 2026-12-18"
    echo "   20261218110400 |                | 2026-12-18" ;;
  *"secrets list"*)
    echo "  NAME                | DIGEST"
    echo "  INBOX_WORKER_SECRET | ${DIGEST}"
    echo "  INBOX_REF_KEY       | REFKEYDIGEST0123456789"
    echo "  ANTHROPIC_API_KEY   | ${DIGEST}" ;;
  *"db push"*) echo "Would push these migrations (stub)" ;;
esac
exit 0
`);
  chmodSync(join(bin, "supabase"), 0o755);
  return { bin, log, calls: () => (existsSync(log) ? readFileSync(log, "utf8").split("\n").filter(Boolean) : []) };
}

/** A clean throwaway checkout with the real scripts, config, migrations (the drop file included) and function folders. */
function checkout({ branch = "local/inbox-deploy", dirty = false } = {}) {
  const dir = mkdtempSync(join(tmpdir(), "inbox-deploy-"));
  const repo = join(dir, "repo");
  mkdirSync(join(repo, "supabase", "scripts"), { recursive: true });
  for (const f of readdirSync(SCRIPTS)) cpSync(join(SCRIPTS, f), join(repo, "supabase", "scripts", f));
  cpSync(join(REPO, "supabase", "config.toml"), join(repo, "supabase", "config.toml"));
  cpSync(join(REPO, "supabase", "migrations"), join(repo, "supabase", "migrations"), { recursive: true });
  for (const fn of ["inbox-ingest", "inbox-api", "inbox-worker", "_shared", "fx"]) {
    mkdirSync(join(repo, "supabase", "functions", fn), { recursive: true });
    writeFileSync(join(repo, "supabase", "functions", fn, "index.ts"), "// stub\n");
  }
  const git = (...a) => { const r = spawnSync("git", a, { cwd: repo, encoding: "utf8" }); assert.equal(r.status, 0, r.stderr); };
  git("init", "-q", "-b", branch);
  git("-c", "user.email=t@t", "-c", "user.name=t", "add", "-A");
  git("-c", "user.email=t@t", "-c", "user.name=t", "commit", "-qm", "init");
  if (dirty) writeFileSync(join(repo, "supabase", "scratch.txt"), "x");
  return { dir, repo, stub: stubBin(dir), done: () => rmSync(dir, { recursive: true, force: true }) };
}

const env = c => ({ ...process.env, PATH: `${c.stub.bin}:${process.env.PATH}`, ANTHROPIC_API_KEY: CANARY, INBOX_WORKER_SECRET: CANARY, INBOX_PREFLIGHT_DB_URL: "" });
const run = (c, script, args = [], input = "") =>
  spawnSync("bash", [join(c.repo, "supabase", "scripts", script), ...args], { cwd: c.repo, env: env(c), encoding: "utf8", input });
/** The same under a pseudo-terminal (python's pty module), so the script's /dev/tty confirmation can be answered. */
const PTY = `
import os, pty, sys, time
args, typed = sys.argv[1:-1], sys.argv[-1]
pid, fd = pty.fork()
if pid == 0:
    os.execvp(args[0], args)
buf = b""
sent = False
while True:
    try:
        d = os.read(fd, 4096)
    except OSError:
        break
    if not d:
        break
    buf += d
    if not sent and b"project ref>" in buf:
        os.write(fd, typed.encode() + b"\\n")
        sent = True
_, st = os.waitpid(pid, 0)
sys.stdout.write(buf.decode("utf8", "replace"))
sys.exit(os.waitstatus_to_exitcode(st))
`;
const runTty = (c, args, typed) =>
  spawnSync("python3", ["-I", "-c", PTY, "bash", join(c.repo, "supabase", "scripts", "inbox-deploy.sh"), ...args, typed],
    { cwd: c.repo, env: env(c), encoding: "utf8", timeout: 60000 });
const out = r => `${r.stdout}${r.stderr}`;
const MUTATING = /(^|\s)(functions deploy|secrets set|secrets unset|db reset|migration repair)(\s|$)/;
const realPush = line => /db push/.test(line) && !/--dry-run/.test(line);
const withCheckout = (opts, fn) => async () => { const c = checkout(opts); try { await fn(c); } finally { c.done(); } };

// ── Syntax ──────────────────────────────────────────────────────────────────────────────────────────────────────────

test("bash -n passes on every script", () => {
  const shells = readdirSync(SCRIPTS).filter(f => f.endsWith(".sh"));
  assert.deepEqual(shells.sort(), ["inbox-deploy.sh", "inbox-preflight.sh"]);
  for (const f of shells) {
    const r = spawnSync("bash", ["-n", join(SCRIPTS, f)], { encoding: "utf8" });
    assert.equal(r.status, 0, `${f}: ${r.stderr}`);
  }
});

// ── Preflight ───────────────────────────────────────────────────────────────────────────────────────────────────────

test("preflight: read-only, names inbox migrations and secrets, never a value or digest", withCheckout({}, c => {
  const r = run(c, "inbox-preflight.sh", ["--project-ref", REF]);
  const text = out(r);
  assert.equal(r.status, 0, text);
  assert.match(text, /version 2\.75\.0/);
  assert.match(text, /pending\s+20261218100000_inbox_core/);
  assert.match(text, /pending\s+20261218110400_inbox_domains_more/);
  assert.match(text, /set\s+INBOX_WORKER_SECRET/);
  assert.match(text, /set\s+INBOX_REF_KEY/);
  assert.ok(!text.includes("REFKEYDIGEST0123456789"), "no reference-key digest in the output");
  assert.match(text, /set\s+ANTHROPIC_API_KEY/);
  assert.match(text, /not set.*INBOX_MODEL_MODE|INBOX_MODEL_MODE is not set/);
  assert.match(text, /pg_cron/);
  assert.ok(!text.includes(DIGEST) && !text.includes(CANARY), "no digest or key in the output");
  for (const line of c.stub.calls()) {
    assert.ok(!MUTATING.test(line) && !realPush(line) && !/\blink\b/.test(line), `read-only, but ran: ${line}`);
  }
}));

test("preflight: a missing INBOX_REF_KEY is a blocker (P1-L14: the worker answers 503 without it)", withCheckout({}, c => {
  writeFileSync(join(c.stub.bin, "supabase"), readFileSync(join(c.stub.bin, "supabase"), "utf8").replace(/echo "  INBOX_REF_KEY[^\n]*\n/, ""));
  const r = run(c, "inbox-preflight.sh", ["--project-ref", REF]);
  assert.equal(r.status, 1);
  assert.match(out(r), /BLOCKER\s+INBOX_REF_KEY is not set/);
}));

test("preflight: a missing worker secret is a blocker", withCheckout({}, c => {
  writeFileSync(join(c.stub.bin, "supabase"), readFileSync(join(c.stub.bin, "supabase"), "utf8").replace(/echo "  INBOX_WORKER_SECRET[^\n]*\n/, ""));
  const r = run(c, "inbox-preflight.sh", ["--project-ref", REF]);
  assert.equal(r.status, 1);
  assert.match(out(r), /BLOCKER\s+INBOX_WORKER_SECRET is not set/);
}));

test("P1-L12: preflight blocks when the cron secret's digest equals the worker secret's, and prints neither", withCheckout({}, c => {
  const stub = readFileSync(join(c.stub.bin, "supabase"), "utf8");
  writeFileSync(join(c.stub.bin, "supabase"), stub.replace(/(echo "  INBOX_WORKER_SECRET[^\n]*\n)/, `$1    echo "  INBOX_CRON_SECRET   | ${DIGEST}"\n`));
  const r = run(c, "inbox-preflight.sh", ["--project-ref", REF]);
  assert.equal(r.status, 1, out(r));
  assert.match(out(r), /BLOCKER\s+INBOX_CRON_SECRET equals INBOX_WORKER_SECRET/);
  assert.ok(!out(r).includes(DIGEST), "no digest in the output");
  // Different digests: fine, and it says so.
  writeFileSync(join(c.stub.bin, "supabase"), stub.replace(/(echo "  INBOX_WORKER_SECRET[^\n]*\n)/, `$1    echo "  INBOX_CRON_SECRET   | OTHERDIGEST987654321"\n`));
  const ok2 = run(c, "inbox-preflight.sh", ["--project-ref", REF]);
  assert.equal(ok2.status, 0, out(ok2));
  assert.match(out(ok2), /ok\s+the cron and kick secrets differ/);
  assert.ok(!out(ok2).includes("OTHERDIGEST987654321"));
}));

test("P1-L11: no credential ever goes on a command line: the database login comes from the libpq environment, the query from stdin", withCheckout({}, c => {
  const psqlLog = join(c.dir, "psql.log");
  writeFileSync(join(c.stub.bin, "psql"), `#!/usr/bin/env bash
echo "ARGS: $*" >> "${psqlLog}"
cat > /dev/null
echo "pg_cron|t"
`);
  chmodSync(join(c.stub.bin, "psql"), 0o755);
  const PW = "PGPASSWORD-CANARY-9";
  // A connection URL in the old variable is not used, and says so.
  let r = spawnSync("bash", [join(c.repo, "supabase", "scripts", "inbox-preflight.sh"), "--project-ref", REF],
    { cwd: c.repo, env: { ...env(c), INBOX_PREFLIGHT_DB_URL: `postgres://u:${PW}@db.example/postgres` }, encoding: "utf8" });
  assert.match(out(r), /INBOX_PREFLIGHT_DB_URL is no longer read/);
  assert.ok(!out(r).includes(PW));
  assert.equal(existsSync(psqlLog), false, "psql wasn't run from the URL");
  // The libpq environment is used, with nothing after the options.
  r = spawnSync("bash", [join(c.repo, "supabase", "scripts", "inbox-preflight.sh"), "--project-ref", REF],
    { cwd: c.repo, env: { ...env(c), PGHOST: "db.example", PGPASSWORD: PW }, encoding: "utf8" });
  assert.match(out(r), /ok\s+pg_cron/);
  const calls = readFileSync(psqlLog, "utf8");
  assert.ok(!calls.includes(PW) && !calls.includes("db.example") && !/postgres(ql)?:\/\//.test(calls), calls);
  assert.ok(!out(r).includes(PW));
}));

test("P1-L11: the rollout notes put no secret or connection string on a command line, and no Vault literal in the SQL", () => {
  const notes = readFileSync(join(SCRIPTS, "inbox-rollout.md"), "utf8");
  assert.doesNotMatch(notes, /create_secret\('%s'|create_secret\('<|psql "\$|--db-url|secrets set ANTHROPIC_API_KEY=/);
  assert.match(notes, /create_secret\(\$1, 'inbox_worker_secret'\) \\bind/);
  for (const f of readdirSync(SCRIPTS)) assert.doesNotMatch(readFileSync(join(SCRIPTS, f), "utf8").replace(/^.*(never|no longer).*$/gim, ""), /create_secret\s*\(\s*'/, f);
});

// ── Deploy: dry run ─────────────────────────────────────────────────────────────────────────────────────────────────

test("deploy: with no ref it only plans and never calls supabase", withCheckout({}, c => {
  const r = run(c, "inbox-deploy.sh");
  const text = out(r);
  assert.equal(r.status, 0, text);
  assert.match(text, /MODE: DRY RUN/);
  for (const fn of ["inbox-ingest", "inbox-api", "inbox-worker"]) assert.ok(text.includes(`  ${fn}`), fn);
  assert.match(text, /step B drop file excluded: 1/);
  assert.deepEqual(c.stub.calls(), []);
}));

test("deploy: dry run with a ref runs link and a dry-run push, and no mutating command; the drop file is never staged", withCheckout({}, c => {
  const r = run(c, "inbox-deploy.sh", ["--project-ref", REF]);
  assert.equal(r.status, 0, out(r));
  const calls = c.stub.calls();
  assert.ok(calls.some(l => /db push --linked --include-all --dry-run/.test(l)), calls.join("\n"));
  for (const l of calls) assert.ok(!MUTATING.test(l) && !realPush(l), `mutating call without --apply: ${l}`);
  // Every --workdir the CLI saw is the stage; it never held the drop file, and the checkout is untouched.
  const stage = calls.find(l => /--workdir \S+ link/.test(l)).match(/--workdir (\S+)/)[1];
  assert.ok(!existsSync(join(stage, "supabase", "migrations", DROP)), "stage is cleaned up or has no drop file");
  assert.ok(existsSync(join(c.repo, "supabase", "migrations", DROP)), "the checkout keeps its drop file");
  assert.doesNotMatch(out(r), new RegExp(DROP.replace(/[.*+?^${}()|[\]\\]/g, "\\$&") + "(?!.*excluded)"), "the drop file is not listed");
}));

test("deploy: --also and --since add functions; a bad name is refused", withCheckout({}, c => {
  let r = run(c, "inbox-deploy.sh", ["--also", "fx"]);
  assert.match(out(r), /^  fx$/m);
  r = run(c, "inbox-deploy.sh", ["--also", "../etc"]);
  assert.equal(r.status, 1);
  r = run(c, "inbox-deploy.sh", ["--since", "HEAD"]);
  assert.equal(r.status, 0, out(r));
}));

// ── Deploy: gates ───────────────────────────────────────────────────────────────────────────────────────────────────

test("deploy: --apply without --project-ref refuses", withCheckout({}, c => {
  const r = run(c, "inbox-deploy.sh", ["--apply"]);
  assert.equal(r.status, 1);
  assert.match(out(r), /--apply needs --project-ref/);
  assert.deepEqual(c.stub.calls(), []);
}));

test("deploy: --apply refuses a dirty tree and an unexpected branch", async () => {
  const dirty = checkout({ dirty: true });
  const wrong = checkout({ branch: "feature/other" });
  try {
    let r = run(dirty, "inbox-deploy.sh", ["--apply", "--project-ref", REF]);
    assert.equal(r.status, 1);
    assert.match(out(r), /working tree is dirty/);
    assert.deepEqual(dirty.stub.calls(), []);
    r = run(wrong, "inbox-deploy.sh", ["--apply", "--project-ref", REF]);
    assert.equal(r.status, 1);
    assert.match(out(r), /not one of/);
    assert.deepEqual(wrong.stub.calls(), []);
  } finally { dirty.done(); wrong.done(); }
});

test("deploy: --apply with a bad ref format refuses", withCheckout({}, c => {
  const r = run(c, "inbox-deploy.sh", ["--apply", "--project-ref", "BAD REF;rm"]);
  assert.equal(r.status, 1);
  assert.deepEqual(c.stub.calls(), []);
}));

test("deploy: --apply with no terminal for the confirmation refuses before any mutation", withCheckout({}, c => {
  const r = run(c, "inbox-deploy.sh", ["--apply", "--project-ref", REF], `${REF}\n`);
  assert.equal(r.status, 1);
  assert.match(out(r), /no interactive terminal|did not match|no confirmation/);
  for (const l of c.stub.calls()) assert.ok(!MUTATING.test(l) && !realPush(l), `mutated without a confirmation: ${l}`);
}));

test("deploy: --apply with a wrong typed ref refuses; with the right one it pushes the stage and deploys", { skip: spawnSync("python3", ["-I", "-c", "import pty"]).status !== 0 }, async () => {
  const bad = checkout();
  const good = checkout();
  try {
    let r = runTty(bad, ["--apply", "--project-ref", REF], "not-the-ref");
    assert.match(out(r), /did not match/);
    for (const l of bad.stub.calls()) assert.ok(!MUTATING.test(l) && !realPush(l), `mutated after a wrong confirmation: ${l}`);

    r = runTty(good, ["--apply", "--project-ref", REF], REF);
    assert.match(out(r), /Applied\./, out(r));
    const calls = good.stub.calls();
    assert.ok(calls.some(realPush), calls.join("\n"));
    for (const fn of ["inbox-ingest", "inbox-api", "inbox-worker"]) {
      assert.ok(calls.some(l => new RegExp(`functions deploy ${fn} --project-ref ${REF} --use-api`).test(l)), fn);
    }
    assert.ok(!calls.some(l => /secrets (set|unset)/.test(l)), "the deploy never sets secrets");
    const stage = calls.find(l => /--workdir \S+ link/.test(l)).match(/--workdir (\S+)/)[1];
    assert.ok(!existsSync(join(stage, "supabase", "migrations", DROP)));
    assert.ok(!out(r).includes(CANARY));
  } finally { bad.done(); good.done(); }
});

test("deploy: a checkout linked to another project refuses --apply", withCheckout({}, c => {
  mkdirSync(join(c.repo, "supabase", ".temp"), { recursive: true });
  writeFileSync(join(c.repo, "supabase", ".temp", "project-ref"), "someotherproject1");
  // .temp is ignored in the real repo; make the throwaway repo ignore it too so the tree stays clean.
  writeFileSync(join(c.repo, ".git", "info", "exclude"), "supabase/.temp\n");
  const r = run(c, "inbox-deploy.sh", ["--apply", "--project-ref", REF], `${REF}\n`);
  assert.equal(r.status, 1);
  assert.match(out(r), /linked to someotherproject1/);
  assert.deepEqual(c.stub.calls(), []);
}));

// ── Secrets in files ────────────────────────────────────────────────────────────────────────────────────────────────

test("the scripts, SQL and checklist contain no secret values", () => {
  for (const f of readdirSync(SCRIPTS)) {
    const text = readFileSync(join(SCRIPTS, f), "utf8");
    assert.doesNotMatch(text, /sk-ant-[A-Za-z0-9_-]{8,}/, f);
    assert.doesNotMatch(text, /eyJ[A-Za-z0-9_-]{20,}\./, f);
    assert.doesNotMatch(text, /postgres(ql)?:\/\/[^\s:]+:[^\s@<]+@/, f);
    assert.doesNotMatch(text, /(SECRET|API_KEY)=["']?[A-Za-z0-9]{24,}/, f);
  }
  const doc = readFileSync(join(SCRIPTS, "inbox-rollout.md"), "utf8");
  for (const name of ["INBOX_WORKER_SECRET", "inbox_worker_secret", "ANTHROPIC_API_KEY", "INBOX_MODEL_MODE", "openssl rand -hex 32", "global_daily_cap_pence"]) {
    assert.ok(doc.includes(name), name);
  }
});

// ── SQL ─────────────────────────────────────────────────────────────────────────────────────────────────────────────

/** The lines starting with "--> " of [file] with the prefix removed (the runnable stages and rollback blocks). */
const staged = (file, from = 0) => readFileSync(join(SCRIPTS, file), "utf8").split("\n").slice(from)
  .filter(l => l.startsWith("--> ")).map(l => l.slice(4)).join("\n");
const sql = file => readFileSync(join(SCRIPTS, file), "utf8");
const flags = async db => Object.fromEntries((await db.query("SELECT key, state FROM clearlist_inbox_flags ORDER BY key")).rows.map(r => [r.key, r.state]));

test("inbox-flags.sql: idempotent baseline, never changes an existing flag; stages apply in order and are idempotent", async () => {
  const f = await queueFixture();
  try {
    const before = await flags(f.db);
    await f.db.exec(sql("inbox-flags.sql"));
    await f.db.exec(sql("inbox-flags.sql"));
    assert.deepEqual(await flags(f.db), before, "the baseline changes nothing that exists");
    assert.ok(Object.values(before).every(s => s === "off"), "everything starts off");
    for (const key of ["ingest", "ai", "auto_file", "channel:ios_share", "domain:booking", "pause:booking"]) assert.ok(key in before, key);

    // Beta users and each stage, in order, twice. (The placeholder user id has no account, so seed a real one.)
    const body = staged("inbox-flags.sql");
    const stageSql = (n) => body.split("\n").filter(l => new RegExp(`'stage${n}_`).test(l)).join("\n");
    for (const n of [1, 2, 3, 4, 5]) { await f.db.exec(stageSql(n)); await f.db.exec(stageSql(n)); }
    const after = await flags(f.db);
    assert.equal(after.ingest, "on");
    assert.equal(after.ai, "on");
    assert.equal(after.auto_file, "on");
    assert.equal(after["channel:ios_app"], "beta");
    assert.equal(after["channel:ios_safari"], "beta");
    // Auto-filing comes last: nothing turns it on before stage 5.
    for (const n of [1, 2, 3, 4]) assert.ok(!/auto_file/.test(stageSql(n)), `stage ${n}`);

    // Rollback blocks.
    const rb = body.split("\n").filter(l => /'rollback_/.test(l)).join("\n");
    await f.db.exec(rb);
    await f.db.exec(rb);
    assert.equal((await f.db.query("SELECT breaker_open FROM clearlist_inbox_ops")).rows[0].breaker_open, true, "the kill switch opens the breaker");
    const rolled = await flags(f.db);
    assert.equal(rolled.auto_file, "off");
    assert.equal(rolled.ai, "off");
    assert.equal(rolled.ingest, "off");
    assert.equal(rolled["pause:booking"], "on");
    const resolved = body.split("\n").filter(l => /'resolved'/.test(l)).join("\n");
    await f.db.exec(resolved);
    await f.db.exec(resolved);
    assert.equal((await f.db.query("SELECT breaker_open FROM clearlist_inbox_ops")).rows[0].breaker_open, false, "resolved closes the breaker");
    const log = (await f.db.query("SELECT DISTINCT actor, action FROM clearlist_inbox_ops_log ORDER BY 2")).rows;
    assert.ok(log.length >= 2 && log.every(r => r.actor === "operator"));
  } finally { await f.db.close(); }
});

test("inbox-flags.sql: the beta user line is valid for a real account", async () => {
  const f = await queueFixture();
  try {
    const { id } = (await f.db.query("SELECT id FROM auth.users LIMIT 1")).rows[0];
    const line = staged("inbox-flags.sql").split("\n").find(l => /clearlist_inbox_beta_users/.test(l)).replace("00000000-0000-0000-0000-000000000000", id);
    await f.db.exec(line); await f.db.exec(line);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_inbox_beta_users")).rows[0].n, 1);
  } finally { await f.db.close(); }
});

const NET_STUB = `CREATE SCHEMA IF NOT EXISTS net;
CREATE OR REPLACE FUNCTION net.http_post(url text, body jsonb, params jsonb, headers jsonb, timeout_milliseconds integer) RETURNS bigint
  LANGUAGE sql AS $$ SELECT 1::bigint $$;`;
const jobs = async db => (await db.query("SELECT jobname, schedule, command FROM cron.job ORDER BY jobname")).rows;
const NAMES = ["clearlist-inbox-retention", "clearlist-inbox-rules-sweep", "inbox-sweep", "inbox-worker-batch-poll", "inbox-worker-batch-submit", "inbox-worker-instant"];

test("inbox-cron.sql: without pg_net schedules the non-net jobs; with pg_net all six, idempotently; the unschedule block removes them", async () => {
  const f = await queueFixture();
  try {
    await f.db.exec(sql("inbox-cron.sql"));
    await f.db.exec(sql("inbox-cron.sql"));
    assert.deepEqual((await jobs(f.db)).map(j => j.jobname).filter(n => /^(inbox-|clearlist-inbox-)/.test(n)),
      ["clearlist-inbox-retention", "clearlist-inbox-rules-sweep", "inbox-sweep"]);

    await f.db.exec(NET_STUB);
    await f.db.exec(sql("inbox-cron.sql"));
    const once = await jobs(f.db);
    await f.db.exec(sql("inbox-cron.sql"));
    const twice = await jobs(f.db);
    assert.deepEqual(twice, once, "running it twice changes nothing");
    const mine = twice.filter(j => NAMES.includes(j.jobname));
    assert.deepEqual(mine.map(j => j.jobname), NAMES);
    assert.equal(mine.find(j => j.jobname === "inbox-worker-batch-submit").schedule, "0 1 * * *");
    assert.equal(mine.find(j => j.jobname === "clearlist-inbox-retention").schedule, "23 * * * *");
    // The jobs call the in-database kick; no URL and no secret is anywhere in the file or the jobs.
    for (const j of mine) assert.doesNotMatch(j.command, /https?:|Bearer|secret/i, j.jobname);
    assert.doesNotMatch(readFileSync(join(SCRIPTS, "inbox-cron.sql"), "utf8"), /https:\/\/[a-z0-9]{15,}\.supabase\.co/);
    assert.match(sql("inbox-cron.sql"), /vault/i);

    const un = staged("inbox-cron.sql");
    assert.match(un, /cron\.unschedule/);
    await f.db.exec(un);
    await f.db.exec(un);
    assert.deepEqual((await jobs(f.db)).filter(j => NAMES.includes(j.jobname)), [], "everything is unscheduled");
    await f.db.exec(sql("inbox-cron.sql"));
    assert.equal((await jobs(f.db)).filter(j => NAMES.includes(j.jobname)).length, 6, "and it can be scheduled again");
  } finally { await f.db.close(); }
});
