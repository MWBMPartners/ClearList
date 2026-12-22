// Booking, ticket and email confirmations: flights, hotels, trains, events, tables and car hire, as new, amended or
// cancelled. Some carry the person's trips as context, so the right trip has to be chosen (matching, not extraction).

import { doc, makeCase } from "../lib/case.mjs";
import {
  addDays, AIRLINES, CITIES, clock, decimal, futureDate, HOTELS, LOCALE_OF_DATE, money, PEOPLE, printDate, printTime,
  RAILS, RESTAURANTS, SHOWS, testAddress, testEmail, testRef, VENUES, minutesOf, timeOf,
} from "../lib/facts.mjs";

const KINDS = ["flight", "hotel", "train", "event", "table", "car"];
const AUTO = new Set(["flight", "hotel", "train", "event"]);
const FRAMES = ["email", "app", "pdf", "forwarded"];

export function booking(r, i) {
  const kind = KINDS[i % KINDS.length];
  const status = r.pick(["confirmed", "confirmed", "confirmed", "confirmed", "amended", "cancelled"]);
  const frame = r.pick(FRAMES);
  const dateStyle = r.pick(["en-long", "en-short", "en-weekday", "iso", "gb-numeric", "us-numeric", "en-us-long", "fr-long", "de-long", "es-long", "de-numeric"]);
  const timeStyle = r.pick(["24h", "24h", "12h", "h"]);
  const locale = LOCALE_OF_DATE[dateStyle] ?? "en_GB";
  const [from, to] = r.sample(CITIES, 2);
  const startDate = futureDate(r);
  const nights = r.int(1, 9);
  const startTime = clock(r, 6, 18);
  const endTime = timeOf(minutesOf(startTime) + r.int(4, 30) * 10);
  const currency = r.pick(["GBP", "EUR", "USD"]);
  const style = r.pick(currency === "EUR" ? ["before", "comma", "code"] : ["before", "code"]);
  const reference = testRef(r);
  const person = r.pick(PEOPLE);
  const printZone = r.chance(0.35);
  const printPrice = r.chance(0.7);
  const total = r.int(1500, 90000);
  const d = doc();
  const D = (iso) => printDate(iso, dateStyle), T = (t) => printTime(t, timeStyle);

  const heading = {
    confirmed: r.pick(["Booking confirmed", "Your reservation is confirmed", "You're all set", "E-ticket and receipt"]),
    amended: r.pick(["Your booking has changed", "Updated confirmation", "Schedule change to your booking"]),
    cancelled: r.pick(["Your booking has been cancelled", "Cancellation confirmed", "CANCELLED — booking withdrawn"]),
  }[status];

  if (frame === "email") d.add(`From: bookings@${kind}.example`, `To: ${testEmail(person, r)}`, `Subject: ${heading} (${reference})`, "", `Dear ${person},`);
  if (frame === "forwarded") d.add("---------- Forwarded message ----------", `From: ${r.pick(PEOPLE)}`, "FYI, see below.", "", `> ${heading}`);
  if (frame === "app") d.add("9:41    ▮▮▮", "< My trips", "");
  if (frame === "pdf") d.add(`Document ${r.int(100, 999)} — page 1 of 1`, "");
  d.field("status", status, heading);
  d.field("reference", reference, r.pick([`Booking reference: ${reference}`, `Confirmation no. ${reference}`, `Ref ${reference}`, `PNR ${reference}`]));

  const old = addDays(startDate, -r.int(1, 6));
  const dateLine = (label) => status === "amended" ? `${label}: ${D(startDate)} (previously ${D(old)})` : `${label}: ${D(startDate)}`;
  let provider, matchCity = to;

  if (kind === "flight") {
    provider = r.pick(AIRLINES);
    const flight = `ZZ${r.int(100, 9999)}`;
    d.field("provider", provider, `${provider} — flight ${flight}`);
    d.field("flightNumber", flight, `Flight ${flight}`);
    d.field("from", from.name, `From: ${from.name} (${from.code})`);
    d.field("to", to.name, `To: ${to.name} (${to.code})`);
    d.field("startDate", startDate, dateLine("Departure date"));
    d.field("startTime", startTime, `Departs ${T(startTime)}${printZone ? ` local time (${from.zone})` : ""}`);
    d.field("endTime", endTime, `Arrives ${T(endTime)}`);
    d.add(`Boarding closes ${T(timeOf(minutesOf(startTime) - 30))}`);
  } else if (kind === "train") {
    provider = r.pick(RAILS);
    d.field("provider", provider, `${provider} mobile ticket`);
    d.field("from", from.name, `${r.pick(["Outbound from", "Departing", "From"])} ${from.name}, Central station`);
    d.field("to", to.name, `Arriving ${to.name}, Junction station`);
    d.field("startDate", startDate, dateLine("Travel date"));
    d.field("startTime", startTime, `Dep ${T(startTime)}${printZone ? ` (${from.zone})` : ""}`);
    d.field("endTime", endTime, `Arr ${T(endTime)}`);
    d.add(`Coach ${r.pick([..."ABCDEF"])} seat ${r.int(1, 80)}`);
  } else if (kind === "hotel") {
    provider = r.pick(HOTELS);
    const endDate = addDays(startDate, nights);
    d.field("provider", provider, provider);
    d.field("venue", provider, `Your stay at ${provider}, ${to.name}`);
    d.add(testAddress(r, to.name));
    d.field("startDate", startDate, dateLine("Check-in"));
    d.field("startTime", "15:00", `Check-in from ${T("15:00")}${printZone ? ` (${to.zone})` : ""}`);
    d.field("endDate", endDate, `Check-out: ${D(endDate)} by ${T("11:00")}`);
    d.claim("endTime", "11:00", d.lines.at(-1));
    d.add(`${nights} night${nights > 1 ? "s" : ""}, ${r.int(1, 2)} guest(s)`, `Free cancellation until ${D(addDays(startDate, -2))}`);
  } else if (kind === "event") {
    provider = r.pick(VENUES);
    const show = r.pick(SHOWS);
    d.field("provider", provider, `Box office: ${provider}`);
    d.field("title", show, show);
    d.field("venue", provider, `Venue: ${provider}, ${to.name}`);
    d.field("startDate", startDate, dateLine("Date"));
    d.field("startTime", startTime, `Show starts ${T(startTime)}${printZone ? ` (${to.zone})` : ""}`);
    d.add(`Doors ${T(timeOf(minutesOf(startTime) - 45))}`, `Seat ${r.pick([..."GHJKL"])}${r.int(1, 30)}`);
  } else if (kind === "table") {
    provider = r.pick(RESTAURANTS);
    d.field("provider", provider, `Your table at ${provider}`);
    d.field("venue", provider, `${provider}, ${to.name}`);
    d.field("startDate", startDate, dateLine("When"));
    d.field("startTime", startTime, `Time ${T(startTime)}${printZone ? ` (${to.zone})` : ""}`);
    const size = String(r.int(2, 8));
    d.field("partySize", size, `Party of ${size}`);
    d.add("Please tell us about allergies when you arrive.");
  } else {
    provider = `${r.pick(["Sample", "Fixture", "Placeholder"])} Car Hire`;
    const endDate = addDays(startDate, nights);
    d.field("provider", provider, provider);
    d.field("venue", `${to.name} Airport`, `Pick-up desk: ${to.name} Airport`);
    d.field("startDate", startDate, dateLine("Pick-up date"));
    d.field("startTime", startTime, `Pick-up time ${T(startTime)}${printZone ? ` (${to.zone})` : ""}`);
    d.field("endDate", endDate, `Return date: ${D(endDate)}`);
    d.add(`Bring your driving licence. Vehicle group ${r.pick([..."ABCD"])}.`);
  }
  if (printZone) d.claim("timeZone", kind === "flight" || kind === "train" ? from.zone : to.zone, d.evidence.startTime);
  else d.absent("timeZone");

  if (printPrice) {
    d.claim("currency", currency, money(total, currency, style));
    d.field("total", decimal(total, currency), `${status === "cancelled" ? "Amount to be refunded" : "Total price"} ${money(total, currency, style)}`);
  } else d.absent("total", "currency");

  if (status === "cancelled") d.add("No further action is needed.");
  d.add(r.pick([`Manage your booking: https://${kind}.example/manage`, "Terms apply. See example.org/terms.", `Questions? help@${kind}.example`]));

  // Trips the person already has. The matching one covers the start date in the destination city.
  const context = {}, actions = [];
  const linking = r.pick(["match", "match", "nomatch", "none"]);
  if (linking !== "none") {
    const other = r.pick(CITIES.filter((c) => c !== matchCity));
    const trips = [{ id: `trip-${r.int(1000, 9999)}`, name: `${other.name} break`, city: other.name, start: addDays(startDate, 20), end: addDays(startDate, 24) }];
    if (linking === "match") {
      const id = `trip-${r.int(10000, 99999)}`;
      trips.push({ id, name: `${matchCity.name} trip`, city: matchCity.name, start: addDays(startDate, -1), end: addDays(startDate, 12) });
      actions.push({ kind: "filing.propose", targetId: id, params: {} });
    } else {
      // Right city, wrong month: must not be linked.
      trips.push({ id: `trip-${r.int(10000, 99999)}`, name: `${matchCity.name} trip (spring)`, city: matchCity.name, start: addDays(startDate, -90), end: addDays(startDate, -85) });
    }
    context.trips = r.shuffle(trips);
  }

  d.fields.kind = kind;
  const silent = status === "confirmed" && AUTO.has(kind);
  return makeCase({
    category: "bookings", index: i, template: `${kind}-${frame}`, purpose: "booking.extract", evidence: [d.text()], context, locale,
    shape: [kind, status, dateStyle, timeStyle, printZone ? "zone" : "-", printPrice ? currency : "noprice", `trip:${linking}`].join("/"),
    expected: {
      decision: silent ? "silent" : "review", autoClass: AUTO.has(kind) ? `booking.${kind}` : null,
      fields: d.fields, evidence: d.evidence, actions,
      critical: ["reference", "startDate", "startTime", "status", "total", "currency", "timeZone"].filter((k) => k in d.fields),
      missing: printPrice ? [] : ["total"],
    },
  });
}
