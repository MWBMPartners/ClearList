import { useEffect } from "react";
import { isAppleMobile } from "./lib/links";

/** On iPhone and iPad, a share link should open the app instead of staying on the page. */
export function useOpenInApp(url: string | null) {
  useEffect(() => {
    if (!url || !isAppleMobile(navigator.userAgent)) return;
    const timer = window.setTimeout(() => {
      window.location.href = url;
    }, 400);
    return () => window.clearTimeout(timer);
  }, [url]);
}
