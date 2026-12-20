import { renderToString } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it } from "vitest";
import { DraftPolicy } from "../components/DraftPolicy";
import { PrivacyPage } from "./Legal";
import legalSource from "./Legal.tsx?raw";

describe("draft policy", () => {
  it("renders nothing from DraftPolicy unless the flag is exactly true", () => {
    expect(import.meta.env.VITE_SHOW_DRAFT_POLICY).not.toBe("true");
    const hidden = renderToString(<MemoryRouter><DraftPolicy><p>to confirm [owner]</p></DraftPolicy></MemoryRouter>);
    expect(hidden).not.toContain("to confirm");
    expect(hidden).not.toContain("owner");
  });
  it("does not render unapproved privacy paragraphs, and the approved text still reads in order", () => {
    const html = renderToString(<MemoryRouter><PrivacyPage /></MemoryRouter>);
    for (const phrase of ["If you import a booking", "Balances and payment links", "to confirm", "Monzo", "Frankfurter", "members can vote for ideas"]) {
      expect(html, phrase).not.toContain(phrase);
    }
    const invite = html.indexOf("Invitation links contain a secret code");
    const backup = html.indexOf("Cloud backup of personal lists");
    const deletion = html.indexOf("Delete your account");
    expect(invite).toBeGreaterThan(0);
    expect(backup).toBeGreaterThan(invite);
    expect(deletion).toBeGreaterThan(backup);
    expect(html).toContain("permissions the owner chose");
  });
  it("publishes the approved Smart Inbox section with every UK GDPR element it needs (owner-approved 20 Dec 2026)", () => {
    const html = renderToString(<MemoryRouter><PrivacyPage /></MemoryRouter>);
    expect(html).toContain('id="smart-inbox"');
    for (const phrase of [
      "Anthropic, our AI provider",
      "some personal information may still be shared with Anthropic",
      "don&#x27;t allow Anthropic to train its models",
      "within 30 days",
      "UK International Data Transfer Addendum to the EU Standard Contractual Clauses",
      "Article 6(1)(b)", "Article 6(1)(a)", "Article 9(2)(a)", "Article 6(1)(f)",
      "You can withdraw in Settings at any time",
      "legal or similarly significant effects",
      "Information Commissioner&#x27;s Office",
      "we will reply within one month",
      "aged 18 and over",
    ]) {
      expect(html, phrase).toContain(phrase);
    }
    // The no-promises rule (owner, 18 Dec 2026): never claim every personal detail is removed before the AI provider.
    expect(html).not.toMatch(/all (personal )?details are removed|never reach(es)? Anthropic|blacked out before/i);
  });
  it("keeps the unapproved wording in source so it can be approved later", () => {
    expect(legalSource).toContain("<DraftPolicy>");
    expect(legalSource).toContain("If you import a booking");
    expect(legalSource).toContain("to confirm");
    expect(legalSource).toContain("members can vote for ideas");
  });
});
