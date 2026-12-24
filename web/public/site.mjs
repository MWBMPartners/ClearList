import { androidReleaseURL, releaseURL, invitationLink } from "./release.mjs";

// The words for an invitation to a folder (list groups, P5; docs/groups/DESIGN.md §10). OWNER REVIEW: new copy, and no promises. The link carries
// `layout=group&lists=N`; the page makes no request, so it shows only what the link says. Anything else is the plain invite.
export function groupInvitation(params) {
  if (params.get("layout") !== "group") return null;
  const raw = params.get("lists");
  const lists = raw !== null && /^\d{1,3}$/.test(raw) ? Number(raw) : null;
  const count = lists !== null && lists <= 50 ? ` (${lists} ${lists === 1 ? "list" : "lists"})` : "";
  return {
    eyebrow: "A folder, shared with you",
    title: "You’re invited to join a folder.",
    description: `Open this invitation in ClearList to join the folder${count}.`,
  };
}

// Public pages never fetch list contents, store invite credentials, or redeem
// an invitation. The authenticated native app asks the person to join.
export function renderPublicPage(document, location, config = {}) {
  const open = document.getElementById("open-app");
  const install = document.getElementById("install-app");
  const unavailable = document.getElementById("release-unavailable");
  const invite = document.body.dataset.page === "invite";
  if (invite) {
    const params = new URL(location.href).searchParams;
    const deepLink = invitationLink(params.get("token"));
    if (deepLink) {
      open.setAttribute("href", deepLink);
      const group = groupInvitation(params);
      if (group) {
        document.getElementById("title").textContent = group.title;
        document.getElementById("description").textContent = group.description;
        const eyebrow = document.getElementById("eyebrow");
        if (eyebrow) eyebrow.textContent = group.eyebrow;
      }
    } else {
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
