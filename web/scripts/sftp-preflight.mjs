import { mkdtempSync, writeFileSync, rmSync, readdirSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { deploymentPlan } from "./deploy.mjs";

const REQUIRED = ["SFTP_HOST", "SFTP_USER", "SFTP_KNOWN_HOSTS", "REMOTE_PATH"];

/** Names only. Values are never returned or logged. */
export function missingSecretNames(env) {
  const missing = REQUIRED.filter(name => !String(env[name] ?? "").trim());
  const key = String(env.SFTP_KEY ?? "").trim();
  const password = String(env.SFTP_PASSWORD ?? "");
  if (!key && password === "") missing.push("SFTP_KEY or SFTP_PASSWORD");
  if (env.DEPLOY_CHANNEL === "live" && !String(env.VITE_RELEASE_URL ?? "").trim()) missing.push("CLEARLIST_RELEASE_URL");
  return missing;
}

export function assertBuildOutput(directory) {
  let names;
  try { names = readdirSync(directory); }
  catch { throw new Error("Build output web/dist is missing or empty."); }
  if (names.length === 0 || !names.includes("index.html") || !names.includes("404.html")) {
    throw new Error("Build output web/dist is missing or empty.");
  }
}

function assertPinnedHostKey(env, directory, plan) {
  const known = join(directory, "known_hosts");
  writeFileSync(known, `${String(env.SFTP_KNOWN_HOSTS).trim()}\n`, { mode: 0o600 });
  const check = spawnSync("ssh-keygen", ["-F", plan.hostKeyName, "-f", known], { stdio: "ignore" });
  if (check.error) throw new Error("ssh-keygen is not available; cannot verify the pinned SFTP host key.");
  if (check.status !== 0) throw new Error("No pinned host key matches the configured SFTP endpoint.");
  return known;
}

function assertConnectivity(env, directory, known) {
  const keyPath = join(directory, "deploy_key");
  const key = String(env.SFTP_KEY);
  writeFileSync(keyPath, key.endsWith("\n") ? key : `${key}\n`, { mode: 0o600 });
  const batch = join(directory, "bye.txt");
  writeFileSync(batch, "bye\n", { mode: 0o600 });
  const result = spawnSync("sftp", [
    "-b", batch,
    "-o", "BatchMode=yes",
    "-o", "PasswordAuthentication=no",
    "-o", "KbdInteractiveAuthentication=no",
    "-o", "StrictHostKeyChecking=yes",
    "-o", `UserKnownHostsFile=${known}`,
    "-o", "GlobalKnownHostsFile=/dev/null",
    "-o", "IdentitiesOnly=yes",
    "-o", "NumberOfPasswordPrompts=0",
    "-o", "ConnectionAttempts=1",
    "-o", "ConnectTimeout=15",
    "-i", keyPath,
    "-P", env.SFTP_PORT || "22",
    `${env.SFTP_USER}@${env.SFTP_HOST}`,
  ], { stdio: "ignore" });
  if (result.error) throw new Error("sftp is not available; cannot verify SFTP connectivity.");
  if (result.status !== 0) throw new Error(`SFTP connectivity check failed (exit ${result.status}). Nothing was uploaded.`);
}

function assertPasswordConnectivity(env, directory, known) {
  const port = env.SFTP_PORT || "22";
  const commands = [
    "set cmd:fail-exit yes",
    "set net:timeout 8",
    "set net:max-retries 1",
    "set sftp:auto-confirm no",
    `set sftp:connect-program "ssh -a -x -o StrictHostKeyChecking=yes -o UserKnownHostsFile=${known} -o PreferredAuthentications=password -o PasswordAuthentication=yes -o KbdInteractiveAuthentication=no -o NumberOfPasswordPrompts=1 -o ConnectTimeout=8 -p ${port}"`,
    "cls",
    "bye",
  ].join("; ");
  const result = spawnSync("lftp", [
    "--norc", "--env-password", "--user", env.SFTP_USER, "-p", String(port), "-e", commands, `sftp://${env.SFTP_HOST}`,
  ], { stdio: "ignore", env: { ...process.env, LFTP_PASSWORD: env.SFTP_PASSWORD ?? "" } });
  if (result.error) throw new Error("lftp is not available; cannot verify SFTP password connectivity. Nothing was uploaded.");
  if (result.status !== 0) throw new Error(`SFTP password connectivity check failed (exit ${result.status}). Nothing was uploaded.`);
}

/**
 * Fail before upload. Checks configuration names, the pinned host key, web/dist,
 * then connectivity: a key login, or an lftp password login that runs cls and quits.
 * The password is passed only as LFTP_PASSWORD and is never printed.
 */
export function sftpPreflight(env = process.env, options = {}) {
  const missing = missingSecretNames(env);
  if (missing.length) throw new Error(`Missing SFTP configuration: ${missing.join(", ")}.`);
  const directory = mkdtempSync(join(tmpdir(), "clearlist-sftp-preflight-"));
  try {
    // SFTP docroot checks stay in deploymentPlan. HTTP routes and 404s are only in public/.htaccess.
    const plan = deploymentPlan(env, directory);
    const known = assertPinnedHostKey(env, directory, plan);
    assertBuildOutput(options.buildDir ?? join(process.cwd(), "web/dist"));
    if (String(env.SFTP_KEY ?? "").trim()) assertConnectivity(env, directory, known);
    else assertPasswordConnectivity(env, directory, known);
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  try { sftpPreflight(); }
  catch (error) { console.error(error instanceof Error ? error.message : "SFTP preflight failed."); process.exitCode = 1; }
}
