import { renderToString } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { DraftPolicy } from "../components/DraftPolicy";
import { PrivacyPage } from "./Legal";
import legalSource from "./Legal.tsx?raw";

describe("draft policy", () => {
  it("renders nothing from DraftPolicy unless the flag is exactly true", () => {
    expect(import.meta.env.VITE_SHOW_DRAFT_POLICY).not.toBe("true");
    const hidden = renderToString(<DraftPolicy><p>to confirm [owner]</p></DraftPolicy>);
    expect(hidden).not.toContain("to confirm");
    expect(hidden).not.toContain("owner");
  });
  it("does not render unapproved privacy paragraphs, and the approved text still reads in order", () => {
    const html = renderToString(<PrivacyPage />);
    for (const phrase of ["If you import a booking", "Balances and payment links", "to confirm", "Monzo", "Frankfurter", "members can vote for ideas"]) {
      expect(html, phrase).not.toContain(phrase);
    }
    const scan = html.indexOf("If you choose receipt scanning");
    const invite = html.indexOf("Invitation links contain a secret");
    const sell = html.indexOf("We do not sell personal information");
    const deletion = html.indexOf("Delete account");
    expect(scan).toBeGreaterThan(0);
    expect(invite).toBeGreaterThan(scan);
    expect(sell).toBeGreaterThan(invite);
    expect(deletion).toBeGreaterThan(sell);
    expect(html).toContain("selected by the owner");
    expect(html).toContain("Last updated 26 September 2026");
  });
  it("keeps the unapproved wording in source so it can be approved later", () => {
    expect(legalSource).toContain("<DraftPolicy>");
    expect(legalSource).toContain("If you import a booking");
    expect(legalSource).toContain("to confirm");
    expect(legalSource).toContain("members can vote for ideas");
  });
});
