// HTML pages for the link-preview parser and handler tests.
export const page = (head, body = "") => `<!doctype html><html><head>${head}</head><body>${body}</body></html>`;
export const ld = data => `<script type="application/ld+json">${JSON.stringify(data)}</script>`;

export const URL_ = "https://shop.example.com/products/pan?ref=1";

export const ogPage = page(`
  <title>Plain &amp; Title | Shop</title>
  <meta property="og:title" content="Le Creuset &quot;Signature&quot; Casserole &ndash; 24cm &#163;&#x41;">
  <meta property="og:site_name" content="Shop">
  <meta property="og:image" content="/img/pan.jpg">
  <meta property="og:price:amount" content="239.00">
  <meta property="og:price:currency" content="gbp">
  <meta name="twitter:title" content="Twitter title">
  <link rel="icon" href="/icon-32.png" sizes="32x32">`);

export const productLd = {
  "@context": "https://schema.org", "@type": "Product", name: "LD Product", image: ["https://cdn.example.com/a.jpg", "https://cdn.example.com/b.jpg"],
  offers: { "@type": "Offer", price: "19.99", priceCurrency: "USD" },
};
