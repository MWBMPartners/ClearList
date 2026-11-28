package com.mwbm.clearlist.core.featureslogic

// The text of ios/ClearlistTests/BookingVectors.json, the canonical file (holiday plan M9b §1), each line indented by 8
// spaces and split into PART_1..PART_n at line boundaries (a JVM string constant holds at most 65,535 bytes). :app's
// BookingVectorsSourcesTest fails when the parts joined differ from the iOS file: edit the iOS file, then copy it here.
// A raw string, not a test resource, so the vectors reach ART through :compat:device as they are (as TravelVectors.kt).

/** The booking mapping cases iOS's BookingImportTests read (BookingVectors.json), for [BookingImportTest]. */
internal object BookingVectors {
    const val PART_1: String =
        """
        {
         "about": "Booking import (holiday plan M9b §1.3, §1.8-1.10). Read by ClearlistTests/BookingImportTests.swift; Android's BookingImportTest must give the same answers. prepare: input and output are a string or a list of [text, count] pairs (repeat text count times); lengths are UTF-16 units and cuts fall on grapheme boundaries. Cases: entries are the server's reply entries; resolved maps a place query to a Place (null or missing means it did not resolve); trip.nodes are in TripTree.tree order (order), zone is the node's own zone; access mirrors access.canEdit/canShape; accept (optional) switches proposals off (stops: null means all); instants are ISO 8601 UTC; draft.place is the resolved place's name; flags are sorted. Drafts are in sort order.",
         "prepare": [
          {
           "name": "line breaks",
           "input": "a\r\nb\rc\nd",
           "output": "a\nb\nc\nd",
           "wasCut": false
          },
          {
           "name": "spaces, hidden characters and blank lines",
           "input": "  Hello\t\tworld  \n\n\n\n  next ​line‮\n",
           "output": "Hello world\n\nnext line",
           "wasCut": false
          },
          {
           "name": "joiners stay",
           "input": "a‍b‌c",
           "output": "a‍b‌c",
           "wasCut": false
          },
          {
           "name": "soft hyphen, C1, tags, bell, BOM",
           "input": "A­BC󠁁D\u0007E﻿FG",
           "output": "ABCDEFG",
           "wasCut": false
          },
          {
           "name": "ends are trimmed",
           "input": "\n\n  x  \n\n",
           "output": "x",
           "wasCut": false
          },
          {
           "name": "a line of spaces is an empty line",
           "input": "a\n   \nb\n \n \nc",
           "output": "a\n\nb\n\nc",
           "wasCut": false
          },
          {
           "name": "no-break spaces are text",
           "input": "a  b",
           "output": "a  b",
           "wasCut": false
          },
          {
           "name": "only hidden text",
           "input": "​‮﻿",
           "output": "",
           "wasCut": false
          },
          {
           "name": "exactly 20000 units",
           "input": [
            [
             "a",
             20000
            ]
           ],
           "output": [
            [
             "a",
             20000
            ]
           ],
           "wasCut": false
          },
          {
           "name": "cut before a grapheme that would cross 20000",
           "input": [
            [
             "a",
             19999
            ],
            [
             "👍🏽",
             1
            ],
            [
             "b",
             1
            ]
           ],
           "output": [
            [
             "a",
             19999
            ]
           ],
           "wasCut": true
          },
          {
           "name": "a surrogate pair that fits ends the text",
           "input": [
            [
             "a",
             19998
            ],
            [
             "😀",
             1
            ],
            [
             "b",
             1
            ]
           ],
           "output": [
            [
             "a",
             19998
            ],
            [
             "😀",
             1
            ]
           ],
           "wasCut": true
          },
          {
           "name": "CJK cut",
           "input": [
            [
             "中",
             20001
            ]
           ],
           "output": [
            [
             "中",
             20000
            ]
           ],
           "wasCut": true
          }
         ],
         "placeQuery": [
          {
           "name": "flight with a code",
           "kind": "flight",
           "place": {
            "name": "London Heathrow Terminal 5",
            "address": null,
            "city": "London",
            "country": "United Kingdom",
            "code": "LHR",
            "timeZone": null
           },
           "expect": "LHR airport"
          },
          {
           "name": "flight without a code",
           "kind": "flight",
           "place": {
            "name": "London Heathrow Terminal 5",
            "address": null,
            "city": "London",
            "country": "United Kingdom",
            "code": null,
            "timeZone": null
           },
           "expect": "London Heathrow Terminal 5, United Kingdom"
          },
          {
           "name": "a train ignores the code",
           "kind": "train",
           "place": {
            "name": "Paris Gare du Nord",
            "address": null,
            "city": "Paris",
            "country": "France",
            "code": "FRPNO",
            "timeZone": null
           },
           "expect": "Paris Gare du Nord, France"
          },
          {
           "name": "an address replaces city and country",
           "kind": "hotel",
           "place": {
            "name": "The Standard",
            "address": "848 Washington St",
            "city": "New York",
            "country": "United States",
            "code": null,
            "timeZone": null
           },
           "expect": "The Standard, 848 Washington St"
          },
          {
           "name": "city and country",
           "kind": "hotel",
           "place": {
            "name": "The Standard, High Line",
            "address": null,
            "city": "New York",
            "country": "United States",
            "code": null,
            "timeZone": null
           },
           "expect": "The Standard, High Line, New York, United States"
          },
          {
           "name": "contained parts drop, ignoring case",
           "kind": "hotel",
           "place": {
            "name": "HOTEL PARIS",
            "address": null,
            "city": "paris",
            "country": "France",
            "code": null,
            "timeZone": null
           },
           "expect": "HOTEL PARIS, France"
          },
          {
           "name": "name only",
           "kind": "event",
           "place": {
            "name": "Old Town",
            "address": null,
            "city": null,
            "country": null,
            "code": null,
            "timeZone": null
           },
           "expect": "Old Town"
          },
          {
           "name": "cut to 100 scalars",
           "kind": "event",
           "place": {
            "name": "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx",
            "address": null,
            "city": null,
            "country": null,
            "code": null,
            "timeZone": null
           },
           "expect": "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"
          },
          {
           "name": "no place",
           "kind": "event",
           "place": null,
           "expect": null
          }
         ],
         "cityQuery": [
          {
           "place": {
            "name": null,
            "address": null,
            "city": "Lisbon",
            "country": "Portugal",
            "code": null,
            "timeZone": null
           },
           "expect": "Lisbon, Portugal"
          },
          {
           "place": {
            "name": null,
            "address": null,
            "city": "Lisbon",
            "country": null,
            "code": null,
            "timeZone": null
           },
           "expect": "Lisbon"
          },
          {
           "place": {
            "name": "Somewhere",
            "address": null,
            "city": null,
            "country": "Portugal",
            "code": null,
            "timeZone": null
           },
           "expect": null
          },
          {
           "place": null,
           "expect": null
          }
         ],
         "zoneCity": [
          [
           "America/New_York",
           "New York"
          ],
          [
           "Asia/Kolkata",
           "Kolkata"
          ],
          [
           "America/Argentina/Buenos_Aires",
           "Buenos Aires"
          ],
          [
           "UTC",
           null
          ],
          [
           "Etc/GMT-3",
           null
          ],
          [
           "Asia/Qatar",
           "Qatar"
          ]
         ],
         "bounded": [
          {
           "name": "fallbacks, codes and zones",
           "input": {
            "kind": "flight",
            "title": "  ",
            "number": "BA1",
            "reference": null,
            "start": {
             "date": "2026-06-31",
             "time": "10:30",
             "place": {
              "name": "X",
              "address": null,
              "city": null,
              "country": null,
              "code": "lhr",
              "timeZone": "Not/AZone"
             }
            },
            "end": null,
            "costMinor": null,
            "currency": null,
            "details": null
           },
           "expect": {
            "kind": "flight",
            "title": "BA1",
            "number": "BA1",
            "reference": null,
            "start": {
             "date": null,
             "time": null,
             "place": {
              "name": "X",
              "address": null,
              "city": null,
              "country": null,
              "code": "LHR",
              "timeZone": null
             }
            },
            "end": null,
            "costMinor": null,
            "currency": null,
            "details": null
           }
          },
          {
           "name": "bad times and codes",
           "input": {
            "kind": "hotel",
            "title": "Inn",
            "number": null,
            "reference": null,
            "start": {
             "date": "2026-06-03",
             "time": "24:00",
             "place": {
              "name": "Inn",
              "address": null,
              "city": "Rome",
              "country": null,
              "code": "L",
              "timeZone": null
             }
            },
            "end": {
             "date": "2026-06-04",
             "time": "9:00",
             "place": null
            },
            "costMinor": null,
            "currency": null,
            "details": null
           },
           "expect": {
            "kind": "hotel",
            "title": "Inn",
            "number": null,
            "reference": null,
            "start": {
             "date": "2026-06-03",
             "time": null,
             "place": {
              "name": "Inn",
              "address": null,
              "city": "Rome",
              "country": null,
              "code": null,
              "timeZone": null
             }
            },
            "end": {
             "date": "2026-06-04",
             "time": null,
             "place": null
            },
            "costMinor": null,
            "currency": null,
            "details": null
           }
          },
          {
           "name": "cost needs both parts and three letters",
           "input": {
            "kind": "event",
            "title": "Show",
            "number": null,
            "reference": null,
            "start": null,
            "end": null,
            "costMinor": 500,
            "currency": "gbp",
            "details": null
           },
           "expect": {
            "kind": "event",
            "title": "Show",
            "number": null,
            "reference": null,
            "start": null,
            "end": null,
            "costMinor": 500,
            "currency": "GBP",
            "details": null
           }
          },
          {
           "name": "a bad currency drops the cost",
           "input": {
            "kind": "event",
            "title": "Show",
            "number": null,
            "reference": null,
            "start": null,
            "end": null,
            "costMinor": 500,
            "currency": "GBPP",
            "details": null
           },
           "expect": {
            "kind": "event",
            "title": "Show",
            "number": null,
            "reference": null,
            "start": null,
            "end": null,
            "costMinor": null,
            "currency": null,
            "details": null
           }
          },
          {
           "name": "a city stands in for a missing name",
           "input": {
            "kind": "event",
            "title": "Show",
            "number": null,
            "reference": null,
            "start": {
             "date": "2026-06-03",
             "time": null,
             "place": {
              "name": null,
              "address": null,
              "city": "Rome",
              "country": null,
              "code": null,
              "timeZone": null
             }
            },
            "end": null,
            "costMinor": null,
            "currency": null,
            "details": null
           },
           "expect": {
            "kind": "event",
            "title": "Show",
            "number": null,
            "reference": null,
            "start": {
             "date": "2026-06-03",
             "time": null,
             "place": {
              "name": "Rome",
              "address": null,
              "city": "Rome",
              "country": null,
              "code": null,
              "timeZone": null
             }
            },
            "end": null,
            "costMinor": null,
            "currency": null,
            "details": null
           }
          },
          {
           "name": "nothing to call it",
           "input": {
            "kind": "other",
            "title": " ",
            "number": null,
            "reference": null,
            "start": null,
            "end": null,
            "costMinor": null,
            "currency": null,
            "details": null
           },
           "expect": null
          }
         ],
         "cases": [
          {
           "name": "london-ny",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Summer",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-06",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
              "id": "london",
              "parent": "trip",
              "name": "London",
              "zone": "Europe/London",
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-03",
              "latitude": 51.5074,
              "longitude": -0.1278,
              "order": 1
             },
             {
              "id": "ny",
              "parent": "trip",
              "name": "New York",
              "zone": "America/New_York",
              "firstDay": "2026-06-03",
              "lastDay": "2026-06-06",
              "latitude": 40.7128,
              "longitude": -74.006,
              "order": 2
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "flight",
             "title": "British Airways",
             "number": "BA117",
             "reference": "XKCD42",
             "start": {
              "date": "2026-06-03",
              "time": "10:30",
              "place": {
               "name": "London Heathrow Terminal 5",
               "address": null,
               "city": "London",
               "country": "United Kingdom",
               "code": "LHR",
               "timeZone": "Europe/London"
              }
             },
             "end": {
              "date": "2026-06-03",
              "time": "13:05",
              "place": {
               "name": "John F. Kennedy International Airport Terminal 7",
               "address": null,
               "city": "New York",
               "country": "United States",
               "code": "JFK",
               "timeZone": "America/New_York"
              }
             },
             "costMinor": 45200,
             "currency": "GBP",
             "details": "Seat 32A"
            },
            {
             "kind": "hotel",
             "title": "The Standard, High Line",
             "number": null,
             "reference": "88812345",
             "start": {
              "date": "2026-06-03",
              "time": "15:00",
              "place": {
               "name": "The Standard, High Line",
               "address": null,
               "city": "New York",
               "country": "United States",
               "code": null,
               "timeZone": null
              }
             },
             "end": {
              "date": "2026-06-06",
              "time": "11:00",
              "place": null
             },
             "costMinor": 129000,
             "currency": "USD",
             "details": null
            }
           ],
           "resolved": {
            "LHR airport": {
             "name": "London Heathrow Airport",
             "address": null,
             "latitude": 51.47,
             "longitude": -0.4543,
             "timeZone": "Europe/London"
            },
            "JFK airport": {
             "name": "John F. Kennedy International Airport",
             "address": null,
             "latitude": 40.6413,
             "longitude": -73.7781,
             "timeZone": "America/New_York"
            },
            "The Standard, High Line, New York, United States": {
             "name": "The Standard, High Line",
             "address": null,
             "latitude": 40.7408,
             "longitude": -74.0081,
             "timeZone": "America/New_York"
            }
           },
           "expect": {
            "tripDates": null,
            "stops": [],
            "queries": [
             "LHR airport",
             "JFK airport",
             "The Standard, High Line, New York, United States"
            ],
            "drafts": [
             {
              "name": "Flight BA117 to New York",
              "target": "london",
              "dayDate": "2026-06-03",
              "start": "2026-06-03T09:30:00Z",
              "end": "2026-06-03T17:05:00Z",
              "place": "London Heathrow Airport",
              "placeLabel": "London Heathrow Airport",
              "placeQuery": null,
              "bookingRef": "XKCD42",
              "costMinor": 45200,
              "currency": "GBP",
              "notes": "Seat 32A\nArrives 13:05 New York time",
              "travelModeToNext": "none",
              "included": true,
              "flags": []
             },
             {
              "name": "Arrive at New York JFK",
              "target": "ny",
              "dayDate": "2026-06-03",
              "start": "2026-06-03T17:05:00Z",
              "end": null,
              "place": "John F. Kennedy International Airport",
              "placeLabel": "John F. Kennedy International Airport",
              "placeQuery": null,
              "bookingRef": "XKCD42",
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Check in: The Standard, High Line",
              "target": "ny",
              "dayDate": "2026-06-03",
              "start": "2026-06-03T19:00:00Z",
              "end": null,
              "place": "The Standard, High Line",
              "placeLabel": "The Standard, High Line",
              "placeQuery": null,
              "bookingRef": "88812345",
              "costMinor": 129000,
              "currency": "USD",
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Check out: The Standard, High Line",
              "target": "ny",
              "dayDate": "2026-06-06",
              "start": "2026-06-06T15:00:00Z",
              "end": null,
              "place": "The Standard, High Line",
              "placeLabel": "The Standard, High Line",
              "placeQuery": null,
              "bookingRef": "88812345",
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           }
          },
          {
           "name": "connection",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Australia",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-12",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
        """

    const val PART_2: String =
        """
              "id": "london",
              "parent": "trip",
              "name": "London",
              "zone": "Europe/London",
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-02",
              "latitude": null,
              "longitude": null,
              "order": 1
             },
             {
              "id": "sydney",
              "parent": "trip",
              "name": "Sydney",
              "zone": "Australia/Sydney",
              "firstDay": "2026-06-04",
              "lastDay": "2026-06-12",
              "latitude": null,
              "longitude": null,
              "order": 2
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "flight",
             "title": "Qatar Airways",
             "number": "QR10",
             "reference": "QRABC1",
             "start": {
              "date": "2026-06-02",
              "time": "21:00",
              "place": {
               "name": "London Heathrow Terminal 5",
               "address": null,
               "city": "London",
               "country": "United Kingdom",
               "code": "LHR",
               "timeZone": "Europe/London"
              }
             },
             "end": {
              "date": "2026-06-03",
              "time": "06:30",
              "place": {
               "name": "Hamad International Airport",
               "address": null,
               "city": "Doha",
               "country": "Qatar",
               "code": "DOH",
               "timeZone": "Asia/Qatar"
              }
             },
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "flight",
             "title": "Qatar Airways",
             "number": "QR908",
             "reference": "QRABC1",
             "start": {
              "date": "2026-06-03",
              "time": "08:45",
              "place": {
               "name": "Hamad International Airport",
               "address": null,
               "city": "Doha",
               "country": "Qatar",
               "code": "DOH",
               "timeZone": "Asia/Qatar"
              }
             },
             "end": {
              "date": "2026-06-04",
              "time": "06:10",
              "place": {
               "name": "Sydney Kingsford Smith Airport",
               "address": null,
               "city": "Sydney",
               "country": "Australia",
               "code": "SYD",
               "timeZone": "Australia/Sydney"
              }
             },
             "costMinor": null,
             "currency": null,
             "details": null
            }
           ],
           "resolved": {},
           "expect": {
            "tripDates": null,
            "stops": [],
            "drafts": [
             {
              "name": "Flight QR10 to Doha",
              "target": "london",
              "dayDate": "2026-06-02",
              "start": "2026-06-02T20:00:00Z",
              "end": "2026-06-03T03:30:00Z",
              "place": null,
              "placeLabel": "London Heathrow Terminal 5",
              "placeQuery": "LHR airport",
              "bookingRef": "QRABC1",
              "costMinor": null,
              "currency": null,
              "notes": "📍 LHR airport\nArrives 06:30 Qatar time",
              "travelModeToNext": "none",
              "included": true,
              "flags": []
             },
             {
              "name": "Flight QR908 to Sydney",
              "target": "not-in-stop",
              "dayDate": "2026-06-03",
              "start": "2026-06-03T05:45:00Z",
              "end": "2026-06-03T20:10:00Z",
              "place": null,
              "placeLabel": "Hamad International Airport",
              "placeQuery": "DOH airport",
              "bookingRef": "QRABC1",
              "costMinor": null,
              "currency": null,
              "notes": "📍 DOH airport\nArrives 06:10 Sydney time",
              "travelModeToNext": "none",
              "included": true,
              "flags": []
             },
             {
              "name": "Arrive at Sydney SYD",
              "target": "sydney",
              "dayDate": "2026-06-04",
              "start": "2026-06-03T20:10:00Z",
              "end": null,
              "place": null,
              "placeLabel": "Sydney Kingsford Smith Airport",
              "placeQuery": "SYD airport",
              "bookingRef": "QRABC1",
              "costMinor": null,
              "currency": null,
              "notes": "📍 SYD airport",
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           }
          },
          {
           "name": "hotel-outside-stops-owner",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Portugal",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-13",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
              "id": "london",
              "parent": "trip",
              "name": "London",
              "zone": "Europe/London",
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-03",
              "latitude": null,
              "longitude": null,
              "order": 1
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "hotel",
             "title": "Hotel Avenida Palace",
             "number": null,
             "reference": "LIS99",
             "start": {
              "date": "2026-06-10",
              "time": "15:00",
              "place": {
               "name": "Hotel Avenida Palace",
               "address": null,
               "city": "Lisbon",
               "country": "Portugal",
               "code": null,
               "timeZone": "Europe/Lisbon"
              }
             },
             "end": {
              "date": "2026-06-13",
              "time": "11:00",
              "place": null
             },
             "costMinor": 54000,
             "currency": "EUR",
             "details": null
            }
           ],
           "resolved": {
            "Hotel Avenida Palace, Lisbon, Portugal": {
             "name": "Hotel Avenida Palace",
             "address": null,
             "latitude": 38.7156,
             "longitude": -9.1405,
             "timeZone": "Europe/Lisbon"
            },
            "Lisbon, Portugal": {
             "name": "Lisbon",
             "address": null,
             "latitude": 38.7223,
             "longitude": -9.1393,
             "timeZone": "Europe/Lisbon"
            }
           },
           "expect": {
            "tripDates": null,
            "stops": [
             {
              "name": "Lisbon",
              "placeQuery": "Lisbon, Portugal",
              "place": "Lisbon",
              "firstDay": "2026-06-10",
              "lastDay": "2026-06-13"
             }
            ],
            "queries": [
             "Hotel Avenida Palace, Lisbon, Portugal",
             "Lisbon, Portugal"
            ],
            "drafts": [
             {
              "name": "Check in: Hotel Avenida Palace",
              "target": "new:0",
              "dayDate": "2026-06-10",
              "start": "2026-06-10T14:00:00Z",
              "end": null,
              "place": "Hotel Avenida Palace",
              "placeLabel": "Hotel Avenida Palace",
              "placeQuery": null,
              "bookingRef": "LIS99",
              "costMinor": 54000,
              "currency": "EUR",
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Check out: Hotel Avenida Palace",
              "target": "new:0",
              "dayDate": "2026-06-13",
              "start": "2026-06-13T10:00:00Z",
              "end": null,
              "place": "Hotel Avenida Palace",
              "placeLabel": "Hotel Avenida Palace",
              "placeQuery": null,
              "bookingRef": "LIS99",
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           }
          },
          {
           "name": "hotel-outside-stops-editor",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": false
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Portugal",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-13",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
              "id": "london",
              "parent": "trip",
              "name": "London",
              "zone": "Europe/London",
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-03",
              "latitude": null,
              "longitude": null,
              "order": 1
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "hotel",
             "title": "Hotel Avenida Palace",
             "number": null,
             "reference": "LIS99",
             "start": {
              "date": "2026-06-10",
              "time": "15:00",
              "place": {
               "name": "Hotel Avenida Palace",
               "address": null,
               "city": "Lisbon",
               "country": "Portugal",
               "code": null,
               "timeZone": "Europe/Lisbon"
              }
             },
             "end": {
              "date": "2026-06-13",
              "time": "11:00",
              "place": null
             },
             "costMinor": 54000,
             "currency": "EUR",
             "details": null
            }
           ],
           "resolved": {
            "Hotel Avenida Palace, Lisbon, Portugal": {
             "name": "Hotel Avenida Palace",
             "address": null,
             "latitude": 38.7156,
             "longitude": -9.1405,
             "timeZone": "Europe/Lisbon"
            },
            "Lisbon, Portugal": {
             "name": "Lisbon",
             "address": null,
             "latitude": 38.7223,
             "longitude": -9.1393,
             "timeZone": "Europe/Lisbon"
            }
           },
           "expect": {
            "tripDates": null,
            "stops": [],
            "drafts": [
             {
              "name": "Check in: Hotel Avenida Palace",
              "target": "not-in-stop",
              "dayDate": "2026-06-10",
              "start": "2026-06-10T14:00:00Z",
              "end": null,
              "place": "Hotel Avenida Palace",
              "placeLabel": "Hotel Avenida Palace",
              "placeQuery": null,
              "bookingRef": "LIS99",
              "costMinor": 54000,
              "currency": "EUR",
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Check out: Hotel Avenida Palace",
              "target": "not-in-stop",
              "dayDate": "2026-06-13",
              "start": "2026-06-13T10:00:00Z",
              "end": null,
              "place": "Hotel Avenida Palace",
              "placeLabel": "Hotel Avenida Palace",
              "placeQuery": null,
              "bookingRef": "LIS99",
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           }
          },
          {
           "name": "hotel-outside-stops-declined",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Portugal",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-13",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
              "id": "london",
              "parent": "trip",
              "name": "London",
              "zone": "Europe/London",
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-03",
              "latitude": null,
              "longitude": null,
              "order": 1
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "hotel",
             "title": "Hotel Avenida Palace",
             "number": null,
             "reference": "LIS99",
             "start": {
              "date": "2026-06-10",
              "time": "15:00",
              "place": {
               "name": "Hotel Avenida Palace",
               "address": null,
               "city": "Lisbon",
               "country": "Portugal",
               "code": null,
               "timeZone": "Europe/Lisbon"
              }
             },
             "end": {
              "date": "2026-06-13",
              "time": "11:00",
              "place": null
             },
             "costMinor": 54000,
             "currency": "EUR",
             "details": null
            }
           ],
           "resolved": {
            "Hotel Avenida Palace, Lisbon, Portugal": {
             "name": "Hotel Avenida Palace",
             "address": null,
             "latitude": 38.7156,
             "longitude": -9.1405,
             "timeZone": "Europe/Lisbon"
            },
            "Lisbon, Portugal": {
             "name": "Lisbon",
             "address": null,
             "latitude": 38.7223,
             "longitude": -9.1393,
             "timeZone": "Europe/Lisbon"
            }
           },
           "expect": {
            "tripDates": null,
            "stops": [
             {
              "name": "Lisbon",
              "placeQuery": "Lisbon, Portugal",
              "place": "Lisbon",
              "firstDay": "2026-06-10",
              "lastDay": "2026-06-13"
             }
            ],
            "drafts": [
             {
              "name": "Check in: Hotel Avenida Palace",
              "target": "not-in-stop",
              "dayDate": "2026-06-10",
              "start": "2026-06-10T14:00:00Z",
              "end": null,
              "place": "Hotel Avenida Palace",
              "placeLabel": "Hotel Avenida Palace",
              "placeQuery": null,
              "bookingRef": "LIS99",
              "costMinor": 54000,
              "currency": "EUR",
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Check out: Hotel Avenida Palace",
              "target": "not-in-stop",
              "dayDate": "2026-06-13",
              "start": "2026-06-13T10:00:00Z",
              "end": null,
              "place": "Hotel Avenida Palace",
              "placeLabel": "Hotel Avenida Palace",
              "placeQuery": null,
              "bookingRef": "LIS99",
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           },
           "accept": {
            "tripDates": true,
            "stops": []
           }
          },
          {
           "name": "fresh-trip",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Trip",
              "zone": null,
              "firstDay": null,
              "lastDay": null,
              "latitude": null,
              "longitude": null,
              "order": 0
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "flight",
             "title": "British Airways",
             "number": "BA117",
             "reference": "XKCD42",
             "start": {
              "date": "2026-06-03",
              "time": "10:30",
              "place": {
               "name": "London Heathrow Terminal 5",
               "address": null,
               "city": "London",
               "country": "United Kingdom",
               "code": "LHR",
               "timeZone": "Europe/London"
              }
             },
             "end": {
              "date": "2026-06-03",
              "time": "13:05",
              "place": {
               "name": "John F. Kennedy International Airport Terminal 7",
               "address": null,
               "city": "New York",
               "country": "United States",
               "code": "JFK",
               "timeZone": "America/New_York"
              }
             },
             "costMinor": 45200,
             "currency": "GBP",
             "details": "Seat 32A"
            },
            {
             "kind": "hotel",
             "title": "The Standard, High Line",
             "number": null,
             "reference": "88812345",
             "start": {
              "date": "2026-06-03",
              "time": "15:00",
              "place": {
               "name": "The Standard, High Line",
               "address": null,
               "city": "New York",
               "country": "United States",
               "code": null,
               "timeZone": null
              }
             },
             "end": {
              "date": "2026-06-06",
              "time": "11:00",
              "place": null
             },
             "costMinor": 129000,
             "currency": "USD",
             "details": null
            }
           ],
           "resolved": {
            "LHR airport": {
             "name": "London Heathrow Airport",
             "address": null,
             "latitude": 51.47,
             "longitude": -0.4543,
             "timeZone": "Europe/London"
            },
            "JFK airport": {
             "name": "John F. Kennedy International Airport",
             "address": null,
             "latitude": 40.6413,
             "longitude": -73.7781,
             "timeZone": "America/New_York"
            },
            "The Standard, High Line, New York, United States": {
             "name": "The Standard, High Line",
             "address": null,
             "latitude": 40.7408,
             "longitude": -74.0081,
             "timeZone": "America/New_York"
            },
            "New York, United States": {
             "name": "New York",
             "address": null,
             "latitude": 40.7128,
             "longitude": -74.006,
             "timeZone": "America/New_York"
            }
           },
           "expect": {
            "tripDates": {
             "firstDay": "2026-06-03",
             "lastDay": "2026-06-06",
             "placeQuery": "New York, United States",
             "place": "New York",
             "city": "New York"
            },
            "stops": [],
            "queries": [
             "LHR airport",
             "JFK airport",
             "The Standard, High Line, New York, United States",
             "New York, United States"
            ],
            "drafts": [
             {
              "name": "Flight BA117 to New York",
              "target": "trip",
              "dayDate": "2026-06-03",
              "start": "2026-06-03T09:30:00Z",
              "end": "2026-06-03T17:05:00Z",
              "place": "London Heathrow Airport",
              "placeLabel": "London Heathrow Airport",
              "placeQuery": null,
              "bookingRef": "XKCD42",
              "costMinor": 45200,
              "currency": "GBP",
              "notes": "Seat 32A",
              "travelModeToNext": "none",
              "included": true,
              "flags": []
             },
             {
              "name": "Arrive at New York JFK",
              "target": "trip",
              "dayDate": "2026-06-03",
              "start": "2026-06-03T17:05:00Z",
              "end": null,
              "place": "John F. Kennedy International Airport",
              "placeLabel": "John F. Kennedy International Airport",
              "placeQuery": null,
              "bookingRef": "XKCD42",
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Check in: The Standard, High Line",
              "target": "trip",
              "dayDate": "2026-06-03",
              "start": "2026-06-03T19:00:00Z",
              "end": null,
              "place": "The Standard, High Line",
              "placeLabel": "The Standard, High Line",
              "placeQuery": null,
              "bookingRef": "88812345",
              "costMinor": 129000,
              "currency": "USD",
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Check out: The Standard, High Line",
              "target": "trip",
              "dayDate": "2026-06-06",
              "start": "2026-06-06T15:00:00Z",
              "end": null,
              "place": "The Standard, High Line",
              "placeLabel": "The Standard, High Line",
              "placeQuery": null,
              "bookingRef": "88812345",
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           }
          },
          {
           "name": "fresh-trip-dates-declined",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Trip",
              "zone": null,
              "firstDay": null,
              "lastDay": null,
              "latitude": null,
              "longitude": null,
        """

    const val PART_3: String =
        """
              "order": 0
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "hotel",
             "title": "The Standard, High Line",
             "number": null,
             "reference": "88812345",
             "start": {
              "date": "2026-06-03",
              "time": "15:00",
              "place": {
               "name": "The Standard, High Line",
               "address": null,
               "city": "New York",
               "country": "United States",
               "code": null,
               "timeZone": null
              }
             },
             "end": {
              "date": "2026-06-06",
              "time": "11:00",
              "place": null
             },
             "costMinor": 129000,
             "currency": "USD",
             "details": null
            }
           ],
           "resolved": {},
           "expect": {
            "tripDates": {
             "firstDay": "2026-06-03",
             "lastDay": "2026-06-06",
             "placeQuery": "New York, United States",
             "place": null,
             "city": "New York"
            },
            "stops": [],
            "drafts": [
             {
              "name": "Check in: The Standard, High Line",
              "target": "not-in-stop",
              "dayDate": null,
              "start": "2026-06-03T14:00:00Z",
              "end": null,
              "place": null,
              "placeLabel": "The Standard, High Line",
              "placeQuery": "The Standard, High Line, New York, United States",
              "bookingRef": "88812345",
              "costMinor": 129000,
              "currency": "USD",
              "notes": "📍 The Standard, High Line, New York, United States",
              "travelModeToNext": null,
              "included": true,
              "flags": [
               "zoneGuessed"
              ]
             },
             {
              "name": "Check out: The Standard, High Line",
              "target": "not-in-stop",
              "dayDate": null,
              "start": "2026-06-06T10:00:00Z",
              "end": null,
              "place": null,
              "placeLabel": "The Standard, High Line",
              "placeQuery": "The Standard, High Line, New York, United States",
              "bookingRef": "88812345",
              "costMinor": null,
              "currency": null,
              "notes": "📍 The Standard, High Line, New York, United States",
              "travelModeToNext": null,
              "included": true,
              "flags": [
               "zoneGuessed"
              ]
             }
            ]
           },
           "accept": {
            "tripDates": false,
            "stops": null
           }
          },
          {
           "name": "date-only-train",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Europe",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-05",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
              "id": "london",
              "parent": "trip",
              "name": "London",
              "zone": "Europe/London",
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-03",
              "latitude": null,
              "longitude": null,
              "order": 1
             },
             {
              "id": "paris",
              "parent": "trip",
              "name": "Paris",
              "zone": "Europe/Paris",
              "firstDay": "2026-06-02",
              "lastDay": "2026-06-05",
              "latitude": null,
              "longitude": null,
              "order": 2
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "train",
             "title": "Eurostar",
             "number": "9014",
             "reference": "EUR77",
             "start": {
              "date": "2026-06-02",
              "time": null,
              "place": {
               "name": "London St Pancras International",
               "address": null,
               "city": "London",
               "country": "United Kingdom",
               "code": "STP",
               "timeZone": "Europe/London"
              }
             },
             "end": {
              "date": "2026-06-02",
              "time": null,
              "place": {
               "name": "Paris Gare du Nord",
               "address": null,
               "city": "Paris",
               "country": "France",
               "code": "FRPNO",
               "timeZone": "Europe/Paris"
              }
             },
             "costMinor": null,
             "currency": null,
             "details": null
            }
           ],
           "resolved": {
            "London St Pancras International, United Kingdom": {
             "name": "London St Pancras International",
             "address": null,
             "latitude": 51.5322,
             "longitude": -0.1263,
             "timeZone": "Europe/London"
            }
           },
           "expect": {
            "tripDates": null,
            "stops": [],
            "drafts": [
             {
              "name": "Train 9014 to Paris",
              "target": "london",
              "dayDate": "2026-06-02",
              "start": null,
              "end": null,
              "place": "London St Pancras International",
              "placeLabel": "London St Pancras International",
              "placeQuery": null,
              "bookingRef": "EUR77",
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           }
          },
          {
           "name": "no-date",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Paris",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-05",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
              "id": "london",
              "parent": "trip",
              "name": "London",
              "zone": "Europe/London",
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-03",
              "latitude": null,
              "longitude": null,
              "order": 1
             },
             {
              "id": "paris",
              "parent": "trip",
              "name": "Paris",
              "zone": "Europe/Paris",
              "firstDay": "2026-06-04",
              "lastDay": "2026-06-05",
              "latitude": null,
              "longitude": null,
              "order": 2
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "hotel",
             "title": "Hotel Lumière",
             "number": null,
             "reference": null,
             "start": {
              "date": null,
              "time": null,
              "place": {
               "name": "Hotel Lumière",
               "address": null,
               "city": "Paris",
               "country": "France",
               "code": null,
               "timeZone": "Europe/Paris"
              }
             },
             "end": {
              "date": "2026-06-04",
              "time": "11:00",
              "place": null
             },
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "Eiffel Tower tour",
             "number": null,
             "reference": null,
             "start": null,
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            }
           ],
           "resolved": {},
           "expect": {
            "tripDates": null,
            "stops": [],
            "drafts": [
             {
              "name": "Check out: Hotel Lumière",
              "target": "paris",
              "dayDate": "2026-06-04",
              "start": "2026-06-04T09:00:00Z",
              "end": null,
              "place": null,
              "placeLabel": "Hotel Lumière",
              "placeQuery": "Hotel Lumière, Paris, France",
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": "📍 Hotel Lumière, Paris, France",
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Check in: Hotel Lumière",
              "target": "paris",
              "dayDate": null,
              "start": null,
              "end": null,
              "place": null,
              "placeLabel": "Hotel Lumière",
              "placeQuery": "Hotel Lumière, Paris, France",
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": "📍 Hotel Lumière, Paris, France",
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Eiffel Tower tour",
              "target": "not-in-stop",
              "dayDate": null,
              "start": null,
              "end": null,
              "place": null,
              "placeLabel": null,
              "placeQuery": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           }
          },
          {
           "name": "duplicate",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Summer",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-06",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
              "id": "london",
              "parent": "trip",
              "name": "London",
              "zone": "Europe/London",
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-03",
              "latitude": 51.5074,
              "longitude": -0.1278,
              "order": 1
             },
             {
              "id": "ny",
              "parent": "trip",
              "name": "New York",
              "zone": "America/New_York",
              "firstDay": "2026-06-03",
              "lastDay": "2026-06-06",
              "latitude": 40.7128,
              "longitude": -74.006,
              "order": 2
             }
            ],
            "plans": [
             {
              "name": "Flight BA117 to New York",
              "bookingRef": "xkcd42",
              "startAt": "2026-06-03T09:30:00Z",
              "dayDate": "2026-06-03"
             },
             {
              "name": " tate MODERN ",
              "bookingRef": null,
              "startAt": "2026-06-02T13:00:00Z",
              "dayDate": "2026-06-02"
             },
             {
              "name": "Arrive at New York JFK",
              "bookingRef": "XKCD42",
              "startAt": "2026-06-03T18:00:00Z",
              "dayDate": "2026-06-03"
             }
            ]
           },
           "entries": [
            {
             "kind": "flight",
             "title": "British Airways",
             "number": "BA117",
             "reference": "XKCD42",
             "start": {
              "date": "2026-06-03",
              "time": "10:30",
              "place": {
               "name": "London Heathrow Terminal 5",
               "address": null,
               "city": "London",
               "country": "United Kingdom",
               "code": "LHR",
               "timeZone": "Europe/London"
              }
             },
             "end": {
              "date": "2026-06-03",
              "time": "13:05",
              "place": {
               "name": "John F. Kennedy International Airport Terminal 7",
               "address": null,
               "city": "New York",
               "country": "United States",
               "code": "JFK",
               "timeZone": "America/New_York"
              }
             },
             "costMinor": 45200,
             "currency": "GBP",
             "details": "Seat 32A"
            },
            {
             "kind": "event",
             "title": "Tate Modern",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "14:00",
              "place": {
               "name": "Tate Modern",
               "address": null,
               "city": "London",
               "country": "United Kingdom",
               "code": null,
               "timeZone": "Europe/London"
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            }
           ],
           "resolved": {
            "LHR airport": {
             "name": "London Heathrow Airport",
             "address": null,
             "latitude": 51.47,
             "longitude": -0.4543,
             "timeZone": "Europe/London"
            },
            "JFK airport": {
             "name": "John F. Kennedy International Airport",
             "address": null,
             "latitude": 40.6413,
             "longitude": -73.7781,
             "timeZone": "America/New_York"
            },
            "The Standard, High Line, New York, United States": {
             "name": "The Standard, High Line",
             "address": null,
             "latitude": 40.7408,
             "longitude": -74.0081,
             "timeZone": "America/New_York"
            },
            "Tate Modern, London, United Kingdom": {
             "name": "Tate Modern",
             "address": null,
             "latitude": 51.5076,
             "longitude": -0.0994,
             "timeZone": "Europe/London"
            }
           },
           "expect": {
            "tripDates": null,
            "stops": [],
            "drafts": [
             {
              "name": "Tate Modern",
              "target": "london",
              "dayDate": "2026-06-02",
              "start": "2026-06-02T13:00:00Z",
              "end": null,
              "place": "Tate Modern",
              "placeLabel": "Tate Modern",
              "placeQuery": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": false,
              "flags": [
               "duplicate"
              ]
             },
             {
              "name": "Flight BA117 to New York",
              "target": "london",
              "dayDate": "2026-06-03",
              "start": "2026-06-03T09:30:00Z",
              "end": "2026-06-03T17:05:00Z",
              "place": "London Heathrow Airport",
              "placeLabel": "London Heathrow Airport",
              "placeQuery": null,
              "bookingRef": "XKCD42",
              "costMinor": 45200,
              "currency": "GBP",
              "notes": "Seat 32A\nArrives 13:05 New York time",
              "travelModeToNext": "none",
              "included": false,
              "flags": [
               "duplicate"
              ]
             },
             {
              "name": "Arrive at New York JFK",
              "target": "ny",
              "dayDate": "2026-06-03",
              "start": "2026-06-03T17:05:00Z",
              "end": null,
              "place": "John F. Kennedy International Airport",
              "placeLabel": "John F. Kennedy International Airport",
              "placeQuery": null,
              "bookingRef": "XKCD42",
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           }
          },
          {
           "name": "unresolved-no-zone",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Italy",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-12",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
              "id": "rome",
              "parent": "trip",
              "name": "Rome",
              "zone": "Europe/Rome",
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-04",
              "latitude": null,
              "longitude": null,
              "order": 1
             },
             {
              "id": "mystery",
              "parent": "trip",
              "name": "Mystery",
              "zone": null,
              "firstDay": "2026-06-10",
              "lastDay": "2026-06-12",
              "latitude": null,
              "longitude": null,
              "order": 2
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "event",
             "title": "Colosseum tour",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "10:00",
              "place": {
               "name": "Colosseum",
               "address": null,
               "city": "Rome",
               "country": "Italy",
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": "Meet at gate B"
            },
            {
             "kind": "event",
             "title": "Walking tour",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-11",
              "time": "12:00",
              "place": {
               "name": "Old Town",
               "address": null,
               "city": null,
               "country": null,
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            }
           ],
           "resolved": {},
           "expect": {
            "tripDates": null,
            "stops": [],
            "drafts": [
             {
              "name": "Colosseum tour",
              "target": "rome",
              "dayDate": "2026-06-02",
              "start": "2026-06-02T08:00:00Z",
              "end": null,
              "place": null,
              "placeLabel": "Colosseum",
              "placeQuery": "Colosseum, Rome, Italy",
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": "📍 Colosseum, Rome, Italy\nMeet at gate B",
              "travelModeToNext": null,
              "included": true,
              "flags": [
               "zoneGuessed"
              ]
             },
             {
              "name": "Walking tour",
              "target": "mystery",
              "dayDate": "2026-06-11",
              "start": "2026-06-11T11:00:00Z",
              "end": null,
              "place": null,
              "placeLabel": "Old Town",
              "placeQuery": "Old Town",
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": "📍 Old Town",
              "travelModeToNext": null,
              "included": true,
              "flags": [
               "zoneGuessed"
              ]
             }
            ]
           }
          },
          {
           "name": "late-show-and-festival",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "London",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-04",
              "latitude": null,
              "longitude": null,
              "order": 0
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "event",
             "title": "Late Jazz",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "23:00",
              "place": null
             },
             "end": {
              "date": "2026-06-03",
              "time": "01:30",
              "place": null
             },
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "Summer Fest",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-01",
              "time": "12:00",
              "place": null
             },
             "end": {
              "date": "2026-06-04",
              "time": "12:00",
        """

    const val PART_4: String =
        """
              "place": null
             },
             "costMinor": null,
             "currency": null,
             "details": null
            }
           ],
           "resolved": {},
           "expect": {
            "tripDates": null,
            "stops": [],
            "drafts": [
             {
              "name": "Summer Fest",
              "target": "trip",
              "dayDate": "2026-06-01",
              "start": "2026-06-01T11:00:00Z",
              "end": null,
              "place": null,
              "placeLabel": null,
              "placeQuery": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": [
               "zoneGuessed"
              ]
             },
             {
              "name": "Late Jazz",
              "target": "trip",
              "dayDate": "2026-06-02",
              "start": "2026-06-02T22:00:00Z",
              "end": "2026-06-03T00:30:00Z",
              "place": null,
              "placeLabel": null,
              "placeQuery": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": [
               "zoneGuessed"
              ]
             }
            ]
           }
          },
          {
           "name": "car-rental",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Portugal",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-06",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
              "id": "lisbon",
              "parent": "trip",
              "name": "Lisbon",
              "zone": "Europe/Lisbon",
              "firstDay": "2026-06-03",
              "lastDay": "2026-06-06",
              "latitude": null,
              "longitude": null,
              "order": 1
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "car",
             "title": "Hertz",
             "number": null,
             "reference": "H123",
             "start": {
              "date": "2026-06-03",
              "time": "10:00",
              "place": {
               "name": "Hertz Lisbon Airport",
               "address": null,
               "city": "Lisbon",
               "country": "Portugal",
               "code": null,
               "timeZone": "Europe/Lisbon"
              }
             },
             "end": {
              "date": "2026-06-06",
              "time": "10:00",
              "place": null
             },
             "costMinor": 18000,
             "currency": "EUR",
             "details": "Compact"
            }
           ],
           "resolved": {
            "Hertz Lisbon Airport, Portugal": {
             "name": "Hertz Lisbon Airport",
             "address": null,
             "latitude": 38.77,
             "longitude": -9.13,
             "timeZone": "Europe/Lisbon"
            }
           },
           "expect": {
            "tripDates": null,
            "stops": [],
            "drafts": [
             {
              "name": "Pick up: Hertz",
              "target": "lisbon",
              "dayDate": "2026-06-03",
              "start": "2026-06-03T09:00:00Z",
              "end": null,
              "place": "Hertz Lisbon Airport",
              "placeLabel": "Hertz Lisbon Airport",
              "placeQuery": null,
              "bookingRef": "H123",
              "costMinor": 18000,
              "currency": "EUR",
              "notes": "Compact",
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Drop off: Hertz",
              "target": "lisbon",
              "dayDate": "2026-06-06",
              "start": "2026-06-06T09:00:00Z",
              "end": null,
              "place": "Hertz Lisbon Airport",
              "placeLabel": "Hertz Lisbon Airport",
              "placeQuery": null,
              "bookingRef": "H123",
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           }
          },
          {
           "name": "dst-gap",
           "today": "2026-03-01",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Spring",
              "zone": null,
              "firstDay": "2026-03-27",
              "lastDay": "2026-03-31",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
              "id": "london",
              "parent": "trip",
              "name": "London",
              "zone": "Europe/London",
              "firstDay": "2026-03-27",
              "lastDay": "2026-03-31",
              "latitude": null,
              "longitude": null,
              "order": 1
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "flight",
             "title": "British Airways",
             "number": "BA2",
             "reference": null,
             "start": {
              "date": "2026-03-29",
              "time": "01:30",
              "place": {
               "name": "London Heathrow Terminal 5",
               "address": null,
               "city": "London",
               "country": "United Kingdom",
               "code": "LHR",
               "timeZone": "Europe/London"
              }
             },
             "end": {
              "date": "2026-03-29",
              "time": "04:30",
              "place": {
               "name": "Paris Charles de Gaulle",
               "address": null,
               "city": "Paris",
               "country": "France",
               "code": "CDG",
               "timeZone": "Europe/Paris"
              }
             },
             "costMinor": null,
             "currency": null,
             "details": null
            }
           ],
           "resolved": {},
           "expect": {
            "tripDates": null,
            "stops": [],
            "drafts": [
             {
              "name": "Flight BA2 to Paris",
              "target": "london",
              "dayDate": "2026-03-29",
              "start": "2026-03-29T01:30:00Z",
              "end": "2026-03-29T02:30:00Z",
              "place": null,
              "placeLabel": "London Heathrow Terminal 5",
              "placeQuery": "LHR airport",
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": "📍 LHR airport\nArrives 04:30 Paris time",
              "travelModeToNext": "none",
              "included": true,
              "flags": []
             },
             {
              "name": "Arrive at Paris CDG",
              "target": "london",
              "dayDate": "2026-03-29",
              "start": "2026-03-29T02:30:00Z",
              "end": null,
              "place": null,
              "placeLabel": "Paris Charles de Gaulle",
              "placeQuery": "CDG airport",
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": "📍 CDG airport",
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           }
          },
          {
           "name": "same-zone-stops",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "France",
              "zone": null,
              "firstDay": "2026-06-02",
              "lastDay": "2026-06-06",
              "latitude": null,
              "longitude": null,
              "order": 0
             },
             {
              "id": "paris",
              "parent": "trip",
              "name": "Paris",
              "zone": "Europe/Paris",
              "firstDay": "2026-06-02",
              "lastDay": "2026-06-04",
              "latitude": 48.8566,
              "longitude": 2.3522,
              "order": 1
             },
             {
              "id": "lyon",
              "parent": "trip",
              "name": "Lyon",
              "zone": "Europe/Paris",
              "firstDay": "2026-06-04",
              "lastDay": "2026-06-06",
              "latitude": 45.764,
              "longitude": 4.8357,
              "order": 2
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "train",
             "title": "SNCF",
             "number": "6601",
             "reference": null,
             "start": {
              "date": "2026-06-04",
              "time": "10:00",
              "place": {
               "name": "Paris Gare de Lyon",
               "address": null,
               "city": "Paris",
               "country": "France",
               "code": null,
               "timeZone": "Europe/Paris"
              }
             },
             "end": {
              "date": "2026-06-04",
              "time": "12:00",
              "place": {
               "name": "Lyon Part-Dieu",
               "address": null,
               "city": "Lyon",
               "country": "France",
               "code": null,
               "timeZone": "Europe/Paris"
              }
             },
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "Bouchon Lyonnais",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-04",
              "time": "20:00",
              "place": {
               "name": "Bouchon Lyonnais",
               "address": null,
               "city": "Lyon",
               "country": "France",
               "code": null,
               "timeZone": "Europe/Paris"
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "Bistro Parisien",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-04",
              "time": "21:00",
              "place": {
               "name": "Bistro Parisien",
               "address": null,
               "city": "Paris",
               "country": "France",
               "code": null,
               "timeZone": "Europe/Paris"
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            }
           ],
           "resolved": {
            "Bouchon Lyonnais, France": {
             "name": "Bouchon Lyonnais",
             "address": null,
             "latitude": 45.764,
             "longitude": 4.8357,
             "timeZone": "Europe/Paris"
            },
            "Bistro Parisien, France": {
             "name": "Bistro Parisien",
             "address": null,
             "latitude": 48.86,
             "longitude": 2.34,
             "timeZone": "Europe/Paris"
            }
           },
           "expect": {
            "tripDates": null,
            "stops": [],
            "drafts": [
             {
              "name": "Train 6601 to Lyon",
              "target": "paris",
              "dayDate": "2026-06-04",
              "start": "2026-06-04T08:00:00Z",
              "end": "2026-06-04T10:00:00Z",
              "place": null,
              "placeLabel": "Paris Gare de Lyon",
              "placeQuery": "Paris Gare de Lyon, France",
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": "📍 Paris Gare de Lyon, France",
              "travelModeToNext": "none",
              "included": true,
              "flags": []
             },
             {
              "name": "Arrive at Lyon Part-Dieu",
              "target": "lyon",
              "dayDate": "2026-06-04",
              "start": "2026-06-04T10:00:00Z",
              "end": null,
              "place": null,
              "placeLabel": "Lyon Part-Dieu",
              "placeQuery": "Lyon Part-Dieu, France",
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": "📍 Lyon Part-Dieu, France",
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Bouchon Lyonnais",
              "target": "lyon",
              "dayDate": "2026-06-04",
              "start": "2026-06-04T18:00:00Z",
              "end": null,
              "place": "Bouchon Lyonnais",
              "placeLabel": "Bouchon Lyonnais",
              "placeQuery": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             },
             {
              "name": "Bistro Parisien",
              "target": "paris",
              "dayDate": "2026-06-04",
              "start": "2026-06-04T19:00:00Z",
              "end": null,
              "place": "Bistro Parisien",
              "placeLabel": "Bistro Parisien",
              "placeQuery": null,
              "bookingRef": null,
              "costMinor": null,
              "currency": null,
              "notes": null,
              "travelModeToNext": null,
              "included": true,
              "flags": []
             }
            ]
           }
          },
          {
           "name": "budget",
           "today": "2026-05-20",
           "deviceZone": "Europe/London",
           "locale": "en-GB",
           "access": {
            "canEdit": true,
            "canShape": true
           },
           "trip": {
            "root": "trip",
            "nodes": [
             {
              "id": "trip",
              "parent": null,
              "name": "Trip",
              "zone": null,
              "firstDay": "2026-06-01",
              "lastDay": "2026-06-03",
              "latitude": null,
              "longitude": null,
              "order": 0
             }
            ],
            "plans": []
           },
           "entries": [
            {
             "kind": "event",
             "title": "P1",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "11:00",
              "place": {
               "name": "P1",
               "address": null,
               "city": null,
               "country": null,
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "P2",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "12:00",
              "place": {
               "name": "P2",
               "address": null,
               "city": null,
               "country": null,
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "P3",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "13:00",
              "place": {
               "name": "P3",
               "address": null,
               "city": null,
               "country": null,
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "P4",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "14:00",
              "place": {
               "name": "P4",
               "address": null,
               "city": null,
               "country": null,
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "P5",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "15:00",
              "place": {
               "name": "P5",
               "address": null,
               "city": null,
               "country": null,
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "P6",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "16:00",
              "place": {
               "name": "P6",
               "address": null,
               "city": null,
               "country": null,
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "P7",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "17:00",
              "place": {
               "name": "P7",
               "address": null,
               "city": null,
               "country": null,
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "P8",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "18:00",
              "place": {
               "name": "P8",
               "address": null,
               "city": null,
               "country": null,
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "P9",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "19:00",
              "place": {
               "name": "P9",
               "address": null,
               "city": null,
               "country": null,
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            },
            {
             "kind": "event",
             "title": "P10",
             "number": null,
             "reference": null,
             "start": {
              "date": "2026-06-02",
              "time": "10:00",
              "place": {
               "name": "P10",
               "address": null,
               "city": null,
               "country": null,
               "code": null,
               "timeZone": null
              }
             },
             "end": null,
             "costMinor": null,
             "currency": null,
             "details": null
            }
           ],
           "resolved": {},
           "expect": {
            "queries": [
             "P1",
             "P2",
             "P3",
             "P4",
             "P5",
             "P6",
             "P7",
             "P8"
            ]
           }
          }
         ]
        }
        """

    val JSON: String = PART_1 + PART_2 + PART_3 + PART_4
}
