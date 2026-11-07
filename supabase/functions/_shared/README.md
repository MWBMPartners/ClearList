# _shared

Helpers shared by the Edge functions. Handlers import them; only `index.ts` files import `supabase.ts`.

## Vendored code

- `tz-lookup.js` is `tz.js` from `@photostructure/tz-lookup@11.8.0`
  (https://www.npmjs.com/package/@photostructure/tz-lookup), licence CC0-1.0 (public domain dedication).
  It is plain data plus one function, with no dependencies and no install scripts.
  The only edit is the last statement: CommonJS `module.exports = tzlookup` became `export default tzlookup`,
  and a three-line header names the version, licence and source. To update it, fetch the new tarball
  (`npm pack @photostructure/tz-lookup@<version> --ignore-scripts`), inspect it and repeat that edit.
  Used through `timezone.ts` (`timeZoneAt`) by the `places` and `weather` functions.
