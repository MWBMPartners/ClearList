import { describe, expect, it } from "vitest";
import getPage from "../../public/open-app.html?raw";
import joinPage from "../../public/invite.html?raw";
import { appBounceJoinURL, appDeepLink, appShareURL, isAppleMobile, tokenFromLocation, webJoinURL } from "./links";

describe("invite links", () => {
  const token = "abc123";

  it("builds a clearl1st.mwbm.io join URL", () => {
    expect(webJoinURL(token)).toBe("https://clearl1st.mwbm.io/join?token=abc123");
  });

  it("builds the edge-function bounce URL", () => {
    expect(appBounceJoinURL(token)).toBe(
      "https://awflqeelefizohkgcopn.supabase.co/functions/v1/join?token=abc123",
    );
  });

  it("builds the share-the-app link", () => {
    expect(appShareURL()).toBe("https://clearl1st.mwbm.io/get");
  });

  it("only auto-opens the app on iPhone and iPad", () => {
    expect(isAppleMobile("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)")).toBe(true);
    expect(isAppleMobile("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)")).toBe(false);
  });

  it("builds the custom-scheme deep link", () => {
    expect(appDeepLink("a b")).toBe("clearlist://joinList?token=a%20b");
  });

  it("serves a join page that opens the app with the token", () => {
    const page = joinPage;
    expect(page).toContain('src="/site.mjs"');
    expect(page).toContain('data-page="invite"');
  });

  it("serves a share-the-app page that opens ClearList", () => {
    const page = getPage;
    expect(page).toContain('href="clearlist://"');
  });

  it("reads a token from the website, www, and the app scheme", () => {
    expect(tokenFromLocation("https://clearl1st.mwbm.io/join?token=abc")).toBe("abc");
    expect(tokenFromLocation("clearlist://joinList?token=abc")).toBe("abc");
    expect(tokenFromLocation("https://clearl1st.mwbm.io/lists")).toBeNull();
    expect(tokenFromLocation("https://clearl1st.mwbm.io/join")).toBeNull();
    expect(tokenFromLocation("not a url")).toBeNull();
    expect(tokenFromLocation("https://evil.test/join?token=abc")).toBeNull();
    expect(tokenFromLocation("https://clearl1st.mwbm.io/join/redirect?token=abc")).toBeNull();
  });
});
