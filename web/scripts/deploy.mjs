import { mkdtempSync, writeFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, posix } from "node:path";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { androidReleaseURL, assetLinks, releaseURL } from "../public/release.mjs";

export function deploymentPlan(env, directory) {
  releaseURL(env.VITE_RELEASE_URL, env.DEPLOY_CHANNEL === "live");
  androidReleaseURL(env.VITE_ANDROID_RELEASE_URL);
  assetLinks(env.ANDROID_CERT_SHA256);
  const host = env.SFTP_HOST ?? "";
  const user = env.SFTP_USER ?? "";
  const port = env.SFTP_PORT || "22";
  // A docroot without a leading "/" (or with "~/") is a folder inside the SFTP login's home, as lftp resolves it.
  const rawRemote = (env.REMOTE_PATH ?? "").trim().replace(/^~\//, "");
  const remote = posix.normalize(rawRemote);
  const absolute = rawRemote.startsWith("/");
  if (!/^[A-Za-z0-9][A-Za-z0-9.-]*$/.test(host) || !/^[A-Za-z0-9_][A-Za-z0-9_.-]*$/.test(user)) throw new Error("Invalid SFTP host or username.");
  if (!/^\d+$/.test(port) || +port < 1 || +port > 65535) throw new Error("Invalid SFTP port.");
  if (!/^\/?[A-Za-z0-9_.][A-Za-z0-9_./-]*$/.test(rawRemote) || rawRemote.split("/").some(part => part === "." || part === "..") || (absolute && (["/", "/home", "/var", "/srv", "/usr", "/etc", "/opt", "/tmp", "/www"].includes(remote.replace(/\/$/, "")) || remote.split("/").filter(Boolean).length < 2))) throw new Error("An explicit SFTP docroot is required: an absolute path, or a folder inside the SFTP home.");
  if (!env.SFTP_KNOWN_HOSTS?.trim()) throw new Error("SFTP_KNOWN_HOSTS must contain independently verified host keys.");
  if (!env.SFTP_KEY?.trim() && !env.SFTP_PASSWORD) throw new Error("An SFTP key or password is required.");
  if (/["\r\n]/.test(env.SFTP_PASSWORD ?? "")) throw new Error("The SFTP password can't contain quotes or line breaks.");
  const key = env.SFTP_KEY?.trim() ? ` -o IdentitiesOnly=yes -i ${directory}/deploy_key` : "";
  // The login is the open -u "user,password" line the September deploys used, so lftp reads the
  // password exactly as it did then. It reaches lftp on standard input, never in its arguments or a file.
  const script = [
    "set cmd:fail-exit yes", "set net:timeout 20", "set net:max-retries 3", "set sftp:auto-confirm no",
    `set sftp:connect-program "ssh -a -x -o StrictHostKeyChecking=yes -o UserKnownHostsFile=${directory}/known_hosts${key} -p ${port}"`,
    key ? `open -u "${user}" -p ${port} sftp://${host}` : `open -u "${user},${env.SFTP_PASSWORD}" -p ${port} sftp://${host}`,
    `mirror --reverse --delete --no-empty-dirs --exclude \\.DS_Store$ --exclude Thumbs\\.db$ web/dist/ ${remote.replace(/\/$/, "")}/`, "bye",
  ].join("\n") + "\n";
  return { hostKeyName: port === "22" ? host : `[${host}]:${port}`, args: ["--norc"], script };
}

export function deploy(env = process.env) {
  const directory = mkdtempSync(join(tmpdir(), "clearlist-sftp-"));
  try {
    const plan = deploymentPlan(env, directory);
    writeFileSync(join(directory, "known_hosts"), env.SFTP_KNOWN_HOSTS + "\n", { mode: 0o600 });
    if (env.SFTP_KEY?.trim()) writeFileSync(join(directory, "deploy_key"), env.SFTP_KEY + "\n", { mode: 0o600 });
    const check = spawnSync("ssh-keygen", ["-F", plan.hostKeyName, "-f", join(directory, "known_hosts")], { stdio: "ignore" });
    if (check.status !== 0) throw new Error("No pinned host key matches the configured SFTP endpoint.");
    const result = spawnSync("lftp", plan.args, { input: plan.script, stdio: ["pipe", "inherit", "inherit"], env });
    if (result.status !== 0) throw new Error("SFTP upload failed.");
  } finally { rmSync(directory, { recursive: true, force: true }); }
}
if (process.argv[1] === fileURLToPath(import.meta.url)) {
  try { deploy(); } catch (error) { console.error(error.message); process.exitCode = 1; }
}
