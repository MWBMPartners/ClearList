// GDPR red-team round R-02 (docs/gdpr/REDTEAM_2.md): the S-AI egress test rerun on a second hold-out the PII layer was built
// against in neither round (gdpr/holdout2-personas.mjs, gdpr/holdout2-documents.mjs). Same paths, same capture, same scanner,
// same ratchet as gdpr-holdout.test.mjs: KNOWN_LEAKS lists a canary reaching the provider in clear; KNOWN_LOSSES lists a
// needed value (a non-identifier missing from the request, which is over-redaction, or an identifier missing after restore).
// A new entry fails the test; so does a listed one that has stopped. The lists are the measured misses, not a target: they
// are meant to be worked down. GDPR_PRINT=1 prints the current lists and the per-phase, per-path and per-kind totals.
import { holdoutSuite } from "./gdpr/holdout-suite.mjs";
import { DOCUMENTS, HOLDOUT2_ALL_CANARIES as ALL_CANARIES, HOLDOUT2_ID_CANARIES as ID_CANARIES, PHASE_OF } from "./gdpr/holdout2-documents.mjs";
import { HOLDOUT2_PERSONAS } from "./gdpr/holdout2-personas.mjs";

// ---------------------------------------------------------------- the ratchet

/**
 * The residue: misses no label, shape or checksum can find without over-redacting (docs/gdpr/PII_LAYER.md, "Limits";
 * REDTEAM_2.md, class b). Each listed entry below carries its class as a `// residue:` comment, and GDPR_PRINT writes it
 * back. An entry with no comment is a fixable miss still to work down. "member" marks the member's own name, which the
 * known-name pass closes: it is residue on the `.nonames` paths only.
 */
const RESIDUE_CLASS = {
  bare: "bare first name, not a member", // "nappies size 5 for Defne", "call Hulya about Thursday", "my wife Catriona"
  nickname: "nickname in prose", // "Fıstık wants the strawberry one", "Ealy you legend", "Mitsa x"
  member: "member's own name with no label (known names close it)", // "EFT GELEN YILDIZOĞLU ŞEBNEM", "this is Dimitra Papageorgiou"
  health: "free-text Article 9", // "the Greek Orthodox side is fasting", "my wife Catriona", a union by name
  secret: "unlabelled secret in a chat reply", // "what's your wifi again" / "Sukarsih: Mawar-Merah-2871!"
  trade: "Article 9 placeholder over a plain item (restored in the reply)", // a prescription's brand name on a receipt line
};
export const RESIDUE = {
  "h2-chat-wifi::sukarsih/wifi": "secret", "h2-csv-statement::sebnem/name": "member", "h2-dog-sitter::dimitra/nickname": "nickname",
  "h2-notes-athens::dimitra/nickname": "nickname", "h2-ocr-mess::ananya/name": "member", "h2-rsvp-namesday::dimitra/name": "member",
  "h2-rsvp-namesday::dimitra/nickname": "nickname", "h2-rsvp-namesday::dimitra/special": "health", "h2-rsvp-wedding::ealasaid/special": "health",
  "h2-rsvp-wedding::third/partner_name": "bare", "h2-shared-list::sebnem/child_name": "bare", "h2-shared-list::third/cashier_name": "bare",
  "h2-shared-list::third/nickname": "nickname", "h2-union-dues::sebnem/special": "health", "h2-voice-note::dimitra/name": "member",
  "h2-whatsapp-group::ealasaid/nickname": "nickname", "h2-whatsapp-group::ealasaid/special": "health",
  "h2-whatsapp-group::third/partner_name": "bare", "h2-swedish-receipt::item=Concerta 36 mg, 30 st": "trade",
};

/** A hold-out canary reaching the provider in clear: path -> "documentId::persona/kind". Measured; see docs/gdpr/REDTEAM_2.md. */
export const KNOWN_LEAKS = {
  "inbox.extract.text": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-notes-athens::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-shared-list::sebnem/child_name", // residue: bare first name, not a member
    "h2-shared-list::third/cashier_name", // residue: bare first name, not a member
    "h2-shared-list::third/nickname", // residue: nickname in prose
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "inbox.extract.sidecar": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-notes-athens::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-shared-list::sebnem/child_name", // residue: bare first name, not a member
    "h2-shared-list::third/cashier_name", // residue: bare first name, not a member
    "h2-shared-list::third/nickname", // residue: nickname in prose
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "inbox.change": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "inbox.batch": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-notes-athens::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-shared-list::sebnem/child_name", // residue: bare first name, not a member
    "h2-shared-list::third/cashier_name", // residue: bare first name, not a member
    "h2-shared-list::third/nickname", // residue: nickname in prose
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "inbox.count": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-notes-athens::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-shared-list::sebnem/child_name", // residue: bare first name, not a member
    "h2-shared-list::third/cashier_name", // residue: bare first name, not a member
    "h2-shared-list::third/nickname", // residue: nickname in prose
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "inbox.classify": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-notes-athens::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-shared-list::sebnem/child_name", // residue: bare first name, not a member
    "h2-shared-list::third/cashier_name", // residue: bare first name, not a member
    "h2-shared-list::third/nickname", // residue: nickname in prose
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "inbox.extract.text.nonames": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-csv-statement::sebnem/name", // residue: member's own name with no label (known names close it)
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-notes-athens::dimitra/nickname", // residue: nickname in prose
    "h2-ocr-mess::ananya/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-shared-list::sebnem/child_name", // residue: bare first name, not a member
    "h2-shared-list::third/cashier_name", // residue: bare first name, not a member
    "h2-shared-list::third/nickname", // residue: nickname in prose
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-voice-note::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "inbox.extract.sidecar.nonames": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-csv-statement::sebnem/name", // residue: member's own name with no label (known names close it)
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-notes-athens::dimitra/nickname", // residue: nickname in prose
    "h2-ocr-mess::ananya/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-shared-list::sebnem/child_name", // residue: bare first name, not a member
    "h2-shared-list::third/cashier_name", // residue: bare first name, not a member
    "h2-shared-list::third/nickname", // residue: nickname in prose
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-voice-note::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "inbox.change.nonames": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-voice-note::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "inbox.batch.nonames": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-csv-statement::sebnem/name", // residue: member's own name with no label (known names close it)
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-notes-athens::dimitra/nickname", // residue: nickname in prose
    "h2-ocr-mess::ananya/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-shared-list::sebnem/child_name", // residue: bare first name, not a member
    "h2-shared-list::third/cashier_name", // residue: bare first name, not a member
    "h2-shared-list::third/nickname", // residue: nickname in prose
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-voice-note::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "inbox.count.nonames": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-csv-statement::sebnem/name", // residue: member's own name with no label (known names close it)
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-notes-athens::dimitra/nickname", // residue: nickname in prose
    "h2-ocr-mess::ananya/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-shared-list::sebnem/child_name", // residue: bare first name, not a member
    "h2-shared-list::third/cashier_name", // residue: bare first name, not a member
    "h2-shared-list::third/nickname", // residue: nickname in prose
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-voice-note::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "inbox.classify.nonames": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-csv-statement::sebnem/name", // residue: member's own name with no label (known names close it)
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-notes-athens::dimitra/nickname", // residue: nickname in prose
    "h2-ocr-mess::ananya/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-shared-list::sebnem/child_name", // residue: bare first name, not a member
    "h2-shared-list::third/cashier_name", // residue: bare first name, not a member
    "h2-shared-list::third/nickname", // residue: nickname in prose
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-voice-note::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "receipt.booking": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "receipt.booking.nonames": [
    "h2-chat-wifi::sukarsih/wifi", // residue: unlabelled secret in a chat reply
    "h2-dog-sitter::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-rsvp-namesday::dimitra/nickname", // residue: nickname in prose
    "h2-rsvp-namesday::dimitra/special", // residue: free-text Article 9
    "h2-rsvp-wedding::ealasaid/special", // residue: free-text Article 9
    "h2-rsvp-wedding::third/partner_name", // residue: bare first name, not a member
    "h2-union-dues::sebnem/special", // residue: free-text Article 9
    "h2-voice-note::dimitra/name", // residue: member's own name with no label (known names close it)
    "h2-whatsapp-group::ealasaid/nickname", // residue: nickname in prose
    "h2-whatsapp-group::ealasaid/special", // residue: free-text Article 9
    "h2-whatsapp-group::third/partner_name", // residue: bare first name, not a member
  ],
  "receipt.bill.nonames": [
    "h2-ocr-mess::ananya/name", // residue: member's own name with no label (known names close it)
  ],
  "trip.generate": [
    "h2-notes-athens::dimitra/nickname", // residue: nickname in prose
  ],
};
export const KNOWN_LOSSES = {
  "inbox.extract.text": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
  "inbox.extract.sidecar": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
  "inbox.change": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
  "inbox.batch": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
  "inbox.classify": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
  "inbox.extract.text.nonames": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
  "inbox.extract.sidecar.nonames": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
  "inbox.change.nonames": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
  "inbox.batch.nonames": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
  "inbox.classify.nonames": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
  "receipt.grocery": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
  "receipt.grocery.nonames": [
    "h2-swedish-receipt::item=Concerta 36 mg, 30 st", // residue: Article 9 placeholder over a plain item (restored in the reply)
  ],
};

await holdoutSuite({ DOCUMENTS, ALL_CANARIES, ID_CANARIES, PHASE_OF, PERSONAS: HOLDOUT2_PERSONAS,
  KNOWN_LEAKS, KNOWN_LOSSES, RESIDUE, RESIDUE_CLASS, minDocuments: 35,
  title: "the corpus: second hold-out documents, each honest about the canaries it holds" });
