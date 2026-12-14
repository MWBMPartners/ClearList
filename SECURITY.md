# Security policy

## Reporting a vulnerability

Please do not open a public issue for a security problem. Report it privately
to the maintainers (MWBM Partners) and include the affected app or service
(iOS, Android, `supabase/`, `web/`), the steps to reproduce, and the impact.
Expect an acknowledgement within a few working days.

## What is checked automatically

- CodeQL code scanning (`.github/workflows/codeql.yml`) and dependency review on PRs (`.github/workflows/dependency-review.yml`), via GitHub Code Security
- Dependabot alerts and update PRs (`.github/dependabot.yml`)
- Dependabot security updates, backported to every long-lived branch (`.github/workflows/dependabot-security-backport.yml`)
- Weekly `npm audit` of every long-lived branch (`.github/workflows/security-audit.yml`)
- actionlint on workflow changes (`.github/workflows/lint.yml`)
- Gitleaks secret scan in CI (`.github/workflows/ci.yml`, allowlist in `.gitleaks.toml`)
