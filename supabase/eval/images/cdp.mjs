// One headless Chrome, offline, with a throwaway profile, driven over the DevTools protocol.
import { spawn } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const CHROME = process.env.CHROME ?? "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";

export async function browser() {
  const profile = mkdtempSync(join(tmpdir(), "clearlist-images-chrome-"));
  const child = spawn(CHROME, ["--headless=new", "--remote-debugging-port=0", `--user-data-dir=${profile}`, "--no-first-run", "--no-default-browser-check",
    "--disable-background-networking", "--disable-component-update", "--disable-sync", "--hide-scrollbars", "--mute-audio",
    "--proxy-server=127.0.0.1:9", "--host-resolver-rules=MAP * ~NOTFOUND", "--font-render-hinting=none", "about:blank"], { stdio: "ignore" });
  const portFile = join(profile, "DevToolsActivePort");
  for (let i = 0; i < 300 && !existsSync(portFile); i++) await new Promise((r) => setTimeout(r, 100));
  await new Promise((r) => setTimeout(r, 200));
  const [port] = readFileSync(portFile, "utf8").split("\n");
  const pages = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
  const ws = new WebSocket(pages.find((p) => p.type === "page").webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
  let next = 0;
  const waiting = new Map();
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    const w = waiting.get(m.id);
    if (!w) return;
    waiting.delete(m.id);
    m.error ? w.rej(new Error(m.error.message)) : w.res(m.result);
  };
  const send = (method, params = {}) => new Promise((res, rej) => { const id = ++next; waiting.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); });
  const { frameTree } = await send("Page.getFrameTree");
  return {
    /** Draws `html` in a window of this size, runs `measure` in it, and returns its result with a PNG of the clip. */
    async shot(html, { width, height, scale }, measure) {
      await send("Emulation.setDeviceMetricsOverride", { width, height, deviceScaleFactor: scale, mobile: false });
      await send("Page.setDocumentContent", { frameId: frameTree.frame.id, html });
      await send("Runtime.evaluate", { expression: "Promise.all([document.fonts.ready, ...[...document.images].map(i => i.decode().catch(() => {}))])", awaitPromise: true });
      const { result, exceptionDetails } = await send("Runtime.evaluate", { expression: `(${measure})()`, returnByValue: true });
      if (exceptionDetails) throw new Error(exceptionDetails.text);
      const clip = result.value.clip;
      const { data } = await send("Page.captureScreenshot", { format: "png", clip: { ...clip, scale: 1 }, captureBeyondViewport: true });
      return { png: Buffer.from(data, "base64"), measured: result.value };
    },
    async close() {
      await send("Browser.close").catch(() => {});
      ws.close();
      await new Promise((r) => (child.exitCode !== null ? r() : child.once("exit", r)));
      rmSync(profile, { recursive: true, force: true });
    },
  };
}
