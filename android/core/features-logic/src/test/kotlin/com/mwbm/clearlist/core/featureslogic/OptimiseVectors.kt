package com.mwbm.clearlist.core.featureslogic

// The text of ios/ClearlistTests/OptimiseVectors.json, the canonical file (holiday plan M9, Optimise my day), each line indented
// by 8 spaces. :app's M9VectorsSourcesTest fails when the two differ: edit the iOS file, then copy it here with that indent. A raw
// string, not a test resource, so the vectors reach ART through :compat:device as they are (as TravelVectors.kt).

/** The estimate, needed-pair, solve, fetch-plan, generator and sort-order vectors iOS's DayOptimiseTests read. */
internal object OptimiseVectors {
    const val JSON: String =
        """
        {
         "about": "Optimise my day (holiday plan M9 item 5; docs/plans/designs/M9a-now-next-map-optimise.md section 4). Read by ClearlistTests/DayOptimiseTests.swift; Android's DayOptimiseTest reads the same text (OptimiseVectors.kt). Every number comes from the design's Appendix A reference implementation. Plans with \"place\": true stand at (51.5, -0.1), and fetchPlan's plans give their point as [lat, lng]. Matrix keys are \"from>to\" with times in whole seconds. Movable plans are untimed, placed, not done and not crossed out; A, B, F, H, F0 and F1 have a start. A solve matrix holds exactly the needed pairs. lcg: state = state * 1664525 + 1013904223 mod 2^32. generated: the property tests' instances for (minK, maxK, seed). fetchPlan rows without maxCalls and maxDestinations use the defaults, 12 and 10. halves: the distance in metres before it is rounded, and the whole metres: floor(x + 0.5).",
         "estimate": [
          {
           "name": "British Museum to the Tower",
           "from": [
            51.519413,
            -0.126957
           ],
           "to": [
            51.508112,
            -0.075949
           ],
           "meters": 3747,
           "walk": 3897,
           "drive": 750,
           "transit": 1470
          },
          {
           "name": "the Tower to the British Museum",
           "from": [
            51.508112,
            -0.075949
           ],
           "to": [
            51.519413,
            -0.126957
           ],
           "meters": 3747,
           "walk": 3897,
           "drive": 750,
           "transit": 1470
          },
          {
           "name": "British Museum to the London Eye",
           "from": [
            51.519413,
            -0.126957
           ],
           "to": [
            51.503324,
            -0.119543
           ],
           "meters": 1861,
           "walk": 1936,
           "drive": 433,
           "transit": 881
          },
          {
           "name": "the London Eye to St Paul's",
           "from": [
            51.503324,
            -0.119543
           ],
           "to": [
            51.513845,
            -0.098351
           ],
           "meters": 1876,
           "walk": 1952,
           "drive": 436,
           "transit": 886
          },
          {
           "name": "the same place",
           "from": [
            51.519413,
            -0.126957
           ],
           "to": [
            51.519413,
            -0.126957
           ],
           "meters": 0,
           "walk": 0,
           "drive": 120,
           "transit": 300
          }
         ],
         "halves": [
          [
           2.5,
           3
          ],
          [
           3.5,
           4
          ],
          [
           0.49999999999999994,
           1
          ],
          [
           3746.5,
           3747
          ],
          [
           3746.4999999,
           3746
          ],
          [
           0,
           0
          ]
         ],
         "needed": [
          {
           "name": "anchors both sides",
           "plans": [
            {
             "id": "A",
             "place": true,
             "start": 1000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "B",
             "place": true,
             "start": 2000,
             "checked": false,
             "crossedOut": false
            }
           ],
           "pairs": [
            "A>u1",
            "A>u2",
            "u1>u2",
            "u1>B",
            "u2>u1",
            "u2>B"
           ]
          },
          {
           "name": "no anchors",
           "plans": [
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u3",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "pairs": [
            "u1>u2",
            "u1>u3",
            "u2>u1",
            "u2>u3",
            "u3>u1",
            "u3>u2"
           ]
          },
          {
           "name": "placeless is transparent",
           "plans": [
            {
             "id": "A",
             "place": true,
             "start": 1000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "x",
             "place": false,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "pairs": [
            "A>u1",
            "A>u2",
            "u1>u2",
            "u2>u1"
           ]
          },
          {
           "name": "fixed between slots",
           "plans": [
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "F",
             "place": true,
             "start": 1500,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "pairs": [
            "u1>F",
            "F>u1",
            "F>u2",
            "u2>F"
           ]
          },
          {
           "name": "crossed out and done",
           "plans": [
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "c",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": true
            },
            {
             "id": "d",
             "place": true,
             "start": null,
             "checked": true,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "pairs": [
            "u1>d",
            "d>u1",
            "d>u2",
            "u2>d"
           ]
          },
          {
           "name": "two fixed in a row add nothing",
           "plans": [
            {
             "id": "A",
             "place": true,
             "start": 1000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "B",
             "place": true,
             "start": 2000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "pairs": [
            "B>u1",
            "B>u2",
            "u1>u2",
            "u2>u1"
           ]
          }
         ],
         "solve": [
          {
           "name": "swap two between anchors",
           "plans": [
            {
             "id": "A",
             "place": true,
             "start": 1000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "B",
             "place": true,
             "start": 2000,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "A>u1": 900,
            "A>u2": 300,
            "u1>u2": 600,
            "u1>B": 300,
            "u2>u1": 600,
            "u2>B": 900
           },
           "order": [
            "A",
            "u2",
            "u1",
            "B"
           ],
           "assignment": [
            1,
            0
           ],
           "before": 2400,
           "after": 1200,
           "saved": 1200,
           "worthApplying": true,
           "method": "bruteForce"
          },
          {
           "name": "a tie keeps the current order",
           "plans": [
            {
             "id": "A",
             "place": true,
             "start": 1000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "B",
             "place": true,
             "start": 2000,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "A>u1": 300,
            "A>u2": 300,
            "u1>u2": 600,
            "u1>B": 300,
            "u2>u1": 600,
            "u2>B": 300
           },
           "order": [
            "A",
            "u1",
            "u2",
            "B"
           ],
           "assignment": [
            0,
            1
           ],
           "before": 1200,
           "after": 1200,
           "saved": 0,
           "worthApplying": false,
           "method": "bruteForce"
          },
          {
           "name": "already the quickest",
           "plans": [
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u3",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "u1>u2": 120,
            "u1>u3": 900,
            "u2>u1": 120,
            "u2>u3": 120,
            "u3>u1": 900,
            "u3>u2": 120
           },
           "order": [
            "u1",
            "u2",
            "u3"
           ],
           "assignment": [
            0,
            1,
            2
           ],
           "before": 240,
           "after": 240,
           "saved": 0,
           "worthApplying": false,
           "method": "bruteForce"
          },
          {
           "name": "a placeless plan keeps its place and is passed through",
           "plans": [
            {
             "id": "A",
             "place": true,
             "start": 1000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "x",
             "place": false,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "A>u1": 1200,
            "A>u2": 240,
            "u1>u2": 600,
            "u2>u1": 600
           },
           "order": [
            "A",
            "u2",
            "x",
            "u1"
           ],
           "assignment": [
            1,
            0
           ],
           "before": 1800,
           "after": 840,
           "saved": 960,
           "worthApplying": true,
           "method": "bruteForce"
          },
          {
           "name": "crossed out and done plans stay put",
           "plans": [
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "c",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": true
            },
            {
             "id": "d",
             "place": true,
             "start": null,
             "checked": true,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "u1>d": 900,
            "d>u1": 120,
            "d>u2": 900,
            "u2>d": 120
           },
           "order": [
            "u2",
            "c",
            "d",
            "u1"
           ],
           "assignment": [
            1,
            0
           ],
           "before": 1800,
           "after": 240,
           "saved": 1560,
           "worthApplying": true,
           "method": "bruteForce"
          },
          {
           "name": "one way streets: asymmetric times",
           "plans": [
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u3",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "u1>u2": 600,
            "u1>u3": 60,
            "u2>u1": 60,
            "u2>u3": 600,
            "u3>u1": 600,
            "u3>u2": 60
           },
           "order": [
            "u1",
            "u3",
            "u2"
           ],
           "assignment": [
            0,
            2,
            1
           ],
           "before": 1200,
           "after": 120,
           "saved": 1080,
           "worthApplying": true,
           "method": "bruteForce"
          },
          {
           "name": "saves under a minute",
           "plans": [
            {
             "id": "A",
             "place": true,
             "start": 1000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "B",
             "place": true,
             "start": 2000,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "A>u1": 330,
            "A>u2": 300,
            "u1>u2": 600,
            "u1>B": 300,
            "u2>u1": 600,
            "u2>B": 315
           },
           "order": [
            "A",
            "u2",
            "u1",
            "B"
           ],
           "assignment": [
            1,
            0
           ],
           "before": 1245,
           "after": 1200,
           "saved": 45,
           "worthApplying": false,
           "method": "bruteForce"
          },
          {
           "name": "saves exactly a minute",
           "plans": [
            {
             "id": "A",
             "place": true,
             "start": 1000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "B",
             "place": true,
             "start": 2000,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "A>u1": 360,
            "A>u2": 300,
            "u1>u2": 600,
            "u1>B": 300,
            "u2>u1": 600,
            "u2>B": 300
           },
           "order": [
            "A",
            "u2",
            "u1",
            "B"
           ],
           "assignment": [
            1,
            0
           ],
           "before": 1260,
           "after": 1200,
           "saved": 60,
           "worthApplying": true,
           "method": "bruteForce"
          },
          {
           "name": "a fixed plan between slots",
           "plans": [
            {
             "id": "u1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "F",
             "place": true,
             "start": 1500,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u3",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "u1>F": 900,
            "u1>u2": 400,
            "u1>u3": 300,
            "F>u1": 200,
            "F>u2": 900,
            "F>u3": 700,
            "u2>u1": 400,
            "u2>F": 100,
            "u2>u3": 800,
            "u3>u1": 300,
            "u3>F": 500,
            "u3>u2": 800
           },
           "order": [
            "u2",
            "F",
            "u1",
            "u3"
           ],
           "assignment": [
            1,
            0,
            2
           ],
           "before": 2600,
           "after": 600,
           "saved": 2000,
           "worthApplying": true,
           "method": "bruteForce"
          },
          {
           "name": "eight on a line from the hotel (brute force)",
           "plans": [
            {
             "id": "H",
             "place": true,
             "start": 500,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "s1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "s2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "s3",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "s4",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "s5",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "s6",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "s7",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "s8",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "H>s1": 1200,
            "H>s2": 2400,
            "H>s3": 600,
            "H>s4": 2100,
            "H>s5": 300,
            "H>s6": 1500,
            "H>s7": 900,
            "H>s8": 1800,
            "s1>s2": 1200,
            "s1>s3": 600,
            "s1>s4": 900,
            "s1>s5": 900,
            "s1>s6": 300,
            "s1>s7": 300,
            "s1>s8": 600,
            "s2>s1": 1200,
            "s2>s3": 1800,
            "s2>s4": 300,
            "s2>s5": 2100,
            "s2>s6": 900,
            "s2>s7": 1500,
            "s2>s8": 600,
            "s3>s1": 600,
            "s3>s2": 1800,
            "s3>s4": 1500,
            "s3>s5": 300,
            "s3>s6": 900,
            "s3>s7": 300,
            "s3>s8": 1200,
            "s4>s1": 900,
            "s4>s2": 300,
            "s4>s3": 1500,
            "s4>s5": 1800,
            "s4>s6": 600,
            "s4>s7": 1200,
            "s4>s8": 300,
            "s5>s1": 900,
            "s5>s2": 2100,
            "s5>s3": 300,
            "s5>s4": 1800,
            "s5>s6": 1200,
            "s5>s7": 600,
            "s5>s8": 1500,
            "s6>s1": 300,
            "s6>s2": 900,
            "s6>s3": 900,
            "s6>s4": 600,
            "s6>s5": 1200,
            "s6>s7": 600,
            "s6>s8": 300,
            "s7>s1": 300,
            "s7>s2": 1500,
            "s7>s3": 300,
            "s7>s4": 1200,
            "s7>s5": 600,
            "s7>s6": 600,
            "s7>s8": 900,
            "s8>s1": 600,
            "s8>s2": 600,
            "s8>s3": 1200,
            "s8>s4": 300,
            "s8>s5": 1500,
            "s8>s6": 300,
            "s8>s7": 900
           },
           "order": [
            "H",
            "s5",
            "s3",
            "s7",
            "s1",
            "s6",
            "s8",
            "s4",
            "s2"
           ],
           "assignment": [
            4,
            2,
            6,
            0,
            5,
            7,
            3,
            1
           ],
           "before": 10200,
           "after": 2400,
           "saved": 7800,
           "worthApplying": true,
           "method": "bruteForce"
          },
          {
           "name": "nine on a line from the hotel (heuristic)",
           "plans": [
            {
             "id": "H",
             "place": true,
             "start": 500,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "n1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "n2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "n3",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "n4",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "n5",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "n6",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "n7",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "n8",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "n9",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "H>n1": 1500,
            "H>n2": 2700,
            "H>n3": 300,
            "H>n4": 2100,
            "H>n5": 900,
            "H>n6": 2400,
            "H>n7": 600,
            "H>n8": 1800,
            "H>n9": 1200,
            "n1>n2": 1200,
            "n1>n3": 1200,
            "n1>n4": 600,
            "n1>n5": 600,
            "n1>n6": 900,
            "n1>n7": 900,
            "n1>n8": 300,
            "n1>n9": 300,
            "n2>n1": 1200,
            "n2>n3": 2400,
            "n2>n4": 600,
            "n2>n5": 1800,
            "n2>n6": 300,
            "n2>n7": 2100,
            "n2>n8": 900,
            "n2>n9": 1500,
            "n3>n1": 1200,
            "n3>n2": 2400,
            "n3>n4": 1800,
            "n3>n5": 600,
            "n3>n6": 2100,
            "n3>n7": 300,
            "n3>n8": 1500,
            "n3>n9": 900,
            "n4>n1": 600,
            "n4>n2": 600,
            "n4>n3": 1800,
            "n4>n5": 1200,
            "n4>n6": 300,
            "n4>n7": 1500,
            "n4>n8": 300,
            "n4>n9": 900,
            "n5>n1": 600,
            "n5>n2": 1800,
            "n5>n3": 600,
            "n5>n4": 1200,
            "n5>n6": 1500,
            "n5>n7": 300,
            "n5>n8": 900,
            "n5>n9": 300,
            "n6>n1": 900,
            "n6>n2": 300,
            "n6>n3": 2100,
            "n6>n4": 300,
            "n6>n5": 1500,
            "n6>n7": 1800,
            "n6>n8": 600,
            "n6>n9": 1200,
            "n7>n1": 900,
            "n7>n2": 2100,
            "n7>n3": 300,
            "n7>n4": 1500,
            "n7>n5": 300,
            "n7>n6": 1800,
            "n7>n8": 1200,
            "n7>n9": 600,
            "n8>n1": 300,
            "n8>n2": 900,
            "n8>n3": 1500,
            "n8>n4": 300,
            "n8>n5": 900,
            "n8>n6": 600,
            "n8>n7": 1200,
            "n8>n9": 600,
            "n9>n1": 300,
            "n9>n2": 1500,
            "n9>n3": 900,
            "n9>n4": 900,
            "n9>n5": 300,
            "n9>n6": 1200,
            "n9>n7": 600,
            "n9>n8": 600
           },
           "order": [
            "H",
            "n3",
            "n7",
            "n5",
            "n9",
            "n1",
            "n8",
            "n4",
            "n6",
            "n2"
           ],
           "assignment": [
            2,
            6,
            4,
            8,
            0,
            7,
            3,
            5,
            1
           ],
           "before": 13200,
           "after": 2700,
           "saved": 10500,
           "worthApplying": true,
           "method": "heuristic"
          },
          {
           "name": "ten round a block between two anchors (heuristic)",
           "plans": [
            {
             "id": "A",
             "place": true,
             "start": 1000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "r1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "r2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "r3",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "r4",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "r5",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "r6",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "r7",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "r8",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "r9",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "r10",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "B",
             "place": true,
             "start": 2000,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "A>r1": 720,
            "A>r2": 360,
            "A>r3": 240,
            "A>r4": 480,
            "A>r5": 480,
            "A>r6": 120,
            "A>r7": 360,
            "A>r8": 600,
            "A>r9": 600,
            "A>r10": 240,
            "r1>r2": 360,
            "r1>r3": 480,
            "r1>r4": 240,
            "r1>r5": 240,
            "r1>r6": 600,
            "r1>r7": 360,
            "r1>r8": 120,
            "r1>r9": 120,
            "r1>r10": 480,
            "r1>B": 600,
            "r2>r1": 360,
            "r2>r3": 600,
            "r2>r4": 120,
            "r2>r5": 600,
            "r2>r6": 480,
            "r2>r7": 720,
            "r2>r8": 240,
            "r2>r9": 480,
            "r2>r10": 120,
            "r2>B": 240,
            "r3>r1": 480,
            "r3>r2": 600,
            "r3>r4": 480,
            "r3>r5": 240,
            "r3>r6": 120,
            "r3>r7": 120,
            "r3>r8": 360,
            "r3>r9": 360,
            "r3>r10": 480,
            "r3>B": 360,
            "r4>r1": 240,
            "r4>r2": 120,
            "r4>r3": 480,
            "r4>r5": 480,
            "r4>r6": 360,
            "r4>r7": 600,
            "r4>r8": 120,
            "r4>r9": 360,
            "r4>r10": 240,
            "r4>B": 360,
            "r5>r1": 240,
            "r5>r2": 600,
            "r5>r3": 240,
            "r5>r4": 480,
            "r5>r6": 360,
            "r5>r7": 120,
            "r5>r8": 360,
            "r5>r9": 120,
            "r5>r10": 480,
            "r5>B": 360,
            "r6>r1": 600,
            "r6>r2": 480,
            "r6>r3": 120,
            "r6>r4": 360,
            "r6>r5": 360,
            "r6>r7": 240,
            "r6>r8": 480,
            "r6>r9": 480,
            "r6>r10": 360,
            "r6>B": 240,
            "r7>r1": 360,
            "r7>r2": 720,
            "r7>r3": 120,
            "r7>r4": 600,
            "r7>r5": 120,
            "r7>r6": 240,
            "r7>r8": 480,
            "r7>r9": 240,
            "r7>r10": 600,
            "r7>B": 480,
            "r8>r1": 120,
            "r8>r2": 240,
            "r8>r3": 360,
            "r8>r4": 120,
            "r8>r5": 360,
            "r8>r6": 480,
            "r8>r7": 480,
            "r8>r9": 240,
            "r8>r10": 360,
            "r8>B": 480,
            "r9>r1": 120,
            "r9>r2": 480,
            "r9>r3": 360,
            "r9>r4": 360,
            "r9>r5": 120,
            "r9>r6": 480,
            "r9>r7": 240,
            "r9>r8": 240,
            "r9>r10": 360,
            "r9>B": 480,
            "r10>r1": 480,
            "r10>r2": 120,
            "r10>r3": 480,
            "r10>r4": 240,
            "r10>r5": 480,
            "r10>r6": 360,
            "r10>r7": 600,
            "r10>r8": 360,
            "r10>r9": 360,
            "r10>B": 120
           },
           "order": [
            "A",
            "r6",
            "r3",
            "r7",
            "r5",
            "r9",
            "r1",
            "r8",
            "r4",
            "r2",
            "r10",
            "B"
           ],
           "assignment": [
            5,
            2,
            6,
            4,
            8,
            0,
            7,
            3,
            1,
            9
           ],
           "before": 4440,
           "after": 1320,
           "saved": 3120,
           "worthApplying": true,
           "method": "heuristic"
          },
          {
           "name": "ties and a fixed plan among the slots (heuristic)",
           "plans": [
            {
             "id": "H",
             "place": true,
             "start": 500,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m0",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m3",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m4",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m5",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "F",
             "place": true,
             "start": 1500,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m6",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m7",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m8",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m9",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "H>m0": 120,
            "H>m1": 60,
            "H>m2": 240,
            "H>m3": 180,
            "H>m4": 120,
            "H>m5": 60,
            "H>m6": 240,
            "H>m7": 180,
            "H>m8": 120,
            "H>m9": 60,
            "m0>m1": 240,
            "m0>m2": 180,
            "m0>m3": 120,
            "m0>m4": 60,
            "m0>m5": 240,
            "m0>F": 180,
            "m0>m6": 120,
            "m0>m7": 60,
            "m0>m8": 240,
            "m0>m9": 180,
            "m1>m0": 120,
            "m1>m2": 60,
            "m1>m3": 240,
            "m1>m4": 180,
            "m1>m5": 120,
            "m1>F": 60,
            "m1>m6": 240,
            "m1>m7": 180,
            "m1>m8": 120,
            "m1>m9": 60,
            "m2>m0": 240,
            "m2>m1": 180,
            "m2>m3": 120,
            "m2>m4": 60,
            "m2>m5": 240,
            "m2>F": 180,
            "m2>m6": 120,
            "m2>m7": 60,
            "m2>m8": 240,
            "m2>m9": 180,
            "m3>m0": 120,
            "m3>m1": 60,
            "m3>m2": 240,
            "m3>m4": 180,
            "m3>m5": 120,
            "m3>F": 60,
            "m3>m6": 240,
            "m3>m7": 180,
            "m3>m8": 120,
            "m3>m9": 60,
            "m4>m0": 240,
            "m4>m1": 180,
            "m4>m2": 120,
            "m4>m3": 60,
            "m4>m5": 240,
            "m4>F": 180,
            "m4>m6": 120,
            "m4>m7": 60,
            "m4>m8": 240,
            "m4>m9": 180,
            "m5>m0": 120,
            "m5>m1": 60,
            "m5>m2": 240,
            "m5>m3": 180,
            "m5>m4": 120,
            "m5>F": 60,
            "m5>m6": 240,
            "m5>m7": 180,
            "m5>m8": 120,
            "m5>m9": 60,
            "F>m0": 240,
            "F>m1": 180,
            "F>m2": 120,
            "F>m3": 60,
            "F>m4": 240,
            "F>m5": 180,
            "F>m6": 120,
            "F>m7": 60,
            "F>m8": 240,
            "F>m9": 180,
            "m6>m0": 120,
            "m6>m1": 60,
            "m6>m2": 240,
            "m6>m3": 180,
            "m6>m4": 120,
            "m6>m5": 60,
            "m6>F": 240,
            "m6>m7": 180,
            "m6>m8": 120,
            "m6>m9": 60,
            "m7>m0": 240,
            "m7>m1": 180,
            "m7>m2": 120,
            "m7>m3": 60,
            "m7>m4": 240,
            "m7>m5": 180,
            "m7>F": 120,
            "m7>m6": 60,
            "m7>m8": 240,
            "m7>m9": 180,
            "m8>m0": 120,
            "m8>m1": 60,
            "m8>m2": 240,
            "m8>m3": 180,
            "m8>m4": 120,
            "m8>m5": 60,
            "m8>F": 240,
            "m8>m6": 180,
            "m8>m7": 120,
            "m8>m9": 60,
            "m9>m0": 240,
            "m9>m1": 180,
            "m9>m2": 120,
            "m9>m3": 60,
            "m9>m4": 240,
            "m9>m5": 180,
            "m9>F": 120,
            "m9>m6": 60,
            "m9>m7": 240,
            "m9>m8": 180
           },
           "order": [
            "H",
            "m8",
            "m1",
            "m2",
            "m4",
            "m3",
            "m9",
            "F",
            "m7",
            "m6",
            "m5",
            "m0"
           ],
           "assignment": [
            8,
            1,
            2,
            4,
            3,
            9,
            7,
            6,
            5,
            0
           ],
           "before": 1620,
           "after": 840,
           "saved": 780,
           "worthApplying": true,
           "method": "heuristic"
          },
          {
           "name": "tied gains take the first reversal (heuristic)",
           "plans": [
            {
             "id": "H",
             "place": true,
             "start": 500,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m0",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m1",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m2",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m3",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m4",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m5",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m6",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m7",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m8",
             "place": true,
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "matrix": {
            "H>m0": 240,
            "H>m1": 180,
            "H>m2": 120,
            "H>m3": 60,
            "H>m4": 240,
            "H>m5": 180,
            "H>m6": 120,
            "H>m7": 60,
            "H>m8": 240,
            "m0>m1": 180,
            "m0>m2": 120,
            "m0>m3": 60,
            "m0>m4": 240,
            "m0>m5": 180,
            "m0>m6": 120,
            "m0>m7": 60,
            "m0>m8": 240,
            "m1>m0": 180,
            "m1>m2": 120,
            "m1>m3": 60,
            "m1>m4": 240,
            "m1>m5": 180,
            "m1>m6": 120,
            "m1>m7": 60,
            "m1>m8": 240,
            "m2>m0": 180,
            "m2>m1": 120,
            "m2>m3": 60,
            "m2>m4": 240,
            "m2>m5": 180,
            "m2>m6": 120,
            "m2>m7": 60,
            "m2>m8": 240,
            "m3>m0": 180,
            "m3>m1": 120,
            "m3>m2": 60,
            "m3>m4": 240,
            "m3>m5": 180,
            "m3>m6": 120,
            "m3>m7": 60,
            "m3>m8": 240,
            "m4>m0": 180,
            "m4>m1": 120,
            "m4>m2": 60,
            "m4>m3": 240,
            "m4>m5": 180,
            "m4>m6": 120,
            "m4>m7": 60,
            "m4>m8": 240,
            "m5>m0": 180,
            "m5>m1": 120,
            "m5>m2": 60,
            "m5>m3": 240,
            "m5>m4": 180,
            "m5>m6": 120,
            "m5>m7": 60,
            "m5>m8": 240,
            "m6>m0": 180,
            "m6>m1": 120,
            "m6>m2": 60,
            "m6>m3": 240,
            "m6>m4": 180,
            "m6>m5": 120,
            "m6>m7": 60,
            "m6>m8": 240,
            "m7>m0": 180,
            "m7>m1": 120,
            "m7>m2": 60,
            "m7>m3": 240,
            "m7>m4": 180,
            "m7>m5": 120,
            "m7>m6": 60,
            "m7>m8": 240,
            "m8>m0": 180,
            "m8>m1": 120,
            "m8>m2": 60,
            "m8>m3": 240,
            "m8>m4": 180,
            "m8>m5": 120,
            "m8>m6": 60,
            "m8>m7": 240
           },
           "order": [
            "H",
            "m3",
            "m2",
            "m7",
            "m6",
            "m1",
            "m0",
            "m5",
            "m4",
            "m8"
           ],
           "assignment": [
            3,
            2,
            7,
            6,
            1,
            0,
            5,
            4,
            8
           ],
           "before": 1440,
           "after": 1140,
           "saved": 300,
           "worthApplying": true,
           "method": "heuristic"
          }
         ],
         "fetchPlan": [
          {
           "name": "eleven untimed after the hotel",
           "plans": [
            {
             "id": "H",
             "point": [
              51.5,
              -0.1
             ],
             "start": 500,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m1",
             "point": [
              51.501,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m2",
             "point": [
              51.502,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m3",
             "point": [
              51.503,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m4",
             "point": [
              51.504,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m5",
             "point": [
              51.505,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m6",
             "point": [
              51.506,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m7",
             "point": [
              51.507,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m8",
             "point": [
              51.508,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m9",
             "point": [
              51.509,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m10",
             "point": [
              51.51,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "m11",
             "point": [
              51.511,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            }
           ],
           "cached": [],
           "send": [
            {
             "origin": "H",
             "to": [
              "m1",
              "m2",
              "m3",
              "m4",
              "m5",
              "m6",
              "m7",
              "m8",
              "m9",
              "m10"
             ]
            },
            {
             "origin": "m1",
             "to": [
              "m2",
              "m3",
              "m4",
              "m5",
              "m6",
              "m7",
              "m8",
              "m9",
              "m10",
              "m11"
             ]
            },
            {
             "origin": "m2",
             "to": [
              "m1",
              "m3",
              "m4",
              "m5",
              "m6",
              "m7",
              "m8",
              "m9",
              "m10",
              "m11"
             ]
            },
            {
             "origin": "m3",
             "to": [
              "m2",
              "m4",
              "m1",
              "m5",
              "m6",
              "m7",
              "m8",
              "m9",
              "m10",
              "m11"
             ]
            },
            {
             "origin": "m4",
             "to": [
              "m3",
              "m5",
              "m2",
              "m6",
              "m1",
              "m7",
              "m8",
              "m9",
              "m10",
              "m11"
             ]
            },
            {
             "origin": "m5",
             "to": [
              "m4",
              "m6",
              "m3",
              "m7",
              "m2",
              "m8",
              "m1",
              "m9",
              "m10",
              "m11"
             ]
            },
            {
             "origin": "m6",
             "to": [
              "m5",
              "m7",
              "m4",
              "m8",
              "m3",
              "m9",
              "m2",
              "m10",
              "m1",
              "m11"
             ]
            },
            {
             "origin": "m7",
             "to": [
              "m6",
              "m8",
              "m5",
              "m9",
              "m4",
              "m10",
              "m3",
              "m11",
              "m2",
              "m1"
             ]
            },
            {
             "origin": "m8",
             "to": [
              "m7",
              "m9",
              "m6",
              "m10",
              "m5",
              "m11",
              "m4",
              "m3",
              "m2",
              "m1"
             ]
            },
            {
             "origin": "m9",
             "to": [
              "m8",
              "m10",
              "m7",
              "m11",
              "m6",
              "m5",
              "m4",
              "m3",
              "m2",
              "m1"
             ]
            },
            {
             "origin": "m10",
             "to": [
              "m9",
              "m11",
              "m8",
              "m7",
              "m6",
              "m5",
              "m4",
              "m3",
              "m2",
              "m1"
             ]
            },
            {
             "origin": "m11",
             "to": [
              "m10",
              "m9",
              "m8",
              "m7",
              "m6",
              "m5",
              "m4",
              "m3",
              "m2",
              "m1"
             ]
            }
           ],
           "estimate": [
            {
             "origin": "H",
             "to": [
              "m11"
             ]
            }
           ]
          },
          {
           "name": "three between anchors, two cached",
           "plans": [
            {
             "id": "A",
             "point": [
              51.5,
              -0.1
             ],
             "start": 1000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u1",
             "point": [
              51.503,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "point": [
              51.501,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u3",
             "point": [
              51.502,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "B",
             "point": [
              51.51,
              -0.1
             ],
             "start": 2000,
             "checked": false,
             "crossedOut": false
            }
           ],
           "cached": [
            "A>u1",
            "u2>u3"
           ],
           "send": [
            {
             "origin": "A",
             "to": [
              "u2",
              "u3"
             ]
            },
            {
             "origin": "u1",
             "to": [
              "u3",
              "u2",
              "B"
             ]
            },
            {
             "origin": "u2",
             "to": [
              "u1",
              "B"
             ]
            },
            {
             "origin": "u3",
             "to": [
              "u1",
              "u2",
              "B"
             ]
            }
           ],
           "estimate": []
          },
          {
           "name": "two calls of two destinations",
           "plans": [
            {
             "id": "A",
             "point": [
              51.5,
              -0.1
             ],
             "start": 1000,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u1",
             "point": [
              51.503,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u2",
             "point": [
              51.501,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "u3",
             "point": [
              51.502,
              -0.1
             ],
             "start": null,
             "checked": false,
             "crossedOut": false
            },
            {
             "id": "B",
             "point": [
              51.51,
              -0.1
             ],
             "start": 2000,
             "checked": false,
             "crossedOut": false
            }
           ],
           "cached": [],
           "maxCalls": 2,
           "maxDestinations": 2,
           "send": [
            {
             "origin": "A",
             "to": [
              "u2",
              "u3"
             ]
            },
            {
             "origin": "u1",
             "to": [
              "u3",
              "u2"
             ]
            }
           ],
           "estimate": [
            {
             "origin": "u2",
             "to": [
              "u3",
              "u1"
             ]
            },
            {
             "origin": "u3",
             "to": [
              "u1",
              "u2"
             ]
            },
            {
             "origin": "A",
             "to": [
              "u1"
             ]
            },
            {
             "origin": "u1",
             "to": [
              "B"
             ]
            },
            {
             "origin": "u2",
             "to": [
              "B"
             ]
            },
            {
             "origin": "u3",
             "to": [
              "B"
             ]
            }
           ]
          }
         ],
         "lcg": {
          "seed": 42,
          "values": [
           1083814273,
           378494188,
           2479403867,
           955863294,
           1613448261
          ]
         },
         "generated": [
          {
           "minK": 2,
           "maxK": 8,
           "seed": 1,
           "k": 7,
           "plans": [
            "F0",
            "x",
            "m0",
            "m1",
            "m2",
            "m3",
            "m4",
            "m5",
            "m6"
           ],
           "before": 10916,
           "after": 3914,
           "order": [
            "F0",
            "x",
            "m3",
            "m6",
            "m1",
            "m4",
            "m2",
            "m5",
            "m0"
           ],
           "method": "bruteForce"
          },
          {
           "minK": 2,
           "maxK": 8,
           "seed": 2,
           "k": 2,
           "plans": [
            "m0",
            "m1",
            "F1"
           ],
           "before": 3754,
           "after": 3754,
           "order": [
            "m0",
            "m1",
            "F1"
           ],
           "method": "bruteForce"
          },
          {
           "minK": 2,
           "maxK": 8,
           "seed": 3,
           "k": 4,
           "plans": [
            "F0",
            "m0",
            "x",
            "m1",
            "m2",
            "m3"
           ],
           "before": 7224,
           "after": 4229,
           "order": [
            "F0",
            "m0",
            "x",
            "m3",
            "m1",
            "m2"
           ],
           "method": "bruteForce"
          },
          {
           "minK": 2,
           "maxK": 8,
           "seed": 4,
           "k": 6,
           "plans": [
            "m0",
            "m1",
            "m2",
            "m3",
            "m4",
            "m5",
            "F1"
           ],
           "before": 9502,
           "after": 4292,
           "order": [
            "m2",
            "m0",
            "m3",
            "m4",
            "m5",
            "m1",
            "F1"
           ],
           "method": "bruteForce"
          },
          {
           "minK": 2,
           "maxK": 8,
           "seed": 5,
           "k": 8,
           "plans": [
            "F0",
            "m0",
            "m1",
            "m2",
            "x",
            "m3",
            "m4",
            "m5",
            "m6",
            "m7"
           ],
           "before": 12558,
           "after": 4668,
           "order": [
            "F0",
            "m3",
            "m4",
            "m5",
            "x",
            "m6",
            "m0",
            "m2",
            "m1",
            "m7"
           ],
           "method": "bruteForce"
          },
          {
           "minK": 9,
           "maxK": 12,
           "seed": 1,
           "k": 9,
           "plans": [
            "F0",
            "m0",
            "m1",
            "x",
            "m2",
            "m3",
            "m4",
            "m5",
            "m6",
            "m7",
            "m8"
           ],
           "before": 13459,
           "after": 5014,
           "order": [
            "F0",
            "m2",
            "m6",
            "x",
            "m3",
            "m7",
            "m0",
            "m8",
            "m1",
            "m5",
            "m4"
           ],
           "method": "heuristic"
          },
          {
           "minK": 9,
           "maxK": 12,
           "seed": 2,
           "k": 10,
           "plans": [
            "m0",
            "m1",
            "m2",
            "m3",
            "m4",
            "m5",
            "m6",
            "m7",
            "m8",
            "m9",
            "F1"
           ],
           "before": 13074,
           "after": 5396,
           "order": [
            "m8",
            "m6",
            "m3",
            "m7",
            "m4",
            "m0",
            "m1",
            "m2",
            "m5",
            "m9",
            "F1"
           ],
           "method": "heuristic"
          },
          {
           "minK": 9,
           "maxK": 12,
           "seed": 3,
           "k": 11,
           "plans": [
            "F0",
            "m0",
            "m1",
            "m2",
            "m3",
            "m4",
            "m5",
            "m6",
            "m7",
            "x",
            "m8",
            "m9",
            "m10"
           ],
           "before": 23755,
           "after": 8266,
           "order": [
            "F0",
            "m1",
            "m9",
            "m0",
            "m4",
            "m7",
            "m6",
            "m10",
            "m2",
            "x",
            "m8",
            "m5",
            "m3"
           ],
           "method": "heuristic"
          }
         ],
         "sortOrders": [
          {
           "name": "two swapped",
           "order": [
            "a",
            "c",
            "b",
            "d"
           ],
           "current": {
            "a": 0,
            "b": 1,
            "c": 2,
            "d": 3
           },
           "expect": {
            "c": 1,
            "b": 2
           }
          },
          {
           "name": "the same order writes nothing",
           "order": [
            "a",
            "b",
            "c"
           ],
           "current": {
            "a": 0,
            "b": 1,
            "c": 2
           },
           "expect": {}
          },
          {
           "name": "gaps in the old values are closed",
           "order": [
            "a",
            "b",
            "c"
           ],
           "current": {
            "a": 0,
            "b": 4,
            "c": 9
           },
           "expect": {
            "b": 1,
            "c": 2
           }
          },
          {
           "name": "a reversed day",
           "order": [
            "d",
            "c",
            "b",
            "a"
           ],
           "current": {
            "a": 0,
            "b": 1,
            "c": 2,
            "d": 3
           },
           "expect": {
            "d": 0,
            "c": 1,
            "b": 2,
            "a": 3
           }
          }
         ]
        }
        """
}
