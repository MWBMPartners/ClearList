/** The production [Net]: Deno's resolver and TLS client. Imported only by index.ts, so node tests never load it. */

import type { Conn, Net } from "./fetch.ts";

export const denoNet: Net = {
  async resolve(host) {
    // Fully qualified (trailing dot) so the resolver never appends search domains; SNI and Host keep the bare name.
    const fqdn = host.endsWith(".") ? host : host + ".";
    const [a, aaaa] = await Promise.allSettled([Deno.resolveDns(fqdn, "A"), Deno.resolveDns(fqdn, "AAAA")]);
    if (a.status === "rejected" && aaaa.status === "rejected") throw new Error("DNS lookup failed");
    return [...(a.status === "fulfilled" ? a.value : []), ...(aaaa.status === "fulfilled" ? aaaa.value : [])];
  },
  async connect(ip, serverName): Promise<Conn> {
    const tcp = await Deno.connect({ hostname: ip, port: 443 });
    try {
      return await Deno.startTls(tcp, { hostname: serverName, alpnProtocols: ["http/1.1"] });
    } catch (error) {
      try { tcp.close(); } catch { /* already closed */ }
      throw error;
    }
  },
};
