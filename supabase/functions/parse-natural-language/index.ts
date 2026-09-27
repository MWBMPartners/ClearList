/** Retired endpoint. Never reads credentials, request bodies, or calls providers. */
import { retired } from "../_shared/http.ts";

Deno.serve(retired("This natural-language service has been retired."));
