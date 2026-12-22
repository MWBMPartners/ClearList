# ClearList V2: operations

**Nothing from V2 is deployed.**

## Flags

| Flag | Where | Default | Effect |
| --- | --- | --- | --- |
| `clearlist.v2.shell` | On the device | Off | Home, Lists and Groups tabs, and Insights |
| `clearlist.v2.startScreen` | On the device | `lists` | Which tab opens at launch in V2 |

Server flags are added with the features that need them, and refuse by default.

## Rollback
Turning `clearlist.v2.shell` off restores V1's tabs at once. Phase 1 stores only preferences, so there is no data to roll back.

## Local checks
The commands are in the repository's CLAUDE.md. Build output goes outside the repository.
