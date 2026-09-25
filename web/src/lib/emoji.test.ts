import { describe, expect, it } from "vitest";
import { guessItem, parseQuantity } from "./emoji";

describe("item parsing", () => {
  it("guesses emoji and aisle from the name", () => {
    expect(guessItem("Whole milk")).toEqual({ emoji: "🥛", category: "dairy" });
    expect(guessItem("Sourdough bread")).toEqual({ emoji: "🍞", category: "bakery" });
    expect(guessItem("mystery box")).toEqual({ emoji: "📦", category: "other" });
  });

  it("pulls a leading or trailing quantity off the name", () => {
    expect(parseQuantity("2x milk")).toEqual({ name: "milk", quantity: 2 });
    expect(parseQuantity("apples x 4")).toEqual({ name: "apples", quantity: 4 });
    expect(parseQuantity("2 litres of milk")).toEqual({ name: "2 litres of milk", quantity: 1 });
    expect(parseQuantity("bananas")).toEqual({ name: "bananas", quantity: 1 });
  });
});
