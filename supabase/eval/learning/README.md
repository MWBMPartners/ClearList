# Learning over time

Does choosing the list get better as a person files things, on both phones, through the apps' own learning code and storage?

- `make.mjs` writes `ios/ClearlistTests/FilingLearningScenarios.json` (seeded: the same file every time; `--check` fails when
  the file is stale). Ten made-up people file 50 things each; three probes per list are asked after 0, 5, 10, 20 and 50
  filings; sixteen step-by-step cases cover one behaviour each (a correction, one odd filing, a change of habit, two similar
  lists, renamed, archived and deleted lists, a shared list, relaunch, Clear, sign-out, undo, nothing chosen without evidence).
- **Tuning people** (`t-…`, topics in `words.mjs` `TUNING`): look at these when changing the rules.
- **Assertion people** (`a-…`, topics in `ASSERT`, none shared with the tuning ones): the floors in `floors.json` are measured
  on these only. Don't tune on them: if a floor fails, fix the cause on the tuning people and fresh cases.
- No network, no AI: a "reading" here is the words a reading would carry (type, concepts, kept-under words).

Run it:

| Phone | Command |
| --- | --- |
| iPhone code, on the Mac | `bash ios/scripts/check-filing-learning.sh` (prints the curve) |
| iPhone, in the test target | `FilingLearningTests` |
| Android | `cd android && ./gradlew :core:data:test --tests '*FilingLearningTest*' -i` (prints the curve) |

`floors.json`: `first` is the least share of probes whose right list comes first after that many filings; `gain` the least
rise from none to fifty; `wrongMarks` and `wrongMarksPerHundred` bound how often the list marked for the person was not the
one things like it go to. Both also fail when lists nobody filed into do worse at the end than at the start. `exact` (not
set yet) pins the printed curve once both phones print the same one.
