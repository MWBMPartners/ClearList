package com.mwbm.clearlist.core.featureslogic

// The text of ios/ClearlistTests/BillVectors.json, the canonical file (docs/plans/designs/M7-bills.md §2.7), each line
// indented by 8 spaces. :app's BillVectorsSourcesTest fails when the two differ: edit the iOS file, then copy it here
// with that indent. A raw string, not a test resource, so the vectors reach ART through :compat:device as they are.

/** The bill-maths vectors iOS's BillMathTests reads (BillVectors.json), for [BillMathTest]. */
internal object BillVectors {
    const val JSON: String =
        """
        {
          "about": [
            "M7 bill maths, shared by iOS and Android (docs/plans/designs/M7-bills.md §2).",
            "This is the canonical file. Android's BillVectors.kt carries the same text; BillVectorsSourcesTest checks it.",
            "An id is idPrefix + the short id left-padded with 0 to 12 hex digits. Amounts are minor units."
          ],
          "idPrefix": "00000000-0000-4000-8000-",
          "partsPerUnit": 720720,
          "ranks": {
            "bill": "b1", "a1": "17478095568315608512", "a2": "5326424462815014561", "a3": "16670368784199658422",
            "a4": "2609954655890560384"
          },
          "rankOrder": {"bill": "b1", "order": ["d3", "d2", "d6", "d5", "d1", "d7", "d4"]},
          "taps": [
            {"quantity": 3, "others": 0, "current": 0, "next": 720720},
            {"quantity": 3, "others": 0, "current": 720720, "next": 1441440},
            {"quantity": 3, "others": 0, "current": 2162160, "next": 0},
            {"quantity": 1, "others": 360360, "current": 0, "next": 360360},
            {"quantity": 1, "others": 360360, "current": 360360, "next": 0},
            {"quantity": 2, "others": 0, "current": 360360, "next": 720720},
            {"quantity": 2, "others": 720720, "current": 720720, "next": 0}
          ],
          "units": [
            {"parts": 720720, "locale": "en_GB", "text": "1"},
            {"parts": 360360, "locale": "en_GB", "text": "½"},
            {"parts": 1081080, "locale": "en_GB", "text": "1½"},
            {"parts": 480480, "locale": "en_GB", "text": "⅔"},
            {"parts": 1201200, "locale": "en_GB", "text": "1⅔"},
            {"parts": 102960, "locale": "en_GB", "text": "1/7"},
            {"parts": 42395, "locale": "en_GB", "text": "0.06"},
            {"parts": 0, "locale": "en_GB", "text": "0"},
            {"parts": 1441440, "locale": "en_GB", "text": "2"},
            {"parts": 540540, "locale": "en_GB", "text": "¾"},
            {"parts": 800800, "locale": "en_GB", "text": "1 1/9"},
            {"parts": 18018, "locale": "en_GB", "text": "0.03"},
            {"parts": 42395, "locale": "de_DE", "text": "0,06"},
            {"parts": 763115, "locale": "de_DE", "text": "1,06"},
            {"parts": 719999280, "locale": "en_GB", "text": "999"}
          ],
          "cashSteps": [
            {"code": "GBP", "exponent": 2, "step": 50},
            {"code": "EUR", "exponent": 2, "step": 50},
            {"code": "CHF", "exponent": 2, "step": 50},
            {"code": "JPY", "exponent": 0, "step": 100},
            {"code": "ISK", "exponent": 0, "step": 100},
            {"code": "CLP", "exponent": 0, "step": 100},
            {"code": "KRW", "exponent": 0, "step": 1000},
            {"code": "PYG", "exponent": 0, "step": 1000},
            {"code": "UGX", "exponent": 0, "step": 1000},
            {"code": "VND", "exponent": 0, "step": 10000},
            {"code": "USD", "exponent": 2, "step": 100},
            {"code": "KWD", "exponent": 3, "step": 1000},
            {"code": "CLF", "exponent": 4, "step": 10000},
            {"code": "XAF", "exponent": 0, "step": 1}
          ],
          "cash": [
            {"code": "GBP", "amount": 1406, "cash": 1450, "suggested": true},
            {"code": "GBP", "amount": 1238, "cash": 1250, "suggested": true},
            {"code": "GBP", "amount": 1069, "cash": 1100, "suggested": true},
            {"code": "GBP", "amount": 1450, "cash": 1450, "suggested": false},
            {"code": "GBP", "amount": 0, "cash": 0, "suggested": false},
            {"code": "GBP", "amount": -100, "cash": 0, "suggested": false},
            {"code": "GBP", "amount": 1, "cash": 50, "suggested": true},
            {"code": "JPY", "amount": 1990, "cash": 2000, "suggested": true},
            {"code": "XAF", "amount": 1234, "cash": 1234, "suggested": false},
            {"code": "VND", "amount": 125000, "cash": 130000, "suggested": true},
            {"code": "USD", "amount": 1577, "cash": 1600, "suggested": true}
          ],
          "cashOver": {"vector": "V4", "code": "GBP", "over": 87},
          "fairness": {"bills": 1000, "a1": 337, "a2": 333, "a3": 330},
          "generator": {
            "seed": 24301,
            "trials": 1000,
            "firstOutputs": ["716632666546416052", "6139096880363046005", "6727192872932819891"],
            "lines": 4488,
            "claims": 8955,
            "billTotalSum": 5531711532,
            "unclaimedSum": 3217473268,
            "weightedShareSum": 6286610487
          },
          "claimParts": [
            {"k": 2, "available": 720720, "parts": 360360},
            {"k": 3, "available": 720720, "parts": 240240},
            {"k": 4, "available": 720720, "parts": 180180},
            {"k": 2, "available": 2162160, "parts": 360360},
            {"k": 2, "available": 100000, "parts": 100000},
            {"k": 4, "available": 0, "parts": 0}
          ],
          "actions": [
            {
              "name": "A1",
              "about": "Share Among: the leftover parts go in rank order (B, C, then A); D keeps its part",
              "action": "shareAmong",
              "bill": "b1",
              "participants": ["a1", "a2", "a3", "a4"],
              "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 1000}],
              "claims": [{"line": "c1", "participant": "a4", "parts": 1}],
              "line": "c1",
              "group": ["a1", "a2", "a3"],
              "expected": [
                {"participant": "a2", "parts": 240240}, {"participant": "a3", "parts": 240240},
                {"participant": "a1", "parts": 240239}
              ]
            },
            {
              "name": "A2",
              "about": "Share Among two people of what's left of three",
              "action": "shareAmong",
              "bill": "b1",
              "participants": ["a1", "a2", "a3"],
              "lines": [{"id": "c1", "position": 0, "quantity": 3, "total": 1650}],
              "claims": [{"line": "c1", "participant": "a1", "parts": 720720}],
              "line": "c1",
              "group": ["a2", "a3"],
              "expected": [{"participant": "a2", "parts": 720720}, {"participant": "a3", "parts": 720720}]
            },
            {
              "name": "A3",
              "about": "Share Among replaces the group's claims; B, outside it, keeps a quarter",
              "action": "shareAmong",
              "bill": "b1",
              "participants": ["a1", "a2", "a3"],
              "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 1000}],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 360360},
                {"line": "c1", "participant": "a2", "parts": 180180}
              ],
              "line": "c1",
              "group": ["a1", "a3"],
              "expected": [{"participant": "a3", "parts": 270270}, {"participant": "a1", "parts": 270270}]
            },
            {
              "name": "A4",
              "about": "Share Among when others hold more than the line: the group gets nothing",
              "action": "shareAmong",
              "bill": "b1",
              "participants": ["a1", "a2", "a3"],
              "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 1000}],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 720720},
                {"line": "c1", "participant": "a2", "parts": 1}
              ],
              "line": "c1",
              "group": ["a3"],
              "expected": [{"participant": "a3", "parts": 0}]
            },
            {
              "name": "A5",
              "about": "Split the Rest Evenly: only lines with something left; leftovers in rank order",
              "action": "splitTheRestEvenly",
              "bill": "b1",
              "participants": ["a1", "a2", "a3"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 1000},
                {"id": "c2", "position": 1, "quantity": 2, "total": 2400},
                {"id": "c3", "position": 2, "quantity": 1, "total": 500}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 1},
                {"line": "c2", "participant": "a2", "parts": 720720},
                {"line": "c2", "participant": "a3", "parts": 720720}
              ],
              "expected": [
                {"line": "c1", "participant": "a2", "parts": 240240},
                {"line": "c1", "participant": "a3", "parts": 240240},
                {"line": "c1", "participant": "a1", "parts": 240240},
                {"line": "c3", "participant": "a2", "parts": 240240},
                {"line": "c3", "participant": "a3", "parts": 240240},
                {"line": "c3", "participant": "a1", "parts": 240240}
              ]
            },
            {
              "name": "A6",
              "about": "Split the Rest Evenly skips an over-claimed line",
              "action": "splitTheRestEvenly",
              "bill": "b1",
              "participants": ["a1", "a2"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 1000},
                {"id": "c2", "position": 1, "quantity": 1, "total": 1000}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 720720},
                {"line": "c1", "participant": "a2", "parts": 720720}
              ],
              "expected": [
                {"line": "c2", "participant": "a2", "parts": 360360},
                {"line": "c2", "participant": "a1", "parts": 360360}
              ]
            }
          ],
          "splitRest": [
            {
              "name": "V16",
              "about": "Split the Rest Evenly leaves C out of c1, which C had none of; everyone shares c2",
              "bill": "b1",
              "participants": ["a1", "a2", "a3"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 900},
                {"id": "c2", "position": 1, "quantity": 2, "total": 1000}
              ],
              "claims": [],
              "hadNone": [{"line": "c1", "participant": "a3"}],
              "extras": {},
              "expected": {
                "claims": [
                  {"line": "c1", "participant": "a2", "parts": 360360},
                  {"line": "c1", "participant": "a1", "parts": 360360},
                  {"line": "c2", "participant": "a2", "parts": 480480},
                  {"line": "c2", "participant": "a3", "parts": 480480},
                  {"line": "c2", "participant": "a1", "parts": 480480}
                ],
                "totals": {"a1": 783, "a2": 784, "a3": 333, "unclaimed": 0}
              }
            },
            {
              "name": "V17",
              "about": "a line everyone had none of stays unclaimed; running it again changes nothing",
              "bill": "b1",
              "participants": ["a1", "a2"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 600},
                {"id": "c2", "position": 1, "quantity": 1, "total": 300}
              ],
              "claims": [],
              "hadNone": [{"line": "c1", "participant": "a1"}, {"line": "c1", "participant": "a2"}],
              "extras": {},
              "expected": {
                "claims": [
                  {"line": "c2", "participant": "a2", "parts": 360360},
                  {"line": "c2", "participant": "a1", "parts": 360360}
                ],
                "totals": {"a1": 150, "a2": 150, "unclaimed": 600}
              }
            },
            {
              "name": "V18",
              "about": "a claim voids a stale mark: A holds a unit of c1 and a mark on it, and still shares the rest",
              "bill": "b1",
              "participants": ["a1", "a2", "a3"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 2, "total": 1000}
              ],
              "claims": [{"line": "c1", "participant": "a1", "parts": 720720}],
              "hadNone": [{"line": "c1", "participant": "a1"}],
              "extras": {},
              "expected": {
                "claims": [
                  {"line": "c1", "participant": "a2", "parts": 240240},
                  {"line": "c1", "participant": "a3", "parts": 240240},
                  {"line": "c1", "participant": "a1", "parts": 960960}
                ],
                "totals": {"a1": 666, "a2": 167, "a3": 167, "unclaimed": 0}
              }
            },
            {
              "name": "V19",
              "about": "D had none of the wine; the service follows what each person had",
              "bill": "b1",
              "participants": ["a1", "a2", "a3", "a4"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 3000},
                {"id": "c2", "position": 1, "quantity": 1, "total": 1200}
              ],
              "claims": [{"line": "c2", "participant": "a4", "parts": 720720}],
              "hadNone": [{"line": "c1", "participant": "a4"}],
              "extras": {"service": {"amount": 525, "split": "pro_rata"}},
              "expected": {
                "claims": [
                  {"line": "c1", "participant": "a2", "parts": 240240},
                  {"line": "c1", "participant": "a3", "parts": 240240},
                  {"line": "c1", "participant": "a1", "parts": 240240}
                ],
                "totals": {"a1": 1125, "a2": 1125, "a3": 1125, "a4": 1350, "unclaimed": 0}
              }
            }
          ],
          "vectors": [
            {
              "name": "V1",
              "about": "one line each",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 1250},
                {"id": "c2", "position": 1, "quantity": 1, "total": 1100}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 720720},
                {"line": "c2", "participant": "a2", "parts": 720720}
              ],
              "extras": {},
              "expected": {
                "total": 2350,
                "claimed": 2350,
                "shares": {
                  "a1": {
                    "items": 1250, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1250, "lines": {"c1": 1250}
                  },
                  "a2": {
                    "items": 1100, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1100, "lines": {"c2": 1100}
                  }
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}}
              }
            },
            {
              "name": "V2",
              "about": "one line shared by three: the tie goes to the lowest rank, B",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2", "a3"],
              "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 1000}],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 240240},
                {"line": "c1", "participant": "a2", "parts": 240240},
                {"line": "c1", "participant": "a3", "parts": 240240}
              ],
              "extras": {},
              "expected": {
                "total": 1000,
                "claimed": 1000,
                "shares": {
                  "a1": {"items": 333, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 333, "lines": {"c1": 333}},
                  "a2": {"items": 334, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 334, "lines": {"c1": 334}},
                  "a3": {"items": 333, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 333, "lines": {"c1": 333}}
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}}
              }
            },
            {
              "name": "V3",
              "about": "two lines shared by three: burden moves the second penny to C",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2", "a3"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 1000},
                {"id": "c2", "position": 1, "quantity": 1, "total": 1000}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 240240},
                {"line": "c1", "participant": "a2", "parts": 240240},
                {"line": "c1", "participant": "a3", "parts": 240240},
                {"line": "c2", "participant": "a1", "parts": 240240},
                {"line": "c2", "participant": "a2", "parts": 240240},
                {"line": "c2", "participant": "a3", "parts": 240240}
              ],
              "extras": {},
              "expected": {
                "total": 2000,
                "claimed": 2000,
                "shares": {
                  "a1": {
                    "items": 666, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 666,
                    "lines": {"c1": 333, "c2": 333}
                  },
                  "a2": {
                    "items": 667, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 667,
                    "lines": {"c1": 334, "c2": 333}
                  },
                  "a3": {
                    "items": 667, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 667,
                    "lines": {"c1": 333, "c2": 334}
                  }
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}}
              }
            },
            {
              "name": "V4",
              "about": "service pro rata",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2", "a3"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 1250},
                {"id": "c2", "position": 1, "quantity": 1, "total": 1100},
                {"id": "c3", "position": 2, "quantity": 1, "total": 950}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 720720},
                {"line": "c2", "participant": "a2", "parts": 720720},
                {"line": "c3", "participant": "a3", "parts": 720720}
              ],
              "extras": {"service": {"amount": 413, "split": "pro_rata"}},
              "expected": {
                "total": 3713,
                "claimed": 3713,
                "shares": {
                  "a1": {
                    "items": 1250, "service": 156, "tip": 0, "tax": 0, "discount": 0, "total": 1406, "lines": {"c1": 1250}
                  },
                  "a2": {
                    "items": 1100, "service": 138, "tip": 0, "tax": 0, "discount": 0, "total": 1238, "lines": {"c2": 1100}
                  },
                  "a3": {
                    "items": 950, "service": 119, "tip": 0, "tax": 0, "discount": 0, "total": 1069, "lines": {"c3": 950}
                  }
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}},
                "cash": {"a1": 1450, "a2": 1250, "a3": 1100}
              }
            },
            {
              "name": "V5",
              "about": "3 x Peroni and a shared dal; discount pro rata",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 3, "total": 1650},
                {"id": "c2", "position": 1, "quantity": 1, "total": 895}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 1441440},
                {"line": "c1", "participant": "a2", "parts": 720720},
                {"line": "c2", "participant": "a1", "parts": 360360},
                {"line": "c2", "participant": "a2", "parts": 360360}
              ],
              "extras": {"discount": {"amount": 255, "split": "pro_rata"}},
              "expected": {
                "total": 2290,
                "claimed": 2290,
                "shares": {
                  "a1": {
                    "items": 1547, "service": 0, "tip": 0, "tax": 0, "discount": 155, "total": 1392,
                    "lines": {"c1": 1100, "c2": 447}
                  },
                  "a2": {
                    "items": 998, "service": 0, "tip": 0, "tax": 0, "discount": 100, "total": 898,
                    "lines": {"c1": 550, "c2": 448}
                  }
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}}
              }
            },
            {
              "name": "V6",
              "about": "unclaimed items keep their service",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 3, "total": 1650},
                {"id": "c2", "position": 1, "quantity": 1, "total": 450}
              ],
              "claims": [{"line": "c1", "participant": "a1", "parts": 720720}],
              "extras": {"service": {"amount": 263, "split": "pro_rata"}},
              "expected": {
                "total": 2363,
                "claimed": 619,
                "shares": {
                  "a1": {"items": 550, "service": 69, "tip": 0, "tax": 0, "discount": 0, "total": 619, "lines": {"c1": 550}},
                  "a2": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}}
                },
                "unclaimed": {
                  "items": 1550, "service": 194, "tip": 0, "tax": 0, "discount": 0, "total": 1744,
                  "lines": {"c1": 1100, "c2": 450}
                }
              }
            },
            {
              "name": "V7",
              "about": "all unclaimed; an equal tip falls on the people",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2", "a3"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 1200},
                {"id": "c2", "position": 1, "quantity": 2, "total": 900}
              ],
              "claims": [],
              "extras": {"service": {"amount": 300, "split": "pro_rata"}, "tip": {"amount": 600, "split": "equal"}},
              "expected": {
                "total": 3000,
                "claimed": 600,
                "shares": {
                  "a1": {"items": 0, "service": 0, "tip": 200, "tax": 0, "discount": 0, "total": 200, "lines": {}},
                  "a2": {"items": 0, "service": 0, "tip": 200, "tax": 0, "discount": 0, "total": 200, "lines": {}},
                  "a3": {"items": 0, "service": 0, "tip": 200, "tax": 0, "discount": 0, "total": 200, "lines": {}}
                },
                "unclaimed": {
                  "items": 2100, "service": 300, "tip": 0, "tax": 0, "discount": 0, "total": 2400,
                  "lines": {"c1": 1200, "c2": 900}
                }
              }
            },
            {
              "name": "V8",
              "about": "JPY, exponent 0; equal service",
              "bill": "b1",
              "currency": "JPY",
              "participants": ["a1", "a2", "a3"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 980},
                {"id": "c2", "position": 1, "quantity": 1, "total": 480},
                {"id": "c3", "position": 2, "quantity": 3, "total": 1650}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 720720},
                {"line": "c2", "participant": "a1", "parts": 240240},
                {"line": "c2", "participant": "a2", "parts": 240240},
                {"line": "c2", "participant": "a3", "parts": 240240},
                {"line": "c3", "participant": "a1", "parts": 720720},
                {"line": "c3", "participant": "a2", "parts": 720720},
                {"line": "c3", "participant": "a3", "parts": 720720}
              ],
              "extras": {"service": {"amount": 900, "split": "equal"}},
              "expected": {
                "total": 4010,
                "claimed": 4010,
                "shares": {
                  "a1": {
                    "items": 1690, "service": 300, "tip": 0, "tax": 0, "discount": 0, "total": 1990,
                    "lines": {"c1": 980, "c2": 160, "c3": 550}
                  },
                  "a2": {
                    "items": 710, "service": 300, "tip": 0, "tax": 0, "discount": 0, "total": 1010,
                    "lines": {"c2": 160, "c3": 550}
                  },
                  "a3": {
                    "items": 710, "service": 300, "tip": 0, "tax": 0, "discount": 0, "total": 1010,
                    "lines": {"c2": 160, "c3": 550}
                  }
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}},
                "cash": {"a1": 2000, "a2": 1100, "a3": 1100}
              }
            },
            {
              "name": "V9",
              "about": "tiny remainders",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2", "a3"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 1},
                {"id": "c2", "position": 1, "quantity": 1, "total": 2}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 240240},
                {"line": "c1", "participant": "a2", "parts": 240240},
                {"line": "c1", "participant": "a3", "parts": 240240},
                {"line": "c2", "participant": "a1", "parts": 240240},
                {"line": "c2", "participant": "a2", "parts": 240240},
                {"line": "c2", "participant": "a3", "parts": 240240}
              ],
              "extras": {},
              "expected": {
                "total": 3,
                "claimed": 3,
                "shares": {
                  "a1": {"items": 1, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1, "lines": {"c2": 1}},
                  "a2": {"items": 1, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1, "lines": {"c1": 1}},
                  "a3": {"items": 1, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1, "lines": {"c2": 1}}
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}}
              }
            },
            {
              "name": "V10",
              "about": "an equal discount makes a credit",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 100},
                {"id": "c2", "position": 1, "quantity": 1, "total": 1000}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 720720},
                {"line": "c2", "participant": "a2", "parts": 720720}
              ],
              "extras": {"discount": {"amount": 400, "split": "equal"}},
              "expected": {
                "total": 700,
                "claimed": 700,
                "shares": {
                  "a1": {
                    "items": 100, "service": 0, "tip": 0, "tax": 0, "discount": 200, "total": -100, "lines": {"c1": 100}
                  },
                  "a2": {
                    "items": 1000, "service": 0, "tip": 0, "tax": 0, "discount": 200, "total": 800, "lines": {"c2": 1000}
                  }
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}}
              }
            },
            {
              "name": "V11",
              "about": "halves; tip pro rata",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2", "a3"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 2, "total": 3000},
                {"id": "c2", "position": 1, "quantity": 1, "total": 1450}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 720720},
                {"line": "c1", "participant": "a2", "parts": 360360},
                {"line": "c1", "participant": "a3", "parts": 360360},
                {"line": "c2", "participant": "a3", "parts": 720720}
              ],
              "extras": {"tip": {"amount": 450, "split": "pro_rata"}},
              "expected": {
                "total": 4900,
                "claimed": 4900,
                "shares": {
                  "a1": {
                    "items": 1500, "service": 0, "tip": 152, "tax": 0, "discount": 0, "total": 1652, "lines": {"c1": 1500}
                  },
                  "a2": {"items": 750, "service": 0, "tip": 76, "tax": 0, "discount": 0, "total": 826, "lines": {"c1": 750}},
                  "a3": {
                    "items": 2200, "service": 0, "tip": 222, "tax": 0, "discount": 0, "total": 2422,
                    "lines": {"c1": 750, "c2": 1450}
                  }
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}}
              }
            },
            {
              "name": "V12",
              "about": "USD: equal tip, tax added pro rata; B wins the tax tie on rank",
              "bill": "b1",
              "currency": "USD",
              "participants": ["a1", "a2", "a3", "a4"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 1, "total": 1895},
                {"id": "c2", "position": 1, "quantity": 2, "total": 2400},
                {"id": "c3", "position": 2, "quantity": 1, "total": 1100}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 720720},
                {"line": "c2", "participant": "a2", "parts": 720720},
                {"line": "c2", "participant": "a3", "parts": 720720},
                {"line": "c3", "participant": "a4", "parts": 720720}
              ],
              "extras": {"tip": {"amount": 1079, "split": "equal"}, "tax": {"amount": 479, "split": "pro_rata"}},
              "expected": {
                "total": 6953,
                "claimed": 6953,
                "shares": {
                  "a1": {
                    "items": 1895, "service": 0, "tip": 269, "tax": 168, "discount": 0, "total": 2332, "lines": {"c1": 1895}
                  },
                  "a2": {
                    "items": 1200, "service": 0, "tip": 270, "tax": 107, "discount": 0, "total": 1577, "lines": {"c2": 1200}
                  },
                  "a3": {
                    "items": 1200, "service": 0, "tip": 270, "tax": 106, "discount": 0, "total": 1576, "lines": {"c2": 1200}
                  },
                  "a4": {
                    "items": 1100, "service": 0, "tip": 270, "tax": 98, "discount": 0, "total": 1468, "lines": {"c3": 1100}
                  }
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}},
                "cash": {"a1": 2400, "a2": 1600, "a3": 1600, "a4": 1500}
              }
            },
            {
              "name": "V13",
              "about": "seven ways",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["d1", "d2", "d3", "d4", "d5", "d6", "d7"],
              "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 10000}],
              "claims": [
                {"line": "c1", "participant": "d1", "parts": 102960},
                {"line": "c1", "participant": "d2", "parts": 102960},
                {"line": "c1", "participant": "d3", "parts": 102960},
                {"line": "c1", "participant": "d4", "parts": 102960},
                {"line": "c1", "participant": "d5", "parts": 102960},
                {"line": "c1", "participant": "d6", "parts": 102960},
                {"line": "c1", "participant": "d7", "parts": 102960}
              ],
              "extras": {},
              "expected": {
                "total": 10000,
                "claimed": 10000,
                "shares": {
                  "d1": {
                    "items": 1428, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1428, "lines": {"c1": 1428}
                  },
                  "d2": {
                    "items": 1429, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1429, "lines": {"c1": 1429}
                  },
                  "d3": {
                    "items": 1429, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1429, "lines": {"c1": 1429}
                  },
                  "d4": {
                    "items": 1428, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1428, "lines": {"c1": 1428}
                  },
                  "d5": {
                    "items": 1429, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1429, "lines": {"c1": 1429}
                  },
                  "d6": {
                    "items": 1429, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1429, "lines": {"c1": 1429}
                  },
                  "d7": {
                    "items": 1428, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 1428, "lines": {"c1": 1428}
                  }
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}}
              }
            },
            {
              "name": "V14",
              "about": "after Split the Rest Evenly",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2", "a3"],
              "lines": [{"id": "c1", "position": 0, "quantity": 3, "total": 1650}],
              "claims": [{"line": "c1", "participant": "a1", "parts": 720720}],
              "extras": {},
              "splitTheRestEvenly": [
                {"line": "c1", "participant": "a2", "parts": 480480},
                {"line": "c1", "participant": "a3", "parts": 480480},
                {"line": "c1", "participant": "a1", "parts": 1201200}
              ],
              "expected": {
                "total": 1650,
                "claimed": 1650,
                "shares": {
                  "a1": {"items": 916, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 916, "lines": {"c1": 916}},
                  "a2": {"items": 367, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 367, "lines": {"c1": 367}},
                  "a3": {"items": 367, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 367, "lines": {"c1": 367}}
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}}
              }
            },
            {
              "name": "V15",
              "about": "zero lines: a pro-rata tip falls back to equal",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2"],
              "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 0}],
              "claims": [{"line": "c1", "participant": "a1", "parts": 720720}],
              "extras": {"tip": {"amount": 500, "split": "pro_rata"}},
              "expected": {
                "total": 500,
                "claimed": 500,
                "shares": {
                  "a1": {"items": 0, "service": 0, "tip": 250, "tax": 0, "discount": 0, "total": 250, "lines": {}},
                  "a2": {"items": 0, "service": 0, "tip": 250, "tax": 0, "discount": 0, "total": 250, "lines": {}}
                },
                "unclaimed": {"items": 0, "service": 0, "tip": 0, "tax": 0, "discount": 0, "total": 0, "lines": {}}
              }
            },
            {
              "name": "V16",
              "about": "the largest amounts: lines of 1,000,000,000 and every extra at 1,000,000,000",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2", "a3"],
              "lines": [
                {"id": "c1", "position": 0, "quantity": 999, "total": 600000000},
                {"id": "c2", "position": 1, "quantity": 1, "total": 400000000}
              ],
              "claims": [
                {"line": "c1", "participant": "a1", "parts": 360360000},
                {"line": "c1", "participant": "a2", "parts": 359158800},
                {"line": "c2", "participant": "a1", "parts": 240240},
                {"line": "c2", "participant": "a2", "parts": 240240},
                {"line": "c2", "participant": "a3", "parts": 240240}
              ],
              "extras": {
                "service": {"amount": 1000000000, "split": "pro_rata"},
                "tip": {"amount": 1000000000, "split": "equal"},
                "tax": {"amount": 1000000000, "split": "pro_rata"},
                "discount": {"amount": 1000000000, "split": "pro_rata"}
              },
              "expected": {
                "total": 3000000000,
                "claimed": 2999199198,
                "shares": {
                  "a1": {
                    "items": 433633633, "service": 433633633, "tip": 333333333, "tax": 433633633, "discount": 433633633,
                    "total": 1200600599, "lines": {"c1": 300300300, "c2": 133333333}
                  },
                  "a2": {
                    "items": 432632633, "service": 432632633, "tip": 333333333, "tax": 432632633, "discount": 432632633,
                    "total": 1198598599, "lines": {"c1": 299299299, "c2": 133333334}
                  },
                  "a3": {
                    "items": 133333333, "service": 133333333, "tip": 333333334, "tax": 133333333, "discount": 133333333,
                    "total": 600000000, "lines": {"c2": 133333333}
                  }
                },
                "unclaimed": {
                  "items": 400401, "service": 400401, "tip": 0, "tax": 400401, "discount": 400401, "total": 800802,
                  "lines": {"c1": 400401}
                }
              }
            },
            {
              "name": "V17",
              "about": "the largest amounts, all unclaimed, with equal extras and an equal discount",
              "bill": "b1",
              "currency": "GBP",
              "participants": ["a1", "a2", "a3", "a4"],
              "lines": [{"id": "c1", "position": 0, "quantity": 999, "total": 1000000000}],
              "claims": [],
              "extras": {
                "service": {"amount": 1000000000, "split": "equal"},
                "tip": {"amount": 1000000000, "split": "pro_rata"},
                "tax": {"amount": 1000000000, "split": "equal"},
                "discount": {"amount": 1000000000, "split": "equal"}
              },
              "expected": {
                "total": 3000000000,
                "claimed": 1000000000,
                "shares": {
                  "a1": {
                    "items": 0, "service": 250000000, "tip": 0, "tax": 250000000, "discount": 250000000, "total": 250000000,
                    "lines": {}
                  },
                  "a2": {
                    "items": 0, "service": 250000000, "tip": 0, "tax": 250000000, "discount": 250000000, "total": 250000000,
                    "lines": {}
                  },
                  "a3": {
                    "items": 0, "service": 250000000, "tip": 0, "tax": 250000000, "discount": 250000000, "total": 250000000,
                    "lines": {}
                  },
                  "a4": {
                    "items": 0, "service": 250000000, "tip": 0, "tax": 250000000, "discount": 250000000, "total": 250000000,
                    "lines": {}
                  }
                },
                "unclaimed": {
                  "items": 1000000000, "service": 0, "tip": 1000000000, "tax": 0, "discount": 0, "total": 2000000000,
                  "lines": {"c1": 1000000000}
                }
              }
            }
          ]
        }
        """
}
