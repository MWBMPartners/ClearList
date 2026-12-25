# Decisions — one file each

**Issues: #41** (Play testing) and **#42** (the server).

Every decision is reachable **both ways**: each record names the issue it
governs, and each open issue a decision governs carries a comment naming the
decision. This folder is the record that travels with the code; the issues are
where it is discussed.

**This file is APPEND-ONLY, and it is SEARCHED BEFORE ANY QUESTION IS PUT TO THE
OWNER.** The rule lives in `~/.claude/CLAUDE.md`, so it binds every project on
this machine.

## How to use it

**Before asking the owner anything, search this folder.** If a decision covers
the question, follow it and say so. Do not ask again.

**A re-ask is legitimate only when a MEASURED fact makes the recorded answer
unworkable.** Then the question must quote the decision, state the fact, and ask
whether it still stands. "I think there might be a problem" is not a measured
fact.

**Never edit a record.** A decision taken again is a NEW file naming the one it
supersedes, so "we decided this twice" is visible rather than hidden.

**What every record carries:** the date, the question in plain words, the
answer, what the answer rules OUT, where it is implemented, and what it
supersedes.

## Maintenance

At every documentation sweep, read the register against the code and against
the instruction files, and realign what has drifted. Three kinds, none
machine-detectable:

- [ ] a decision whose record no longer matches the code
- [ ] a superseded decision still being followed somewhere
- [ ] an instruction file restating a decision instead of pointing at it

## The register

| No. | Date | Decision | Status |
|---|---|---|---|
| D-001 | 2026-12-25 | [Android testers get clearlist-v2 through Play internal testing](001-android-testing-source-and-track.md) | In force |
| D-002 | 2026-12-25 | [The V2 server changes come before testers use V2](002-server-changes-before-v2.md) | In force |
| D-003 | 2026-12-25 | [Android builds are made on the Mac, with GitHub as the fallback](003-local-build-first.md) | In force |
| D-004 | 2026-12-25 | [The Android package name is ltd.mwbmpartners.clearlist](004-android-package-name.md) | In force |
| D-005 | 2026-12-25 | [Android test releases are automated, from the Mac first](005-releases-are-one-command.md) | In force |
