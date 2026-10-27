import { androidReleaseURL, releaseURL, invitationLink } from "./release.mjs";

// Public pages never fetch list contents, store invite credentials, or redeem
// an invitation. The authenticated native app asks the person to join.
export function renderPublicPage(document, location, config = {}) {
  const open = document.getElementById("open-app");
  const install = document.getElementById("install-app");
  const unavailable = document.getElementById("release-unavailable");
  const invite = document.body.dataset.page === "invite";
  if (invite) {
    const deepLink = invitationLink(new URL(location.href).searchParams.get("token"));
    if (deepLink) open.setAttribute("href", deepLink);
    else {
      open.hidden = true;
      document.getElementById("title").textContent = "This invitation is incomplete";
      document.getElementById("description").textContent = "Ask the list owner to send you a new ClearList invitation.";
    }
  }
  const show = (element, parse, value) => {
    let url = null;
    try { url = parse(value); } catch { /* fail closed */ }
    if (!url) return;
    element.setAttribute("href", url);
    element.hidden = false;
    unavailable.hidden = true;
  };
  show(install, releaseURL, config.releaseURL);
  show(document.getElementById("install-android"), androidReleaseURL, config.androidReleaseURL);
}

if (typeof document !== "undefined") renderPublicPage(document, window.location, window.CLEARLIST_CONFIG);
