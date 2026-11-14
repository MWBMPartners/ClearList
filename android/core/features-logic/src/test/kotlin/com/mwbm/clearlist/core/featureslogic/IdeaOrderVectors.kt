package com.mwbm.clearlist.core.featureslogic

// The text of ios/ClearlistTests/IdeaOrderVectors.json, the canonical file (holiday plan M9.4), each line indented by 8
// spaces. :app's PlanVoteVectorsSourcesTest fails when the two differ: edit the iOS file, then copy it here with that indent.
// A raw string, not a test resource, so the vectors reach ART through :compat:device as they are (as BillVectors.kt).

/** The ideas-board order, tally and vote text vectors iOS's PlanVotesTests read, for [PlanVotesTest]. */
internal object IdeaOrderVectors {
    const val JSON: String =
        """
        {
          "about": [
            "M9.4 ideas-board rules, shared by iOS and Android (docs/plans/designs/M9c-votes-web-trip.md A5).",
            "This is the canonical file. Android's IdeaOrderVectors.json is byte-identical; PlanVoteVectorsSourcesTest checks it.",
            "An id is idPrefix + the short id left-padded with 0 to 12 hex digits. Order cases list ideas and expect ids in board order.",
            "tallies null means a personal trip (or votes unavailable): sort order, then id."
          ],
          "idPrefix": "00000000-0000-4000-8000-",
          "order": [
            {
              "name": "personal trips keep sort order",
              "ideas": [
                {
                  "id": "1",
                  "sortOrder": 2,
                  "crossedOut": false
                },
                {
                  "id": "2",
                  "sortOrder": 0,
                  "crossedOut": false
                },
                {
                  "id": "3",
                  "sortOrder": 0,
                  "crossedOut": false
                }
              ],
              "tallies": null,
              "expected": [
                "2",
                "3",
                "1"
              ]
            },
            {
              "name": "most votes first",
              "ideas": [
                {
                  "id": "1",
                  "sortOrder": 0,
                  "crossedOut": false
                },
                {
                  "id": "2",
                  "sortOrder": 1,
                  "crossedOut": false
                },
                {
                  "id": "3",
                  "sortOrder": 2,
                  "crossedOut": false
                }
              ],
              "tallies": {
                "1": 1,
                "2": 3,
                "3": 0
              },
              "expected": [
                "2",
                "1",
                "3"
              ]
            },
            {
              "name": "ties go by sort order, then id",
              "ideas": [
                {
                  "id": "4",
                  "sortOrder": 5,
                  "crossedOut": false
                },
                {
                  "id": "3",
                  "sortOrder": 5,
                  "crossedOut": false
                },
                {
                  "id": "2",
                  "sortOrder": 1,
                  "crossedOut": false
                },
                {
                  "id": "1",
                  "sortOrder": 9,
                  "crossedOut": false
                }
              ],
              "tallies": {
                "1": 1,
                "2": 1,
                "3": 1,
                "4": 1
              },
              "expected": [
                "2",
                "3",
                "4",
                "1"
              ]
            },
            {
              "name": "crossed out counts as no votes",
              "ideas": [
                {
                  "id": "1",
                  "sortOrder": 0,
                  "crossedOut": true
                },
                {
                  "id": "2",
                  "sortOrder": 1,
                  "crossedOut": false
                },
                {
                  "id": "3",
                  "sortOrder": 2,
                  "crossedOut": false
                }
              ],
              "tallies": {
                "1": 5,
                "2": 0,
                "3": 1
              },
              "expected": [
                "3",
                "1",
                "2"
              ]
            },
            {
              "name": "no votes reads as sort order",
              "ideas": [
                {
                  "id": "1",
                  "sortOrder": 1,
                  "crossedOut": false
                },
                {
                  "id": "2",
                  "sortOrder": 0,
                  "crossedOut": false
                }
              ],
              "tallies": {},
              "expected": [
                "2",
                "1"
              ]
            }
          ],
          "tallies": {
            "me": "9",
            "rows": [
              {
                "item": "a",
                "user": "7",
                "voted": true
              },
              {
                "item": "a",
                "user": "8",
                "voted": true
              },
              {
                "item": "a",
                "user": "6",
                "voted": false
              },
              {
                "item": "b",
                "user": "9",
                "voted": true
              }
            ],
            "cases": [
              {
                "name": "a pending unvote removes mine",
                "pending": {
                  "b": false
                },
                "expected": {
                  "a": {
                    "count": 2,
                    "mine": false
                  },
                  "b": {
                    "count": 0,
                    "mine": false
                  }
                }
              },
              {
                "name": "a pending vote adds mine",
                "pending": {
                  "a": true
                },
                "expected": {
                  "a": {
                    "count": 3,
                    "mine": true
                  },
                  "b": {
                    "count": 1,
                    "mine": true
                  }
                }
              }
            ]
          },
          "text": [
            {
              "count": 0,
              "mine": false,
              "expected": "No votes"
            },
            {
              "count": 1,
              "mine": true,
              "expected": "Your vote"
            },
            {
              "count": 1,
              "mine": false,
              "expected": "1 vote"
            },
            {
              "count": 2,
              "mine": false,
              "expected": "2 votes"
            },
            {
              "count": 3,
              "mine": true,
              "expected": "3 votes, including yours"
            }
          ]
        }
        """
}
