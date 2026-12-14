# Security policy

## Reporting a vulnerability

Please do not open a public issue for a security problem. Report it privately
to the maintainers (MWBM Partners) and include the affected app or service
(iOS, Android, `supabase/`, `web/`), the steps to reproduce, and the impact.
Expect an acknowledgement within a few working days.

## What is checked automatically

- Dependabot alerts and update PRs (`.github/dependabot.yml`)
- CodeQL code scanning (`.github/workflows/codeql.yml`)
- Gitleaks secret scan in CI (`.github/workflows/ci.yml`)
