#!/usr/bin/env python3
"""Fetches public-domain and CC0 photographs of ordinary things from Wikimedia Commons, gently, sending only the
search word and a generic client name. `fetch` collects candidates for a person to look at; `check` verifies the
files a kept entry of photos.json names (downloading any that are missing) against their recorded hashes."""
import hashlib, html, json, os, re, sys, time, urllib.error, urllib.parse, urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.environ.get("CLEARLIST_IMAGES") or os.path.expanduser("~/ExternalDev/ClearList-builds/v2/uni-images")
RAW = os.path.join(OUT, "photos-raw")
AGENT = "ImageTestBank/1.0 (offline evaluation)"
TERMS = ["teapot", "bicycle parked", "wooden chair", "coffee mug", "houseplant pot", "garden shed", "watering can", "park bench", "acoustic guitar", "bookshelf", "desk lamp", "umbrella", "hiking boots", "sewing machine", "toolbox", "wheelbarrow", "lighthouse", "wooden door", "bread loaf", "apples in basket", "kettle", "armchair", "bathroom tiles", "brick wall", "rowing boat", "tent camping", "cast iron pan", "yarn skeins", "pottery bowls", "hammer and nails", "mailbox", "stone bridge", "sunflower", "mushrooms forest", "alarm clock", "vinyl record player", "kitchen scales", "fireplace", "picnic basket", "snow shovel",
         "teacups", "old key", "padlock", "rope coil", "flower pot", "wicker basket", "frying pan", "wooden spoons", "candlestick", "typewriter", "camera antique", "violin", "drum", "skateboard", "roller skates", "globe", "compass instrument", "lantern", "bucket", "ladder",
         "hand saw", "pliers", "paint brushes", "pencils", "scissors", "thimble", "buttons", "seashells", "pumpkins", "tomatoes", "cabbage", "cheese wheel", "honey jar", "wine barrel", "windmill", "water well", "garden gate", "bird house", "sundial", "wooden bench forest",
         "stool furniture", "ceramic vase", "glass jar", "spoon", "fork cutlery", "plate ceramic", "cup and saucer", "jug pottery", "basket weaving", "broom", "watering hose", "flower bulbs", "fern leaves", "cactus pot", "lemon fruit", "onions", "carrots bunch", "bread rolls", "cake stand", "croissant",
         "wool blanket", "leather boots", "straw hat", "mittens knitted", "cardigan", "quilt", "rug pattern", "curtain fabric", "light bulb filament", "oil lamp", "kite flying sky", "toy wooden train", "rubber duck", "chess pieces", "dice", "marbles glass", "harmonica", "accordion", "bicycle bell", "anchor"]


def get(url):
    """One request every few seconds, and a long wait when the site asks for one."""
    for wait in (60, 180, 0):
        time.sleep(6)
        try:
            return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": AGENT}), timeout=40).read()
        except urllib.error.HTTPError as error:
            if error.code != 429 or not wait:
                raise
            time.sleep(min(600, int(error.headers.get("Retry-After") or wait)))


def plain(value):
    return html.unescape(re.sub(r"<[^>]+>", "", value or "")).strip()[:120]


def fetch():
    os.makedirs(RAW, exist_ok=True)
    saved = os.path.join(RAW, "candidates.json")
    found, failures = json.load(open(saved)) if os.path.exists(saved) else [], 0
    asked = os.environ.get("TERMS_AFTER")
    for term in [t for t in TERMS[TERMS.index(asked) + 1 if asked else 0:] if t not in {f["term"] for f in found}]:
        if len(found) >= 135:
            break
        query = urllib.parse.urlencode({"action": "query", "format": "json", "generator": "search", "gsrnamespace": 6, "gsrlimit": 30, "gsrsearch": f"{term} filetype:bitmap" + (" haswbstatement:P275=Q6938433" if TERMS.index(term) % 3 else ""), "prop": "imageinfo", "iiprop": "url|extmetadata|mime", "iiurlwidth": 960})
        try:
            pages = json.loads(get("https://commons.wikimedia.org/w/api.php?" + query)).get("query", {}).get("pages", {})
            kept = 0
            for page in sorted(pages.values(), key=lambda p: p.get("index", 0)):
                info = page["imageinfo"][0]
                meta = info.get("extmetadata", {})
                licence = plain(meta.get("LicenseShortName", {}).get("value"))
                if info.get("mime") != "image/jpeg" or not re.match(r"(CC0|Public domain)", licence, re.I):
                    continue
                data = get(info.get("thumburl") or info["url"])
                name = f"r{len(found) + 1:03d}.jpg"
                open(os.path.join(RAW, name), "wb").write(data)
                found.append({"file": name, "term": term, "source": info["descriptionurl"], "download": info.get("thumburl") or info["url"], "author": plain(meta.get("Artist", {}).get("value")) or "not recorded", "licence": licence, "sha256": hashlib.sha256(data).hexdigest()})
                kept += 1
                if kept == 2:
                    break
        except Exception as error:
            failures += 1
            print(f"{term}: {type(error).__name__} {error}", flush=True)
            if failures > 3:
                print("giving up: the site is refusing or unreachable")
                break
        json.dump(found, open(os.path.join(RAW, "candidates.json"), "w"), indent=1)
        print(f"{term}: {len(found)} so far", flush=True)


def check():
    os.makedirs(RAW, exist_ok=True)
    for p in json.load(open(os.path.join(HERE, "photos.json"))):
        path = os.path.join(RAW, p["file"])
        if not os.path.exists(path):
            open(path, "wb").write(get(p["download"]))
        ok = hashlib.sha256(open(path, "rb").read()).hexdigest() == p["sha256"]
        print(p["file"], "ok" if ok else "CHANGED at the source")


if __name__ == "__main__":
    {"fetch": fetch, "check": check}[sys.argv[1]]()
