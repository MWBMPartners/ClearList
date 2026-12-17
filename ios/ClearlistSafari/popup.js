// Reads ONLY the page URL, the title and the current text selection, after the user taps the button
// (activeTab). It never reads the page body, form fields or cookies.
const button = document.getElementById("save");
const status = document.getElementById("status");

function readPage() {
  // Runs in the page. Selection only: no DOM traversal, no inputs.
  return { url: location.href, title: document.title, selection: String(window.getSelection() || "") };
}

button.addEventListener("click", async () => {
  button.disabled = true;
  status.textContent = "";
  try {
    const [tab] = await browser.tabs.query({ active: true, currentWindow: true });
    let page = { url: tab && tab.url, title: tab && tab.title, selection: "" };
    try {
      const [result] = await browser.scripting.executeScript({ target: { tabId: tab.id }, func: readPage });
      if (result && result.result) page = result.result;
    } catch (_) {
      // The page can't be read (a restricted page): keep the URL and title only.
    }
    const reply = await browser.runtime.sendNativeMessage("application.id", {
      type: "save_page", url: page.url, title: page.title, selection: page.selection,
    });
    status.textContent = (reply && reply.message) || "Couldn't save that page. Nothing was saved.";
  } catch (_) {
    status.textContent = "Couldn't save that page. Nothing was saved.";
  } finally {
    button.disabled = false;
  }
});
