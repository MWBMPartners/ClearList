import { ownerInBrackets } from "../../scripts/check-no-drafts.mjs";

describe("draft placeholder regex", () => {
  it("does not treat minified property access as a placeholder", () => {
    for (const sample of ["n[e.owner]", "return[t.owner,e]", "[a.owner===b.id]"]) {
      expect(sample).not.toMatch(ownerInBrackets);
    }
  });

  it("matches the real policy placeholders", () => {
    for (const placeholder of [
      "[POSTAL ADDRESS — owner to supply]",
      "[COMPANY NUMBER — owner to supply]",
      "[DELETION RECEIPT PERIOD — owner to confirm if a maximum is wanted. The repo does not set one.]",
      "[SUPABASE BACKUP / PITR WINDOW — not stated in the repo. Owner to fill in the project's backup and point-in-time recovery window.]",
    ]) {
      expect(placeholder).toMatch(ownerInBrackets);
    }
  });
});
