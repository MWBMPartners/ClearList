package com.mwbm.clearlist.core.featureslogic

// The text of ios/ClearlistTests/BalanceVectors.json, the canonical file (docs/plans/designs/M8-balances.md §2.12), each line
// indented by 8 spaces. :app's BalanceVectorsSourcesTest fails when the two differ: edit the iOS file, then copy it here
// with that indent. A raw string, not a test resource, so the vectors reach ART through :compat:device as they are.

/** The balance vectors iOS's BalanceMathTests, FxTests, PaymentLinkTests and RecurrenceTests read (BalanceVectors.json). */
internal object BalanceVectors {
    const val JSON: String =
        """
        {
          "about": ["M8 balances, currency and payment-link vectors, shared by iOS and Android (docs/plans/designs/M8-balances.md §2).", "This is the canonical file. Android's BalanceVectors.kt carries the same text; BalanceVectorsSourcesTest checks it.", "An id is idPrefix + the short id left-padded with 0 to 12 hex digits. m:<short> is a member's party key, g:<name> a guest's (see guestKeys).", "Amounts are minor units."],
          "idPrefix": "00000000-0000-4000-8000-",
          "partsPerUnit": 720720,
          "guestKeys": [
            {"name": "Sam", "key": "g:e96e02d8e47f2a7c03be5117b3ed175c52aa30fb22028cf9c96f261563577605"},
            {"name": "sam", "key": "g:e96e02d8e47f2a7c03be5117b3ed175c52aa30fb22028cf9c96f261563577605"},
            {"name": "Émile", "key": "g:a56b363ca23dd9db9bd117840f28aab076b474f8cbea85416f715281dc809d56"},
            {"name": "émile", "key": "g:a56b363ca23dd9db9bd117840f28aab076b474f8cbea85416f715281dc809d56"}
          ],
          "ledgers": [
            {"name": "B1 taxi, three ways",
             "bills": [
               {"id": "b1", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
             ],
             "settlements": [],
             "expected": {"nets": {"GBP": {"m:e1": 2667, "m:e2": -1334, "m:e3": -1333}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 1334}, {"from": "m:e3", "to": "m:e1", "amount": 1333}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
            {"name": "B2 pay at the table owes nothing",
             "bills": [
               {"id": "b2", "currency": "GBP", "mode": "pay_at_table", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
             ],
             "settlements": [],
             "expected": {"nets": {}, "transfers": {}, "former": {}, "unclaimed": {}, "noPayer": 0}},
            {"name": "B3 one paid without a payer",
             "bills": [
               {"id": "b3", "currency": "GBP", "mode": "one_paid", "payer": null, "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
             ],
             "settlements": [],
             "expected": {"nets": {}, "transfers": {}, "former": {}, "unclaimed": {}, "noPayer": 1}},
            {"name": "B4 unclaimed is reported, not owed",
             "bills": [
               {"id": "b4", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 1000}], "claims": [{"line": "c1", "person": "a2", "parts": 360360}]}
             ],
             "settlements": [],
             "expected": {"nets": {"GBP": {"m:e1": 500, "m:e2": -500}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 500}]}, "former": {}, "unclaimed": {"GBP": 500}, "noPayer": 0}},
            {"name": "B5 each currency on its own",
             "bills": [
               {"id": "b5", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}], "lines": [{"id": "c1", "position": 0, "quantity": 2, "total": 2000}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}, {"line": "c1", "person": "a2", "parts": 720720}]},
               {"id": "b6", "currency": "EUR", "mode": "one_paid", "payer": "a2", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 3, "total": 3000}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}, {"line": "c1", "person": "a2", "parts": 720720}, {"line": "c1", "person": "a3", "parts": 720720}]}
             ],
             "settlements": [],
             "expected": {"nets": {"GBP": {"m:e1": 1000, "m:e2": -1000}, "EUR": {"m:e1": -1000, "m:e2": 2000, "m:e3": -1000}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 1000}], "EUR": [{"from": "m:e1", "to": "m:e2", "amount": 1000}, {"from": "m:e3", "to": "m:e2", "amount": 1000}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
            {"name": "B6 a settlement nets the debt",
             "bills": [
               {"id": "b1", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
             ],
             "settlements": [{"id": "f1", "from": {"kind": "member", "user": "e2"}, "to": {"kind": "member", "user": "e1"}, "amount": 1334, "currency": "GBP"}],
             "expected": {"nets": {"GBP": {"m:e1": 1333, "m:e3": -1333}}, "transfers": {"GBP": [{"from": "m:e3", "to": "m:e1", "amount": 1333}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
            {"name": "B7 guests match by name across bills",
             "bills": [
               {"id": "b7", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "guest", "name": "Sam"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 500}], "claims": [{"line": "c1", "person": "a2", "parts": 720720}]},
               {"id": "b8", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "guest", "name": "sam"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 300}], "claims": [{"line": "c1", "person": "a2", "parts": 720720}]}
             ],
             "settlements": [],
             "expected": {"nets": {"GBP": {"g:Sam": -800, "m:e1": 800}}, "transfers": {"GBP": [{"from": "g:Sam", "to": "m:e1", "amount": 800}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
            {"name": "B8 former members stay out of the transfers",
             "bills": [
               {"id": "b9", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "former"}, {"id": "a3", "kind": "member", "user": "e2"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 700}, {"id": "c2", "position": 1, "quantity": 1, "total": 300}], "claims": [{"line": "c1", "person": "a2", "parts": 720720}, {"line": "c2", "person": "a3", "parts": 720720}]}
             ],
             "settlements": [],
             "expected": {"nets": {"GBP": {"m:e1": 300, "m:e2": -300}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 300}]}, "former": {"GBP": {"m:e1": 700}}, "unclaimed": {}, "noPayer": 0}},
            {"name": "B9 a credit makes the payer owe",
             "bills": [
               {"id": "b1", "currency": "GBP", "mode": "one_paid", "payer": "a2", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 100}, {"id": "c2", "position": 1, "quantity": 1, "total": 1000}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}, {"line": "c2", "person": "a2", "parts": 720720}], "extras": {"discount": {"amount": 400, "split": "equal"}}}
             ],
             "settlements": [],
             "expected": {"nets": {"GBP": {"m:e1": 100, "m:e2": -100}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 100}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
            {"name": "B10 a guest who paid, part settled",
             "bills": [
               {"id": "ba", "currency": "EUR", "mode": "one_paid", "payer": "a2", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "guest", "name": "Émile"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 2500}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}]}
             ],
             "settlements": [{"id": "f2", "from": {"kind": "member", "user": "e1"}, "to": {"kind": "guest", "name": "émile"}, "amount": 1000, "currency": "EUR"}],
             "expected": {"nets": {"EUR": {"g:Émile": 1500, "m:e1": -1500}}, "transfers": {"EUR": [{"from": "m:e1", "to": "g:Émile", "amount": 1500}]}, "former": {}, "unclaimed": {}, "noPayer": 0}},
            {"name": "B11 a pending payment leaves the debt and is reported",
             "bills": [
               {"id": "b1", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
             ],
             "settlements": [{"id": "f3", "from": {"kind": "member", "user": "e2"}, "to": {"kind": "member", "user": "e1"}, "amount": 1334, "currency": "GBP", "status": "pending"}],
             "expected": {"nets": {"GBP": {"m:e1": 2667, "m:e2": -1334, "m:e3": -1333}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 1334}, {"from": "m:e3", "to": "m:e1", "amount": 1333}]}, "former": {}, "unclaimed": {}, "noPayer": 0, "pending": [{"from": "m:e2", "to": "m:e1", "amount": 1334, "currency": "GBP"}]}},
            {"name": "B12 once confirmed it settles",
             "bills": [
               {"id": "b1", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 1, "total": 4000}], "claims": [{"line": "c1", "person": "a1", "parts": 240240}, {"line": "c1", "person": "a2", "parts": 240240}, {"line": "c1", "person": "a3", "parts": 240240}]}
             ],
             "settlements": [{"id": "f3", "from": {"kind": "member", "user": "e2"}, "to": {"kind": "member", "user": "e1"}, "amount": 1334, "currency": "GBP", "status": "confirmed"}],
             "expected": {"nets": {"GBP": {"m:e1": 1333, "m:e3": -1333}}, "transfers": {"GBP": [{"from": "m:e3", "to": "m:e1", "amount": 1333}]}, "former": {}, "unclaimed": {}, "noPayer": 0, "pending": []}},
            {"name": "B13 pending payments add up per pair and currency; one to a guest is confirmed",
             "bills": [
               {"id": "b5", "currency": "GBP", "mode": "one_paid", "payer": "a1", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}], "lines": [{"id": "c1", "position": 0, "quantity": 2, "total": 2000}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}, {"line": "c1", "person": "a2", "parts": 720720}]},
               {"id": "b6", "currency": "EUR", "mode": "one_paid", "payer": "a2", "people": [{"id": "a1", "kind": "member", "user": "e1"}, {"id": "a2", "kind": "member", "user": "e2"}, {"id": "a3", "kind": "member", "user": "e3"}], "lines": [{"id": "c1", "position": 0, "quantity": 3, "total": 3000}], "claims": [{"line": "c1", "person": "a1", "parts": 720720}, {"line": "c1", "person": "a2", "parts": 720720}, {"line": "c1", "person": "a3", "parts": 720720}]}
             ],
             "settlements": [{"id": "f4", "from": {"kind": "member", "user": "e2"}, "to": {"kind": "member", "user": "e1"}, "amount": 400, "currency": "GBP", "status": "pending"}, {"id": "f5", "from": {"kind": "member", "user": "e2"}, "to": {"kind": "member", "user": "e1"}, "amount": 600, "currency": "GBP", "status": "pending"}, {"id": "f6", "from": {"kind": "member", "user": "e1"}, "to": {"kind": "member", "user": "e2"}, "amount": 1000, "currency": "EUR", "status": "pending"}, {"id": "f7", "from": {"kind": "member", "user": "e1"}, "to": {"kind": "guest", "name": "Émile"}, "amount": 500, "currency": "EUR", "status": "pending"}],
             "expected": {"nets": {"GBP": {"m:e1": 1000, "m:e2": -1000}, "EUR": {"g:Émile": -500, "m:e1": -500, "m:e2": 2000, "m:e3": -1000}}, "transfers": {"GBP": [{"from": "m:e2", "to": "m:e1", "amount": 1000}], "EUR": [{"from": "m:e3", "to": "m:e2", "amount": 1000}, {"from": "g:Émile", "to": "m:e2", "amount": 500}, {"from": "m:e1", "to": "m:e2", "amount": 500}]}, "former": {}, "unclaimed": {}, "noPayer": 0, "pending": [{"from": "m:e1", "to": "m:e2", "amount": 1000, "currency": "EUR"}, {"from": "m:e2", "to": "m:e1", "amount": 1000, "currency": "GBP"}]}}
          ],
          "simplify": [
            {"name": "S1 one creditor", "nets": {"m:e1": 30, "m:e2": -10, "m:e3": -20}, "transfers": [{"from": "m:e3", "to": "m:e1", "amount": 20}, {"from": "m:e2", "to": "m:e1", "amount": 10}]},
            {"name": "S2 greedy alone isn't minimal", "nets": {"m:e1": 3000, "m:e2": 4000, "m:e3": -3000, "m:e4": -2000, "m:e5": -2000}, "transfers": [{"from": "m:e3", "to": "m:e1", "amount": 3000}, {"from": "m:e4", "to": "m:e2", "amount": 2000}, {"from": "m:e5", "to": "m:e2", "amount": 2000}], "greedyAlone": [{"from": "m:e3", "to": "m:e2", "amount": 3000}, {"from": "m:e4", "to": "m:e1", "amount": 2000}, {"from": "m:e5", "to": "m:e1", "amount": 1000}, {"from": "m:e5", "to": "m:e2", "amount": 1000}]},
            {"name": "S3 equal pairs", "nets": {"m:e1": 1000, "m:e2": 1000, "m:e3": -1000, "m:e4": -1000}, "transfers": [{"from": "m:e3", "to": "m:e1", "amount": 1000}, {"from": "m:e4", "to": "m:e2", "amount": 1000}]},
            {"name": "S4 zero nets take no part", "nets": {"m:e2": 500, "m:e1": -500, "m:e3": 0}, "transfers": [{"from": "m:e1", "to": "m:e2", "amount": 500}]},
            {"name": "S5 seventeen parties use the greedy match", "nets": {"m:e1": 100, "m:e2": 200, "m:e3": 300, "m:e4": 400, "m:e5": 500, "m:e6": 600, "m:e7": 700, "m:e8": 800, "m:e9": -400, "m:e10": -400, "m:e11": -400, "m:e12": -400, "m:e13": -400, "m:e14": -400, "m:e15": -400, "m:e16": -400, "m:e17": -400}, "transfers": [{"from": "m:e9", "to": "m:e8", "amount": 400}, {"from": "m:e10", "to": "m:e7", "amount": 400}, {"from": "m:e11", "to": "m:e6", "amount": 400}, {"from": "m:e12", "to": "m:e5", "amount": 400}, {"from": "m:e13", "to": "m:e4", "amount": 400}, {"from": "m:e14", "to": "m:e8", "amount": 400}, {"from": "m:e15", "to": "m:e3", "amount": 300}, {"from": "m:e16", "to": "m:e7", "amount": 300}, {"from": "m:e17", "to": "m:e2", "amount": 200}, {"from": "m:e17", "to": "m:e6", "amount": 200}, {"from": "m:e15", "to": "m:e1", "amount": 100}, {"from": "m:e16", "to": "m:e5", "amount": 100}]},
            {"name": "S6 beyond the settlement cap", "nets": {"m:e1": 2500000000, "m:e2": -1500000000, "m:e3": -1000000000}, "transfers": [{"from": "m:e2", "to": "m:e1", "amount": 1500000000}, {"from": "m:e3", "to": "m:e1", "amount": 1000000000}]},
            {"name": "S7 the walk back keeps the smallest index", "nets": {"m:e1": 100, "m:e2": 100, "m:e3": 100, "m:e4": -100, "m:e5": -200}, "transfers": [{"from": "m:e4", "to": "m:e3", "amount": 100}, {"from": "m:e5", "to": "m:e1", "amount": 100}, {"from": "m:e5", "to": "m:e2", "amount": 100}]}
          ],
          "property": {"seedBase": "0xBA1A0000", "trials": 1000, "parties": 5868, "exactTransfers": 3900, "greedyTransfers": 4192, "trialsWhereExactBeatsGreedy": 250},
          "fx": {
            "date": "2026-11-12",
            "rates": {"AUD": "1.6246", "BRL": "6.2241", "CAD": "1.5789", "CHF": "0.9232", "CNY": "7.3891", "CZK": "24.379", "DKK": "7.4754", "GBP": "0.83595", "HKD": "8.6928", "HUF": "364.98", "IDR": "20225.76", "ILS": "3.5495", "INR": "104.2118", "ISK": "136.6", "JPY": "176.96", "KRW": "1478.32", "MXN": "20.7113", "MYR": "4.5194", "NOK": "10.563", "NZD": "1.9942", "PHP": "70.616", "PLN": "4.4088", "RON": "5.3473", "SEK": "11.0628", "SGD": "1.4249", "THB": "37.47", "TRY": "55.6906", "USD": "1.1081", "ZAR": "18.5219"},
            "conversions": [
              {"amount": 1000, "from": "EUR", "to": "GBP", "result": 836},
              {"amount": 2340, "from": "GBP", "to": "EUR", "result": 2799},
              {"amount": 2340, "from": "GBP", "to": "JPY", "result": 4953},
              {"amount": 150000, "from": "JPY", "to": "GBP", "result": 70859},
              {"amount": -1000, "from": "EUR", "to": "GBP", "result": -836},
              {"amount": 10000, "from": "EUR", "to": "GBP", "result": 8360},
              {"amount": -10000, "from": "EUR", "to": "GBP", "result": -8360},
              {"amount": 1, "from": "ISK", "to": "EUR", "result": 1},
              {"amount": 500, "from": "USD", "to": "GBP", "result": 377},
              {"amount": 12345, "from": "KWD", "to": "GBP", "result": null},
              {"amount": 2340, "from": "GBP", "to": "GBP", "result": 2340},
              {"amount": 0, "from": "EUR", "to": "GBP", "result": 0},
              {"amount": 1000000000, "from": "GBP", "to": "IDR", "result": 24194939888749},
              {"amount": 1000000000000, "from": "IDR", "to": "GBP", "result": 41330956}
            ]
          },
          "converted": [
            {"name": "X1 three currencies, I pay", "home": "GBP", "me": "m:e1", "other": "m:e2", "transfers": [{"from": "m:e1", "to": "m:e2", "amount": 2340, "currency": "GBP"}, {"from": "m:e1", "to": "m:e2", "amount": 1000, "currency": "EUR"}, {"from": "m:e2", "to": "m:e1", "amount": 500, "currency": "USD"}], "parts": {"GBP": 2340, "EUR": 836, "USD": -377}, "payer": "m:e1", "paid": 2799, "paidCurrency": "GBP"},
            {"name": "X2 they pay", "home": "GBP", "me": "m:e1", "other": "m:e2", "transfers": [{"from": "m:e2", "to": "m:e1", "amount": 2340, "currency": "GBP"}, {"from": "m:e1", "to": "m:e2", "amount": 1000, "currency": "EUR"}], "parts": {"GBP": -2340, "EUR": 836}, "payer": "m:e2", "paid": 1504, "paidCurrency": "GBP"},
            {"name": "X3 no rate", "home": "GBP", "me": "m:e1", "other": "m:e2", "transfers": [{"from": "m:e1", "to": "m:e2", "amount": 2340, "currency": "GBP"}, {"from": "m:e1", "to": "m:e2", "amount": 1000, "currency": "AED"}], "plan": null}
          ],
          "chunks": [
            {"amount": 2500000000, "rows": [1000000000, 1000000000, 500000000]},
            {"amount": 1000000000, "rows": [1000000000]},
            {"amount": 1, "rows": [1]},
            {"amount": 20000000000, "rowCount": 20, "each": 1000000000},
            {"amount": 20000000001, "rows": null}
          ],
          "paymentLinks": {
            "normalise": [
              {"provider": "monzo", "input": "  @Sam ", "handle": "sam"},
              {"provider": "monzo", "input": "https://monzo.me/SamSmith/10?d=x", "handle": "samsmith"},
              {"provider": "monzo", "input": "monzo.me/sam-smith", "handle": "sam-smith"},
              {"provider": "monzo", "input": "https://evil.example/sam", "handle": "invalid"},
              {"provider": "monzo", "input": "sam smith", "handle": "invalid"},
              {"provider": "monzo", "input": "s", "handle": "invalid"},
              {"provider": "monzo", "input": "-sam", "handle": "invalid"},
              {"provider": "monzo", "input": "", "handle": null},
              {"provider": "paypal", "input": "https://www.paypal.com/paypalme/JohnSmith", "handle": "johnsmith"},
              {"provider": "paypal", "input": "paypal.me/John_Smith", "handle": "invalid"},
              {"provider": "paypal", "input": "abcdefghijklmnopqrstu", "handle": "invalid"},
              {"provider": "revolut", "input": "https://revolut.me/@sam123", "handle": "sam123"},
              {"provider": "revolut", "input": "sa", "handle": "invalid"},
              {"provider": "revolut", "input": "sám", "handle": "invalid"}
            ],
            "urls": [
              {"provider": "monzo", "handle": "sam", "amount": 2340, "currency": "GBP", "url": "https://monzo.me/sam/23.40"},
              {"provider": "monzo", "handle": "sam", "amount": 5, "currency": "GBP", "url": "https://monzo.me/sam/0.05"},
              {"provider": "monzo", "handle": "sam", "amount": 2340, "currency": "EUR", "url": null},
              {"provider": "paypal", "handle": "johnsmith", "amount": 2340, "currency": "GBP", "url": "https://paypal.me/johnsmith/23.40GBP"},
              {"provider": "paypal", "handle": "johnsmith", "amount": 1500, "currency": "JPY", "url": "https://paypal.me/johnsmith/1500JPY"},
              {"provider": "paypal", "handle": "johnsmith", "amount": 12345, "currency": "KWD", "url": "https://paypal.me/johnsmith/12.345KWD"},
              {"provider": "paypal", "handle": "johnsmith", "amount": 1000000000, "currency": "GBP", "url": "https://paypal.me/johnsmith/10000000.00GBP"},
              {"provider": "revolut", "handle": "sam123", "amount": 2340, "currency": "GBP", "url": "https://revolut.me/sam123"}
            ],
            "amountText": [
              {"amount": 2340, "currency": "GBP", "text": "23.40"},
              {"amount": 1500, "currency": "JPY", "text": "1500"},
              {"amount": 12345, "currency": "KWD", "text": "12.345"},
              {"amount": 5, "currency": "GBP", "text": "0.05"}
            ]
          },
          "recurrence": {
            "dates": [
              {"anchor": "2026-01-31", "repeats": "monthly", "index": 0, "date": "2026-01-31"},
              {"anchor": "2026-01-31", "repeats": "monthly", "index": 1, "date": "2026-02-28"},
              {"anchor": "2026-01-31", "repeats": "monthly", "index": 2, "date": "2026-03-31"},
              {"anchor": "2026-01-31", "repeats": "monthly", "index": 3, "date": "2026-04-30"},
              {"anchor": "2026-01-31", "repeats": "monthly", "index": 12, "date": "2027-01-31"},
              {"anchor": "2026-01-31", "repeats": "monthly", "index": 13, "date": "2027-02-28"},
              {"anchor": "2028-01-31", "repeats": "monthly", "index": 1, "date": "2028-02-29"},
              {"anchor": "2026-08-30", "repeats": "monthly", "index": 6, "date": "2027-02-28"},
              {"anchor": "2027-02-28", "repeats": "monthly", "index": 1, "date": "2027-03-28"},
              {"anchor": "2026-11-02", "repeats": "weekly", "index": 3, "date": "2026-11-23"},
              {"anchor": "2026-12-28", "repeats": "biweekly", "index": 1, "date": "2027-01-11"}
            ],
            "due": [
              {"nextDue": "2026-12-01", "today": "2026-11-30", "due": false},
              {"nextDue": "2026-12-01", "today": "2026-12-01", "due": true},
              {"nextDue": "2026-12-01", "today": "2027-01-05", "due": true}
            ],
            "parts": [
              {"weights": [1, 1, 1], "parts": [240240, 240240, 240240]},
              {"weights": [40, 30, 30], "parts": [288288, 216216, 216216]},
              {"weights": [33, 33, 34], "parts": [237838, 237837, 245045]},
              {"weights": [2, 1, 1], "parts": [360360, 180180, 180180]},
              {"weights": [3, 1], "parts": [540540, 180180]},
              {"weights": [1], "parts": [720720]},
              {"weights": [1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1], "parts": [42396, 42396, 42396, 42396, 42396, 42395, 42395, 42395, 42395, 42395, 42395, 42395, 42395, 42395, 42395, 42395, 42395]}
            ]
          }
        }
        """
}
