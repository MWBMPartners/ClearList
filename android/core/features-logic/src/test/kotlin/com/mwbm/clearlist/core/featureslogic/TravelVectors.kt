package com.mwbm.clearlist.core.featureslogic

// The text of ios/ClearlistTests/TravelVectors.json, the canonical file (holiday plan M6), each line indented by 8 spaces.
// :app's TravelVectorsSourcesTest fails when the two differ: edit the iOS file, then copy it here with that indent. A raw
// string, not a test resource, so the vectors reach ART through :compat:device as they are (as TripVectors.kt).

/** The gap, minutes, lateness, cache key, batch, queue, budget, back-off and directions vectors iOS's TravelLogicTests read. */
internal object TravelVectors {
    const val JSON: String =
        """
        {
         "about": "Travel time between plans (holiday plan M6). Read by ClearlistTests/TravelTests.swift; Android's TravelLogicTest must give the same answers. Times are whole seconds since 1970 (queue and budget: milliseconds). Coordinates round on the shortest decimal text of the Double (51.51945 is a half, whatever its binary value), halves away from zero: Kotlin BigDecimal(value.toString()).setScale(4, RoundingMode.HALF_UP). A walk takes no departure, so its key always ends in hx; drive and transit keep the hour of the week. A plan with endsElsewhere true (travelModeToNext \"none\", holiday plan M9b) has no gap after it; the plans after it still pair up.",
         "gaps": [
          {
           "name": "consecutive plans with places",
           "plans": [
            {
             "id": "a",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            },
            {
             "id": "b",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            },
            {
             "id": "c",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            }
           ],
           "expect": [
            [
             "a",
             "b"
            ],
            [
             "b",
             "c"
            ]
           ]
          },
          {
           "name": "a plan without a place breaks both gaps",
           "plans": [
            {
             "id": "a",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            },
            {
             "id": "b",
             "place": false,
             "start": null,
             "end": null,
             "crossedOut": false
            },
            {
             "id": "c",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            }
           ],
           "expect": []
          },
          {
           "name": "a crossed-out plan is skipped",
           "plans": [
            {
             "id": "a",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            },
            {
             "id": "x",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": true
            },
            {
             "id": "c",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            }
           ],
           "expect": [
            [
             "a",
             "c"
            ]
           ]
          },
          {
           "name": "a crossed-out plan without a place is skipped too",
           "plans": [
            {
             "id": "a",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            },
            {
             "id": "x",
             "place": false,
             "start": null,
             "end": null,
             "crossedOut": true
            },
            {
             "id": "c",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            }
           ],
           "expect": [
            [
             "a",
             "c"
            ]
           ]
          },
          {
           "name": "one plan",
           "plans": [
            {
             "id": "a",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            }
           ],
           "expect": []
          },
          {
           "name": "untimed plans still get a gap",
           "plans": [
            {
             "id": "a",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            },
            {
             "id": "b",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            }
           ],
           "expect": [
            [
             "a",
             "b"
            ]
           ]
          },
          {
           "name": "first has no place",
           "plans": [
            {
             "id": "a",
             "place": false,
             "start": null,
             "end": null,
             "crossedOut": false
            },
            {
             "id": "b",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            },
            {
             "id": "c",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            }
           ],
           "expect": [
            [
             "b",
             "c"
            ]
           ]
          },
          {
           "name": "a plan that ends elsewhere has no gap after it",
           "plans": [
            {
             "id": "a",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false,
             "endsElsewhere": true
            },
            {
             "id": "b",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            },
            {
             "id": "c",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            }
           ],
           "expect": [
            [
             "b",
             "c"
            ]
           ]
          },
          {
           "name": "a crossed-out plan that ends elsewhere is skipped, so the one before it still gets its gap",
           "plans": [
            {
             "id": "a",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            },
            {
             "id": "x",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": true,
             "endsElsewhere": true
            },
            {
             "id": "c",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            }
           ],
           "expect": [
            [
             "a",
             "c"
            ]
           ]
          },
          {
           "name": "a plan that ends elsewhere has no gap even when the next plan has a place",
           "plans": [
            {
             "id": "a",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false,
             "endsElsewhere": true
            },
            {
             "id": "b",
             "place": true,
             "start": null,
             "end": null,
             "crossedOut": false
            }
           ],
           "expect": []
          }
         ],
         "minutes": [
          [
           0,
           1
          ],
          [
           1,
           1
          ],
          [
           60,
           1
          ],
          [
           61,
           2
          ],
          [
           790,
           14
          ],
          [
           840,
           14
          ],
          [
           841,
           15
          ],
          [
           -5,
           1
          ],
          [
           3600,
           60
          ],
          [
           3601,
           61
          ]
         ],
         "free": [
          [
           0,
           3600,
           60
          ],
          [
           0,
           3599,
           59
          ],
          [
           0,
           -90,
           -2
          ],
          [
           100,
           100,
           0
          ],
          [
           0,
           59,
           0
          ],
          [
           0,
           -60,
           -1
          ],
          [
           0,
           -1,
           -1
          ]
         ],
         "verdict": [
          {
           "name": "plenty of time during the trip",
           "travelMinutes": 14,
           "end": 1000,
           "nextStart": 4600,
           "showsLeaveBy": true,
           "now": 0,
           "expect": {
            "kind": "leaveBy",
            "value": 3760
           }
          },
          {
           "name": "8 minutes late",
           "travelMinutes": 14,
           "end": 0,
           "nextStart": 360,
           "showsLeaveBy": true,
           "now": 0,
           "expect": {
            "kind": "late",
            "value": 8
           }
          },
          {
           "name": "exactly enough time is not late",
           "travelMinutes": 14,
           "end": 0,
           "nextStart": 840,
           "showsLeaveBy": true,
           "now": 0,
           "expect": {
            "kind": "leaveBy",
            "value": 0
           }
          },
          {
           "name": "free time rounds down: 14 min 59 s is 14",
           "travelMinutes": 14,
           "end": 0,
           "nextStart": 899,
           "showsLeaveBy": true,
           "now": 0,
           "expect": {
            "kind": "leaveBy",
            "value": 59
           }
          },
          {
           "name": "13 min 59 s is 13 so 1 minute late",
           "travelMinutes": 14,
           "end": 0,
           "nextStart": 839,
           "showsLeaveBy": true,
           "now": 0,
           "expect": {
            "kind": "late",
            "value": 1
           }
          },
          {
           "name": "no end: leave by only",
           "travelMinutes": 14,
           "end": null,
           "nextStart": 5000,
           "showsLeaveBy": true,
           "now": 0,
           "expect": {
            "kind": "leaveBy",
            "value": 4160
           }
          },
          {
           "name": "outside the trip: nothing",
           "travelMinutes": 14,
           "end": 0,
           "nextStart": 3600,
           "showsLeaveBy": false,
           "now": 0,
           "expect": {
            "kind": "none"
           }
          },
          {
           "name": "late shows outside the trip too",
           "travelMinutes": 14,
           "end": 0,
           "nextStart": 360,
           "showsLeaveBy": false,
           "now": 0,
           "expect": {
            "kind": "late",
            "value": 8
           }
          },
          {
           "name": "next plan untimed",
           "travelMinutes": 14,
           "end": 0,
           "nextStart": null,
           "showsLeaveBy": true,
           "now": 0,
           "expect": {
            "kind": "none"
           }
          },
          {
           "name": "leave-by already past",
           "travelMinutes": 10,
           "end": 0,
           "nextStart": 3600,
           "showsLeaveBy": true,
           "now": 3100,
           "expect": {
            "kind": "none"
           }
          },
          {
           "name": "overlapping plans count the overlap",
           "travelMinutes": 10,
           "end": 600,
           "nextStart": 300,
           "showsLeaveBy": true,
           "now": 0,
           "expect": {
            "kind": "late",
            "value": 15
           }
          }
         ],
         "showsLeaveBy": [
          {
           "day": "2026-03-02",
           "today": "2026-03-02",
           "first": "2026-03-01",
           "last": "2026-03-05",
           "expect": true
          },
          {
           "day": "2026-03-04",
           "today": "2026-03-02",
           "first": "2026-03-01",
           "last": "2026-03-05",
           "expect": true
          },
          {
           "day": "2026-03-01",
           "today": "2026-03-02",
           "first": "2026-03-01",
           "last": "2026-03-05",
           "expect": false
          },
          {
           "day": "2026-03-02",
           "today": "2026-02-27",
           "first": "2026-03-01",
           "last": "2026-03-05",
           "expect": false
          },
          {
           "day": "2026-03-02",
           "today": "2026-03-06",
           "first": "2026-03-01",
           "last": "2026-03-05",
           "expect": false
          },
          {
           "day": "2026-03-02",
           "today": "2026-03-02",
           "first": null,
           "last": null,
           "expect": false
          }
         ],
         "coordinate": [
          [
           51.51946,
           "51.5195"
          ],
          [
           51.51944,
           "51.5194"
          ],
          [
           -0.12706,
           "-0.1271"
          ],
          [
           -4e-05,
           "0.0000"
          ],
          [
           2.0,
           "2.0000"
          ],
          [
           -33.8688,
           "-33.8688"
          ],
          [
           0.05,
           "0.0500"
          ],
          [
           151.2093,
           "151.2093"
          ],
          [
           51.51945,
           "51.5195"
          ],
          [
           -0.12705,
           "-0.1271"
          ]
         ],
         "hourOfWeek": [
          {
           "name": "london mon 09:30",
           "zone": "Europe/London",
           "epoch": 1794216600,
           "expect": 9
          },
          {
           "name": "london sunday 23:59:59",
           "zone": "Europe/London",
           "epoch": 1794787199,
           "expect": 167
          },
          {
           "name": "new york sunday 22:30 (EST)",
           "zone": "America/New_York",
           "epoch": 1794195000,
           "expect": 166
          },
          {
           "name": "tokyo tuesday 00:30",
           "zone": "Asia/Tokyo",
           "epoch": 1794238200,
           "expect": 24
          },
          {
           "name": "london before the clocks go forward",
           "zone": "Europe/London",
           "epoch": 1774745999,
           "expect": 144
          },
          {
           "name": "london after the clocks go forward",
           "zone": "Europe/London",
           "epoch": 1774746000,
           "expect": 146
          },
          {
           "name": "london fall-back: 01:30 BST (first), Sunday",
           "zone": "Europe/London",
           "epoch": 1792888200,
           "expect": 145
          },
          {
           "name": "london fall-back: 01:30 GMT (second), Sunday",
           "zone": "Europe/London",
           "epoch": 1792891800,
           "expect": 145
          },
          {
           "name": "kolkata +5:30: Tuesday 00:15 local",
           "zone": "Asia/Kolkata",
           "epoch": 1794249900,
           "expect": 24
          },
          {
           "name": "kathmandu +5:45: Tuesday 00:00:00 local",
           "zone": "Asia/Kathmandu",
           "epoch": 1794248100,
           "expect": 24
          },
          {
           "name": "kathmandu +5:45: Monday 23:59:59 local",
           "zone": "Asia/Kathmandu",
           "epoch": 1794248099,
           "expect": 23
          },
          {
           "name": "sydney summer (AEDT +11): Tuesday 00:30 local",
           "zone": "Australia/Sydney",
           "epoch": 1794231000,
           "expect": 24
          },
          {
           "name": "sydney winter (AEST +10): Tuesday 00:30 local",
           "zone": "Australia/Sydney",
           "epoch": 1783348200,
           "expect": 24
          }
         ],
         "key": [
          {
           "from": [
            51.519413,
            -0.126957
           ],
           "to": [
            51.508112,
            -0.075949
           ],
           "mode": "drive",
           "departure": 1794216600,
           "zone": "Europe/London",
           "expect": "v1|drive|51.5194,-0.1270|51.5081,-0.0759|h9"
          },
          {
           "from": [
            51.519413,
            -0.126957
           ],
           "to": [
            51.508112,
            -0.075949
           ],
           "mode": "drive",
           "departure": null,
           "zone": "Europe/London",
           "expect": "v1|drive|51.5194,-0.1270|51.5081,-0.0759|hx"
          },
          {
           "from": [
            51.51941,
            -0.12696
           ],
           "to": [
            51.50811,
            -0.07596
           ],
           "mode": "drive",
           "departure": 1794218399,
           "zone": "Europe/London",
           "expect": "v1|drive|51.5194,-0.1270|51.5081,-0.0760|h9"
          },
          {
           "from": [
            51.519413,
            -0.126957
           ],
           "to": [
            51.508112,
            -0.075949
           ],
           "mode": "walk",
           "departure": 1794216600,
           "zone": "Europe/London",
           "expect": "v1|walk|51.5194,-0.1270|51.5081,-0.0759|hx"
          }
         ],
         "batches": [
          {
           "name": "twelve to one origin: 10 and 2",
           "requests": [
            {
             "id": "r1",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r2",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r3",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r4",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r5",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r6",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r7",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r8",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r9",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r10",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r11",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r12",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            }
           ],
           "expect": [
            [
             "r1",
             "r2",
             "r3",
             "r4",
             "r5",
             "r6",
             "r7",
             "r8",
             "r9",
             "r10"
            ],
            [
             "r11",
             "r12"
            ]
           ]
          },
          {
           "name": "origins interleaved",
           "requests": [
            {
             "id": "r1",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r2",
             "from": [
              48.85,
              2.35
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r3",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            }
           ],
           "expect": [
            [
             "r1",
             "r3"
            ],
            [
             "r2"
            ]
           ]
          },
          {
           "name": "duplicate keys dropped",
           "requests": [
            {
             "id": "r1",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r1",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r2",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            }
           ],
           "expect": [
            [
             "r1",
             "r2"
            ]
           ]
          },
          {
           "name": "modes apart",
           "requests": [
            {
             "id": "r1",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            },
            {
             "id": "r2",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "drive",
             "departure": null
            },
            {
             "id": "r3",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            }
           ],
           "expect": [
            [
             "r1",
             "r3"
            ],
            [
             "r2"
            ]
           ]
          },
          {
           "name": "same departure hour together, next hour apart",
           "requests": [
            {
             "id": "r1",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": 360000
            },
            {
             "id": "r2",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": 363599
            },
            {
             "id": "r3",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": 363600
            },
            {
             "id": "r4",
             "from": [
              51.5,
              -0.1
             ],
             "mode": "walk",
             "departure": null
            }
           ],
           "expect": [
            [
             "r1",
             "r2"
            ],
            [
             "r3"
            ],
            [
             "r4"
            ]
           ]
          }
         ],
         "queue": [
          {
           "name": "debounce of one second, replace on change, same request keeps its wait",
           "steps": [
            {
             "op": "add",
             "slot": "s1",
             "key": "k1",
             "at": 0
            },
            {
             "op": "add",
             "slot": "s2",
             "key": "k2",
             "at": 200
            },
            {
             "op": "take",
             "at": 999,
             "expect": []
            },
            {
             "op": "add",
             "slot": "s1",
             "key": "k1",
             "at": 500
            },
            {
             "op": "take",
             "at": 1000,
             "expect": [
              "s1"
             ]
            },
            {
             "op": "add",
             "slot": "s2",
             "key": "k3",
             "at": 1100
            },
            {
             "op": "take",
             "at": 1200,
             "expect": []
            },
            {
             "op": "next",
             "expect": 2100
            },
            {
             "op": "take",
             "at": 2100,
             "expect": [
              "s2"
             ]
            },
            {
             "op": "next",
             "expect": null
            }
           ]
          }
         ],
         "budget": {
          "limit": 3,
          "steps": [
           {
            "op": "spend",
            "at": 0,
            "expect": true
           },
           {
            "op": "spend",
            "at": 10,
            "expect": true
           },
           {
            "op": "spend",
            "at": 20,
            "expect": true
           },
           {
            "op": "spend",
            "at": 30,
            "expect": false
           },
           {
            "op": "wait",
            "at": 30,
            "expect": 59970
           },
           {
            "op": "spend",
            "at": 60000,
            "expect": true
           },
           {
            "op": "spend",
            "at": 60005,
            "expect": false
           },
           {
            "op": "wait",
            "at": 60005,
            "expect": 5
           }
          ]
         },
         "backoff": [
          [
           0,
           0
          ],
          [
           1,
           30000
          ],
          [
           2,
           60000
          ],
          [
           3,
           120000
          ],
          [
           5,
           480000
          ],
          [
           6,
           900000
          ],
          [
           20,
           900000
          ]
         ],
         "directions": [
          {
           "from": [
            51.519413,
            -0.126957
           ],
           "to": [
            51.508112,
            -0.075949
           ],
           "mode": "walk",
           "apple": "https://maps.apple.com/?saddr=51.519413,-0.126957&daddr=51.508112,-0.075949&dirflg=w",
           "google": "https://www.google.com/maps/dir/?api=1&origin=51.519413,-0.126957&destination=51.508112,-0.075949&travelmode=walking"
          },
          {
           "from": [
            51.519413,
            -0.126957
           ],
           "to": [
            51.508112,
            -0.075949
           ],
           "mode": "drive",
           "apple": "https://maps.apple.com/?saddr=51.519413,-0.126957&daddr=51.508112,-0.075949&dirflg=d",
           "google": "https://www.google.com/maps/dir/?api=1&origin=51.519413,-0.126957&destination=51.508112,-0.075949&travelmode=driving"
          },
          {
           "from": [
            51.519413,
            -0.126957
           ],
           "to": [
            51.508112,
            -0.075949
           ],
           "mode": "transit",
           "apple": "https://maps.apple.com/?saddr=51.519413,-0.126957&daddr=51.508112,-0.075949&dirflg=r",
           "google": "https://www.google.com/maps/dir/?api=1&origin=51.519413,-0.126957&destination=51.508112,-0.075949&travelmode=transit"
          }
         ]
        }
        """
}
