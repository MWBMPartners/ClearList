package com.mwbm.clearlist.core.featureslogic

// The text of ios/ClearlistTests/IcsVectors.json, the canonical file (holiday plan M9b §2), each line indented by 8 spaces.
// :app's IcsVectorsSourcesTest fails when the two differ: edit the iOS file, then copy it here with that indent. A raw
// string, not a test resource, so the vectors reach ART through :compat:device as they are (as TravelVectors.kt).

/** The calendar export cases iOS's TripCalendarTests read (IcsVectors.json), for [TripCalendarTest]. */
internal object IcsVectors {
    const val JSON: String =
        """
        {
         "about": "Calendar export (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md section 2). Read by ClearlistTests/TripCalendarTests.swift; Android's TripCalendarTest must give the same bytes. Every case: the trip's value snapshot (nodes with their resolved zone, plans), the export instant, and the expected .ics text (CRLF line ends) or null when nothing is exported. A node's zone null means the device zone (deviceZone), as TripTree.zone resolves a trip with no place. title is the root's name; the day-scope calendar name and file name add the day number. Times are ISO Z strings. The expected files were produced by an independent reference script that applies the section 2.3 rules, and the four normative cases were checked against the design text.",
         "cases": [
          {
           "name": "london-day",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "Europe/London",
           "title": "London weekend",
           "scope": {
            "kind": "day",
            "node": "aaaaaaaa-0000-4000-8000-000000000001",
            "day": "2026-06-02"
           },
           "trip": {
            "nodes": [
             {
              "id": "aaaaaaaa-0000-4000-8000-000000000001",
              "parent": null,
              "name": "London weekend",
              "zone": "Europe/London",
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-03",
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "11111111-1111-4111-8111-111111111111",
              "node": "aaaaaaaa-0000-4000-8000-000000000001",
              "name": "British Museum",
              "dayDate": "2026-06-02",
              "startAt": "2026-06-02T09:30:00Z",
              "endAt": "2026-06-02T11:00:00Z",
              "durationMinutes": null,
              "place": {
               "name": "British Museum",
               "address": "Great Russell St, London WC1B 3DG, United Kingdom",
               "lat": 51.519413,
               "lng": -0.126957
              },
              "bookingRef": "ABC123",
              "costMinor": 2400,
              "currency": "GBP",
              "notes": "Bring tickets; arrive early, please",
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             },
             {
              "id": "22222222-2222-4222-8222-222222222222",
              "node": "aaaaaaaa-0000-4000-8000-000000000001",
              "name": "Buy an Oyster card",
              "dayDate": "2026-06-02",
              "startAt": null,
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             },
             {
              "id": "33333333-3333-4333-8333-333333333333",
              "node": "aaaaaaaa-0000-4000-8000-000000000001",
              "name": "Kew Gardens",
              "dayDate": null,
              "startAt": "2026-06-02T12:00:00Z",
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             },
             {
              "id": "44444444-4444-4444-8444-444444444444",
              "node": "aaaaaaaa-0000-4000-8000-000000000001",
              "name": "Shard",
              "dayDate": "2026-06-02",
              "startAt": "2026-06-02T14:00:00Z",
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": true,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "London weekend - Day 2.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:London weekend · Day 2\r\nBEGIN:VTIMEZONE\r\nTZID:Europe/London\r\nBEGIN:DAYLIGHT\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0100\r\nEND:DAYLIGHT\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:22222222-2222-4222-8222-222222222222\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20260602\r\nDTEND;VALUE=DATE:20260603\r\nSUMMARY:Buy an Oyster card\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:11111111-1111-4111-8111-111111111111\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Europe/London:20260602T103000\r\nDTEND;TZID=Europe/London:20260602T120000\r\nSUMMARY:British Museum\r\nLOCATION:British Museum\\, Great Russell St\\, London WC1B 3DG\\, United Kingd\r\n om\r\nGEO:51.519413;-0.126957\r\nDESCRIPTION:Booking reference: ABC123\\nCost: 24.00 GBP\\nBring tickets\\; arr\r\n ive early\\, please\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "two-zones-fall-back",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "Europe/London",
           "title": "Autumn trip",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "bbbbbbbb-0000-4000-8000-000000000001",
              "parent": null,
              "name": "Autumn trip",
              "zone": null,
              "firstDay": "2026-10-24",
              "lastDay": "2026-10-29",
              "place": null,
              "order": 0
             },
             {
              "id": "bbbbbbbb-0000-4000-8000-000000000002",
              "parent": "bbbbbbbb-0000-4000-8000-000000000001",
              "name": "London",
              "zone": "Europe/London",
              "firstDay": "2026-10-24",
              "lastDay": "2026-10-26",
              "place": {
               "name": "London",
               "address": null,
               "lat": 51.507351,
               "lng": -0.127758
              },
              "order": 0
             },
             {
              "id": "bbbbbbbb-0000-4000-8000-000000000003",
              "parent": "bbbbbbbb-0000-4000-8000-000000000001",
              "name": "Tokyo",
              "zone": "Asia/Tokyo",
              "firstDay": "2026-10-27",
              "lastDay": "2026-10-29",
              "place": {
               "name": "Tokyo",
               "address": "Japan",
               "lat": 35.676191,
               "lng": 139.650311
              },
              "order": 1
             }
            ],
            "plans": [
             {
              "id": "55555555-5555-4555-8555-555555555555",
              "node": "bbbbbbbb-0000-4000-8000-000000000002",
              "name": "Dinner at Dishoom",
              "dayDate": "2026-10-24",
              "startAt": "2026-10-24T18:00:00Z",
              "endAt": null,
              "durationMinutes": 90,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             },
             {
              "id": "66666666-6666-4666-8666-666666666666",
              "node": "bbbbbbbb-0000-4000-8000-000000000002",
              "name": "Tower of London",
              "dayDate": "2026-10-25",
              "startAt": "2026-10-25T10:00:00Z",
              "endAt": "2026-10-25T12:30:00Z",
              "durationMinutes": null,
              "place": null,
              "bookingRef": "TOL-77",
              "costMinor": 3480,
              "currency": "GBP",
              "notes": null,
              "link": "https://www.hrp.org.uk/tower-of-london/",
              "crossedOut": false,
              "sortOrder": 0
             },
             {
              "id": "77777777-7777-4777-8777-777777777777",
              "node": "bbbbbbbb-0000-4000-8000-000000000003",
              "name": "東京スカイツリー展望デッキと天望回廊のセットチケット（当日券）",
              "dayDate": "2026-10-28",
              "startAt": "2026-10-28T01:00:00Z",
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": 3500,
              "currency": "JPY",
              "notes": "Line 1\nLine 2 🗼",
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Autumn trip.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Autumn trip\r\nBEGIN:VTIMEZONE\r\nTZID:Asia/Tokyo\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0900\r\nTZOFFSETTO:+0900\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\nBEGIN:VTIMEZONE\r\nTZID:Europe/London\r\nBEGIN:DAYLIGHT\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0100\r\nEND:DAYLIGHT\r\nBEGIN:STANDARD\r\nDTSTART:20261025T020000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0000\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:bbbbbbbb-0000-4000-8000-000000000002\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20261024\r\nDTEND;VALUE=DATE:20261027\r\nSUMMARY:London\r\nLOCATION:London\r\nGEO:51.507351;-0.127758\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:bbbbbbbb-0000-4000-8000-000000000003\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20261027\r\nDTEND;VALUE=DATE:20261030\r\nSUMMARY:Tokyo\r\nLOCATION:Tokyo\\, Japan\r\nGEO:35.676191;139.650311\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:55555555-5555-4555-8555-555555555555\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Europe/London:20261024T190000\r\nDTEND;TZID=Europe/London:20261024T203000\r\nSUMMARY:Dinner at Dishoom\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:66666666-6666-4666-8666-666666666666\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Europe/London:20261025T100000\r\nDTEND;TZID=Europe/London:20261025T123000\r\nSUMMARY:Tower of London\r\nDESCRIPTION:Booking reference: TOL-77\\nCost: 34.80 GBP\\nhttps://www.hrp.org\r\n .uk/tower-of-london/\r\nURL:https://www.hrp.org.uk/tower-of-london/\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:77777777-7777-4777-8777-777777777777\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Asia/Tokyo:20261028T100000\r\nSUMMARY:東京スカイツリー展望デッキと天望回廊のセット\r\n チケット（当日券）\r\nDESCRIPTION:Cost: 3500 JPY\\nLine 1\\nLine 2 🗼\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "lord-howe-half-hour",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "Australia/Lord_Howe",
           "title": "Lord Howe: \"island\" week",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "cccccccc-0000-4000-8000-000000000001",
              "parent": null,
              "name": "Lord Howe: \"island\" week",
              "zone": null,
              "firstDay": "2026-10-03",
              "lastDay": "2026-10-05",
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "88888888-8888-4888-8888-888888888888",
              "node": "cccccccc-0000-4000-8000-000000000001",
              "name": "Snorkel\\dive, Ned's Beach",
              "dayDate": "2026-10-04",
              "startAt": "2026-10-04T00:00:00Z",
              "endAt": null,
              "durationMinutes": 120,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Lord Howe- -island- week.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Lord Howe: \"island\" week\r\nBEGIN:VTIMEZONE\r\nTZID:Australia/Lord_Howe\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+1030\r\nTZOFFSETTO:+1030\r\nEND:STANDARD\r\nBEGIN:DAYLIGHT\r\nDTSTART:20261004T020000\r\nTZOFFSETFROM:+1030\r\nTZOFFSETTO:+1100\r\nEND:DAYLIGHT\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:cccccccc-0000-4000-8000-000000000001\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20261003\r\nDTEND;VALUE=DATE:20261006\r\nSUMMARY:Lord Howe: \"island\" week\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:88888888-8888-4888-8888-888888888888\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Australia/Lord_Howe:20261004T110000\r\nDTEND;TZID=Australia/Lord_Howe:20261004T130000\r\nSUMMARY:Snorkel\\\\dive\\, Ned's Beach\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "utc-device",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "Lord Howe: \"island\" week",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "cccccccc-0000-4000-8000-000000000001",
              "parent": null,
              "name": "Lord Howe: \"island\" week",
              "zone": null,
              "firstDay": "2026-10-03",
              "lastDay": "2026-10-05",
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "88888888-8888-4888-8888-888888888888",
              "node": "cccccccc-0000-4000-8000-000000000001",
              "name": "Snorkel\\dive, Ned's Beach",
              "dayDate": "2026-10-04",
              "startAt": "2026-10-04T00:00:00Z",
              "endAt": null,
              "durationMinutes": 120,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Lord Howe- -island- week.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Lord Howe: \"island\" week\r\nBEGIN:VEVENT\r\nUID:cccccccc-0000-4000-8000-000000000001\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20261003\r\nDTEND;VALUE=DATE:20261006\r\nSUMMARY:Lord Howe: \"island\" week\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:88888888-8888-4888-8888-888888888888\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART:20261004T000000Z\r\nDTEND:20261004T020000Z\r\nSUMMARY:Snorkel\\\\dive\\, Ned's Beach\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "empty",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "Empty trip",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000001",
              "parent": null,
              "name": "Empty trip",
              "zone": null,
              "firstDay": null,
              "lastDay": null,
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "99999999-9999-4999-8999-999999999999",
              "node": "dddddddd-0000-4000-8000-000000000001",
              "name": "An idea",
              "dayDate": null,
              "startAt": "2026-06-02T12:00:00Z",
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             },
             {
              "id": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
              "node": "dddddddd-0000-4000-8000-000000000001",
              "name": "Crossed",
              "dayDate": "2026-06-02",
              "startAt": "2026-06-02T12:00:00Z",
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": true,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Empty trip.ics",
           "ics": null
          },
          {
           "name": "zero-length",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "Europe/London",
           "title": "Zero",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000002",
              "parent": null,
              "name": "Zero",
              "zone": "Europe/London",
              "firstDay": null,
              "lastDay": null,
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
              "node": "dddddddd-0000-4000-8000-000000000002",
              "name": "Quick call",
              "dayDate": "2026-06-02",
              "startAt": "2026-06-02T09:00:00Z",
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Zero.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Zero\r\nBEGIN:VTIMEZONE\r\nTZID:Europe/London\r\nBEGIN:DAYLIGHT\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0100\r\nEND:DAYLIGHT\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Europe/London:20260602T100000\r\nSUMMARY:Quick call\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "overnight",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "Europe/London",
           "title": "Overnight",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000003",
              "parent": null,
              "name": "Overnight",
              "zone": "Europe/London",
              "firstDay": null,
              "lastDay": null,
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "cccccccc-cccc-4ccc-8ccc-cccccccccccc",
              "node": "dddddddd-0000-4000-8000-000000000003",
              "name": "Late show",
              "dayDate": "2026-06-02",
              "startAt": "2026-06-02T22:00:00Z",
              "endAt": "2026-06-03T01:30:00Z",
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Overnight.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Overnight\r\nBEGIN:VTIMEZONE\r\nTZID:Europe/London\r\nBEGIN:DAYLIGHT\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0100\r\nEND:DAYLIGHT\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:cccccccc-cccc-4ccc-8ccc-cccccccccccc\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Europe/London:20260602T230000\r\nDTEND;TZID=Europe/London:20260603T023000\r\nSUMMARY:Late show\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "kwd-cost",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "Asia/Kuwait",
           "title": "Kuwait",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000004",
              "parent": null,
              "name": "Kuwait",
              "zone": "Asia/Kuwait",
              "firstDay": null,
              "lastDay": null,
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "dddddddd-dddd-4ddd-8ddd-dddddddddddd",
              "node": "dddddddd-0000-4000-8000-000000000004",
              "name": "Souk tour",
              "dayDate": "2026-06-02",
              "startAt": "2026-06-02T06:00:00Z",
              "endAt": null,
              "durationMinutes": 60,
              "place": null,
              "bookingRef": null,
              "costMinor": 12346,
              "currency": "KWD",
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             },
             {
              "id": "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee",
              "node": "dddddddd-0000-4000-8000-000000000004",
              "name": "Refund",
              "dayDate": "2026-06-02",
              "startAt": null,
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": -500,
              "currency": "KWD",
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 1
             }
            ]
           },
           "fileName": "Kuwait.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Kuwait\r\nBEGIN:VTIMEZONE\r\nTZID:Asia/Kuwait\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0300\r\nTZOFFSETTO:+0300\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20260602\r\nDTEND;VALUE=DATE:20260603\r\nSUMMARY:Refund\r\nDESCRIPTION:Cost: -0.500 KWD\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:dddddddd-dddd-4ddd-8ddd-dddddddddddd\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Asia/Kuwait:20260602T090000\r\nDTEND;TZID=Asia/Kuwait:20260602T100000\r\nSUMMARY:Souk tour\r\nDESCRIPTION:Cost: 12.346 KWD\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "fold-exactly-75",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "Fold",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000005",
              "parent": null,
              "name": "Fold",
              "zone": "UTC",
              "firstDay": null,
              "lastDay": null,
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "ffffffff-ffff-4fff-8fff-ffffffffffff",
              "node": "dddddddd-0000-4000-8000-000000000005",
              "name": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
              "dayDate": "2026-06-02",
              "startAt": null,
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Fold.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Fold\r\nBEGIN:VEVENT\r\nUID:ffffffff-ffff-4fff-8fff-ffffffffffff\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20260602\r\nDTEND;VALUE=DATE:20260603\r\nSUMMARY:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "fold-76",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "Fold",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000006",
              "parent": null,
              "name": "Fold",
              "zone": "UTC",
              "firstDay": null,
              "lastDay": null,
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "ffffffff-ffff-4fff-8fff-ffffffffffff",
              "node": "dddddddd-0000-4000-8000-000000000006",
              "name": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
              "dayDate": "2026-06-02",
              "startAt": null,
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Fold.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Fold\r\nBEGIN:VEVENT\r\nUID:ffffffff-ffff-4fff-8fff-ffffffffffff\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20260602\r\nDTEND;VALUE=DATE:20260603\r\nSUMMARY:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\r\n a\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "fold-emoji-boundary",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "Fold",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000007",
              "parent": null,
              "name": "Fold",
              "zone": "UTC",
              "firstDay": null,
              "lastDay": null,
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "ffffffff-ffff-4fff-8fff-ffffffffffff",
              "node": "dddddddd-0000-4000-8000-000000000007",
              "name": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa🗼🗼🗼",
              "dayDate": "2026-06-02",
              "startAt": null,
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Fold.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Fold\r\nBEGIN:VEVENT\r\nUID:ffffffff-ffff-4fff-8fff-ffffffffffff\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20260602\r\nDTEND;VALUE=DATE:20260603\r\nSUMMARY:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\r\n 🗼🗼🗼\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "control-chars",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "Controls",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000008",
              "parent": null,
              "name": "Controls",
              "zone": "UTC",
              "firstDay": null,
              "lastDay": null,
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "ffffffff-ffff-4fff-8fff-ffffffffffff",
              "node": "dddddddd-0000-4000-8000-000000000008",
              "name": "Tab\there\u0007bellend",
              "dayDate": "2026-06-02",
              "startAt": null,
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": "line1\r\nline2\rline3;a,b\\c\u000bz",
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Controls.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Controls\r\nBEGIN:VEVENT\r\nUID:ffffffff-ffff-4fff-8fff-ffffffffffff\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20260602\r\nDTEND;VALUE=DATE:20260603\r\nSUMMARY:Tab herebellend\r\nDESCRIPTION:line1\\nline2\\nline3\\;a\\,b\\\\cz\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "file-name",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "a/b:c*?",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000009",
              "parent": null,
              "name": "a/b:c*?",
              "zone": "UTC",
              "firstDay": null,
              "lastDay": null,
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "ffffffff-ffff-4fff-8fff-ffffffffffff",
              "node": "dddddddd-0000-4000-8000-000000000009",
              "name": "x",
              "dayDate": "2026-06-02",
              "startAt": null,
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "a-b-c--.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:a/b:c*?\r\nBEGIN:VEVENT\r\nUID:ffffffff-ffff-4fff-8fff-ffffffffffff\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20260602\r\nDTEND;VALUE=DATE:20260603\r\nSUMMARY:x\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "london-both-transitions",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "Long trip",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000010",
              "parent": null,
              "name": "Long trip",
              "zone": "Europe/London",
              "firstDay": "2026-03-20",
              "lastDay": "2026-11-05",
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "11111111-1111-4111-8111-111111111111",
              "node": "dddddddd-0000-4000-8000-000000000010",
              "name": "First",
              "dayDate": "2026-03-20",
              "startAt": "2026-03-20T12:00:00Z",
              "endAt": null,
              "durationMinutes": 60,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             },
             {
              "id": "22222222-2222-4222-8222-222222222222",
              "node": "dddddddd-0000-4000-8000-000000000010",
              "name": "Last",
              "dayDate": "2026-11-05",
              "startAt": "2026-11-05T12:00:00Z",
              "endAt": null,
              "durationMinutes": 60,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Long trip.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Long trip\r\nBEGIN:VTIMEZONE\r\nTZID:Europe/London\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0000\r\nTZOFFSETTO:+0000\r\nEND:STANDARD\r\nBEGIN:DAYLIGHT\r\nDTSTART:20260329T010000\r\nTZOFFSETFROM:+0000\r\nTZOFFSETTO:+0100\r\nEND:DAYLIGHT\r\nBEGIN:STANDARD\r\nDTSTART:20261025T020000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0000\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:dddddddd-0000-4000-8000-000000000010\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20260320\r\nDTEND;VALUE=DATE:20261106\r\nSUMMARY:Long trip\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:11111111-1111-4111-8111-111111111111\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Europe/London:20260320T120000\r\nDTEND;TZID=Europe/London:20260320T130000\r\nSUMMARY:First\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:22222222-2222-4222-8222-222222222222\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Europe/London:20261105T120000\r\nDTEND;TZID=Europe/London:20261105T130000\r\nSUMMARY:Last\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "dublin-both-transitions",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "Long trip",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000011",
              "parent": null,
              "name": "Long trip",
              "zone": "Europe/Dublin",
              "firstDay": "2026-03-20",
              "lastDay": "2026-11-05",
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "11111111-1111-4111-8111-111111111111",
              "node": "dddddddd-0000-4000-8000-000000000011",
              "name": "First",
              "dayDate": "2026-03-20",
              "startAt": "2026-03-20T12:00:00Z",
              "endAt": null,
              "durationMinutes": 60,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             },
             {
              "id": "22222222-2222-4222-8222-222222222222",
              "node": "dddddddd-0000-4000-8000-000000000011",
              "name": "Last",
              "dayDate": "2026-11-05",
              "startAt": "2026-11-05T12:00:00Z",
              "endAt": null,
              "durationMinutes": 60,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Long trip.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Long trip\r\nBEGIN:VTIMEZONE\r\nTZID:Europe/Dublin\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0000\r\nTZOFFSETTO:+0000\r\nEND:STANDARD\r\nBEGIN:DAYLIGHT\r\nDTSTART:20260329T010000\r\nTZOFFSETFROM:+0000\r\nTZOFFSETTO:+0100\r\nEND:DAYLIGHT\r\nBEGIN:STANDARD\r\nDTSTART:20261025T020000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0000\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:dddddddd-0000-4000-8000-000000000011\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20260320\r\nDTEND;VALUE=DATE:20261106\r\nSUMMARY:Long trip\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:11111111-1111-4111-8111-111111111111\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Europe/Dublin:20260320T120000\r\nDTEND;TZID=Europe/Dublin:20260320T130000\r\nSUMMARY:First\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:22222222-2222-4222-8222-222222222222\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Europe/Dublin:20261105T120000\r\nDTEND;TZID=Europe/Dublin:20261105T130000\r\nSUMMARY:Last\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "new-york-fall-back",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "Long trip",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000012",
              "parent": null,
              "name": "Long trip",
              "zone": "America/New_York",
              "firstDay": "2026-10-30",
              "lastDay": "2026-11-03",
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "11111111-1111-4111-8111-111111111111",
              "node": "dddddddd-0000-4000-8000-000000000012",
              "name": "First",
              "dayDate": "2026-10-30",
              "startAt": "2026-10-30T12:00:00Z",
              "endAt": null,
              "durationMinutes": 60,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             },
             {
              "id": "22222222-2222-4222-8222-222222222222",
              "node": "dddddddd-0000-4000-8000-000000000012",
              "name": "Last",
              "dayDate": "2026-11-03",
              "startAt": "2026-11-03T12:00:00Z",
              "endAt": null,
              "durationMinutes": 60,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Long trip.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Long trip\r\nBEGIN:VTIMEZONE\r\nTZID:America/New_York\r\nBEGIN:DAYLIGHT\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:-0400\r\nTZOFFSETTO:-0400\r\nEND:DAYLIGHT\r\nBEGIN:STANDARD\r\nDTSTART:20261101T020000\r\nTZOFFSETFROM:-0400\r\nTZOFFSETTO:-0500\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:dddddddd-0000-4000-8000-000000000012\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20261030\r\nDTEND;VALUE=DATE:20261104\r\nSUMMARY:Long trip\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:11111111-1111-4111-8111-111111111111\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=America/New_York:20261030T080000\r\nDTEND;TZID=America/New_York:20261030T090000\r\nSUMMARY:First\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:22222222-2222-4222-8222-222222222222\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=America/New_York:20261103T070000\r\nDTEND;TZID=America/New_York:20261103T080000\r\nSUMMARY:Last\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "fixed-offset-writes-utc",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "GMT+0900",
           "title": "Fixed",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000013",
              "parent": null,
              "name": "Fixed",
              "zone": "GMT+0900",
              "firstDay": null,
              "lastDay": null,
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "11111111-1111-4111-8111-111111111111",
              "node": "dddddddd-0000-4000-8000-000000000013",
              "name": "Offset",
              "dayDate": "2026-06-02",
              "startAt": "2026-06-02T01:00:00Z",
              "endAt": null,
              "durationMinutes": 30,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Fixed.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Fixed\r\nBEGIN:VEVENT\r\nUID:11111111-1111-4111-8111-111111111111\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART:20260602T010000Z\r\nDTEND:20260602T013000Z\r\nSUMMARY:Offset\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "etc-gmt-minus-3",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "Etc",
           "scope": {
            "kind": "trip"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000014",
              "parent": null,
              "name": "Etc",
              "zone": "Etc/GMT-3",
              "firstDay": null,
              "lastDay": null,
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "11111111-1111-4111-8111-111111111111",
              "node": "dddddddd-0000-4000-8000-000000000014",
              "name": "Fixed",
              "dayDate": "2026-06-02",
              "startAt": "2026-06-02T01:00:00Z",
              "endAt": null,
              "durationMinutes": 30,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Etc.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Etc\r\nBEGIN:VTIMEZONE\r\nTZID:Etc/GMT-3\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0300\r\nTZOFFSETTO:+0300\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:11111111-1111-4111-8111-111111111111\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Etc/GMT-3:20260602T040000\r\nDTEND;TZID=Etc/GMT-3:20260602T043000\r\nSUMMARY:Fixed\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          },
          {
           "name": "day-scope-zones-and-order",
           "exportedAt": "2026-11-12T10:00:00Z",
           "deviceZone": "UTC",
           "title": "Day order",
           "scope": {
            "kind": "day",
            "node": "dddddddd-0000-4000-8000-000000000015",
            "day": "2026-06-02"
           },
           "trip": {
            "nodes": [
             {
              "id": "dddddddd-0000-4000-8000-000000000015",
              "parent": null,
              "name": "Day order",
              "zone": "Asia/Tokyo",
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-02",
              "place": null,
              "order": 0
             }
            ],
            "plans": [
             {
              "id": "11111111-1111-4111-8111-111111111111",
              "node": "dddddddd-0000-4000-8000-000000000015",
              "name": "Later",
              "dayDate": "2026-06-02",
              "startAt": "2026-06-02T08:00:00Z",
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             },
             {
              "id": "22222222-2222-4222-8222-222222222222",
              "node": "dddddddd-0000-4000-8000-000000000015",
              "name": "Earlier",
              "dayDate": "2026-06-02",
              "startAt": "2026-06-02T01:00:00Z",
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 5
             },
             {
              "id": "33333333-3333-4333-8333-333333333333",
              "node": "dddddddd-0000-4000-8000-000000000015",
              "name": "Same time b",
              "dayDate": "2026-06-02",
              "startAt": "2026-06-02T01:00:00Z",
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 7
             },
             {
              "id": "44444444-4444-4444-8444-444444444444",
              "node": "dddddddd-0000-4000-8000-000000000015",
              "name": "Untimed b",
              "dayDate": "2026-06-02",
              "startAt": null,
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 2
             },
             {
              "id": "55555555-5555-4555-8555-555555555555",
              "node": "dddddddd-0000-4000-8000-000000000015",
              "name": "Untimed a",
              "dayDate": "2026-06-02",
              "startAt": null,
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 1
             },
             {
              "id": "66666666-6666-4666-8666-666666666666",
              "node": "dddddddd-0000-4000-8000-000000000015",
              "name": "Other day",
              "dayDate": "2026-06-01",
              "startAt": "2026-06-01T01:00:00Z",
              "endAt": null,
              "durationMinutes": null,
              "place": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "link": null,
              "crossedOut": false,
              "sortOrder": 0
             }
            ]
           },
           "fileName": "Day order - Day 2.ics",
           "ics": "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//ClearList//Trip Calendar 1//EN\r\nCALSCALE:GREGORIAN\r\nMETHOD:PUBLISH\r\nX-WR-CALNAME:Day order · Day 2\r\nBEGIN:VTIMEZONE\r\nTZID:Asia/Tokyo\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0900\r\nTZOFFSETTO:+0900\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nUID:55555555-5555-4555-8555-555555555555\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20260602\r\nDTEND;VALUE=DATE:20260603\r\nSUMMARY:Untimed a\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:44444444-4444-4444-8444-444444444444\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;VALUE=DATE:20260602\r\nDTEND;VALUE=DATE:20260603\r\nSUMMARY:Untimed b\r\nTRANSP:TRANSPARENT\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:22222222-2222-4222-8222-222222222222\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Asia/Tokyo:20260602T100000\r\nSUMMARY:Earlier\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:33333333-3333-4333-8333-333333333333\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Asia/Tokyo:20260602T100000\r\nSUMMARY:Same time b\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:11111111-1111-4111-8111-111111111111\r\nDTSTAMP:20261112T100000Z\r\nSEQUENCE:454200\r\nDTSTART;TZID=Asia/Tokyo:20260602T170000\r\nSUMMARY:Later\r\nTRANSP:OPAQUE\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
          }
         ]
        }
        """
}
