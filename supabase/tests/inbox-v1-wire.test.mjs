import assert from "node:assert/strict";
import { readFile, writeFile } from "node:fs/promises";
import test from "node:test";
import { workerFixture } from "./inbox-worker-harness.mjs";
import { transcript } from "./inbox-v1-wire.mjs";

// What the released apps receive from Smart Inbox (V2 P4-1): the worker's own actions, read and moved through the device
// RPCs, compared with the answers recorded in inbox-v1-wire.json from the code as it was before choosing a destination
// existed (commit f15be3268). A difference here is a change every phone already in use would see.
// RECORD_V1_WIRE=1 writes the file again; that is a contract change, and the release notes have to say so.

const FILE = new URL("./inbox-v1-wire.json", import.meta.url);

test("a released app gets exactly the answers it got before destinations existed", async () => {
  const w = await workerFixture();
  try {
    const now = await transcript(w);
    if (process.env.RECORD_V1_WIRE) await writeFile(FILE, JSON.stringify(now, null, 1) + "\n");
    const recorded = JSON.parse(await readFile(FILE, "utf8"));
    assert.equal(now.length, recorded.length);
    for (const [i, step] of recorded.entries()) assert.deepEqual(now[i], step, step.step);
  } finally { await w.db.close(); }
});
