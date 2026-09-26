# Retired deployed functions

These `.ts.txt` files preserve the source recovered from the existing deployed
`parse-natural-language` and `collab-notify` functions on 2026-09-26. They are
audit evidence only, outside the executable function directories. Do not deploy
them. Their current replacements return HTTP 410 without reading secrets,
parsing request bodies, querying the database, or contacting any provider.

Neither endpoint has a caller in the checked-in Swift app or current Edge
functions. Natural-language parsing exposed authenticated, unbounded paid
Anthropic calls without quotas or output validation. The notification function
used the obsolete `shared_lists` / `shared_list_activity` schema, ignored insert
failures, and did not deliver a push notification. Current app collaboration
uses its realtime service. Retirement must be deployed before these remote
risks are resolved; a checked-in replacement alone does not change production.
