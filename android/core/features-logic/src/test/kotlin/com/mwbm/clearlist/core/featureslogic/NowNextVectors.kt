package com.mwbm.clearlist.core.featureslogic

// The text of ios/ClearlistTests/NowNextVectors.json, the canonical file (holiday plan M9a), each line indented by 8 spaces.
// :app's M9VectorsSourcesTest fails when the two differ: edit the iOS file, then copy it here with that indent. A raw
// string, not a test resource, so the vectors reach ART through :compat:device as they are (as TravelVectors.kt).

/** The plans, leave-by, moments, notices, minutes-left and day-link vectors iOS's NowNextTests read. */
internal object NowNextVectors {
    const val JSON: String =
        """
        {
         "zone": "Europe/London",
         "plans": [
          {
           "id": "p1",
           "name": "British Museum",
           "start": 1780392600,
           "checked": false,
           "crossedOut": false,
           "onDay": true,
           "remindsHere": true,
           "travelSeconds": 840
          },
          {
           "id": "p2",
           "name": "Tower of London",
           "start": 1780401600,
           "checked": false,
           "crossedOut": false,
           "onDay": true,
           "remindsHere": true,
           "travelSeconds": 1330
          },
          {
           "id": "p3",
           "name": "Dinner",
           "start": 1780423200,
           "checked": false,
           "crossedOut": false,
           "onDay": true,
           "remindsHere": true,
           "travelSeconds": null
          },
          {
           "id": "p4",
           "name": "Crossed out",
           "start": 1780394400,
           "checked": false,
           "crossedOut": true,
           "onDay": true,
           "remindsHere": true,
           "travelSeconds": 300
          },
          {
           "id": "p5",
           "name": "Done",
           "start": 1780393500,
           "checked": true,
           "crossedOut": false,
           "onDay": true,
           "remindsHere": true,
           "travelSeconds": 300
          },
          {
           "id": "p6",
           "name": "Idea",
           "start": 1780393200,
           "checked": false,
           "crossedOut": false,
           "onDay": false,
           "remindsHere": true,
           "travelSeconds": 300
          },
          {
           "id": "p7",
           "name": "Sam's",
           "start": 1780412400,
           "checked": false,
           "crossedOut": false,
           "onDay": true,
           "remindsHere": false,
           "travelSeconds": 600
          }
         ],
         "leaveBy": {
          "p1": 1780391760,
          "p2": 1780400220,
          "p3": null,
          "p4": 1780394100,
          "p5": 1780393200,
          "p6": 1780392900,
          "p7": 1780411800
         },
         "moments": [
          {
           "now": 1780358400,
           "upcoming": [
            "p1",
            "p2",
            "p7"
           ],
           "phase": {
            "kind": "leaveIn",
            "until": 1780391760
           },
           "activity": null,
           "ongoing": {
            "show": null,
            "phase": null,
            "alarms": {
             "open": 1780388160
            }
           },
           "notices": [
            [
             "p1",
             1780391160
            ],
            [
             "p2",
             1780399620
            ]
           ]
          },
          {
           "now": 1780372800,
           "upcoming": [
            "p1",
            "p2",
            "p7"
           ],
           "phase": {
            "kind": "leaveIn",
            "until": 1780391760
           },
           "activity": "p1",
           "ongoing": {
            "show": null,
            "phase": null,
            "alarms": {
             "open": 1780388160
            }
           },
           "notices": [
            [
             "p1",
             1780391160
            ],
            [
             "p2",
             1780399620
            ]
           ]
          },
          {
           "now": 1780390800,
           "upcoming": [
            "p1",
            "p2",
            "p7"
           ],
           "phase": {
            "kind": "leaveIn",
            "until": 1780391760
           },
           "activity": "p1",
           "ongoing": {
            "show": "p1",
            "phase": "leaveIn",
            "alarms": {
             "leave": 1780391760,
             "start": 1780392600
            }
           },
           "notices": [
            [
             "p1",
             1780391160
            ],
            [
             "p2",
             1780399620
            ]
           ]
          },
          {
           "now": 1780392000,
           "upcoming": [
            "p1",
            "p2",
            "p7"
           ],
           "phase": {
            "kind": "timeToLeave",
            "until": 1780392600
           },
           "activity": "p1",
           "ongoing": {
            "show": "p1",
            "phase": "timeToLeave",
            "alarms": {
             "start": 1780392600
            }
           },
           "notices": [
            [
             "p2",
             1780399620
            ]
           ]
          },
          {
           "now": 1780392660,
           "upcoming": [
            "p2",
            "p7",
            "p3"
           ],
           "phase": {
            "kind": "leaveIn",
            "until": 1780400220
           },
           "activity": "p2",
           "ongoing": {
            "show": null,
            "phase": null,
            "alarms": {
             "open": 1780396620
            }
           },
           "notices": [
            [
             "p2",
             1780399620
            ]
           ]
          },
          {
           "now": 1780400400,
           "upcoming": [
            "p2",
            "p7",
            "p3"
           ],
           "phase": {
            "kind": "timeToLeave",
            "until": 1780401600
           },
           "activity": "p2",
           "ongoing": {
            "show": "p2",
            "phase": "timeToLeave",
            "alarms": {
             "start": 1780401600
            }
           },
           "notices": []
          },
          {
           "now": 1780401600,
           "upcoming": [
            "p7",
            "p3"
           ],
           "phase": {
            "kind": "leaveIn",
            "until": 1780411800
           },
           "activity": "p7",
           "ongoing": {
            "show": null,
            "phase": null,
            "alarms": {
             "open": 1780408200
            }
           },
           "notices": []
          },
          {
           "now": 1780425000,
           "upcoming": [],
           "phase": null,
           "activity": null,
           "ongoing": {
            "show": null,
            "phase": null,
            "alarms": {}
           },
           "notices": []
          }
         ],
         "notices": [
          {
           "name": "fired",
           "now": 1780390800,
           "fired": {
            "p2": 1780401600
           },
           "plans": "shared",
           "expect": [
            [
             "p1",
             1780391160
            ]
           ]
          },
          {
           "name": "firedForAnOldStart",
           "now": 1780390800,
           "fired": {
            "p2": 1780398000
           },
           "plans": "shared",
           "expect": [
            [
             "p1",
             1780391160
            ],
            [
             "p2",
             1780399620
            ]
           ]
          },
          {
           "name": "cap",
           "now": 1780390800,
           "fired": {},
           "plans": [
            {
             "id": "q1",
             "name": "Q1",
             "start": 1780394400,
             "checked": false,
             "crossedOut": false,
             "onDay": true,
             "remindsHere": true,
             "travelSeconds": 600
            },
            {
             "id": "q2",
             "name": "Q2",
             "start": 1780398000,
             "checked": false,
             "crossedOut": false,
             "onDay": true,
             "remindsHere": true,
             "travelSeconds": 600
            },
            {
             "id": "q3",
             "name": "Q3",
             "start": 1780401600,
             "checked": false,
             "crossedOut": false,
             "onDay": true,
             "remindsHere": true,
             "travelSeconds": 600
            },
            {
             "id": "q4",
             "name": "Q4",
             "start": 1780405200,
             "checked": false,
             "crossedOut": false,
             "onDay": true,
             "remindsHere": true,
             "travelSeconds": 600
            },
            {
             "id": "q5",
             "name": "Q5",
             "start": 1780408800,
             "checked": false,
             "crossedOut": false,
             "onDay": true,
             "remindsHere": true,
             "travelSeconds": 600
            },
            {
             "id": "q6",
             "name": "Q6",
             "start": 1780412400,
             "checked": false,
             "crossedOut": false,
             "onDay": true,
             "remindsHere": true,
             "travelSeconds": 600
            },
            {
             "id": "q7",
             "name": "Q7",
             "start": 1780416000,
             "checked": false,
             "crossedOut": false,
             "onDay": true,
             "remindsHere": true,
             "travelSeconds": 600
            },
            {
             "id": "q8",
             "name": "Q8",
             "start": 1780419600,
             "checked": false,
             "crossedOut": false,
             "onDay": true,
             "remindsHere": true,
             "travelSeconds": 600
            }
           ],
           "expect": [
            [
             "q1",
             1780393200
            ],
            [
             "q2",
             1780396800
            ],
            [
             "q3",
             1780400400
            ],
            [
             "q4",
             1780404000
            ],
            [
             "q5",
             1780407600
            ],
            [
             "q6",
             1780411200
            ]
           ]
          },
          {
           "name": "horizon",
           "now": 1780390800,
           "fired": {},
           "plans": [
            {
             "id": "f1",
             "name": "F1",
             "start": 1780479000,
             "checked": false,
             "crossedOut": false,
             "onDay": true,
             "remindsHere": true,
             "travelSeconds": 60
            }
           ],
           "expect": []
          },
          {
           "name": "tooLate",
           "now": 1780390800,
           "fired": {},
           "plans": [
            {
             "id": "s1",
             "name": "S1",
             "start": 1780392000,
             "checked": false,
             "crossedOut": false,
             "onDay": true,
             "remindsHere": true,
             "travelSeconds": 900
            }
           ],
           "expect": []
          },
          {
           "name": "exactlyFiveSecondsAhead",
           "now": 1780390800,
           "fired": {},
           "plans": [
            {
             "id": "e1",
             "name": "E1",
             "start": 1780392005,
             "checked": false,
             "crossedOut": false,
             "onDay": true,
             "remindsHere": true,
             "travelSeconds": 600
            }
           ],
           "expect": [
            [
             "e1",
             1780390805
            ]
           ]
          }
         ],
         "minutesLeft": [
          {
           "leaveBy": 1780391760,
           "now": 1780391160,
           "minutes": 10
          },
          {
           "leaveBy": 1780391760,
           "now": 1780391550,
           "minutes": 4
          },
          {
           "leaveBy": 1780391760,
           "now": 1780391760,
           "minutes": 0
          },
          {
           "leaveBy": 1780391760,
           "now": 1780391790,
           "minutes": 0
          }
         ],
         "dayLinks": [
          {
           "stop": "3f2b8a52-9c1d-4e7a-8b61-0d5e2f7c4a19",
           "day": "2026-06-02",
           "valid": true
          },
          {
           "stop": null,
           "day": "2026-06-02",
           "valid": false
          },
          {
           "stop": "3f2b8a52-9c1d-4e7a-8b61-0d5e2f7c4a19",
           "day": "2026-02-30",
           "valid": false
          },
          {
           "stop": "abc",
           "day": "2026-06-02",
           "valid": false
          }
         ]
        }
        """
}
