// Import this first in any test file whose stubbed fetch waits on an
// `AbortSignal.timeout(...)` abort (a "hang" that only the deadline ends).
//
// Node unrefs the timer behind `AbortSignal.timeout`, so when the test is
// otherwise waiting on a promise that only that abort can settle, the event
// loop drains and node:test cancels the whole file with "Promise resolution is
// still pending but the event loop has already resolved". Production (Deno)
// does not have this problem. This keeps a ref'd timer alive for each signal
// until it fires, so the deadline can arrive.
const timeout = AbortSignal.timeout.bind(AbortSignal);

AbortSignal.timeout = (ms) => {
  const signal = timeout(ms);
  const keepAlive = setTimeout(() => {}, ms + 5);
  signal.addEventListener("abort", () => clearTimeout(keepAlive), { once: true });
  return signal;
};
