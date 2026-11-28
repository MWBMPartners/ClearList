import { describe, expect, it } from "vitest";
import { draftCheckFailsOnRealBuild, placeholderShape } from "../../scripts/draft-build-probe.mjs";
import { deploymentPlan } from "../../scripts/deploy.mjs";
import { hostKey, outputDir, removeDir } from "../../scripts/preflight-fixtures.mjs";
import { missingSecretNames, sftpPreflight } from "../../scripts/sftp-preflight.mjs";

const password = "sensitive-test-value";
const base = {
  SFTP_HOST: "example.test",
  SFTP_USER: "website",
  SFTP_PASSWORD: password,
  SFTP_KNOWN_HOSTS: "",
  REMOTE_PATH: "/home/site/public",
  DEPLOY_CHANNEL: "dev",
};

describe("draft build check", () => {
  it("fails a real production build that emits the owner placeholder", () => {
    expect(placeholderShape()).toEqual({ matches: true, ignoresMinifiedAccess: false });
    const result = draftCheckFailsOnRealBuild();
    expect(result.detected, result.output.slice(-800)).toBe(true);
    expect(result.status).not.toBe(0);
    expect(result.output).not.toContain("OPENSSH PRIVATE KEY");
  }, 120_000);
});

describe("SFTP preflight", () => {
  it("rejects a dot-prefixed docroot exactly when deploymentPlan does", () => {
    const env = { ...base, SFTP_KNOWN_HOSTS: "unused", REMOTE_PATH: "/home/site/.private" };
    let planMessage = "";
    try { deploymentPlan(env, "/tmp/unused"); }
    catch (error) { planMessage = (error as Error).message; }
    const buildDir = outputDir();
    let preflightMessage = "";
    try { sftpPreflight({ ...env, SFTP_KNOWN_HOSTS: hostKey("example.test").line }, { buildDir }); }
    catch (error) { preflightMessage = (error as Error).message; }
    removeDir(buildDir);
    if (planMessage) expect(preflightMessage).toBe(planMessage);
    else expect(preflightMessage).toBe("");
  });
  it("names missing configuration and does not repeat secret values", () => {
    expect(missingSecretNames({})).toEqual(["SFTP_HOST", "SFTP_USER", "SFTP_KNOWN_HOSTS", "REMOTE_PATH", "SFTP_KEY or SFTP_PASSWORD"]);
    expect(missingSecretNames({ ...base, SFTP_KNOWN_HOSTS: " ", DEPLOY_CHANNEL: "live" })).toEqual(["SFTP_KNOWN_HOSTS", "CLEARLIST_RELEASE_URL"]);
    let message = "";
    try { sftpPreflight({ SFTP_HOST: "visible-host.example", SFTP_PASSWORD: password }); }
    catch (error) { message = (error as Error).message; }
    expect(message).toContain("SFTP_USER");
    expect(message).not.toContain(password);
    expect(message).not.toContain("visible-host.example");
  });
  it("rejects a pinned key that does not match the host, without echoing it", () => {
    const { line } = hostKey("other.test");
    const buildDir = outputDir();
    let message = "";
    try { sftpPreflight({ ...base, SFTP_KNOWN_HOSTS: `${line}\nSENTINEL-KEY-MATERIAL` }, { buildDir }); }
    catch (error) { message = (error as Error).message; }
    expect(message).toMatch(/pinned host key/);
    expect(message).not.toContain(password);
    expect(message).not.toContain("SENTINEL-KEY-MATERIAL");
    removeDir(buildDir);
  });
  it("does not echo the password when a password login cannot reach the server", () => {
    const { line } = hostKey("example.test");
    const buildDir = outputDir();
    let message = "";
    try { sftpPreflight({ ...base, SFTP_KNOWN_HOSTS: line }, { buildDir }); }
    catch (error) { message = (error as Error).message; }
    expect(message).toMatch(/password connectivity check failed|lftp is not available/);
    expect(message).not.toContain(password);
    expect(message).toContain("Nothing was uploaded.");
    removeDir(buildDir);
  }, 20_000);
  it("fails when the build output is missing or empty", () => {
    const { line } = hostKey("example.test");
    const empty = outputDir({});
    try {
      expect(() => sftpPreflight({ ...base, SFTP_KNOWN_HOSTS: line }, { buildDir: empty })).toThrow(/missing or empty/);
      expect(() => sftpPreflight({ ...base, SFTP_KNOWN_HOSTS: line }, { buildDir: `${empty}/absent` })).toThrow(/missing or empty/);
    } finally { removeDir(empty); }
  });
  it("fails a key-based connection that never reaches a server, without echoing the key", () => {
    const { line, priv } = hostKey("[127.0.0.1]:1");
    const buildDir = outputDir();
    let message = "";
    try {
      sftpPreflight({
        ...base,
        SFTP_HOST: "127.0.0.1",
        SFTP_PORT: "1",
        SFTP_KEY: priv,
        SFTP_PASSWORD: "",
        SFTP_KNOWN_HOSTS: line,
      }, { buildDir });
    } catch (error) { message = (error as Error).message; }
    expect(message).toMatch(/connectivity check failed \(exit \d+\)/);
    expect(message).toContain("Nothing was uploaded.");
    expect(message).not.toContain(priv.slice(40, 80));
    expect(message).not.toContain(password);
    removeDir(buildDir);
  }, 20_000);
});
