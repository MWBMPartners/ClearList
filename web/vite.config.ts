import { defineConfig, loadEnv } from "vite";
import react from "@vitejs/plugin-react";
import { releaseURL } from "./public/release.mjs";

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), ""); // prefix "": every process.env key, overriding .env
  const url = releaseURL(env.VITE_RELEASE_URL, env.REQUIRE_RELEASE_URL === "1");
  const source = `window.CLEARLIST_CONFIG=Object.freeze(${JSON.stringify({ releaseURL: url })});`;
  return {
  plugins: [react(), {
    name: "clearlist-release-config",
    generateBundle() { this.emitFile({ type: "asset", fileName: "release-config.js", source }); },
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
