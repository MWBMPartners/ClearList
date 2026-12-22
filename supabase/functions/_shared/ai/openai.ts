// OpenAI is a named provider with no implementation. It sends nothing: every call is refused. Adding it takes an owner
// decision, a data processing agreement and an adapter that passes the same egress check (ARCHITECTURE.md A7).

import { fail, type ProviderAdapter } from "./provider.ts";

export const openaiAdapter: ProviderAdapter = {
  name: "openai",
  maxInputTokens: () => null,
  refusal: () => "egress_purpose",
  send: () => Promise.resolve(fail("provider_not_implemented", false)),
};
