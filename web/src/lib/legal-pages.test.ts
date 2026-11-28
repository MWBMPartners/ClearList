import { describe, expect, it } from "vitest";
import { createElement, type ComponentType } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import invite from "../../public/invite.html?raw";
import get from "../../public/open-app.html?raw";
import apache from "../../public/.htaccess?raw";
import redirects from "../../public/_redirects?raw";
import sitemap from "../../public/sitemap.xml?raw";
import indexHtml from "../../index.html?raw";
import appSource from "../App.tsx?raw";
import legalSource from "../pages/Legal.tsx?raw";
import landingSource from "../pages/Landing.tsx?raw";
import { Landing } from "../pages/Landing";
import { DeleteAccountPage, PrivacyPage, SupportPage } from "../pages/Legal";
import { appName, appStoreUrl, developerName, supportEmail } from "./config";

function render(page: ComponentType) {
  return renderToStaticMarkup(createElement(MemoryRouter, null, createElement(page)));
}
const text = (html: string) => html.replace(/<[^>]+>/g, "").replace(/&#x27;|&#39;/g, "'").replace(/&quot;/g, '"').replace(/&amp;/g, "&").replace(/\s+/g, " ");

describe("account deletion page", () => {
  const html = render(DeleteAccountPage);
  const words = text(html);
  it("is routed at /delete-account and linked from the footer and the static pages", () => {
    expect(appSource).toContain('<Route path="/delete-account" element={<DeleteAccountPage />} />');
    expect(appSource).toContain('<Link to="/delete-account">Delete account</Link></span></footer>');
    for (const page of [invite, get]) expect(page).toContain('<a href="/delete-account">Delete account</a>');
  });
  it("is served by every route file and listed in the sitemap", () => {
    expect(redirects).toContain("/delete-account /index.html 200");
    expect(redirects).toContain("/delete-account/ /index.html 200");
    expect(redirects.indexOf("/delete-account ")).toBeLessThan(redirects.indexOf("/* /index.html 200"));
    expect(apache).toMatch(/RewriteRule \^\(privacy\|support\|delete-account\)\/\?\$ index\.html \[L\]/);
    expect(apache.indexOf("delete-account)")).toBeLessThan(apache.indexOf("RewriteRule ^ index.html [L]"));
    expect(sitemap).toContain("<loc>https://clearl1st.mwbm.io/delete-account</loc>");
  });
  it("names the app and the developer, as Google Play asks", () => {
    expect(appName).toBe("ClearList");
    expect(developerName).toBe("MWBM Partners Ltd");
    expect(words).toContain(`Delete your ${appName} account`);
    expect(words).toContain(`by ${developerName}`);
    expect(words).toContain("Google Play");
    expect(words).toContain("App Store");
  });
  it("gives the in-app steps on Android and on iPhone", () => {
    const android = words.slice(words.indexOf("On Android"), words.indexOf("On iPhone"));
    const iphone = words.slice(words.indexOf("On iPhone"), words.indexOf("Without the app"));
    for (const steps of [android, iphone]) {
      expect(steps).toContain("Settings");
      expect(steps).toContain("Under Account, tap Delete Account.");
    }
    expect(android).toContain("Continue with Google");
    expect(android).not.toContain("Apple");
    expect(iphone).toContain("Continue with Apple");
    expect(words).toContain("Resume Account Deletion");
  });
  it("explains asking without the app, what goes, what stays and how long it takes", () => {
    expect(html).toContain(`href="mailto:${supportEmail}?subject=Delete%20my%20ClearList%20account"`);
    expect(words).toContain("from the email address linked to your account");
    for (const heading of ["What is deleted", "What is kept", "Delete some data without deleting your account", "How long it takes"]) {
      expect(html).toContain(`>${heading}</h2>`);
    }
    expect(words).toContain("deletion receipt");
    expect(words).toContain("Items you added to other people's shared lists");
    expect(words).toContain("within 30 days");
    expect(words).toContain("Never send passwords");
  });
});

describe("privacy policy", () => {
  const html = render(PrivacyPage);
  const words = text(html);
  it("covers both apps and is dated", () => {
    expect(words).toContain("ClearList for iPhone");
    expect(words).toContain("ClearList for Android");
    expect(words).toContain("Last updated 28 November 2026.");
    expect(words).toContain("data controller");
    expect(words).toContain("[POSTAL ADDRESS — owner to supply]");
    expect(words).toContain("[COMPANY NUMBER — owner to supply]");
    expect(words).toContain("Article 6(1)(b)");
    expect(words).toContain("Article 6(1)(a)");
    expect(words).toContain("Article 6(1)(f)");
    expect(words).toContain("eu-west-1");
    expect(words).toContain("United States");
    expect(words).toContain("https://ico.org.uk/make-a-complaint/");
    expect(words).toContain("restrict how we use your personal information");
    expect(words).toContain("portable copy");
    expect(words).toContain("object to processing");
    expect(words).toContain("withdraw consent");
    expect(words).toContain("not directed at children");
    expect(words).toContain("under 13");
    expect(words).toContain("localStorage");
    expect(words).toContain("no non-essential cookies");
    expect(words).toContain("clearlist.db");
    expect(words).toContain("allowBackup=true");
    expect(words).toContain("90 days");
    expect(words).toContain("Apple Maps Server API");
    expect(words).toContain("WeatherKit");
    expect(words).toContain("Location in the Background");
    expect(words).toContain("processed on your device");
    expect(legalSource).toContain("{/* DRAFT, NOT YET APPROVED */}");
    expect(words).toContain("Monzo, PayPal or Revolut");
    expect(words).toContain("If you import a booking");
    expect(words).toContain("members can vote for ideas");
    expect(words).toContain(`developed by ${developerName}`);
  });
  it("describes Google sign-in on Android and Apple on iPhone only", () => {
    expect(words).toContain("On Android you sign in with Google.");
    expect(words).toContain("On iPhone you sign in with Apple.");
  });
  it("fills the Android gaps Play's Data safety review checks", () => {
    for (const phrase of [
      "Firebase Cloud Messaging", "installation ID", "Allow all the time", "off until you turn them on",
      "Find Receipts in Photos", "photos from the last 7 days", "Open Food Facts", "Anthropic",
      "Calendar Scanning", "microphone", "ML Kit", "Android's backup", "What it's for",
      "Everyone in a shared list can see", "How long we keep it", "Cloud backup of personal lists",
    ]) expect(words).toContain(phrase);
    expect(words).toContain("your location and saved stores are never sent to our server");
  });
  it("links the deletion page and doesn't mention shelved features", () => {
    expect(html).toContain('href="/delete-account"');
    expect(words).not.toMatch(/AI agent/i);
    expect(words).not.toContain("In the iPhone app");
  });
  it("describes Find Receipts in Photos as iPhone only, and Android's photo picker", () => {
    expect(words).toContain("Find Receipts in Photos (iPhone only;");
    expect(words).toContain("The Android app doesn't have this feature and never reads your photo library.");
    expect(words).toContain("On Android, ClearList uses the system photo picker and asks for no photo permission.");
    expect(words).toContain("When you use a scanner, ML Kit sends Google");
  });
  it("takes the app's name from one place, except owner-draft paragraphs kept verbatim", () => {
    const stripped = legalSource
      .replace(/\{\/\*[\s\S]*?\*\/\}/g, "")
      .replace(/<p>If you import a booking[\s\S]*?<\/p>/, "")
      .replace(/<p>Balances and payment links\.[\s\S]*?<\/p>/, "")
      .replace(/<p>On a shared trip[\s\S]*?<\/p>/, "");
    expect(stripped).not.toContain("ClearList");
    expect(legalSource).toContain("A booking you share into ClearList waits");
    expect(landingSource).not.toContain("ClearList");
  });
});

describe("landing page and meta tags", () => {
  const words = text(renderToStaticMarkup(createElement(Landing)));
  it("names Android as well as iPhone, with no Play link until the listing is live", () => {
    expect(words).toContain("For iPhone and Android.");
    expect(words).not.toContain("Made for iPhone");
    // The iPhone button follows the build's VITE_RELEASE_URL: set for a live deploy, unset locally.
    if (appStoreUrl) {
      expect(words).toContain(`Get ${appName} for iPhone`);
      expect(words).not.toContain("Release link coming soon");
    } else {
      expect(words).toContain("Release link coming soon");
    }
    expect(renderToStaticMarkup(createElement(Landing))).not.toContain("play.google.com");
    for (const tag of indexHtml.match(/<meta[^>]+content="[^"]*"/g)!.filter(tag => /description/.test(tag))) {
      expect(tag).toContain("iPhone and Android");
    }
    expect(get).toContain("together in ClearList for iPhone and Android.");
    expect(get).toContain('id="install-android" hidden');
  });
});

describe("support page", () => {
  const words = text(render(SupportPage));
  it("helps Android users as well as iPhone users", () => {
    expect(words).toContain("ClearList for iPhone or Android");
    expect(words).toContain("On iPhone or Android, open Settings in ClearList and choose Account › Delete Account.");
    expect(words).not.toMatch(/in the iPhone app\./);
    expect(render(SupportPage)).toContain('href="/delete-account"');
    expect(render(SupportPage)).toContain('href="/privacy"');
  });
});
