/** P(X >= k) for X ~ Binomial(n, p), summed in log space. */
export function binomialTail(k, n, p) {
  if (k <= 0) return 1;
  if (p <= 0) return 0;
  if (p >= 1) return 1;
  let logChoose = 0, sum = 0;
  for (let i = 0; i <= n; i++) {
    if (i > 0) logChoose += Math.log(n - i + 1) - Math.log(i);
    if (i >= k) sum += Math.exp(logChoose + i * Math.log(p) + (n - i) * Math.log1p(-p));
  }
  return Math.min(1, sum);
}

/** The exact (Clopper-Pearson) one-sided lower confidence bound on a success rate, `alpha` 0.05 for 95%. */
export function lowerBound(successes, n, alpha = 0.05) {
  if (!Number.isInteger(n) || !Number.isInteger(successes) || successes < 0 || successes > n) throw new Error("need whole numbers with 0 <= successes <= n");
  if (successes === 0) return 0;
  if (successes === n) return alpha ** (1 / n);
  let lo = 0, hi = 1;
  for (let i = 0; i < 60; i++) {
    const mid = (lo + hi) / 2;
    if (binomialTail(successes, n, mid) > alpha) hi = mid; else lo = mid;
  }
  return lo;
}

/** Nearest-rank percentile, or null for no values. */
export function percentile(values, p) {
  if (!values.length) return null;
  const sorted = [...values].sort((a, b) => a - b);
  return sorted[Math.max(0, Math.ceil(p / 100 * sorted.length) - 1)];
}

export const rate = (a, b) => b ? a / b : null;
export const sum = (xs, f) => xs.reduce((n, x) => n + f(x), 0);
export const count = (xs, f) => xs.filter(f).length;
