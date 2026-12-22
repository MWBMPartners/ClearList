// Screenshots, PDFs and web shares of things that aren't a receipt or a booking: posters, product and restaurant pages,
// delivery notices, appointment cards, parking signs, warranties and articles. The task is the type, the facts that are
// there, and nothing for the ones that aren't.

import { doc, makeCase } from "../lib/case.mjs";
import {
  CITIES, clock, decimal, futureDate, GROCERIES, money, PEOPLE, printDate, printTime, RESTAURANTS, RETAILERS, SHOWS,
  testAddress, testPhone, testRef, VENUES,
} from "../lib/facts.mjs";

const TYPES = {
  poster(r, d, h) {
    d.field("title", h.show, h.show.toUpperCase());
    h.maybe("date", h.date, (s) => `${s} only`, h.printDate);
    h.maybe("time", h.time, (s) => `From ${s}`, h.printTime);
    d.field("venue", h.venue, `at ${h.venue}`);
    h.maybe("price", h.price, (s) => `Entry ${s}`, h.printMoney);
    d.add(r.pick(["Under 16s with an adult", "Tickets on the door", "All welcome"]));
  },
  product(r, d, h) {
    const name = r.pick(["kettle", "desk lamp", "rucksack", "frying pan", "tent", "headphones"]);
    d.field("title", `Sample ${name}`, `Sample ${name}`);
    h.maybe("price", h.price, (s) => `${s} incl. delivery`, h.printMoney);
    h.maybe("retailer", h.retailer, (s) => `Sold by ${s}`, (v) => v);
    if (d.fields.price) d.add(`Was ${h.printMoney(String(Number(h.price) + 900))}`);
    d.add(`★★★★☆ (${r.int(3, 900)} reviews)`, "Add to basket", "Customers also viewed: Sample toaster");
  },
  restaurant(r, d, h) {
    d.field("title", h.restaurant, h.restaurant);
    h.maybe("address", testAddress(r, h.city), (s) => s, (v) => v);
    h.maybe("phone", testPhone(r), (s) => `Call ${s}`, (v) => v);
    h.maybe("openingHours", `${r.int(11, 12)}:00-${r.int(21, 23)}:00`, (s) => `Open daily ${s}`, (v) => v);
    d.add(`"Lovely ${r.pick(["risotto", "noodles", "tart"])}" — a reviewer`, "Menu · Photos · Directions");
    d.absent("date");
  },
  delivery(r, d, h) {
    d.field("title", `Parcel from ${h.retailer}`, `Parcel from ${h.retailer}`);
    d.field("trackingNumber", h.ref, `Tracking ${h.ref}`);
    h.maybe("date", h.date, (s) => `Expected ${s}`, h.printDate);
    h.maybe("time", h.time, (s) => `after ${s}`, h.printTime);
    d.add(r.pick(["Out for delivery soon", "Your parcel is on its way", "We'll leave it in your safe place"]));
  },
  appointment(r, d, h) {
    const what = r.pick(["Bike service", "Boiler service", "Haircut", "Car MOT", "Window fitting"]);
    d.field("title", what, `Appointment: ${what}`);
    h.maybe("date", h.date, (s) => `Date ${s}`, h.printDate);
    h.maybe("time", h.time, (s) => `Time ${s}`, h.printTime);
    d.field("venue", h.venue, `Where: ${h.venue}`);
    d.add(`Give ${r.int(24, 48)} hours' notice to change.`);
  },
  parking(r, d, h) {
    d.field("title", `${h.city} permit zone`, `${h.city} permit zone`);
    const hours = `${r.int(7, 9)}:00-${r.int(17, 19)}:00`;
    d.field("hours", hours, `Mon-Sat ${hours}`);
    h.maybe("price", h.price, (s) => `${s} per hour`, h.printMoney);
    d.add(`Zone code ${r.int(100, 999)}`, "No return within 2 hours");
    d.absent("date");
  },
  warranty(r, d, h) {
    const what = r.pick(["Sample blender", "Example drill", "Fixture bicycle"]);
    d.field("title", what, `Warranty certificate — ${what}`);
    d.field("serialNumber", h.ref, `Serial ${h.ref}`);
    h.maybe("expiryDate", h.date, (s) => `Cover ends ${s}`, h.printDate);
    d.add(`Registered to ${r.pick(PEOPLE)}`, "Keep this with your proof of purchase.");
  },
  article(r, d, h) {
    const t = `${r.int(5, 12)} ways to store ${r.pick(GROCERIES).toLowerCase()}`;
    d.field("title", t, t);
    d.add(`By ${r.pick(PEOPLE)} · ${r.int(2, 9)} min read`, r.pick(["Keep it cool and dry.", "Most people get this wrong.", "A short guide for busy kitchens."]), "Subscribe to our newsletter");
    d.absent("date", "price", "venue");
  },
};

export function share(r, i) {
  const type = Object.keys(TYPES)[i % 8];
  const source = r.pick(["screenshot", "pdf", "web"]);
  const currency = r.pick(["GBP", "EUR", "USD"]);
  const moneyStyle = r.pick(["before", "code"]);
  const dateStyle = r.pick(["en-long", "en-short", "en-weekday", "iso", "fr-long", "de-long", "es-long"]);
  const timeStyle = r.pick(["24h", "12h"]);
  const d = doc(), missing = [], present = [];
  const city = r.pick(CITIES).name;
  const h = {
    show: r.pick(SHOWS), venue: r.pick(VENUES), restaurant: r.pick(RESTAURANTS), retailer: r.pick(RETAILERS), city,
    date: futureDate(r), time: clock(r, 9, 20), price: String(r.int(300, 9000)), ref: testRef(r, 8),
    printDate: (v) => printDate(v, dateStyle), printTime: (v) => printTime(v, timeStyle), printMoney: (v) => money(Number(v), currency, moneyStyle),
    maybe(name, value, line, show) {
      if (r.chance(0.3)) { d.absent(name); if (name === "price") d.absent("currency"); missing.push(name); return; }
      present.push(name);
      if (name === "price") { d.field(name, decimal(Number(value), currency), line(show(value))); d.claim("currency", currency, show(value)); }
      else d.field(name, value, line(show(value)));
    },
  };
  if (source === "screenshot") d.add(`${r.int(1, 12)}:${r.int(10, 59)}  5G ▮▮`, r.pick(["‹ Back", "Share  ···", "example.net"]));
  if (source === "web") d.add(`https://${type}.example/p/${r.int(100, 9999)}`, "Home > Sharing > Page", "Accept cookies?  Yes  No");
  if (source === "pdf") d.add(`${type}.pdf — 1 of ${r.int(1, 4)}`);
  d.fields.documentType = type;
  TYPES[type](r, d, h);
  if (source === "web") d.add("© Example Publishing", `${r.int(2, 40)} comments`);
  return makeCase({
    category: "shares", index: i, template: `${type}-${source}`, purpose: "share.extract", evidence: [d.text()],
    shape: [type, source, present.sort().join("+") || "-", "missing:" + missing.sort().join("+"), dateStyle].join("/"),
    expected: { fields: d.fields, evidence: d.evidence, critical: ["documentType", "date", "time", "price", "trackingNumber"].filter((k) => k in d.fields), missing },
  });
}
