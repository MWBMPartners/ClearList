import { defineConfig, loadEnv } from "vite";
import react from "@vitejs/plugin-react";
import { androidReleaseURL, assetLinks, releaseURL } from "./public/release.mjs";

export default defineConfig(({ mode }) => {
  const env = { ...loadEnv(mode, process.cwd(), ""), ...process.env };
  const url = releaseURL(env.VITE_RELEASE_URL, env.REQUIRE_RELEASE_URL === "1");
  const android = androidReleaseURL(env.VITE_ANDROID_RELEASE_URL);
  const source = `window.CLEARLIST_CONFIG=Object.freeze(${JSON.stringify({ releaseURL: url, androidReleaseURL: android })});`;
  // Only with real signing fingerprints: a wrong file would make Android refuse the links.
  const links = assetLinks(env.ANDROID_CERT_SHA256);
  return {
  plugins: [react(), {
    name: "clearlist-release-config",
    generateBundle() {
      this.emitFile({ type: "asset", fileName: "release-config.js", source });
      if (links) this.emitFile({ type: "asset", fileName: ".well-known/assetlinks.json", source: JSON.stringify(links, null, 2) });
    },
    configureServer(server) {
      server.middlewares.use("/release-config.js", (_req, res) => {
        res.setHeader("Content-Type", "application/javascript"); res.end(source);
      });
    },
  }],
  server: { host: "0.0.0.0", port: 5173 },
  test: {
    environment: "node",
    include: ["src/**/*.test.ts"],
    globals: true,
  },
}; });
