// Ephemeral signing keys for the tests, generated at runtime (nothing here is a real secret). A key comes back as
// the key pair plus its private half as PKCS#8 PEM, written the way the secret under test holds it.
//   escaped:  "\n" written as the two characters backslash-n, as an env var or a pasted secret holds it
//   trailing: end the PEM with a line break, as a service-account JSON does
//   wrap:     break the base64 body at 64 columns (false keeps it on one line)

async function pemOf(privateKey, { escaped = false, trailing = false, wrap = true } = {}) {
  const nl = escaped ? "\\n" : "\n";
  const pkcs8 = Buffer.from(await crypto.subtle.exportKey("pkcs8", privateKey)).toString("base64");
  const body = wrap ? pkcs8.match(/.{1,64}/g).join(nl) : pkcs8;
  return `-----BEGIN PRIVATE KEY-----${nl}${body}${nl}-----END PRIVATE KEY-----${trailing ? "\n" : ""}`; // gitleaks:allow -- ephemeral test key generated at runtime
}

/** A P-256 key (ES256, as an APNs .p8). */
export async function ecKey(options) {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  return { pem: await pemOf(pair.privateKey, options), publicKey: pair.publicKey, privateKey: pair.privateKey };
}

/** A 2048-bit RSA key (RS256, as a Google service account or Apple's own identity tokens). */
export async function rsaKey(options) {
  const pair = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048,
    publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
  return { pem: await pemOf(pair.privateKey, options), publicKey: pair.publicKey, privateKey: pair.privateKey };
}
