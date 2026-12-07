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
  it("keeps the unapproved wording in source so it can be approved later", () => {
    expect(legalSource).toContain("<DraftPolicy>");
    expect(legalSource).toContain("If you import a booking");
    expect(legalSource).toContain("to confirm");
    expect(legalSource).toContain("members can vote for ideas");
  });
});
