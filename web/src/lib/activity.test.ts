import { describe, expect, it } from "vitest";
import { activitySentence } from "./api";
import type { ActivityRow } from "./types";

function row(partial: Partial<ActivityRow>): ActivityRow {
  return {
    id: "1",
    list_id: "l",
    user_id: "u",
    user_name: "Alex",
    action: "added",
    item_name: "Milk",
    item_emoji: "🥛",
    created_at: "2026-09-25T00:00:00Z",
    ...partial,
  };
}

describe("activity sentences", () => {
  it("describes the same actions the iPhone app writes", () => {
    expect(activitySentence(row({ action: "added" }))).toBe("Alex added 🥛 Milk");
    expect(activitySentence(row({ action: "checked" }))).toBe("Alex checked off 🥛 Milk");
    expect(activitySentence(row({ action: "left", item_name: null, item_emoji: null }))).toBe("Alex left the list");
  });
});