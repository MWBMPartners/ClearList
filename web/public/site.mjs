import { releaseURL, invitationLink } from "./release.mjs";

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
  let release = null;
  try { release = releaseURL(config.releaseURL); } catch { /* fail closed */ }
  if (release) {
    install.setAttribute("href", release);
    install.hidden = false;
    unavailable.hidden = true;
  }
}

if (typeof document !== "undefined") renderPublicPage(document, window.location, window.CLEARLIST_CONFIG);
