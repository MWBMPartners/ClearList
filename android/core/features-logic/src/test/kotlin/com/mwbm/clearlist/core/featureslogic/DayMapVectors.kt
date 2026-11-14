package com.mwbm.clearlist.core.featureslogic

// The text of ios/ClearlistTests/DayMapVectors.json, the canonical file (holiday plan M9a), each line indented by 8 spaces.
// :app's M9VectorsSourcesTest fails when the two differ: edit the iOS file, then copy it here with that indent. A raw
// string, not a test resource, so the vectors reach ART through :compat:device as they are (as TravelVectors.kt).

/** The plans, pins, next-stop and link vectors iOS's DayMapTests read. */
internal object DayMapVectors {
    const val JSON: String =
        """
        {
         "available": true,
         "day": "2026-06-02",
         "defaultMode": "walk",
         "doc": "Day map vectors (M9a design 3.2), shared by iOS DayMapTests and Android DayMapTest. Day 2026-06-02, zone Europe/London; times are epoch seconds. plans are in DayOrder; point is null for a plan without a place; travelModeToNext is null when unset. pins: the placed, not crossed-out plans numbered from 1 with modeIn (the previous pin's travelModeToNext, else defaultMode). nextStop: each moment runs on the pins (allChecked: true marks every pin checked first). links: the Apple Maps and Google Maps URLs for a destination and mode, coordinates to 6 decimals.",
         "links": [
          {
           "apple": "https://maps.apple.com/?daddr=51.508112,-0.075949&dirflg=w",
           "google": "https://www.google.com/maps/dir/?api=1&destination=51.508112,-0.075949&travelmode=walking",
           "lat": 51.508112,
           "lng": -0.075949,
           "mode": "walk"
          },
          {
           "apple": "https://maps.apple.com/?daddr=51.508112,-0.075949&dirflg=d",
           "google": "https://www.google.com/maps/dir/?api=1&destination=51.508112,-0.075949&travelmode=driving",
           "lat": 51.508112,
           "lng": -0.075949,
           "mode": "drive"
          },
          {
           "apple": "https://maps.apple.com/?daddr=51.508112,-0.075949&dirflg=r",
           "google": "https://www.google.com/maps/dir/?api=1&destination=51.508112,-0.075949&travelmode=transit",
           "lat": 51.508112,
           "lng": -0.075949,
           "mode": "transit"
          },
          {
           "apple": "https://maps.apple.com/?daddr=51.500000,-0.100000&dirflg=w",
           "google": "https://www.google.com/maps/dir/?api=1&destination=51.500000,-0.100000&travelmode=walking",
           "lat": 51.5,
           "lng": -0.1,
           "mode": "walk"
          },
          {
           "apple": "https://maps.apple.com/?daddr=51.500000,-0.100000&dirflg=d",
           "google": "https://www.google.com/maps/dir/?api=1&destination=51.500000,-0.100000&travelmode=driving",
           "lat": 51.5,
           "lng": -0.1,
           "mode": "drive"
          },
          {
           "apple": "https://maps.apple.com/?daddr=51.500000,-0.100000&dirflg=r",
           "google": "https://www.google.com/maps/dir/?api=1&destination=51.500000,-0.100000&travelmode=transit",
           "lat": 51.5,
           "lng": -0.1,
           "mode": "transit"
          }
         ],
         "nextStop": [
          {
           "case": "today 11:00",
           "isToday": true,
           "now": 1780394400,
           "result": "B"
          },
          {
           "case": "today 14:30",
           "isToday": true,
           "now": 1780407000,
           "result": "E"
          },
          {
           "case": "today 17:00",
           "isToday": true,
           "now": 1780416000,
           "result": "B"
          },
          {
           "case": "another day",
           "isToday": false,
           "now": 1780394400,
           "result": "B"
          },
          {
           "case": "today before anything starts 08:00",
           "isToday": true,
           "now": 1780383600,
           "result": "B"
          },
          {
           "allChecked": true,
           "case": "all checked, another day",
           "isToday": false,
           "now": 1780394400,
           "result": "A"
          },
          {
           "allChecked": true,
           "case": "all checked, today 11:00",
           "isToday": true,
           "now": 1780394400,
           "result": "A"
          }
         ],
         "pins": [
          {
           "id": "A",
           "modeIn": "walk",
           "number": 1
          },
          {
           "id": "B",
           "modeIn": "drive",
           "number": 2
          },
          {
           "id": "C",
           "modeIn": "walk",
           "number": 3
          },
          {
           "id": "E",
           "modeIn": "walk",
           "number": 4
          },
          {
           "id": "F",
           "modeIn": "transit",
           "number": 5
          }
         ],
         "plans": [
          {
           "checked": true,
           "crossedOut": false,
           "id": "A",
           "lat": 51.5194,
           "lng": -0.127,
           "name": "Plan A",
           "start": 1780387200,
           "travelModeToNext": "drive"
          },
          {
           "checked": false,
           "crossedOut": false,
           "id": "B",
           "lat": 51.5128,
           "lng": -0.1269,
           "name": "Plan B",
           "start": null,
           "travelModeToNext": null
          },
          {
           "checked": false,
           "crossedOut": false,
           "id": "X",
           "lat": null,
           "lng": null,
           "name": "Plan X",
           "start": null,
           "travelModeToNext": null
          },
          {
           "checked": false,
           "crossedOut": false,
           "id": "C",
           "lat": 51.5081,
           "lng": -0.0759,
           "name": "Plan C",
           "start": 1780405200,
           "travelModeToNext": null
          },
          {
           "checked": false,
           "crossedOut": true,
           "id": "D",
           "lat": 51.5073,
           "lng": -0.1657,
           "name": "Plan D",
           "start": null,
           "travelModeToNext": null
          },
          {
           "checked": false,
           "crossedOut": false,
           "id": "E",
           "lat": 51.5055,
           "lng": -0.091,
           "name": "Plan E",
           "start": null,
           "travelModeToNext": "transit"
          },
          {
           "checked": false,
           "crossedOut": false,
           "id": "F",
           "lat": 51.5133,
           "lng": -0.1318,
           "name": "Plan F",
           "start": 1780412400,
           "travelModeToNext": null
          }
         ],
         "unplacedCount": 1,
         "zone": "Europe/London"
        }
        """
}
