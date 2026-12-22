// Known providers (V2 brief §2.8, PLAN P4-4): who an item is from, told by the site it was shared from, before any AI.
// A provider suggests a type. It never files anything, never lifts a gate, and never overrides what the item itself prints.
//
// Only a host decides. A name in the text ("easyJet"), a link's label or a display name is never read, because anyone can
// write one. A host counts only as the listed domain itself or a subdomain of it, compared after the URL parser has
// lower-cased it and turned any other alphabet into punycode, so easyjet.com.example.net, my-easyjet.com, a Cyrillic
// "еasyjet.com" and https://easyjet.com@example.net are none of them easyJet.
//
// The page a capture was shared from is where the person was. A "From:" line in a pasted message is only what the message
// says of itself: it still suggests a type, and is marked `claimed` so the review screen can say so.
//
// The table is small on purpose and reviewed by hand: a row is the company's own domain, with no user pages on it. Pure.

import type { ItemSubtype } from "./item-type.ts";
import type { ExtractionInput } from "./adapter.ts";

type Provider = { id: string; subtype: ItemSubtype; hosts: readonly string[] };

const PROVIDERS: readonly Provider[] = [
  { id: "easyjet", subtype: "flight", hosts: ["easyjet.com"] },
  { id: "british-airways", subtype: "flight", hosts: ["ba.com", "britishairways.com"] },
  { id: "ryanair", subtype: "flight", hosts: ["ryanair.com"] },
  { id: "jet2", subtype: "flight", hosts: ["jet2.com"] },
  { id: "trainline", subtype: "train", hosts: ["thetrainline.com"] },
  { id: "lner", subtype: "train", hosts: ["lner.co.uk"] },
  { id: "avanti", subtype: "train", hosts: ["avantiwestcoast.co.uk"] },
  { id: "eurostar", subtype: "train", hosts: ["eurostar.com"] },
  { id: "national-express", subtype: "coach", hosts: ["nationalexpress.com"] },
  { id: "flixbus", subtype: "coach", hosts: ["flixbus.co.uk", "flixbus.com"] },
  { id: "brittany-ferries", subtype: "ferry", hosts: ["brittany-ferries.co.uk"] },
  { id: "po-ferries", subtype: "ferry", hosts: ["poferries.com"] },
  { id: "booking-com", subtype: "hotel", hosts: ["booking.com"] },
  { id: "hotels-com", subtype: "hotel", hosts: ["hotels.com"] },
  { id: "airbnb", subtype: "hotel", hosts: ["airbnb.com", "airbnb.co.uk"] },
  { id: "premier-inn", subtype: "hotel", hosts: ["premierinn.com"] },
  { id: "travelodge", subtype: "hotel", hosts: ["travelodge.co.uk"] },
  { id: "hertz", subtype: "carHire", hosts: ["hertz.com", "hertz.co.uk"] },
  { id: "europcar", subtype: "carHire", hosts: ["europcar.com", "europcar.co.uk"] },
  { id: "enterprise", subtype: "carHire", hosts: ["enterprise.com", "enterprise.co.uk"] },
  { id: "ticketmaster", subtype: "concert", hosts: ["ticketmaster.co.uk", "ticketmaster.com"] },
  { id: "see-tickets", subtype: "concert", hosts: ["seetickets.com"] },
  { id: "odeon", subtype: "cinema", hosts: ["odeon.co.uk"] },
  { id: "vue", subtype: "cinema", hosts: ["myvue.com"] },
  { id: "opentable", subtype: "restaurant", hosts: ["opentable.co.uk", "opentable.com"] },
  { id: "royal-mail", subtype: "delivery", hosts: ["royalmail.com"] },
  { id: "evri", subtype: "delivery", hosts: ["evri.com"] },
  { id: "dpd", subtype: "delivery", hosts: ["dpd.co.uk"] },
];
const BY_HOST = new Map(PROVIDERS.flatMap((p) => p.hosts.map((h) => [h, p] as const)));

export type KnownProvider = { id: string; subtype: ItemSubtype; claimed: boolean };

/** The provider whose domain `host` is, or is a subdomain of. `host` is as the URL parser writes it. */
function byHost(host: string): Provider | null {
  const labels = host.replace(/\.$/, "").split(".");
  for (let i = 0; i < labels.length - 1; i++) {
    const found = BY_HOST.get(labels.slice(i).join("."));
    if (found) return found;
  }
  return null;
}

function hostOf(url: string | null): string | null {
  if (!url) return null;
  try {
    const u = new URL(url);
    return u.protocol === "https:" || u.protocol === "http:" ? u.hostname : null;
  } catch { return null; }
}

/** The domains of a pasted message's "From:" lines, read from the address only: a display name is anybody's to choose. */
function senderHosts(text: string | null): string[] {
  const out: string[] = [];
  for (const line of (text ?? "").slice(0, 20_000).split(/\r\n|\r|\n/u)) {
    if (line.length > 300 || !/^[\s>*]*From\s*:/i.test(line)) continue;
    // The address is the last thing on the line, in angle brackets or bare: one inside a quoted name isn't it.
    const address = /(?:<[^<>\s@]{1,64}@([^<>\s@]{1,253})>|\s[^<>\s@"]{1,64}@([^<>\s@"]{1,253}))\s*$/.exec(line);
    const host = address && hostOf(`https://${address[1] ?? address[2]}/`);
    if (host) out.push(host);
  }
  return out;
}

/** Who the item is from, or null. The site it was shared from decides when there is one, known or not: a message on
 *  another site that says it is from an airline isn't believed. Two different senders in one text settle nothing. */
export function knownProvider(input: Pick<ExtractionInput, "url" | "text">): KnownProvider | null {
  const host = hostOf(input.url);
  if (host) {
    const p = byHost(host);
    return p && { id: p.id, subtype: p.subtype, claimed: false };
  }
  const senders = new Set(senderHosts(input.text).map(byHost));
  const [only] = senders;
  return senders.size === 1 && only ? { id: only.id, subtype: only.subtype, claimed: true } : null;
}
