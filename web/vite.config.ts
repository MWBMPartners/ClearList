import { defineConfig, loadEnv, type Connect } from "vite";
import react from "@vitejs/plugin-react";
import { releaseURL } from "./public/release.mjs";

// Production serves these as static pages ahead of the app (public/_redirects,
// public/.htaccess), keeping the query string. Dev and preview do the same, so
// the React app never sees /join or /get.
const staticPages = new Map([
  ["/join", "/invite.html"], ["/join/", "/invite.html"], ["/get", "/open-app.html"], ["/get/", "/open-app.html"],
]);
const serveStaticPages: Connect.NextHandleFunction = (req, _res, next) => {
  const url = req.url ?? "";
  const query = url.indexOf("?");
  const page = staticPages.get(query === -1 ? url : url.slice(0, query));
  if (page) req.url = page + (query === -1 ? "" : url.slice(query));
  next();
};

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), ""); // prefix "": every process.env key, overriding .env
  const url = releaseURL(env.VITE_RELEASE_URL, env.REQUIRE_RELEASE_URL === "1");
  const source = `window.CLEARLIST_CONFIG=Object.freeze(${JSON.stringify({ releaseURL: url })});`;
  return {
  plugins: [react(), {
    name: "clearlist-release-config",
    generateBundle() { this.emitFile({ type: "asset", fileName: "release-config.js", source }); },
    configureServer(server) {
      server.middlewares.use(serveStaticPages);
      server.middlewares.use("/release-config.js", (_req, res) => {
        res.setHeader("Content-Type", "application/javascript"); res.end(source);
      });
    },
    configurePreviewServer(server) { server.middlewares.use(serveStaticPages); },
  }],
  server: { host: "0.0.0.0", port: 5173 },
  test: {
    environment: "node",
    include: ["src/**/*.test.ts"],
    globals: true,
  },
}; });
