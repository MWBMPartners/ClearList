# Smart Inbox deterministic parsers: ICS and schema.org JSON-LD

Written by S2-09 for S2-10, which builds the parsers (`_shared/ics.ts`, the adapters in `_shared/inbox/adapters/`) and their shared vectors. PLAN §5 puts deterministic parsing second among the cost levers: a calendar file or a page's structured data costs no model call and no task. The wire contract is `CONTRACT.md` (§8 for the actions, §17 for the domains).

## 0. Rules for every parser

- **Pure and bounded.** No network, no model, no database, no clock (the capture's time and zone come in `ExtractionInput`), no logs. The same input always gives the same output. Every loop is bounded by the limits below.
- **Same output, same validator.** A parser returns a `DeterministicResult`: a raw draft in the shape the model's schema returns (`schemas.ts`) and the evidence text it rests on: one line per value, written from the values themselves (`Starts: 2027-03-20 09:15`), as `adapters/booking.ts` does for reservations. The router validates it with `validateDraft`, exactly as a model's reply. A value the parser can't read is left empty; nothing is guessed.
- **Null when it can't read the input,** so the router goes on to the next adapter, then the model.
- **Personal data is not read.** Attendees, organizers, customers, contacts, e-mail addresses, phone numbers, account and payment details are never copied into a draft or the evidence.
- **Text values** are cleaned as the slice cleans them: HTML tags removed, entities decoded, control, hidden and bidi characters removed, whitespace collapsed, then cut at the field's bound (titles 200, places 300, names 200, addresses 500).

## 1. ICS import (RFC 5545) to plans

### 1.1 Input and limits

- **Detection.** A text item, a file's text (an `.ics` shared from Mail or Files arrives as `text/plain`: the envelope has no calendar type, and the bytes sniff as UTF-8 text) or a fetched page's text whose first non-blank line is `BEGIN:VCALENDAR` (any case, after an optional byte-order mark) and that holds `END:VCALENDAR`. The worker passes it as `StructuredData.ics`.
- **Limits.** At most 100,000 characters (the contract's text limit), 5,000 content lines after unfolding, 1,000 characters per value, 50 `VEVENT` components read, 20 plans proposed. Past a limit the rest is ignored and the import is flagged `truncated`.

### 1.2 Lexing

1. Lines end with CRLF or LF.
2. **Unfold:** a line that starts with a space or a tab continues the line before it; remove the line break and that one character.
3. A content line is `name *(";" param "=" value) ":" value`. Names and parameter names ignore case. A parameter value may be quoted (`"…"`), and then may hold `;`, `:` and `,`. A line that doesn't parse is skipped.
4. **Text values** (`SUMMARY`, `LOCATION`): `\\` is `\`, `\;` is `;`, `\,` is `,`, and `\n` or `\N` is a line break, which becomes a space.

### 1.3 Components

- Only `VEVENT` inside `VCALENDAR` makes plans. `VALARM` inside a `VEVENT` is ignored. `VTIMEZONE` is read only for its `TZID` (never for its rules). `VTODO`, `VJOURNAL` and `VFREEBUSY` are ignored.
- `METHOD:CANCEL` on the calendar, or `STATUS:CANCELLED` on an event, is not a plan: it is a cancellation notice for reconciliation (CONTRACT §15), keyed by the event's `UID` (S2-20: `reconcile.ts` reads it in the preflight and cancels the entity those UIDs name; an ICS plan's own UIDs are recorded as verified references when it is proposed, so the notice finds it). `STATUS:TENTATIVE` and `CONFIRMED` are plans.
- A `VEVENT` with `RECURRENCE-ID` (one changed occurrence of a series) is skipped.

### 1.4 One event, one plan

The raw draft is the booking schema's: `{bookings: [{kind: "event", title, reference: "", number: "", start, end, price: {amount: null, currency: "", quote: ""}}]}`, one entry per event, earliest start first. `proposeBookings` then makes the `trip.add_plans` action, as for any booking.

| ICS | Plan |
| --- | --- |
| `SUMMARY` | `title` (an event with no summary gets the plan's default title, "Event") |
| `LOCATION` | `start.place` |
| `DTSTART`, `DTEND`, `DURATION` | `start` and `end` (section 1.5) |
| `UID`, `SEQUENCE` | Not in the draft. `UID` is the event's stable reference for reconciliation: kept only as reconcile.ts's keyed hash, never shown or stored raw. A later delivery of the same `UID` with a higher `SEQUENCE` is an amendment. |
| `DESCRIPTION`, `URL`, `ATTENDEE`, `ORGANIZER`, `CONTACT`, `ATTACH`, `GEO`, `X-…` | Never read. |

### 1.5 Dates, times and zones

- **All-day** (`VALUE=DATE`, `YYYYMMDD`): `start.date` only, no time. `DTEND` of a date is exclusive: `end.date` is `DTEND` less one day, left out when it is `start.date`. No `DTEND`: one day. `DURATION:P<n>D`: `end.date` is `start.date` plus n less one days (n at most 366, else no end). A plan with only days is untimed (`start_date`, `end_date`); no midnight is invented.
- **A timed value is an exact instant**:
  - with `Z`, a UTC instant;
  - with `TZID`, the local time in that zone. A `TZID` is used when `ianaZone()` accepts it; else its last `Area/City` part when that is accepted (`/mozilla.org/20050126_1/Europe/Paris`); else it is unresolved;
  - with neither (a floating time), or an unresolved `TZID`, the local time in the capture's zone, and the import is flagged `zone_assumed` (S2-10 adds the flag), which keeps it in review.
- **A local time that doesn't exist** (a spring-forward gap) moves forward by the length of the gap; **an ambiguous one** (a fall-back hour) is its first occurrence (RFC 5545 §3.3.5).
- **Writing the endpoint.** The draft's `date` and `time` are the instant's wall time in the event's zone when the zone is known and the event has a `LOCATION` (so the validator keeps `time_zone`, which must rest on a place); otherwise its wall time in the capture's zone, with `time_zone` empty. Either way `proposeBookings` writes the same instant.
- **The end.** `DTEND` wins over `DURATION`. A timed `DURATION` (`P…W`, `D`, `H`, `M`, `S`) is added to the start instant; a negative one is ignored, and so is one longer than 366 days (`ICS_LIMITS.durationDays`, S2-18: a huge one threw an invalid-date error). An end before the start is dropped (the validator's `end_before_start`).

### 1.6 Recurrence

`RRULE`, `RDATE` and `EXDATE` are never expanded. The first occurrence (`DTSTART`) is the plan, and the import is flagged `recurrence_ignored` (S2-10 adds the flag), so it stays in review with "Only the first date was added".

### 1.7 Vectors (`IcsImportVectors.json`, S2-10)

Shared by `supabase/tests` and `ios/ClearlistTests`, identical copies. Each entry: `{name, ics, captured_at, time_zone, expect}`, where `expect` is `{plans: [TripPlanDraft as proposeBookings writes it], flags: [], notice: null}`, or `{notice: {kind: "cancellation", uid_present: true, uids: ["..."]}}` (the UIDs the calendar names, trimmed, each at most 255 characters, at most 50; reconciliation matches them, CONTRACT section 15), or `null` (not read). At least:

| Case | Expect |
| --- | --- |
| One all-day event | `start_date` only |
| A three-day all-day event (`DTEND` exclusive) | `start_date`, `end_date` two days later |
| A UTC event captured in `Europe/London` in summer | `starts_at` with `+01:00`, the same instant |
| A `TZID=Europe/Paris` event with a `LOCATION` | `starts_at` with `+01:00` or `+02:00` as the date has it; place set |
| The same without a `LOCATION`, captured in `America/New_York` | the same instant, written in the capture's zone |
| An unknown `TZID`; a floating time | local time in the capture's zone; flag `zone_assumed` |
| `DURATION:PT1H30M` | `ends_at` 90 minutes later |
| A folded `SUMMARY` with `\,`, `\;` and `\n` | one clean title |
| `RRULE:FREQ=WEEKLY` | one plan; flag `recurrence_ignored` |
| `METHOD:CANCEL`; `STATUS:CANCELLED` | a cancellation notice, no plan |
| 25 events | the earliest 20; flag `truncated` |
| `DTEND` before `DTSTART` | no end |
| 01:30 on 28 March 2027 in `Europe/London` (a gap) | 02:30 local, `+01:00` |
| 01:30 on 31 October 2027 in `Europe/London` (twice) | the first, `+01:00` |
| A `VALARM` inside the event; LF line ends | ignored; read the same |
| No `VEVENT`; text that isn't a calendar | `null` |
| `ATTENDEE`, `ORGANIZER` with e-mail addresses | none of them in the draft or the evidence |

## 2. schema.org JSON-LD

### 2.1 Common rules

- **Input:** the safe fetcher's JSON-LD blocks (`StructuredData.jsonLd`), flattened through arrays and `@graph` by `jsonLdNodes` (at most 200 nodes, depth 4). Microdata and RDFa are not read.
- **Types** match on the last segment of `@type` after `/` or `#` (`http://schema.org/Restaurant` is `Restaurant`); an array of types matches on any. `@id` references are never followed and no URL is fetched.
- **Numbers:** a JSON number, or a string of digits with at most four decimals (`"89.40"`). **Currencies:** three letters, upper-cased, checked by the validator. **Amounts** are read as printed and turned into minor units by the validator.
- **Dates:** `YYYY-MM-DD` is a day. A date-time with an offset or `Z` is an exact instant, written as section 1.5 writes one (the instant's wall time in the place's zone when known and a place is printed, else in the capture's zone). A date-time with no offset is a floating time (section 1.5, flag `zone_assumed`).
  - **Known gap for S2-10 to fix:** `adapters/booking.ts`'s `when()` keeps a reservation's printed date and time and drops its offset, and `proposeBookings` then reads it in the capture's zone. A flight that departs Amsterdam at `10:50+01:00`, captured in London, becomes 10:50 London time (an hour late in winter). Reservations should follow this rule.
- **Addresses:** a `PostalAddress` gives `address` (`streetAddress`, `postalCode`, joined with ", "), `city` (`addressLocality`) and `country` (`addressCountry`, or its `name`). A plain string is the address.
- **Several matching nodes:** the most specific type wins (a subtype over its parent, then the first in document order). One page makes at most one place, one invoice or one order; events, at most 20.

### 2.2 Restaurants and attractions to a saved place

Types and the `category` they give (`PLACE_CATEGORIES`):

| Types | `category` |
| --- | --- |
| `Restaurant`, `FastFoodRestaurant`, `FoodEstablishment`, `Winery` | `restaurant` |
| `CafeOrCoffeeShop`, `IceCreamShop` | `cafe` |
| `BarOrPub`, `Brewery`, `Distillery`, `NightClub` | `bar` |
| `Bakery` | `bakery` |
| `TouristAttraction`, `LandmarksOrHistoricalBuildings`, `AmusementPark`, `Zoo`, `Aquarium` | `attraction` |
| `Museum`, `ArtGallery` | `museum` |
| `Park` | `park` |
| `Store` and its subtypes | `shop` |
| `PerformingArtsTheater`, `MovieTheater`, `MusicVenue`, `EventVenue`, `StadiumOrArena` | `venue` |
| `LocalBusiness`, `LodgingBusiness`, `Place` | `other` |

- **Fields:** `name` (required; no name, no place), the address fields (section 2.1), `url` (the node's own http or https `url`, else the shared page). Never read: `telephone`, `email`, `openingHours`, `geo`, `review`, `aggregateRating`, `priceRange`, `menu`.
- **Raw draft:** the link schema's `{kind: "place", title, description, place: {name, address, city, country, category}}` (title and description from the page's metadata, as now). It proposes `list.add_link` and the typed draft `place.save {name, url, address?, city?, country?, category}` behind `domain:places`.

### 2.3 Events

`Event` and its subtypes (`MusicEvent`, `TheaterEvent`, `SportsEvent`, `Festival`, `ComedyEvent`, `ExhibitionEvent`, `ScreeningEvent`, `FoodEvent`, `BusinessEvent`, `SocialEvent`, `ChildrensEvent`, `DanceEvent`, `LiteraryEvent`, `EducationEvent`). An `EventReservation` stays a booking (`adapters/booking.ts`).

- `name` is `title`; `startDate` and `endDate` are `start` and `end` (a date is a day, and an `endDate` day is inclusive, unlike ICS); `location` is the place (a `Place`'s name, else its address; a `VirtualLocation` gives none).
- `eventStatus`: `EventCancelled` makes a cancellation notice (no plan); `EventPostponed` makes no plan and the import goes to review; `EventRescheduled` and `EventScheduled` (or none) make a plan.
- `offers` are not read: a listing isn't a purchase.
- The raw draft is the booking schema's, `kind: "event"`, with no reference. **It never auto-files:** a page that lists an event proves no booking. S2-10 adds the review reason `not_booked`.

### 2.4 Invoices

`Invoice` (as in e-mail and billing-page markup).

| schema.org | Draft (`invoice` schema) |
| --- | --- |
| `provider` (an `Organization` or a `LocalBusiness` type; a `Person` is never read) | `supplier` |
| `confirmationNumber`, else `identifier` | `reference` (the validator's reference rules) |
| `paymentDueDate`, else `paymentDue` | `due_on` (its day) |
| `totalPaymentDue` (`MonetaryAmount` `value`+`currency`, or `PriceSpecification` `price`+`priceCurrency`) | `amount_due` and `currency` |
| `paymentStatus` | `PaymentComplete`: `paid`, with the evidence line `Status: paid in full`; `PaymentDue`, `PaymentPastDue` or `PaymentDeclined`: `due`; absent: `unknown` |
| `customer`, `accountId`, `paymentMethod`, `paymentMethodId`, `broker`, `billingPeriod`, `minimumPaymentDue` | Never read. |

There is no issue date in schema.org's Invoice, so `issued_on` stays empty, and a paid invoice read from markup has no `spent_on` for `expense.create`: it goes to review with its draft. `referencesOrder` is read as an `Order` (section 2.5) only when it is its own node.

### 2.5 Orders

`Order` (order confirmations).

| schema.org | Draft (`receipt` schema, `kind: "shop"`) |
| --- | --- |
| `seller`, else `merchant` (an `Organization` name) | `merchant` |
| `orderDate` | `purchased_on` (its day) |
| `orderNumber` | Not in the receipt draft: an evidence line `Order number: …`, so reconciliation (CONTRACT §15) reads it as the order's reference. |
| `acceptedOffer[]` (`Offer`: `itemOffered.name`, `price`, `priceCurrency`, `eligibleQuantity.value`) or `orderedItem[]` (`OrderItem`: `orderedItem.name`, `orderQuantity`) | `items[] {name, quantity, amount}`. With a quantity n over 1, the line's amount is n × the unit price, and its evidence line prints both (`2 x Desk lamp @ GBP 9.00 = GBP 18.00`), so the amount rests on a printed figure. At most 200. |
| `price` + `priceCurrency` on the order, else `partOfInvoice.totalPaymentDue` | `total` and `currency`. With no total, the totals check is `unchecked` and the receipt is reviewed. |
| `discount` (a number) | `savings` |
| `orderStatus` | `OrderCancelled`: a cancellation notice; `OrderReturned`: a refund notice (both for reconciliation); anything else: the receipt. |
| `customer`, `billingAddress`, `paymentMethod`, `paymentMethodId`, `confirmationNumber` of a payment | Never read. |

It proposes `receipt.create` and the typed draft `budget.expense` behind `domain:budget`.

### 2.6 Vectors (`JsonLdDomainVectors.json`, S2-10)

Shared like the ICS vectors. Each entry: `{name, blocks, page_url, captured_at, time_zone, expect}`, where `expect` is `{domain, draft, action_kind, typed_drafts: [{kind, draft}], flags, notice}` (the validated draft and what is proposed) or `null`. At least: a `Restaurant` with a `PostalAddress`; a `CafeOrCoffeeShop` inside an `@graph`; a page with both `LocalBusiness` and `Restaurant` nodes (the `Restaurant` wins); a `Museum` with `@type` as a full URL; a `MusicEvent` with an offset date-time; an `Event` with only dates; an `EventCancelled`; an `Invoice` with `PaymentComplete`; an `Invoice` that is due, with a `Person` as provider (no supplier: not read); an `Order` with two offers, one of quantity 2; an `OrderCancelled`; an `Order` with no total; a node with an e-mail address and a telephone (neither in the output); 250 nodes (only the first 200 read).
