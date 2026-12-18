// The server-side link cleaner (GDPR 3P-01) passes the same vectors as the iOS and Android sanitizers.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { sanitizeFetchUrl } from "../functions/_shared/safe-fetch/sanitize-url.ts";

const { cases } = JSON.parse(readFileSync(new URL("./url-sanitize-vectors.json", import.meta.url), "utf8"));

for (const c of cases) test(`sanitizeFetchUrl: ${c.name}`, () => assert.equal(sanitizeFetchUrl(c.input), c.expected));
