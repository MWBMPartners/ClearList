/** Retired endpoint. Collaboration uses the app's current realtime service. */
import { retired } from "../_shared/http.ts";

Deno.serve(retired("This collaboration notification service has been retired."));
