import { describe, expect, it } from "vitest";
import { appBounceJoinURL, appDeepLink, tokenFromLocation, webJoinURL } from "./links";

describe("invite links", () => {
  const token = "abc123";

  it("builds a clearlist.app join URL", () => {
    expect(webJoinURL(token)).toBe("https://clearlist.app/join?token=abc123");
  });

  it("builds the edge-function bounce URL", () => {
    expect(appBounceJoinURL(token)).toBe(
      "https://awflqeelefizohkgcopn.supabase.co/functions/v1/join?token=abc123",
    );
  });

  it("builds the custom-scheme deep link", () => {
    expect(appDeepLink("a b")).toBe("clearlist://joinList?token=a%20b");
  });

  it("reads a token from the website, www, and the app scheme", () => {
    expect(tokenFromLocation("https://clearlist.app/join?token=abc")).toBe("abc");
    expect(tokenFromLocation("https://www.clearlist.app/join?token=abc")).toBe("abc");
    expect(tokenFromLocation("clearlist://joinList?token=abc")).toBe("abc");
    expect(tokenFromLocation("https://clearlist.app/lists")).toBeNull();
    expect(tokenFromLocation("https://clearlist.app/join")).toBeNull();
    expect(tokenFromLocation("not a url")).toBeNull();
  });
});
