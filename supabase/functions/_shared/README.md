# _shared

Helpers shared by the Edge functions. Handlers import them; only `index.ts` files import `supabase.ts`.

## Vendored code

- `tz-lookup.js` is `tz.js` from `@photostructure/tz-lookup@11.8.0`
  (https://www.npmjs.com/package/@photostructure/tz-lookup). It is plain data plus one function, with no
  dependencies and no install scripts. Used through `timezone.ts` (`timeZoneAt`) by the `places` and `weather`
  functions.
  - **Licences.** The code is CC0-1.0 (public domain dedication), as the package's `LICENSE` and `package.json`
    say. The packed boundary table inside it is derived from
    [timezone-boundary-builder](https://github.com/evansiroky/timezone-boundary-builder) (the package README's
    "Sources"), whose README licenses its output data under the Open Data Commons Open Database License
    (ODbL-1.0); that data is built from OpenStreetMap. Attribution: "Time zone boundaries: timezone-boundary-builder,
    © OpenStreetMap contributors, ODbL-1.0". ODbL asks for that notice wherever a work produced from the data is
    used publicly, so the owner decides where the apps credit OpenStreetMap contributors for the place time zones
    (`supabase/ROLLOUT.md`, "Apple Maps and WeatherKit").
  - **Checked** on 7 November 2026 against a fresh `npm pack @photostructure/tz-lookup@11.8.0 --ignore-scripts`:
    upstream `tz.js` has SHA-256 `a08388e1ee9286a80f5d00614f8bdd2024e8399e114559d3d2611e2eee6499a0` (73,397
    bytes, one line). The vendored file is that line with exactly one change: its trailing
    `"undefined"!=typeof module&&(module.exports=tzlookup);` became `export default tzlookup;`, after a header
    naming the version, hash, licences and source. Everything before that statement is byte-identical.
  - **To update it:** fetch the new tarball into an empty directory
    (`npm pack @photostructure/tz-lookup@<version> --ignore-scripts`), inspect it, record its `tz.js` hash and
    licences here, and repeat that one edit.
