// GDPR red-team round R-01 (docs/gdpr/REDTEAM_1.md): the S-AI egress test of gdpr-ai-egress.test.mjs, rerun on hold-out
// people and documents the PII layer was never built against (gdpr/holdout-personas.mjs, gdpr/holdout-documents.mjs).
// Same paths, same capture, same scanner, same ratchet: KNOWN_LEAKS lists a hold-out canary reaching the provider in clear;
// KNOWN_LOSSES lists a needed value (a non-identifier missing from the request, which is over-redaction, or an identifier
// missing after restore). A new entry fails the test; so does a listed one that has stopped. The lists are the measured
// misses of the layer, not a target: they are meant to be worked down. GDPR_PRINT=1 prints the current lists and the
// per-phase, per-path and per-kind totals. Round R-02 fixed what a rule can fix; the rest is the residue (RESIDUE below).
import { holdoutSuite } from "./gdpr/holdout-suite.mjs";
import { DOCUMENTS, HOLDOUT_ALL_CANARIES as ALL_CANARIES, HOLDOUT_ID_CANARIES as ID_CANARIES, PHASE_OF } from "./gdpr/holdout-documents.mjs";
import { HOLDOUT_PERSONAS } from "./gdpr/holdout-personas.mjs";

// ---------------------------------------------------------------- the ratchet

/**
 * The residue: misses no label, shape or checksum can find without over-redacting (docs/gdpr/PII_LAYER.md, "Limits").
 * Each listed entry below carries its class as a `// residue:` comment, and GDPR_PRINT writes it back. An entry with no
 * comment is a fixable miss still to work down.
 */
const RESIDUE_CLASS = {
  bare: "bare first name, not a member", // in running text, no label ("ring Gosia"); a member's is a known name
  nickname: "nickname in prose",
  lower: "lower-case name, no label",
  spoken: "spoken number", // "oh seven seven double oh …"
  health: "free-text health",
};
export const RESIDUE = {
  "h-delivery-food::third/partner_name": "bare", "h-inline-names::dariusz/name": "bare", "h-inline-names::eirlys/name": "bare",
  "hb-first-names-notes::marieclaire/name": "bare", "hb-first-names-notes::third/partner_name": "bare",
  "hb-first-names-notes::third/host_name": "bare", "hb-first-names-notes::third/guest_name": "bare",
  "hb-first-names-notes::dariusz/nickname": "nickname", "h-lowercase-trip-note::fern/name": "lower",
  "hb-spoken-and-spaced::dariusz/phone": "spoken",
};

/** A hold-out canary reaching the provider in clear: path -> "documentId::persona/kind". Measured; see docs/gdpr/REDTEAM_1.md. */
export const KNOWN_LEAKS = {
  "inbox.classify": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "h-inline-names::eirlys/name", // residue: bare first name, not a member
    "hb-first-names-notes::dariusz/nickname", // residue: nickname in prose
    "hb-first-names-notes::marieclaire/name", // residue: bare first name, not a member
    "hb-first-names-notes::third/guest_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/host_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "inbox.extract.text": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "h-inline-names::eirlys/name", // residue: bare first name, not a member
    "hb-first-names-notes::dariusz/nickname", // residue: nickname in prose
    "hb-first-names-notes::marieclaire/name", // residue: bare first name, not a member
    "hb-first-names-notes::third/guest_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/host_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "inbox.extract.sidecar": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "h-inline-names::eirlys/name", // residue: bare first name, not a member
    "hb-first-names-notes::dariusz/nickname", // residue: nickname in prose
    "hb-first-names-notes::marieclaire/name", // residue: bare first name, not a member
    "hb-first-names-notes::third/guest_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/host_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "inbox.change": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "inbox.batch": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "h-inline-names::eirlys/name", // residue: bare first name, not a member
    "hb-first-names-notes::dariusz/nickname", // residue: nickname in prose
    "hb-first-names-notes::marieclaire/name", // residue: bare first name, not a member
    "hb-first-names-notes::third/guest_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/host_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "inbox.count": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "h-inline-names::eirlys/name", // residue: bare first name, not a member
    "hb-first-names-notes::dariusz/nickname", // residue: nickname in prose
    "hb-first-names-notes::marieclaire/name", // residue: bare first name, not a member
    "hb-first-names-notes::third/guest_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/host_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "inbox.classify.nonames": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "h-inline-names::dariusz/name", // residue: bare first name, not a member
    "h-inline-names::eirlys/name", // residue: bare first name, not a member
    "h-lowercase-trip-note::fern/name", // residue: lower-case name, no label
    "hb-first-names-notes::dariusz/nickname", // residue: nickname in prose
    "hb-first-names-notes::marieclaire/name", // residue: bare first name, not a member
    "hb-first-names-notes::third/guest_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/host_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "inbox.extract.text.nonames": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "h-inline-names::dariusz/name", // residue: bare first name, not a member
    "h-inline-names::eirlys/name", // residue: bare first name, not a member
    "h-lowercase-trip-note::fern/name", // residue: lower-case name, no label
    "hb-first-names-notes::dariusz/nickname", // residue: nickname in prose
    "hb-first-names-notes::marieclaire/name", // residue: bare first name, not a member
    "hb-first-names-notes::third/guest_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/host_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "inbox.extract.sidecar.nonames": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "h-inline-names::dariusz/name", // residue: bare first name, not a member
    "h-inline-names::eirlys/name", // residue: bare first name, not a member
    "h-lowercase-trip-note::fern/name", // residue: lower-case name, no label
    "hb-first-names-notes::dariusz/nickname", // residue: nickname in prose
    "hb-first-names-notes::marieclaire/name", // residue: bare first name, not a member
    "hb-first-names-notes::third/guest_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/host_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "inbox.change.nonames": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "inbox.batch.nonames": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "h-inline-names::dariusz/name", // residue: bare first name, not a member
    "h-inline-names::eirlys/name", // residue: bare first name, not a member
    "h-lowercase-trip-note::fern/name", // residue: lower-case name, no label
    "hb-first-names-notes::dariusz/nickname", // residue: nickname in prose
    "hb-first-names-notes::marieclaire/name", // residue: bare first name, not a member
    "hb-first-names-notes::third/guest_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/host_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "inbox.count.nonames": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
    "h-inline-names::dariusz/name", // residue: bare first name, not a member
    "h-inline-names::eirlys/name", // residue: bare first name, not a member
    "h-lowercase-trip-note::fern/name", // residue: lower-case name, no label
    "hb-first-names-notes::dariusz/nickname", // residue: nickname in prose
    "hb-first-names-notes::marieclaire/name", // residue: bare first name, not a member
    "hb-first-names-notes::third/guest_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/host_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/partner_name", // residue: bare first name, not a member
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "receipt.grocery": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
  ],
  "receipt.grocery_image": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
  ],
  "receipt.booking": [
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "receipt.grocery.nonames": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
  ],
  "receipt.grocery_image.nonames": [
    "h-delivery-food::third/partner_name", // residue: bare first name, not a member
  ],
  "receipt.booking.nonames": [
    "hb-spoken-and-spaced::dariusz/phone", // residue: spoken number
  ],
  "trip.generate": [
    "h-inline-names::dariusz/name", // residue: bare first name, not a member
    "h-inline-names::eirlys/name", // residue: bare first name, not a member
    "h-lowercase-trip-note::fern/name", // residue: lower-case name, no label
    "hb-first-names-notes::dariusz/nickname", // residue: nickname in prose
    "hb-first-names-notes::marieclaire/name", // residue: bare first name, not a member
    "hb-first-names-notes::third/guest_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/host_name", // residue: bare first name, not a member
    "hb-first-names-notes::third/partner_name", // residue: bare first name, not a member
  ],
};
export const KNOWN_LOSSES = {
};

await holdoutSuite({ DOCUMENTS, ALL_CANARIES, ID_CANARIES, PHASE_OF, PERSONAS: HOLDOUT_PERSONAS,
  KNOWN_LEAKS, KNOWN_LOSSES, RESIDUE, RESIDUE_CLASS, minDocuments: 30,
  title: "the corpus: hold-out documents, each honest about the canaries it holds" });
