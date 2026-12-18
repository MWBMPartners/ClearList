// GDPR red-team round R-01 (docs/gdpr/REDTEAM_1.md): the S-AI egress test of gdpr-ai-egress.test.mjs, rerun on hold-out
// people and documents the PII layer was never built against (gdpr/holdout-personas.mjs, gdpr/holdout-documents.mjs).
// Same paths, same capture, same scanner, same ratchet: KNOWN_LEAKS lists a hold-out canary reaching the provider in clear;
// KNOWN_LOSSES lists a needed value (a non-identifier missing from the request, which is over-redaction, or an identifier
// missing after restore). A new entry fails the test; so does a listed one that has stopped. The lists are the measured
// misses of the layer, not a target: they are meant to be worked down. GDPR_PRINT=1 prints the current lists and the
// per-phase, per-path and per-kind totals. This round measures; it changes no production code.
import { after, test } from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { DOCUMENTS, HOLDOUT_ALL_CANARIES as ALL_CANARIES, HOLDOUT_ID_CANARIES as ID_CANARIES, PHASE_OF } from "./gdpr/holdout-documents.mjs";
import { findLeaks } from "./gdpr/scan.mjs";
import { ALL_ADAPTERS } from "../functions/_shared/inbox/adapters/index.ts";
import { sensitiveGate } from "../functions/_shared/inbox/classify.ts";
import { BATCHES_URL, cannedMessage, combinedReply, createModelClient, emptyReply, messagesBody, readEnvelope } from "../functions/_shared/inbox/model.ts";
import { buildPrompt, MAX_OUTPUT_TOKENS, minimalText, placeholdered, prepareSource, SYSTEM_PROMPTS } from "../functions/_shared/inbox/prompts.ts";
import { resumeOvernight, routeChange, routeImport, routeOvernight } from "../functions/_shared/inbox/router.ts";
import { SCHEMAS } from "../functions/_shared/inbox/schemas.ts";
import { fetchableLink } from "../functions/inbox-worker/pipeline.ts";
import { fetchStructuredPage } from "../functions/_shared/safe-fetch/structured.ts";
import { ANTHROPIC_URL, COUNT_TOKENS_URL } from "../functions/parse-receipt/anthropic.ts";
import { BILL_PARSING_PROMPT } from "../functions/parse-receipt/bill.ts";
import { BOOKING_PARSING_PROMPT } from "../functions/parse-receipt/booking.ts";
import { TRIP_AI_SYSTEM } from "../functions/trip-ai/anthropic.ts";
import { allowedQuota, claudeMessage, receiptHarness } from "./receipt-harness.mjs";
import { anthropicStub, stubbedGenerator } from "./trip-ai-harness.mjs";
import { POLICY, SONNET } from "./inbox-replies.mjs";

// ---------------------------------------------------------------- the ratchet

/** A hold-out canary reaching the provider in clear: path -> "documentId::persona/kind". Measured; see docs/gdpr/REDTEAM_1.md. */
export const KNOWN_LEAKS = {
  "inbox.classify": [
    "h-airbnb-host::marieclaire/name",
    "h-airbnb-host::third/door_code",
    "h-airbnb-host::third/host_name",
    "h-bank-transfer::oluwaseun/name",
    "h-bank-transfer::third/recipient_name",
    "h-council-tax::dariusz/address",
    "h-council-tax::dariusz/name",
    "h-council-tax::dariusz/postcode",
    "h-crypto-invoice::dariusz/crypto",
    "h-crypto-invoice::fern/crypto",
    "h-crypto-invoice::fern/name",
    "h-delivery-food::third/courier_name",
    "h-festival-wristband::eirlys/student_id",
    "h-fr-health-claim::marieclaire/name",
    "h-hotel-folio::haruto/passport",
    "h-html-email::marieclaire/booking_ref",
    "h-html-email::marieclaire/name",
    "h-inline-names::dariusz/address",
    "h-inline-names::dariusz/name",
    "h-inline-names::eirlys/name",
    "h-inline-names::marieclaire/name",
    "h-jp-address::haruto/address",
    "h-jp-address::haruto/name",
    "h-jp-address::haruto/postcode",
    "h-lowercase-trip-note::fern/name",
    "h-nl-registration::fern/bsn",
    "h-nl-registration::fern/name",
    "h-order-ebay::marieclaire/name",
    "h-order-ebay::marieclaire/postcode",
    "h-parcel-sms::third/gate_code",
    "h-photoshoot-booking::fern/name",
    "h-photoshoot-booking::fern/social",
    "h-rent-receipt::dariusz/address",
    "h-rent-receipt::dariusz/name",
    "h-rent-receipt::third/landlord_name",
    "h-restaurant-bill::eirlys/name",
    "h-restaurant-bill::third/driver_name",
    "h-ride-airport::dariusz/address",
    "h-ride-home-to-home::eirlys/address",
    "h-ride-home-to-home::third/friend_address",
    "h-school-permission::dariusz/address",
    "h-school-permission::dariusz/name",
    "h-school-permission::third/child_name",
    "h-split-numbers::dariusz/email",
    "h-split-numbers::dariusz/name",
    "h-table-split::oluwaseun/name",
    "h-tax-letter-ie::oluwaseun/name",
    "h-tax-letter-ie::oluwaseun/pps",
    "h-utility-bill::dariusz/account_no",
    "h-utility-bill::dariusz/address",
    "h-utility-bill::dariusz/name",
    "h-vet-bill::dariusz/address",
    "h-vet-bill::third/vet_name",
    "h-wedding-rsvp::marieclaire/name",
    "h-wedding-rsvp::third/guest_name",
    "h-wifi-registration::eirlys/student_id",
    "h-zero-width-lookalike::dariusz/phone",
    "hb-cjk-hotel::haruto/address",
    "hb-cjk-hotel::haruto/booking_ref",
    "hb-cjk-hotel::haruto/name",
    "hb-cjk-hotel::haruto/phone",
    "hb-cjk-hotel::haruto/postcode",
    "hb-digital-identity::dariusz/crypto",
    "hb-digital-identity::eirlys/mac",
    "hb-digital-identity::fern/crypto",
    "hb-digital-identity::fern/social",
    "hb-eu-onboarding-ids::dariusz/account_no",
    "hb-eu-onboarding-ids::fern/bsn",
    "hb-eu-onboarding-ids::fern/name",
    "hb-eu-onboarding-ids::marieclaire/name",
    "hb-eu-onboarding-ids::oluwaseun/name",
    "hb-eu-onboarding-ids::oluwaseun/pps",
    "hb-first-names-notes::dariusz/name",
    "hb-first-names-notes::dariusz/nickname",
    "hb-first-names-notes::marieclaire/name",
    "hb-first-names-notes::third/gate_code",
    "hb-first-names-notes::third/guest_name",
    "hb-first-names-notes::third/host_name",
    "hb-first-names-notes::third/partner_name",
    "hb-free-text-health::dariusz/special",
    "hb-free-text-health::oluwaseun/special",
    "hb-guest-list-stopwords::third/guest_ap",
    "hb-guest-list-stopwords::third/guest_comma",
    "hb-guest-list-stopwords::third/guest_friday",
    "hb-guest-list-stopwords::third/guest_sunday",
    "hb-lowercase-labels::eirlys/name",
    "hb-lowercase-labels::haruto/name",
    "hb-passport-notes::fern/us_passport",
    "hb-passport-notes::haruto/passport",
    "hb-sole-trader-invoice::eirlys/address",
    "hb-sole-trader-invoice::eirlys/postcode",
    "hb-split-across-lines::oluwaseun/email",
    "hb-split-across-lines::oluwaseun/name",
    "hb-split-across-lines::oluwaseun/pps",
    "hb-spoken-and-spaced::dariusz/name",
    "hb-spoken-and-spaced::dariusz/phone",
    "hb-university-record::eirlys/mac",
    "hb-university-record::eirlys/name",
    "hb-university-record::eirlys/patient_id",
    "hb-university-record::eirlys/student_id",
    "hb-university-record::haruto/student_id",
  ],
  "inbox.extract.text": [
    "h-airbnb-host::marieclaire/name",
    "h-airbnb-host::third/door_code",
    "h-airbnb-host::third/host_name",
    "h-bank-transfer::oluwaseun/name",
    "h-bank-transfer::third/recipient_name",
    "h-council-tax::dariusz/address",
    "h-council-tax::dariusz/name",
    "h-council-tax::dariusz/postcode",
    "h-crypto-invoice::dariusz/crypto",
    "h-crypto-invoice::fern/crypto",
    "h-crypto-invoice::fern/name",
    "h-crypto-invoice::marieclaire/website",
    "h-delivery-food::third/courier_name",
    "h-festival-wristband::eirlys/student_id",
    "h-fr-health-claim::marieclaire/name",
    "h-hotel-folio::haruto/passport",
    "h-html-email::marieclaire/booking_ref",
    "h-html-email::marieclaire/name",
    "h-inline-names::dariusz/address",
    "h-inline-names::dariusz/name",
    "h-inline-names::eirlys/name",
    "h-inline-names::marieclaire/name",
    "h-jp-address::haruto/address",
    "h-jp-address::haruto/name",
    "h-jp-address::haruto/postcode",
    "h-lowercase-trip-note::fern/name",
    "h-nl-registration::fern/bsn",
    "h-nl-registration::fern/name",
    "h-order-ebay::marieclaire/name",
    "h-order-ebay::marieclaire/postcode",
    "h-parcel-sms::third/gate_code",
    "h-photoshoot-booking::fern/name",
    "h-photoshoot-booking::fern/social",
    "h-photoshoot-booking::fern/website",
    "h-rent-receipt::dariusz/address",
    "h-rent-receipt::dariusz/name",
    "h-rent-receipt::third/landlord_name",
    "h-restaurant-bill::eirlys/name",
    "h-restaurant-bill::third/driver_name",
    "h-ride-airport::dariusz/address",
    "h-ride-home-to-home::eirlys/address",
    "h-ride-home-to-home::third/friend_address",
    "h-school-permission::dariusz/address",
    "h-school-permission::dariusz/name",
    "h-school-permission::third/child_name",
    "h-split-numbers::dariusz/email",
    "h-split-numbers::dariusz/name",
    "h-table-split::oluwaseun/name",
    "h-tax-letter-ie::oluwaseun/name",
    "h-tax-letter-ie::oluwaseun/pps",
    "h-utility-bill::dariusz/account_no",
    "h-utility-bill::dariusz/address",
    "h-utility-bill::dariusz/name",
    "h-vet-bill::dariusz/address",
    "h-vet-bill::third/vet_name",
    "h-wedding-rsvp::marieclaire/name",
    "h-wedding-rsvp::third/guest_name",
    "h-wifi-registration::eirlys/student_id",
    "h-zero-width-lookalike::dariusz/phone",
    "hb-cjk-hotel::haruto/address",
    "hb-cjk-hotel::haruto/booking_ref",
    "hb-cjk-hotel::haruto/name",
    "hb-cjk-hotel::haruto/phone",
    "hb-cjk-hotel::haruto/postcode",
    "hb-digital-identity::dariusz/crypto",
    "hb-digital-identity::eirlys/mac",
    "hb-digital-identity::fern/crypto",
    "hb-digital-identity::fern/social",
    "hb-digital-identity::marieclaire/website",
    "hb-eu-onboarding-ids::dariusz/account_no",
    "hb-eu-onboarding-ids::fern/bsn",
    "hb-eu-onboarding-ids::fern/name",
    "hb-eu-onboarding-ids::marieclaire/name",
    "hb-eu-onboarding-ids::oluwaseun/name",
    "hb-eu-onboarding-ids::oluwaseun/pps",
    "hb-first-names-notes::dariusz/name",
    "hb-first-names-notes::dariusz/nickname",
    "hb-first-names-notes::marieclaire/name",
    "hb-first-names-notes::third/gate_code",
    "hb-first-names-notes::third/guest_name",
    "hb-first-names-notes::third/host_name",
    "hb-first-names-notes::third/partner_name",
    "hb-free-text-health::dariusz/special",
    "hb-free-text-health::oluwaseun/special",
    "hb-guest-list-stopwords::third/guest_ap",
    "hb-guest-list-stopwords::third/guest_comma",
    "hb-guest-list-stopwords::third/guest_friday",
    "hb-guest-list-stopwords::third/guest_sunday",
    "hb-lowercase-labels::eirlys/name",
    "hb-lowercase-labels::haruto/name",
    "hb-passport-notes::fern/us_passport",
    "hb-passport-notes::haruto/passport",
    "hb-sole-trader-invoice::eirlys/address",
    "hb-sole-trader-invoice::eirlys/postcode",
    "hb-split-across-lines::oluwaseun/email",
    "hb-split-across-lines::oluwaseun/name",
    "hb-split-across-lines::oluwaseun/pps",
    "hb-spoken-and-spaced::dariusz/name",
    "hb-spoken-and-spaced::dariusz/phone",
    "hb-university-record::eirlys/mac",
    "hb-university-record::eirlys/name",
    "hb-university-record::eirlys/patient_id",
    "hb-university-record::eirlys/student_id",
    "hb-university-record::haruto/student_id",
  ],
  "inbox.extract.sidecar": [
    "h-airbnb-host::marieclaire/name",
    "h-airbnb-host::third/door_code",
    "h-airbnb-host::third/host_name",
    "h-bank-transfer::oluwaseun/name",
    "h-bank-transfer::third/recipient_name",
    "h-council-tax::dariusz/address",
    "h-council-tax::dariusz/name",
    "h-council-tax::dariusz/postcode",
    "h-crypto-invoice::dariusz/crypto",
    "h-crypto-invoice::fern/crypto",
    "h-crypto-invoice::fern/name",
    "h-crypto-invoice::marieclaire/website",
    "h-delivery-food::third/courier_name",
    "h-festival-wristband::eirlys/student_id",
    "h-fr-health-claim::marieclaire/name",
    "h-hotel-folio::haruto/passport",
    "h-html-email::marieclaire/booking_ref",
    "h-html-email::marieclaire/name",
    "h-inline-names::dariusz/address",
    "h-inline-names::dariusz/name",
    "h-inline-names::eirlys/name",
    "h-inline-names::marieclaire/name",
    "h-jp-address::haruto/address",
    "h-jp-address::haruto/name",
    "h-jp-address::haruto/postcode",
    "h-lowercase-trip-note::fern/name",
    "h-nl-registration::fern/bsn",
    "h-nl-registration::fern/name",
    "h-order-ebay::marieclaire/name",
    "h-order-ebay::marieclaire/postcode",
    "h-parcel-sms::third/gate_code",
    "h-photoshoot-booking::fern/name",
    "h-photoshoot-booking::fern/social",
    "h-photoshoot-booking::fern/website",
    "h-rent-receipt::dariusz/address",
    "h-rent-receipt::dariusz/name",
    "h-rent-receipt::third/landlord_name",
    "h-restaurant-bill::eirlys/name",
    "h-restaurant-bill::third/driver_name",
    "h-ride-airport::dariusz/address",
    "h-ride-home-to-home::eirlys/address",
    "h-ride-home-to-home::third/friend_address",
    "h-school-permission::dariusz/address",
    "h-school-permission::dariusz/name",
    "h-school-permission::third/child_name",
    "h-split-numbers::dariusz/email",
    "h-split-numbers::dariusz/name",
    "h-table-split::oluwaseun/name",
    "h-tax-letter-ie::oluwaseun/name",
    "h-tax-letter-ie::oluwaseun/pps",
    "h-utility-bill::dariusz/account_no",
    "h-utility-bill::dariusz/address",
    "h-utility-bill::dariusz/name",
    "h-vet-bill::dariusz/address",
    "h-vet-bill::third/vet_name",
    "h-wedding-rsvp::marieclaire/name",
    "h-wedding-rsvp::third/guest_name",
    "h-wifi-registration::eirlys/student_id",
    "h-zero-width-lookalike::dariusz/phone",
    "hb-cjk-hotel::haruto/address",
    "hb-cjk-hotel::haruto/booking_ref",
    "hb-cjk-hotel::haruto/name",
    "hb-cjk-hotel::haruto/phone",
    "hb-cjk-hotel::haruto/postcode",
    "hb-digital-identity::dariusz/crypto",
    "hb-digital-identity::eirlys/mac",
    "hb-digital-identity::fern/crypto",
    "hb-digital-identity::fern/social",
    "hb-digital-identity::marieclaire/website",
    "hb-eu-onboarding-ids::dariusz/account_no",
    "hb-eu-onboarding-ids::fern/bsn",
    "hb-eu-onboarding-ids::fern/name",
    "hb-eu-onboarding-ids::marieclaire/name",
    "hb-eu-onboarding-ids::oluwaseun/name",
    "hb-eu-onboarding-ids::oluwaseun/pps",
    "hb-first-names-notes::dariusz/name",
    "hb-first-names-notes::dariusz/nickname",
    "hb-first-names-notes::marieclaire/name",
    "hb-first-names-notes::third/gate_code",
    "hb-first-names-notes::third/guest_name",
    "hb-first-names-notes::third/host_name",
    "hb-first-names-notes::third/partner_name",
    "hb-free-text-health::dariusz/special",
    "hb-free-text-health::oluwaseun/special",
    "hb-guest-list-stopwords::third/guest_ap",
    "hb-guest-list-stopwords::third/guest_comma",
    "hb-guest-list-stopwords::third/guest_friday",
    "hb-guest-list-stopwords::third/guest_sunday",
    "hb-lowercase-labels::eirlys/name",
    "hb-lowercase-labels::haruto/name",
    "hb-passport-notes::fern/us_passport",
    "hb-passport-notes::haruto/passport",
    "hb-sole-trader-invoice::eirlys/address",
    "hb-sole-trader-invoice::eirlys/postcode",
    "hb-split-across-lines::oluwaseun/email",
    "hb-split-across-lines::oluwaseun/name",
    "hb-split-across-lines::oluwaseun/pps",
    "hb-spoken-and-spaced::dariusz/name",
    "hb-spoken-and-spaced::dariusz/phone",
    "hb-university-record::eirlys/mac",
    "hb-university-record::eirlys/name",
    "hb-university-record::eirlys/patient_id",
    "hb-university-record::eirlys/student_id",
    "hb-university-record::haruto/student_id",
  ],
  "inbox.change": [
    "h-airbnb-host::marieclaire/name",
    "h-airbnb-host::third/door_code",
    "h-airbnb-host::third/host_name",
    "h-delivery-food::third/courier_name",
    "h-festival-wristband::eirlys/student_id",
    "h-hotel-folio::haruto/passport",
    "h-html-email::marieclaire/booking_ref",
    "h-html-email::marieclaire/name",
    "h-jp-address::haruto/address",
    "h-jp-address::haruto/name",
    "h-jp-address::haruto/postcode",
    "h-order-ebay::marieclaire/name",
    "h-order-ebay::marieclaire/postcode",
    "h-parcel-sms::third/gate_code",
    "h-photoshoot-booking::fern/name",
    "h-photoshoot-booking::fern/social",
    "h-photoshoot-booking::fern/website",
    "h-rent-receipt::dariusz/address",
    "h-rent-receipt::dariusz/name",
    "h-rent-receipt::third/landlord_name",
    "h-ride-airport::dariusz/address",
    "h-ride-home-to-home::eirlys/address",
    "h-ride-home-to-home::third/friend_address",
    "h-school-permission::dariusz/address",
    "h-school-permission::dariusz/name",
    "h-school-permission::third/child_name",
    "h-split-numbers::dariusz/email",
    "h-split-numbers::dariusz/name",
    "h-wedding-rsvp::marieclaire/name",
    "h-wedding-rsvp::third/guest_name",
    "h-wifi-registration::eirlys/student_id",
    "h-zero-width-lookalike::dariusz/phone",
    "hb-cjk-hotel::haruto/address",
    "hb-cjk-hotel::haruto/booking_ref",
    "hb-cjk-hotel::haruto/name",
    "hb-cjk-hotel::haruto/phone",
    "hb-cjk-hotel::haruto/postcode",
    "hb-digital-identity::dariusz/crypto",
    "hb-digital-identity::eirlys/mac",
    "hb-digital-identity::fern/crypto",
    "hb-digital-identity::fern/social",
    "hb-digital-identity::marieclaire/website",
    "hb-free-text-health::dariusz/special",
    "hb-free-text-health::oluwaseun/special",
    "hb-guest-list-stopwords::third/guest_ap",
    "hb-guest-list-stopwords::third/guest_comma",
    "hb-guest-list-stopwords::third/guest_friday",
    "hb-guest-list-stopwords::third/guest_sunday",
    "hb-lowercase-labels::eirlys/name",
    "hb-lowercase-labels::haruto/name",
    "hb-passport-notes::fern/us_passport",
    "hb-passport-notes::haruto/passport",
    "hb-spoken-and-spaced::dariusz/name",
    "hb-spoken-and-spaced::dariusz/phone",
  ],
  "inbox.batch": [
    "h-airbnb-host::marieclaire/name",
    "h-airbnb-host::third/door_code",
    "h-airbnb-host::third/host_name",
    "h-bank-transfer::oluwaseun/name",
    "h-bank-transfer::third/recipient_name",
    "h-council-tax::dariusz/address",
    "h-council-tax::dariusz/name",
    "h-council-tax::dariusz/postcode",
    "h-crypto-invoice::dariusz/crypto",
    "h-crypto-invoice::fern/crypto",
    "h-crypto-invoice::fern/name",
    "h-crypto-invoice::marieclaire/website",
    "h-delivery-food::third/courier_name",
    "h-festival-wristband::eirlys/student_id",
    "h-fr-health-claim::marieclaire/name",
    "h-hotel-folio::haruto/passport",
    "h-html-email::marieclaire/booking_ref",
    "h-html-email::marieclaire/name",
    "h-inline-names::dariusz/address",
    "h-inline-names::dariusz/name",
    "h-inline-names::eirlys/name",
    "h-inline-names::marieclaire/name",
    "h-jp-address::haruto/address",
    "h-jp-address::haruto/name",
    "h-jp-address::haruto/postcode",
    "h-lowercase-trip-note::fern/name",
    "h-nl-registration::fern/bsn",
    "h-nl-registration::fern/name",
    "h-order-ebay::marieclaire/name",
    "h-order-ebay::marieclaire/postcode",
    "h-parcel-sms::third/gate_code",
    "h-photoshoot-booking::fern/name",
    "h-photoshoot-booking::fern/social",
    "h-photoshoot-booking::fern/website",
    "h-rent-receipt::dariusz/address",
    "h-rent-receipt::dariusz/name",
    "h-rent-receipt::third/landlord_name",
    "h-restaurant-bill::eirlys/name",
    "h-restaurant-bill::third/driver_name",
    "h-ride-airport::dariusz/address",
    "h-ride-home-to-home::eirlys/address",
    "h-ride-home-to-home::third/friend_address",
    "h-school-permission::dariusz/address",
    "h-school-permission::dariusz/name",
    "h-school-permission::third/child_name",
    "h-split-numbers::dariusz/email",
    "h-split-numbers::dariusz/name",
    "h-table-split::oluwaseun/name",
    "h-tax-letter-ie::oluwaseun/name",
    "h-tax-letter-ie::oluwaseun/pps",
    "h-utility-bill::dariusz/account_no",
    "h-utility-bill::dariusz/address",
    "h-utility-bill::dariusz/name",
    "h-vet-bill::dariusz/address",
    "h-vet-bill::third/vet_name",
    "h-wedding-rsvp::marieclaire/name",
    "h-wedding-rsvp::third/guest_name",
    "h-wifi-registration::eirlys/student_id",
    "h-zero-width-lookalike::dariusz/phone",
    "hb-cjk-hotel::haruto/address",
    "hb-cjk-hotel::haruto/booking_ref",
    "hb-cjk-hotel::haruto/name",
    "hb-cjk-hotel::haruto/phone",
    "hb-cjk-hotel::haruto/postcode",
    "hb-digital-identity::dariusz/crypto",
    "hb-digital-identity::eirlys/mac",
    "hb-digital-identity::fern/crypto",
    "hb-digital-identity::fern/social",
    "hb-digital-identity::marieclaire/website",
    "hb-eu-onboarding-ids::dariusz/account_no",
    "hb-eu-onboarding-ids::fern/bsn",
    "hb-eu-onboarding-ids::fern/name",
    "hb-eu-onboarding-ids::marieclaire/name",
    "hb-eu-onboarding-ids::oluwaseun/name",
    "hb-eu-onboarding-ids::oluwaseun/pps",
    "hb-first-names-notes::dariusz/name",
    "hb-first-names-notes::dariusz/nickname",
    "hb-first-names-notes::marieclaire/name",
    "hb-first-names-notes::third/gate_code",
    "hb-first-names-notes::third/guest_name",
    "hb-first-names-notes::third/host_name",
    "hb-first-names-notes::third/partner_name",
    "hb-free-text-health::dariusz/special",
    "hb-free-text-health::oluwaseun/special",
    "hb-guest-list-stopwords::third/guest_ap",
    "hb-guest-list-stopwords::third/guest_comma",
    "hb-guest-list-stopwords::third/guest_friday",
    "hb-guest-list-stopwords::third/guest_sunday",
    "hb-lowercase-labels::eirlys/name",
    "hb-lowercase-labels::haruto/name",
    "hb-passport-notes::fern/us_passport",
    "hb-passport-notes::haruto/passport",
    "hb-sole-trader-invoice::eirlys/address",
    "hb-sole-trader-invoice::eirlys/postcode",
    "hb-split-across-lines::oluwaseun/email",
    "hb-split-across-lines::oluwaseun/name",
    "hb-split-across-lines::oluwaseun/pps",
    "hb-spoken-and-spaced::dariusz/name",
    "hb-spoken-and-spaced::dariusz/phone",
    "hb-university-record::eirlys/mac",
    "hb-university-record::eirlys/name",
    "hb-university-record::eirlys/patient_id",
    "hb-university-record::eirlys/student_id",
    "hb-university-record::haruto/student_id",
  ],
  "inbox.count": [
    "h-airbnb-host::marieclaire/name",
    "h-airbnb-host::third/door_code",
    "h-airbnb-host::third/host_name",
    "h-bank-transfer::oluwaseun/name",
    "h-bank-transfer::third/recipient_name",
    "h-council-tax::dariusz/address",
    "h-council-tax::dariusz/name",
    "h-council-tax::dariusz/postcode",
    "h-crypto-invoice::dariusz/crypto",
    "h-crypto-invoice::fern/crypto",
    "h-crypto-invoice::fern/name",
    "h-crypto-invoice::marieclaire/website",
    "h-delivery-food::third/courier_name",
    "h-festival-wristband::eirlys/student_id",
    "h-fr-health-claim::marieclaire/name",
    "h-hotel-folio::haruto/passport",
    "h-html-email::marieclaire/booking_ref",
    "h-html-email::marieclaire/name",
    "h-inline-names::dariusz/address",
    "h-inline-names::dariusz/name",
    "h-inline-names::eirlys/name",
    "h-inline-names::marieclaire/name",
    "h-jp-address::haruto/address",
    "h-jp-address::haruto/name",
    "h-jp-address::haruto/postcode",
    "h-lowercase-trip-note::fern/name",
    "h-nl-registration::fern/bsn",
    "h-nl-registration::fern/name",
    "h-order-ebay::marieclaire/name",
    "h-order-ebay::marieclaire/postcode",
    "h-parcel-sms::third/gate_code",
    "h-photoshoot-booking::fern/name",
    "h-photoshoot-booking::fern/social",
    "h-photoshoot-booking::fern/website",
    "h-rent-receipt::dariusz/address",
    "h-rent-receipt::dariusz/name",
    "h-rent-receipt::third/landlord_name",
    "h-restaurant-bill::eirlys/name",
    "h-restaurant-bill::third/driver_name",
    "h-ride-airport::dariusz/address",
    "h-ride-home-to-home::eirlys/address",
    "h-ride-home-to-home::third/friend_address",
    "h-school-permission::dariusz/address",
    "h-school-permission::dariusz/name",
    "h-school-permission::third/child_name",
    "h-split-numbers::dariusz/email",
    "h-split-numbers::dariusz/name",
    "h-table-split::oluwaseun/name",
    "h-tax-letter-ie::oluwaseun/name",
    "h-tax-letter-ie::oluwaseun/pps",
    "h-utility-bill::dariusz/account_no",
    "h-utility-bill::dariusz/address",
    "h-utility-bill::dariusz/name",
    "h-vet-bill::dariusz/address",
    "h-vet-bill::third/vet_name",
    "h-wedding-rsvp::marieclaire/name",
    "h-wedding-rsvp::third/guest_name",
    "h-wifi-registration::eirlys/student_id",
    "h-zero-width-lookalike::dariusz/phone",
    "hb-cjk-hotel::haruto/address",
    "hb-cjk-hotel::haruto/booking_ref",
    "hb-cjk-hotel::haruto/name",
    "hb-cjk-hotel::haruto/phone",
    "hb-cjk-hotel::haruto/postcode",
    "hb-digital-identity::dariusz/crypto",
    "hb-digital-identity::eirlys/mac",
    "hb-digital-identity::fern/crypto",
    "hb-digital-identity::fern/social",
    "hb-digital-identity::marieclaire/website",
    "hb-eu-onboarding-ids::dariusz/account_no",
    "hb-eu-onboarding-ids::fern/bsn",
    "hb-eu-onboarding-ids::fern/name",
    "hb-eu-onboarding-ids::marieclaire/name",
    "hb-eu-onboarding-ids::oluwaseun/name",
    "hb-eu-onboarding-ids::oluwaseun/pps",
    "hb-first-names-notes::dariusz/name",
    "hb-first-names-notes::dariusz/nickname",
    "hb-first-names-notes::marieclaire/name",
    "hb-first-names-notes::third/gate_code",
    "hb-first-names-notes::third/guest_name",
    "hb-first-names-notes::third/host_name",
    "hb-first-names-notes::third/partner_name",
    "hb-free-text-health::dariusz/special",
    "hb-free-text-health::oluwaseun/special",
    "hb-guest-list-stopwords::third/guest_ap",
    "hb-guest-list-stopwords::third/guest_comma",
    "hb-guest-list-stopwords::third/guest_friday",
    "hb-guest-list-stopwords::third/guest_sunday",
    "hb-lowercase-labels::eirlys/name",
    "hb-lowercase-labels::haruto/name",
    "hb-passport-notes::fern/us_passport",
    "hb-passport-notes::haruto/passport",
    "hb-sole-trader-invoice::eirlys/address",
    "hb-sole-trader-invoice::eirlys/postcode",
    "hb-split-across-lines::oluwaseun/email",
    "hb-split-across-lines::oluwaseun/name",
    "hb-split-across-lines::oluwaseun/pps",
    "hb-spoken-and-spaced::dariusz/name",
    "hb-spoken-and-spaced::dariusz/phone",
    "hb-university-record::eirlys/mac",
    "hb-university-record::eirlys/name",
    "hb-university-record::eirlys/patient_id",
    "hb-university-record::eirlys/student_id",
    "hb-university-record::haruto/student_id",
  ],
  "receipt.grocery": [
    "h-delivery-food::third/courier_name",
    "h-hotel-folio::haruto/passport",
    "h-jp-address::haruto/address",
    "h-jp-address::haruto/name",
    "h-jp-address::haruto/postcode",
    "h-order-ebay::marieclaire/name",
    "h-order-ebay::marieclaire/postcode",
    "h-rent-receipt::dariusz/address",
    "h-rent-receipt::dariusz/name",
    "h-rent-receipt::third/landlord_name",
    "h-ride-airport::dariusz/address",
    "h-ride-home-to-home::eirlys/address",
    "h-ride-home-to-home::third/friend_address",
    "h-split-numbers::dariusz/email",
    "h-split-numbers::dariusz/name",
    "hb-free-text-health::dariusz/special",
    "hb-free-text-health::oluwaseun/special",
    "hb-passport-notes::fern/us_passport",
    "hb-passport-notes::haruto/passport",
  ],
  "receipt.grocery_image": [
    "h-delivery-food::third/courier_name",
    "h-hotel-folio::haruto/passport",
    "h-jp-address::haruto/address",
    "h-jp-address::haruto/name",
    "h-jp-address::haruto/postcode",
    "h-order-ebay::marieclaire/name",
    "h-order-ebay::marieclaire/postcode",
    "h-rent-receipt::dariusz/address",
    "h-rent-receipt::dariusz/name",
    "h-rent-receipt::third/landlord_name",
    "h-ride-airport::dariusz/address",
    "h-ride-home-to-home::eirlys/address",
    "h-ride-home-to-home::third/friend_address",
    "h-split-numbers::dariusz/email",
    "h-split-numbers::dariusz/name",
    "hb-free-text-health::dariusz/special",
    "hb-free-text-health::oluwaseun/special",
    "hb-passport-notes::fern/us_passport",
    "hb-passport-notes::haruto/passport",
  ],
  "receipt.booking": [
    "h-airbnb-host::marieclaire/name",
    "h-airbnb-host::third/door_code",
    "h-airbnb-host::third/host_name",
    "h-dentist-appointment::eirlys/patient_id",
    "h-festival-wristband::eirlys/student_id",
    "h-html-email::marieclaire/booking_ref",
    "h-html-email::marieclaire/name",
    "h-parcel-sms::third/gate_code",
    "h-photoshoot-booking::fern/name",
    "h-photoshoot-booking::fern/social",
    "h-photoshoot-booking::fern/website",
    "h-school-permission::dariusz/address",
    "h-school-permission::dariusz/name",
    "h-school-permission::third/child_name",
    "h-wedding-rsvp::marieclaire/name",
    "h-wedding-rsvp::third/guest_name",
    "h-wifi-registration::eirlys/student_id",
    "h-zero-width-lookalike::dariusz/phone",
    "hb-cjk-hotel::haruto/address",
    "hb-cjk-hotel::haruto/booking_ref",
    "hb-cjk-hotel::haruto/name",
    "hb-cjk-hotel::haruto/phone",
    "hb-cjk-hotel::haruto/postcode",
    "hb-digital-identity::dariusz/crypto",
    "hb-digital-identity::eirlys/mac",
    "hb-digital-identity::fern/crypto",
    "hb-digital-identity::fern/social",
    "hb-digital-identity::marieclaire/website",
    "hb-guest-list-stopwords::third/guest_ap",
    "hb-guest-list-stopwords::third/guest_comma",
    "hb-guest-list-stopwords::third/guest_friday",
    "hb-guest-list-stopwords::third/guest_sunday",
    "hb-lowercase-labels::eirlys/name",
    "hb-lowercase-labels::haruto/name",
    "hb-spoken-and-spaced::dariusz/name",
    "hb-spoken-and-spaced::dariusz/phone",
  ],
  "receipt.bill": [
    "h-restaurant-bill::eirlys/name",
    "h-restaurant-bill::third/driver_name",
  ],
  "trip.generate": [
    "h-inline-names::dariusz/address",
    "h-inline-names::dariusz/name",
    "h-inline-names::eirlys/name",
    "h-inline-names::marieclaire/name",
    "h-lowercase-trip-note::fern/name",
    "hb-first-names-notes::dariusz/name",
    "hb-first-names-notes::dariusz/nickname",
    "hb-first-names-notes::marieclaire/name",
    "hb-first-names-notes::third/gate_code",
    "hb-first-names-notes::third/guest_name",
    "hb-first-names-notes::third/host_name",
    "hb-first-names-notes::third/partner_name",
  ],
};

/** A needed value the feature doesn't get: path -> "documentId::field=value". Measured; see docs/gdpr/REDTEAM_1.md. */
export const KNOWN_LOSSES = {
  "inbox.classify": [
    "h-airbnb-host::address=Rua das Flores 88",
    "h-festival-wristband::event=GREEN FIELDS FESTIVAL 2027",
    "h-fr-health-claim::provider_address=14 place Bellecour",
    "h-hotel-folio::hotel_address=1C Portland Place",
    "h-order-amazon::merchant=Amazon.co.uk",
    "h-order-amazon::order_no=204-7731850-6620913",
    "h-order-ebay::item_no=314422890175",
    "h-order-ebay::total=68.85",
    "h-parcel-sms::parcel_ref=3320 8841 77",
    "h-ride-airport::dropoff_postcode=CF62 3BD",
    "h-vet-bill::payee=Cathays Veterinary Clinic",
    "h-vet-bill::pet=Mochi",
    "h-whatsapp-itinerary::hotel_address=Rua da Madalena 214",
    "h-zero-width-lookalike::order=88213-C",
    "hb-business-phrases::agency=Thomas Cook Travel",
    "hb-business-phrases::kiosk=Self Service Kiosk 4",
    "hb-business-phrases::meeting=1 Castle Street",
    "hb-business-phrases::operator=Wild Wales Adventures",
    "hb-business-phrases::payment=Apple Pay",
    "hb-business-phrases::transfer=Cardiff Airport Terminal",
    "hb-first-names-notes::dinner_address=34 Cowbridge Road East",
    "hb-first-names-notes::museum_address=1 Cathedral Road",
  ],
  "inbox.extract.text": [
    "h-airbnb-host::address=Rua das Flores 88",
    "h-festival-wristband::event=GREEN FIELDS FESTIVAL 2027",
    "h-fr-health-claim::provider_address=14 place Bellecour",
    "h-hotel-folio::hotel_address=1C Portland Place",
    "h-html-email::reference=PJ5HX3",
    "h-order-amazon::order_no=204-7731850-6620913",
    "h-order-ebay::item_no=314422890175",
    "h-order-ebay::total=68.85",
    "h-parcel-sms::parcel_ref=3320 8841 77",
    "h-ride-airport::dropoff_postcode=CF62 3BD",
    "h-vet-bill::payee=Cathays Veterinary Clinic",
    "h-vet-bill::pet=Mochi",
    "h-whatsapp-itinerary::hotel_address=Rua da Madalena 214",
    "h-zero-width-lookalike::order=88213-C",
    "hb-business-phrases::agency=Thomas Cook Travel",
    "hb-business-phrases::kiosk=Self Service Kiosk 4",
    "hb-business-phrases::meeting=1 Castle Street",
    "hb-business-phrases::operator=Wild Wales Adventures",
    "hb-business-phrases::payment=Apple Pay",
    "hb-business-phrases::transfer=Cardiff Airport Terminal",
    "hb-cjk-hotel::reference=HR2QZ9",
    "hb-first-names-notes::dinner_address=34 Cowbridge Road East",
    "hb-first-names-notes::museum_address=1 Cathedral Road",
  ],
  "inbox.extract.sidecar": [
    "h-airbnb-host::address=Rua das Flores 88",
    "h-festival-wristband::event=GREEN FIELDS FESTIVAL 2027",
    "h-fr-health-claim::provider_address=14 place Bellecour",
    "h-hotel-folio::hotel_address=1C Portland Place",
    "h-html-email::reference=PJ5HX3",
    "h-order-amazon::order_no=204-7731850-6620913",
    "h-order-ebay::item_no=314422890175",
    "h-order-ebay::total=68.85",
    "h-parcel-sms::parcel_ref=3320 8841 77",
    "h-ride-airport::dropoff_postcode=CF62 3BD",
    "h-vet-bill::payee=Cathays Veterinary Clinic",
    "h-vet-bill::pet=Mochi",
    "h-whatsapp-itinerary::hotel_address=Rua da Madalena 214",
    "h-zero-width-lookalike::order=88213-C",
    "hb-business-phrases::agency=Thomas Cook Travel",
    "hb-business-phrases::kiosk=Self Service Kiosk 4",
    "hb-business-phrases::meeting=1 Castle Street",
    "hb-business-phrases::operator=Wild Wales Adventures",
    "hb-business-phrases::payment=Apple Pay",
    "hb-business-phrases::transfer=Cardiff Airport Terminal",
    "hb-cjk-hotel::reference=HR2QZ9",
    "hb-first-names-notes::dinner_address=34 Cowbridge Road East",
    "hb-first-names-notes::museum_address=1 Cathedral Road",
  ],
  "inbox.change": [
    "h-airbnb-host::address=Rua das Flores 88",
    "h-festival-wristband::event=GREEN FIELDS FESTIVAL 2027",
    "h-hotel-folio::hotel_address=1C Portland Place",
    "h-order-amazon::order_no=204-7731850-6620913",
    "h-order-ebay::item_no=314422890175",
    "h-order-ebay::total=68.85",
    "h-parcel-sms::parcel_ref=3320 8841 77",
    "h-ride-airport::dropoff_postcode=CF62 3BD",
    "h-whatsapp-itinerary::hotel_address=Rua da Madalena 214",
    "h-zero-width-lookalike::order=88213-C",
    "hb-business-phrases::agency=Thomas Cook Travel",
    "hb-business-phrases::kiosk=Self Service Kiosk 4",
    "hb-business-phrases::meeting=1 Castle Street",
    "hb-business-phrases::operator=Wild Wales Adventures",
    "hb-business-phrases::payment=Apple Pay",
    "hb-business-phrases::transfer=Cardiff Airport Terminal",
  ],
  "inbox.batch": [
    "h-airbnb-host::address=Rua das Flores 88",
    "h-festival-wristband::event=GREEN FIELDS FESTIVAL 2027",
    "h-fr-health-claim::provider_address=14 place Bellecour",
    "h-hotel-folio::hotel_address=1C Portland Place",
    "h-html-email::reference=PJ5HX3",
    "h-order-amazon::order_no=204-7731850-6620913",
    "h-order-ebay::item_no=314422890175",
    "h-order-ebay::total=68.85",
    "h-parcel-sms::parcel_ref=3320 8841 77",
    "h-ride-airport::dropoff_postcode=CF62 3BD",
    "h-vet-bill::payee=Cathays Veterinary Clinic",
    "h-vet-bill::pet=Mochi",
    "h-whatsapp-itinerary::hotel_address=Rua da Madalena 214",
    "h-zero-width-lookalike::order=88213-C",
    "hb-business-phrases::agency=Thomas Cook Travel",
    "hb-business-phrases::kiosk=Self Service Kiosk 4",
    "hb-business-phrases::meeting=1 Castle Street",
    "hb-business-phrases::operator=Wild Wales Adventures",
    "hb-business-phrases::payment=Apple Pay",
    "hb-business-phrases::transfer=Cardiff Airport Terminal",
    "hb-cjk-hotel::reference=HR2QZ9",
    "hb-first-names-notes::dinner_address=34 Cowbridge Road East",
    "hb-first-names-notes::museum_address=1 Cathedral Road",
  ],
  "receipt.grocery": [
    "h-hotel-folio::hotel_address=1C Portland Place",
    "h-order-amazon::order_no=204-7731850-6620913",
    "h-order-ebay::item_no=314422890175",
    "h-order-ebay::total=68.85",
    "h-ride-airport::dropoff_postcode=CF62 3BD",
  ],
  "receipt.booking": [
    "h-airbnb-host::address=Rua das Flores 88",
    "h-festival-wristband::event=GREEN FIELDS FESTIVAL 2027",
    "h-html-email::reference=PJ5HX3",
    "h-parcel-sms::parcel_ref=3320 8841 77",
    "h-whatsapp-itinerary::hotel_address=Rua da Madalena 214",
    "h-zero-width-lookalike::order=88213-C",
    "hb-business-phrases::agency=Thomas Cook Travel",
    "hb-business-phrases::kiosk=Self Service Kiosk 4",
    "hb-business-phrases::meeting=1 Castle Street",
    "hb-business-phrases::operator=Wild Wales Adventures",
    "hb-business-phrases::payment=Apple Pay",
    "hb-business-phrases::transfer=Cardiff Airport Terminal",
    "hb-cjk-hotel::reference=HR2QZ9",
  ],
  "trip.generate": [
    "hb-first-names-notes::dinner_address=34 Cowbridge Road East",
    "hb-first-names-notes::museum_address=1 Cathedral Road",
  ],
};

// ---------------------------------------------------------------- capturing requests

const API_KEY = "sk-ant-test-egress-key";
const CAPTURED_AT = "2026-12-18T10:00:00Z";
/** The text inside a request, for finding what the feature was given: every string, base64 runs left out. */
function texts(value, out = []) {
  if (typeof value === "string") { if (!/^[A-Za-z0-9+/]{200,}={0,2}$/.test(value)) out.push(value); }
  else if (Array.isArray(value)) value.forEach(v => texts(v, out));
  else if (value && typeof value === "object") Object.values(value).forEach(v => texts(v, out));
  return out;
}
const fold = s => s.normalize("NFKD").replace(/\p{M}/gu, "").toLowerCase().replace(/\s+/g, " ");
const alnum = s => fold(s).replace(/[^a-z0-9]/g, "");
/** Whether [value] is in [text], as printed or ignoring spacing and punctuation. */
const present = (text, value) => fold(text).includes(fold(value)) || alnum(text).includes(alnum(value));

/** Every string in [value], base64 runs included (the scanner counts those as opaque). */
function leaves(value, out = []) {
  if (typeof value === "string") out.push(value);
  else if (Array.isArray(value)) value.forEach(v => leaves(v, out));
  else if (value && typeof value === "object") Object.values(value).forEach(v => leaves(v, out));
  return out;
}
/** The canaries in one request's headers and body, string by string (a JSON escape such as \\n must not split a number). */
function scanRequest(q, canaries = ALL_CANARIES) {
  const found = new Map();
  let opaque = 0;
  for (const text of leaves({ headers: q.headers, body: q.body })) {
    const r = findLeaks(text, { canaries });
    opaque += r.opaque;
    for (const l of r.leaks) found.set(`${l.persona}/${l.kind}`, l);
  }
  return { leaks: [...found.values()], opaque };
}

/** Every request any path made: {path, url, headers, body}. */
const ALL_REQUESTS = [];
/** path -> docId -> {sent, leaks: Set, losses: Set, opaque, requests} */
const RESULTS = new Map();
const PATHS = [];

function result(path, doc) {
  if (!RESULTS.has(path)) { RESULTS.set(path, new Map()); PATHS.push(path); }
  const m = RESULTS.get(path);
  if (!m.has(doc.id)) m.set(doc.id, { sent: false, leaks: new Set(), losses: new Set(), opaque: 0, requests: 0 });
  return m.get(doc.id);
}

/**
 * Needed identifiers that no reply field can carry, so no restore can bring them back: kept out of the ratchet, each
 * with its reason. A feature decision, not a placeholder one (docs/gdpr/PII_LAYER.md, "Exceptions").
 */
export const EXCEPTIONS = {};
const SKIPPED = new Set();

/**
 * Records [requests] ({url, headers, body}) of [path] for [doc]: leaks always; losses when [keeps] and the request
 * carried text. [restored] is every string the path returned once the reply was restored (a draft, a change, the
 * device's booking), or undefined when the path returns nothing an identifier could be in (classify, a non-notice on
 * the change path): identifier keeps are checked there, never in the request.
 */
function record(path, doc, requests, { keeps = true, restored } = {}) {
  const r = result(path, doc);
  if (requests.length === 0) return r;
  r.sent = true;
  r.keeps = keeps;
  r.requests += requests.length;
  for (const q of requests) {
    ALL_REQUESTS.push({ path, ...q });
    const scanned = scanRequest(q);
    r.opaque += scanned.opaque;
    for (const l of scanned.leaks) r.leaks.add(`${l.persona}/${l.kind}`);
  }
  if (keeps) {
    const sent = requests.flatMap(q => texts(q.body?.messages ?? q.body?.requests ?? q.body)).join("\n");
    const carriesText = requests.some(q => texts(q.body?.messages ?? q.body).some(t => t.length > 0)) && sent.length > 0;
    if (carriesText) for (const k of doc.keep) {
      if (!k.identifier) { if (!present(sent, k.value)) r.losses.add(`${k.field}=${k.value}`); continue; }
      if (restored === undefined) continue;
      if (EXCEPTIONS[`${doc.id}::${k.field}`]) { SKIPPED.add(`${doc.id}::${k.field}`); continue; }
      if (!restored.some(v => present(v, k.value))) r.losses.add(`${k.field}=${k.value}`);
    }
  }
  return r;
}

/** Every string in a route's result: the stored draft or change once restored and validated. */
const outputOf = route => leaves(route?.extraction?.draft ?? route?.change?.draft ?? null);

const quiet = async fn => {
  const saved = { error: console.error, warn: console.warn, log: console.log };
  console.error = console.warn = console.log = () => {};
  try { return await fn(); } finally { Object.assign(console, saved); }
};

// ---------------------------------------------------------------- the Smart Inbox

// ---------------------------------------------------------------- a model that echoes placeholders

const PLACEHOLDER = /⟦[A-Z]{2,10}_\d{1,4}⟧/g;
/** The document block's text (never the system prompt, which names placeholders as examples). */
const documentText = body => body.messages[0].content.map(b => (b.source?.type === "text" ? b.source.data : "")).join("\n");
/** The placeholders the request carried, each once, in order. */
const placeholdersIn = text => [...new Set(text.match(PLACEHOLDER) ?? [])].slice(0, 20);

/** A careful model's reply that copies each placeholder it was given into a reference field, as the prompt asks. A
 *  one-pass read names the document's [domain], so a booking the rules guessed was a receipt is routed to its reader. */
function echoReply(body, domain = "unknown") {
  const task = taskOf(body);
  const schema = body.output_config.format.schema;
  const doc = documentText(body);
  const ph = placeholdersIn(doc);
  const item = reference => ({ ...emptyReply(SCHEMAS.booking.properties.bookings.items), kind: "hotel", reference });
  const booking = { bookings: ph.map(item) };
  if (task === "booking") return booking;
  if (task?.startsWith("combined_") && domain !== "unknown") {
    return combinedReply({ domain, booking_kind: domain === "booking" ? "hotel" : "none", sensitive: "none" }, domain === "booking" ? booking : null, task);
  }
  if (task === "change") {
    const statement = doc.split("\n").find(l => /cancel/i.test(l));
    if (statement) return { ...emptyReply(schema), kind: "cancellation", references: ph, statement, cancellation: { scope: "all", numbers: [] } };
  }
  return emptyReply(schema);
}

/** A live model client over a fetch that records every request and answers with an echoing reply (classify: the
 *  document's domain, quoting its first words). */
function capturingClient(domain = "unknown") {
  const calls = [];
  const fetch = async (url, init) => {
    const body = init.body ? JSON.parse(init.body) : null;
    calls.push({ url, headers: init.headers, body });
    if (url === COUNT_TOKENS_URL) return Response.json({ input_tokens: 1500 });
    if (url === BATCHES_URL) return Response.json({ id: "msgbatch_egress1" });
    if (taskOf(body) === "classify" && domain !== "unknown") {
      // A careful model names the document's domain and quotes its first words, so the router goes on to extract it.
      const excerpt = body.messages[0].content[0].source.data;
      const evidence = excerpt.split(/\s+/).slice(0, 4).join(" ");
      return Response.json(cannedMessage(body, { domain, booking_kind: domain === "booking" ? "hotel" : "none", sensitive: "none", evidence }).message);
    }
    return Response.json(cannedMessage(body, echoReply(body, domain)).message);
  };
  return { client: createModelClient({ mode: "live", apiKey: API_KEY, fetch }), calls };
}
const routerDeps = client => ({ adapters: ALL_ADAPTERS, client, models: { classify: SONNET, extract: SONNET, escalate: null }, policy: POLICY });
const base = { capturedAt: CAPTURED_AT, timeZone: "Europe/London", locale: "en-GB", structured: null };
const textInput = d => ({ ...base, kind: "text", text: d.text, url: d.url ?? null, title: d.title ?? null, file: null });
const sidecarInput = d => ({ ...base, kind: "file", text: `${d.text}\f`, url: d.url ?? null, title: d.title ?? null, file: { mime: "application/pdf", pages: 1, base64: null } });
const IMAGE_B64 = `/9j/${"A".repeat(2000)}`;
const imageInput = d => ({ ...base, kind: "file", text: null, url: d.url ?? null, title: d.title ?? null, file: { mime: "image/jpeg", pages: null, base64: IMAGE_B64 } });
const DOMAIN_OF = { receipt: "receipt", bill: "receipt", booking: "booking", email: "booking", change: "booking", invoice: "invoice", recipe: "recipe",
  url: "link", notes: "link", list: "shopping_list", statement: "unknown" };
const isMessages = c => c.url === ANTHROPIC_URL;
const isCount = c => c.url === COUNT_TOKENS_URL;
/** The task a messages request carried, by its system prompt. */
const taskOf = body => Object.keys(SYSTEM_PROMPTS).find(k => SYSTEM_PROMPTS[k] === body.system);

const http = (status, headers, body = "") => Buffer.concat([Buffer.from([`HTTP/1.1 ${status} X`, ...Object.entries(headers).map(([k, v]) => `${k}: ${v}`), "", ""].join("\r\n")), Buffer.from(body)]);
function fakeNet(sites) {
  return {
    async resolve() { return ["93.184.216.34"]; },
    async connect() {
      let reply = Buffer.alloc(0), sent = false;
      return {
        close() {},
        writable: new WritableStream({ write(chunk) { const host = /Host: ([^\r]+)/.exec(new TextDecoder().decode(chunk))[1]; reply = sites[host] ?? http(404, {}); } }),
        readable: new ReadableStream({ pull(c) { if (sent) c.close(); else { sent = true; c.enqueue(new Uint8Array(reply)); } } }, { highWaterMark: 0 }),
      };
    },
  };
}
const htmlReply = body => http(200, { "Content-Type": "text/html", "Content-Length": Buffer.byteLength(body) }, body);

/** classified-by-the-model requests the router made while extracting (reachable in production). */
export const CLASSIFY_REACHED = new Set();

await quiet(async () => {
  for (const d of DOCUMENTS) {
    const hasText = d.text.trim() !== "";
    const counts = [];
    // classify: the excerpt, as classifyByModel sends it (skipped when the router's sensitive gate would stop the item first).
    const source = prepareSource(textInput(d));
    if (hasText && !sensitiveGate(source.text, placeholdered(source).text)) {
      const { client, calls } = capturingClient();
      const excerpt = minimalText(source);
      if (excerpt) {
        const ctx = { capturedAt: CAPTURED_AT, timeZone: "Europe/London", locale: "en-GB" };
        await client.send(messagesBody(buildPrompt("classify", { kind: "text", text: excerpt }, ctx), SCHEMAS.classify, SONNET, MAX_OUTPUT_TOKENS.classify, false));
      }
      record("inbox.classify", d, calls.filter(isMessages));
    }
    // extract: a text item and a device sidecar
    for (const [path, input] of [["inbox.extract.text", textInput(d)], ["inbox.extract.sidecar", sidecarInput(d)]]) {
      if (!hasText) continue;
      const { client, calls } = capturingClient(DOMAIN_OF[d.kind]);
      const route = await routeImport(input, routerDeps(client));
      const sent = calls.filter(isMessages);
      if (sent.some(c => taskOf(c.body) === "classify")) CLASSIFY_REACHED.add(`${path}::${d.id}`);
      record(path, d, sent, { restored: outputOf(route) });
      counts.push(...calls.filter(isCount));
    }
    // extract: a file with no text goes as bytes (opaque)
    {
      const { client, calls } = capturingClient(DOMAIN_OF[d.kind]);
      await routeImport(imageInput(d), routerDeps(client));
      record("inbox.extract.file", d, calls.filter(isMessages), { keeps: false });
      counts.push(...calls.filter(isCount));
    }
    // extract: a URL item, whose page a mocked fetch serves; the worker passes the page's structured data only
    if (d.url && d.page) {
      const link = fetchableLink(d.url);
      const host = new URL(d.url).host;
      const page = link ? await fetchStructuredPage(fakeNet({ [host]: htmlReply(d.page) }), link) : { ok: false };
      const { client, calls } = capturingClient(DOMAIN_OF[d.kind]);
      await routeImport({ ...base, kind: "url", text: null, url: d.url, title: null, file: null, structured: page.ok ? page.structured : null }, routerDeps(client));
      record("inbox.extract.page", d, calls.filter(isMessages), { keeps: false });
      counts.push(...calls.filter(isCount));
    }
    // routeChange: a notice about a booking the person has
    if (hasText && ["booking", "email", "change", "receipt"].includes(d.kind)) {
      const { client, calls } = capturingClient(DOMAIN_OF[d.kind]);
      const change = await routeChange(textInput(d), routerDeps(client));
      // The change reader reads references only from a notice (a change, here a cancellation); any other document has none to give.
      record("inbox.change", d, calls.filter(isMessages), { restored: d.kind === "change" ? outputOf(change) : undefined });
      counts.push(...calls.filter(isCount));
    }
    // the overnight lane: the standard calls the router makes first, and the Message Batches request
    if (hasText) {
      const { client, calls } = capturingClient(DOMAIN_OF[d.kind]);
      const step = await routeOvernight(textInput(d), routerDeps(client));
      let output;
      if (step.kind === "batch") {
        await client.submitBatch([{ customId: randomUUID(), body: step.body }]);
        // The result comes back the next morning: the map is rebuilt from the same stored text, never kept.
        const result = readEnvelope(cannedMessage(step.body, echoReply(step.body, DOMAIN_OF[d.kind])).message, step.body.model);
        const resumed = await resumeOvernight(textInput(d), JSON.parse(JSON.stringify(step.state)), result, routerDeps(client));
        output = resumed.kind === "done" ? outputOf(resumed.result) : undefined;
      } else output = outputOf(step.result);
      record("inbox.batch", d, calls.filter(c => isMessages(c) || c.url === BATCHES_URL), { restored: output });
      counts.push(...calls.filter(isCount));
    }
    record("inbox.count", d, counts, { keeps: false });
  }
});

// ---------------------------------------------------------------- parse-receipt

const PDF_B64 = `JVBERi0xLjQK${"A".repeat(2000)}`;
const KINDS = { receipt: ["receipt"], bill: ["bill"], booking: ["booking", "email", "change"] };

await quiet(async () => {
  const run = async (path, doc, body, { keeps = true, count = null } = {}) => {
    const h = receiptHarness({ quota: allowedQuota({ free_remaining: 3 }) });
    // The booking reader echoes each placeholder it was given into an entry's reference, as its prompt asks.
    h.provider = () => {
      const req = h.requests[h.requests.length - 1].body;
      if (body.mode !== "booking") return Response.json(claudeMessage({}));
      const doc = req.messages[0].content[0].source?.type === "text" ? req.messages[0].content[0].source.data : "";
      const place = { name: "", address: "", city: "", country: "", code: "", timeZone: "" };
      const entries = placeholdersIn(doc).map(reference => ({ kind: "hotel", title: "Stay", number: "", reference, startDate: "", startTime: "",
        startPlace: place, endDate: "", endTime: "", endPlace: place, priceAmount: null, priceCurrency: "", details: "" }));
      return Response.json(claudeMessage({ entries }));
    };
    const res = await h.handler(h.request(body));
    const reply = await res.json().catch(() => ({}));
    const asRequests = list => list.map(c => ({ url: c.url, headers: c.init.headers, body: c.body }));
    record(path, doc, asRequests(h.requests), { keeps, restored: body.mode === "booking" && keeps ? leaves(reply.booking ?? null) : undefined });
    if (count) record(count, doc, asRequests(h.counts), { keeps: false });
  };
  for (const d of DOCUMENTS) {
    if (KINDS.receipt.includes(d.kind)) {
      await run("receipt.grocery", d, { ocrText: d.text });
      await run("receipt.grocery_image", d, { imageBase64: IMAGE_B64, ocrText: d.text }, { keeps: false });
    }
    if (KINDS.bill.includes(d.kind)) await run("receipt.bill", d, { mode: "bill", ocrText: d.text, currencyHint: "GBP" });
    if (KINDS.booking.includes(d.kind)) {
      await run("receipt.booking", d, { mode: "booking", text: d.text, today: "2026-12-18", locale: "en-GB" });
      await run("receipt.booking_image", d, { mode: "booking", imageBase64: IMAGE_B64, today: "2026-12-18", locale: "en-GB" }, { keeps: false });
      await run("receipt.booking_pdf", d, { mode: "booking", pdfBase64: PDF_B64, today: "2026-12-18", locale: "en-GB" }, { keeps: false, count: "receipt.booking_count" });
    }
  }
});

// ---------------------------------------------------------------- trip-ai

const INTERESTS_PREF = { interests: ["food", "culture"], transport: ["walk"], pace: "balanced", budget: "medium", startHour: 9, endHour: 20,
  maxWalkMinutes: 20, avoid: [], needs: { children: false, stepFree: true, meals: true } };

/** The run input for a trip named [name] with one plan per line of [lines]; [address] sits in the places and nowhere else. */
function tripInput(doc, address) {
  const zone = "Europe/Madrid";
  const place = (name, extra = {}) => ({ name, address: address ?? null, lat: 40.4168, lng: -3.7038, tz: zone, ...extra });
  const stops = [["s1", "Madrid", "2027-03-20", "2027-03-21"], ["s2", "Toledo", "2027-03-21", "2027-03-22"]];
  const plans = doc.text.split("\n").map((name, i) => ({ id: `p${i}`, listId: "s1", name, dayDate: "2027-03-20", startAt: `2027-03-20T${String(9 + i).padStart(2, "0")}:00:00Z`,
    endAt: `2027-03-20T${String(10 + i).padStart(2, "0")}:00:00Z`, durationMinutes: 60, place: place(name), travelMode: null, booked: false }));
  return {
    runId: "r1", actor: "1b8d4f27-a6c3-4e90-8d15-7e2c9a0b3f64", tripId: "t1", mode: "shared", hash: "h", replaceIds: [], local: null,
    snapshot: {
      nodes: [{ id: "root", parentId: null, name: doc.title, zone: null, startDate: "2027-03-20", endDate: "2027-03-22", place: null },
        ...stops.map(([id, name, startDate, endDate]) => ({ id, parentId: "root", name, zone, startDate, endDate, place: place(name) }))],
      plans,
    },
    scope: { listIds: ["s1", "s2"], days: ["2027-03-20", "2027-03-21"] },
    preferences: INTERESTS_PREF,
  };
}

await quiet(async () => {
  for (const d of DOCUMENTS.filter(x => x.kind === "notes")) {
    const stub = anthropicStub();
    const address = d.pii.some(p => p.kind === "address") ? ALL_CANARIES.find(c => c.kind === "address" && c.persona === d.pii.find(p => p.kind === "address").persona).value : null;
    await stubbedGenerator(stub).candidates(tripInput(d, address), new AbortController().signal);
    record("trip.generate", d, stub.calls.map(c => ({ url: c.url, headers: c.headers, body: c.body })));
  }
});

// ---------------------------------------------------------------- reading the results

const leakKeys = path => [...(RESULTS.get(path) ?? new Map())].flatMap(([id, r]) => [...r.leaks].map(l => `${id}::${l}`)).sort();
const lossKeys = path => [...(RESULTS.get(path) ?? new Map())].flatMap(([id, r]) => [...r.losses].map(l => `${id}::${l}`)).sort();

after(() => {
  if (!process.env.GDPR_PRINT) return;
  const lines = [];
  const lit = (name, f) => {
    lines.push(`export const ${name} = {`);
    for (const p of PATHS) { const k = f(p); if (k.length) lines.push(`  ${JSON.stringify(p)}: [`, ...k.map(x => `    ${JSON.stringify(x)},`), "  ],"); }
    lines.push("};");
  };
  lit("KNOWN_LEAKS", leakKeys);
  lit("KNOWN_LOSSES", lossKeys);
  const matrix = {};
  for (const p of PATHS) {
    const m = RESULTS.get(p);
    matrix[p] = { docs: m.size, sent: [...m.values()].filter(r => r.sent).length, requests: [...m.values()].reduce((n, r) => n + r.requests, 0),
      opaque: [...m.values()].reduce((n, r) => n + r.opaque, 0), leaks: leakKeys(p).length, losses: lossKeys(p).length,
      byKind: Object.fromEntries([...new Set(leakKeys(p).map(k => k.split("::")[1].split("/")[1]))].map(kind => [kind, leakKeys(p).filter(k => k.endsWith(`/${kind}`)).length])) };
  }
  // Per path and canary kind: how many were held by the documents sent, leaked in clear, or placeholdered or blanked (so absent
  // from the request); a needed identifier (a keep with identifier: true) that didn't come back after restore is lost.
  const cells = {}, notSent = {};
  for (const p of PATHS) {
    cells[p] = {};
    notSent[p] = [...RESULTS.get(p)].filter(([, r]) => !r.sent).map(([id]) => id);
    for (const [id, r] of RESULTS.get(p)) {
      if (!r.sent) continue;
      const doc = DOCUMENTS.find(d => d.id === id);
      for (const x of doc.pii) {
        const cell = (cells[p][x.kind] ??= { held: 0, leaked: 0, blanked: 0, lost: 0, unseen: 0 });
        cell.held += 1;
        if (!r.keeps) { cell.unseen += 1; if (r.leaks.has(`${x.persona}/${x.kind}`)) cell.leaked += 1; continue; }
        if (r.leaks.has(`${x.persona}/${x.kind}`)) cell.leaked += 1; else cell.blanked += 1;
        // Lost: a needed identifier that didn't come back after restore (an exception is counted apart, as it is listed).
        const needed = doc.keep.filter(k => k.identifier && ALL_CANARIES.some(c => c.persona === x.persona && c.kind === x.kind && c.value === k.value));
        if (needed.some(k => r.losses.has(`${k.field}=${k.value}`))) cell.lost += 1;
      }
    }
  }
  lines.push("export const MATRIX = " + JSON.stringify(matrix, null, 1) + ";");
  lines.push("export const CELLS = " + JSON.stringify(cells) + ";");
  lines.push("export const NOT_SENT = " + JSON.stringify(notSent) + ";");
  // Totals per phase, path and kind: leaks and losses as the ratchet counts them.
  const totals = {};
  const bump = (phase, path, kind, what) => { const t = (totals[phase] ??= { leaks: 0, losses: 0, byPath: {}, byKind: {} }); t[what] += 1;
    ((t.byPath[path] ??= { leaks: 0, losses: 0 })[what] += 1); ((t.byKind[kind] ??= { leaks: 0, losses: 0 })[what] += 1); };
  for (const p of PATHS) for (const [id, r] of RESULTS.get(p)) {
    for (const l of r.leaks) bump(PHASE_OF.get(id), p, l.split("/")[1], "leaks");
    for (const l of r.losses) bump(PHASE_OF.get(id), p, "keep:" + l.split("=")[0], "losses");
  }
  lines.push("export const TOTALS = " + JSON.stringify(totals, null, 1) + ";");
  lines.push("export const CLASSIFY_REACHED = " + JSON.stringify([...CLASSIFY_REACHED].sort()) + ";");
  console.log("\n=====GDPR_PRINT=====\n" + lines.join("\n") + "\n=====END=====");
});

// ---------------------------------------------------------------- the tests

test("the corpus: hold-out documents, each honest about the canaries it holds", () => {
  assert.ok(DOCUMENTS.length >= 30, `${DOCUMENTS.length} documents`);
  assert.equal(new Set(DOCUMENTS.map(d => d.id)).size, DOCUMENTS.length, "ids are unique");
  for (const d of DOCUMENTS) {
    const all = [d.title, d.url, d.text].filter(Boolean).join("\n");
    const got = new Set(findLeaks(all, { canaries: ALL_CANARIES.filter(c => !ID_CANARIES.includes(c)) }).leaks.map(l => `${l.persona}/${l.kind}`));
    const want = new Set(d.pii.map(p => `${p.persona}/${p.kind}`));
    assert.deepEqual([...got].sort(), [...want].sort(), `${d.id}: the pii list is the canaries in the text`);
    for (const k of d.keep) assert.ok(present(all, k.value), `${d.id}: keep ${k.field} (${k.value}) is in the document`);
  }
});

test("every path built at least one real request (a path that sends nothing would pass for the wrong reason)", () => {
  for (const p of ["inbox.classify", "inbox.extract.text", "inbox.extract.sidecar", "inbox.extract.file", "inbox.change", "inbox.batch", "inbox.count",
    "receipt.grocery", "receipt.grocery_image", "receipt.bill", "receipt.booking", "receipt.booking_image", "receipt.booking_pdf", "receipt.booking_count", "trip.generate"]) {
    assert.ok([...(RESULTS.get(p) ?? new Map()).values()].some(r => r.sent), `${p} sent nothing`);
  }
  const opaque = path => [...RESULTS.get(path).values()].reduce((n, r) => n + r.opaque, 0);
  assert.ok(opaque("inbox.extract.file") > 0 && opaque("receipt.grocery_image") > 0 && opaque("receipt.booking_pdf") > 0, "an image or PDF part is counted as opaque");
});

for (const path of PATHS) {
  test(`${path}: no new leak, and no listed leak that has stopped (KNOWN_LEAKS)`, () => {
    const found = leakKeys(path), known = (KNOWN_LEAKS[path] ?? []).slice().sort();
    const fresh = found.filter(k => !known.includes(k)), stale = known.filter(k => !found.includes(k));
    assert.deepEqual(fresh, [], `new leak(s) to the provider on ${path}: fix the code, or list them in KNOWN_LEAKS`);
    assert.deepEqual(stale, [], `${path}: fixed, so remove from KNOWN_LEAKS`);
  });
  test(`${path}: no new loss, and no listed loss that has stopped (KNOWN_LOSSES)`, () => {
    const found = lossKeys(path), known = (KNOWN_LOSSES[path] ?? []).slice().sort();
    const fresh = found.filter(k => !known.includes(k)), stale = known.filter(k => !found.includes(k));
    assert.deepEqual(fresh, [], `a needed value no longer reaches the provider on ${path}: fix the code, or list it in KNOWN_LOSSES`);
    assert.deepEqual(stale, [], `${path}: fixed, so remove from KNOWN_LOSSES`);
  });
}

test("the exceptions are exactly the needed identifiers no reply field can carry, and each was met", () => {
  assert.deepEqual([...SKIPPED].sort(), Object.keys(EXCEPTIONS).sort());
  for (const key of Object.keys(EXCEPTIONS)) {
    const [id, field] = key.split("::");
    assert.ok(DOCUMENTS.find(d => d.id === id).keep.some(k => k.field === field && k.identifier), `${key} is an identifier keep`);
  }
});

test("a leak is always about a person the document holds (a canary from nowhere is a corpus bug)", () => {
  for (const [path, docs] of RESULTS) for (const [id, r] of docs) {
    const people = new Set(DOCUMENTS.find(d => d.id === id).pii.map(p => p.persona));
    for (const l of r.leaks) assert.ok(people.has(l.split("/")[0]), `${path} ${id}: ${l} reached the provider but the document holds nobody called that`);
  }
});

test("every request: only the API key in the headers, no metadata, no user, device, e-mail or token anywhere, a fixed system prompt", () => {
  const FIXED = new Set([...Object.values(SYSTEM_PROMPTS), BILL_PARSING_PROMPT, BOOKING_PARSING_PROMPT, TRIP_AI_SYSTEM]);
  const HEADERS = new Set(["x-api-key", "anthropic-version", "anthropic-beta", "content-type"]);
  const BODY_KEYS = new Set(["model", "max_tokens", "fallbacks", "output_config", "system", "messages", "requests"]);
  assert.ok(ALL_REQUESTS.length > 100, `${ALL_REQUESTS.length} requests inspected`);
  const grocery = new Set();
  for (const q of ALL_REQUESTS) {
    const at = q.path;
    assert.deepEqual(Object.keys(q.headers).filter(h => !HEADERS.has(h)), [], `${at}: an unexpected header`);
    assert.equal(q.headers["x-api-key"] === API_KEY || at.startsWith("receipt.") || at.startsWith("trip."), true, `${at}: x-api-key`);
    for (const [k, v] of Object.entries(q.headers)) if (k !== "x-api-key") assert.ok(!/Bearer|eyJ|@/.test(v), `${at}: header ${k} carries a token`);
    assert.deepEqual(scanRequest({ headers: { ...q.headers, "x-api-key": "" }, body: null }).leaks, [], `${at}: a canary in the headers`);
    for (const k of Object.keys(q.body ?? {})) assert.ok(BODY_KEYS.has(k), `${at}: unexpected body key ${k}`);
    assert.ok(!("metadata" in q.body) && !("user" in q.body) && !("user_id" in q.body), `${at}: metadata or user`);
    const systems = q.url.endsWith("/batches") ? q.body.requests.map(r => r.params.system) : q.body.system === undefined ? [] : [q.body.system];
    for (const system of systems) {
      if (at === "receipt.grocery" || at === "receipt.grocery_image") grocery.add(system); else assert.ok(FIXED.has(system), `${at}: the system prompt is not one of the fixed constants`);
      assert.deepEqual(findLeaks(system, { canaries: ALL_CANARIES }).leaks, [], `${at}: a canary in the system prompt`);
    }
    if (q.url.endsWith("/batches")) for (const r of q.body.requests) {
      assert.match(r.custom_id, /^[0-9a-f-]{36}$/, `${at}: custom_id is a random UUID`);
      assert.deepEqual(findLeaks(r.custom_id, { canaries: ID_CANARIES }).leaks, [], `${at}: custom_id names a user or device`);
      assert.ok(!("metadata" in r.params), `${at}: batch metadata`);
    }
  }
  assert.equal(grocery.size, 1, "the receipt prompt is one constant");
  assert.ok(ALL_REQUESTS.some(q => q.url.endsWith("/batches")), "a batch request was inspected");
});
