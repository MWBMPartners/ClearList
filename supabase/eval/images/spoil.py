#!/usr/bin/env python3
"""Spoils the drawn pages (tilt, light, blur, crop ...), follows every marked box through the same changes and says
whether a careful person could still read it. Seeded: the same job makes the same bytes."""
import hashlib, json, math, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

MAX_SIDE = 2400


def homography(src, dst):
    a, b = [], []
    for (x, y), (u, v) in zip(src, dst):
        a.append([x, y, 1, 0, 0, 0, -u * x, -u * y]); b.append(u)
        a.append([0, 0, 0, x, y, 1, -v * x, -v * y]); b.append(v)
    h = np.linalg.solve(np.array(a, float), np.array(b, float))
    return np.append(h, 1).reshape(3, 3)


def apply(h, pts):
    p = np.c_[pts, np.ones(len(pts))] @ h.T
    return p[:, :2] / p[:, 2:]


def texture(w, h, kind, rng):
    base = {"wood": (150, 105, 66), "fabric": (96, 104, 122), "concrete": (158, 156, 150), "plain": None, "speckle": (206, 200, 188), "tiles": (188, 190, 184)}[kind]
    if base is None:
        base = tuple(int(v) for v in rng.integers(40, 230, 3))
    arr = np.ones((h, w, 3), np.float32) * np.array(base, np.float32)
    def noise(scale_x, scale_y, amp):
        small = rng.normal(0, 1, (max(2, h // scale_y), max(2, w // scale_x))).astype(np.float32)
        return np.asarray(Image.fromarray(small).resize((w, h), Image.BICUBIC)) * amp
    if kind == "wood":
        arr += (noise(160, 5, 16) + noise(30, 3, 8))[..., None]
        for y in range(int(rng.integers(100, 300)), h, int(rng.integers(220, 420))):
            arr[y:y + 4] *= 0.65
    elif kind == "fabric":
        arr += (noise(3, 3, 14) + noise(1, 9, 6))[..., None]
    elif kind == "concrete":
        arr += (noise(80, 80, 12) + noise(4, 4, 9))[..., None]
    elif kind == "speckle":
        arr += noise(2, 2, 18)[..., None]
    elif kind == "tiles":
        step = int(rng.integers(240, 420))
        arr += noise(60, 60, 6)[..., None]
        arr[::step] -= 55; arr[1::step] -= 55; arr[:, ::step] -= 55; arr[:, 1::step] -= 55
    else:
        arr += noise(200, 200, 14)[..., None]
    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8))


def quad_of(box, k):
    x, y, w, h = box["x"] * k, box["y"] * k, box["w"] * k, box["h"] * k
    return np.array([[x, y], [x + w, y], [x + w, y + h], [x, y + h]], float)


def motion_blur(img, length, angle):
    length = max(2, int(length))
    a = np.asarray(img, np.float32)
    acc = np.zeros_like(a)
    steps = min(length, 40)
    dx, dy = math.cos(math.radians(angle)), math.sin(math.radians(angle))
    for i in range(steps):
        t = (i / (steps - 1) - 0.5) * length
        acc += np.roll(a, (int(round(dy * t)), int(round(dx * t))), axis=(0, 1))
    return Image.fromarray((acc / steps).astype(np.uint8))


def dhash(img):
    g = np.asarray(img.convert("L").resize((9, 8), Image.LANCZOS), np.int16)
    return "%016x" % int("".join("1" if v else "0" for v in (g[:, 1:] > g[:, :-1]).flatten()), 2)


def spoil(job):
    spec = job["spoil"]
    rng = np.random.default_rng(spec["seed"])
    img = Image.open(job["clean"]).convert("RGB")
    k = job["scale"]
    items = [("line", l, quad_of(l["box"], k)) for l in job["lines"] if l["box"]]
    items += [("pii", p, quad_of(p["box"], k)) for p in job["pii"] if p["box"]]
    if job.get("code"):
        items.append(("code", job["code"], quad_of(job["code"]["box"], k)))
    quads = [q for _, _, q in items]
    n = len(items)
    covered = [0.0] * n
    washed = [0.0] * n
    light = [1.0] * n
    sigma = 0.0      # blur in pixels of the current picture
    noise_sigma = 0.0
    quality = None
    frame = None

    def transform(h):
        for i in range(n):
            quads[i] = apply(h, quads[i])

    def scale_all(s):
        nonlocal sigma
        transform(np.diag([s, s, 1.0]))
        sigma *= s

    if max(img.size) > MAX_SIDE:
        s = MAX_SIDE / max(img.size)
        img = img.resize((round(img.width * s), round(img.height * s)), Image.LANCZOS)
        scale_all(s)

    for op in spec["ops"]:
        name = op["op"]
        W, H = img.size
        if name == "place":
            m = op["margin"]
            cw, ch = int(W * (1 + 2 * m)), int(H * (1 + 2 * m))
            src = [(0, 0), (W, 0), (W, H), (0, H)]
            a = math.radians(op["tilt"])
            cx, cy = cw / 2, ch / 2
            dst = []
            for x, y in src:
                px, py = x - W / 2, y - H / 2
                jx, jy = rng.uniform(-1, 1) * op["perspective"] * W, rng.uniform(-1, 1) * op["perspective"] * H
                dst.append((cx + px * math.cos(a) - py * math.sin(a) + jx, cy + px * math.sin(a) + py * math.cos(a) + jy))
            h = homography(src, dst)
            back = homography(dst, src)
            coeffs = (back / back[2, 2]).flatten()[:8]
            warped = img.transform((cw, ch), Image.PERSPECTIVE, tuple(coeffs), Image.BICUBIC)
            mask = Image.new("L", img.size, 255).transform((cw, ch), Image.PERSPECTIVE, tuple(coeffs), Image.BILINEAR)
            canvas = texture(cw, ch, op["background"], rng)
            drop = mask.filter(ImageFilter.GaussianBlur(cw * 0.008))
            canvas = Image.composite(Image.new("RGB", (cw, ch), (20, 18, 16)), canvas, drop.point(lambda v: int(v * 0.4)).transform((cw, ch), Image.AFFINE, (1, 0, -cw * 0.006, 0, 1, -ch * 0.008)))
            canvas.paste(warped, (0, 0), mask)
            img = canvas
            transform(h)
            frame = True
            if max(img.size) > MAX_SIDE:
                s = MAX_SIDE / max(img.size)
                img = img.resize((round(img.width * s), round(img.height * s)), Image.LANCZOS)
                scale_all(s)
        elif name == "shadow":
            yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
            a = math.radians(op["angle"])
            t = ((xx / W - 0.5) * math.cos(a) + (yy / H - 0.5) * math.sin(a))
            f = 1 - op["strength"] / (1 + np.exp(-t * 14))
            img = Image.fromarray(np.clip(np.asarray(img, np.float32) * f[..., None], 0, 255).astype(np.uint8))
            for i in range(n):
                x, y = quads[i].mean(0)
                light[i] *= float(f[int(np.clip(y, 0, H - 1)), int(np.clip(x, 0, W - 1))])
        elif name == "moire":
            yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
            p = op["pitch"]
            wave = np.sin(xx * 2 * math.pi / p + yy / 37.0) + np.sin((xx * 0.12 + yy) * 2 * math.pi / (p * 1.07)) + np.sin((xx + yy * 0.3) * 2 * math.pi / (p * 9))
            arr = np.asarray(img, np.float32) * (1 + op["amount"] * wave[..., None] * np.array([1.0, 0.7, 1.15], np.float32))
            img = Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8))
        elif name == "crease":
            a = np.asarray(img, np.float32)
            length = W if op["vertical"] else H
            at = op["at"] * length
            t = np.arange(length, dtype=np.float32) - at
            band = 1 + 0.2 * np.exp(-((t + 6) / 9) ** 2) - 0.3 * np.exp(-((t - 4) / 7) ** 2) - 0.05 / (1 + np.exp(np.clip(-t / 3, -50, 50)))
            a = a * (band[None, :, None] if op["vertical"] else band[:, None, None])
            shift = int(op["depth"] * (H if op["vertical"] else W))
            if op["vertical"]:
                a[:, int(at):] = np.roll(a[:, int(at):], shift, axis=0)
            else:
                a[int(at):, :] = np.roll(a[int(at):, :], shift, axis=1)
            img = Image.fromarray(np.clip(a, 0, 255).astype(np.uint8))
        elif name == "cover":
            cx, cy, r = op["x"] * W, op["y"] * H, op["radius"] * min(W, H)
            layer = Image.new("RGB", (W, H))
            mask = Image.new("L", (W, H), 0)
            d, md = ImageDraw.Draw(layer), ImageDraw.Draw(mask)
            if op["what"] == "finger":
                edge = min((cx, "l"), (W - cx, "r"), (H - cy, "b"))[1]
                start = {"l": (-r, cy + r), "r": (W + r, cy + r), "b": (cx + r, H + r)}[edge]
                for dr in (d, md):
                    fill = (196, 140, 112) if dr is d else 255
                    dr.line([start, (cx, cy)], fill=fill, width=int(r * 1.3))
                    dr.ellipse([cx - r * 0.65, cy - r * 0.65, cx + r * 0.65, cy + r * 0.65], fill=fill)
                soft = max(2, r * 0.08)
            else:
                box = [cx - r, cy - r * 0.55, cx + r, cy + r * 0.55]
                colour = tuple(int(v) for v in rng.integers(60, 250, 3)) if op["what"] == "sticker" else (188, 170, 130)
                d.rectangle(box, fill=colour); md.rectangle(box, fill=255)
                soft = 1
            m = np.asarray(mask) > 127
            for i in range(n):
                pts = np.array([quads[i][0] + (quads[i][1] - quads[i][0]) * u + (quads[i][3] - quads[i][0]) * v for u in np.linspace(0.02, 0.98, 12) for v in (0.25, 0.5, 0.75)])
                hit = [m[int(y), int(x)] for x, y in pts if 0 <= x < W and 0 <= y < H]
                covered[i] = max(covered[i], sum(hit) / len(pts) if len(pts) else 0)
            img = Image.composite(layer.filter(ImageFilter.GaussianBlur(soft)), img, mask.filter(ImageFilter.GaussianBlur(soft)))
        elif name == "glare":
            yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
            cx, cy, r = op["x"] * W, op["y"] * H, op["radius"] * max(W, H)
            g = op["strength"] * np.exp(-(((xx - cx) / r) ** 2 + ((yy - cy) / (r * 0.7)) ** 2) ** 2)
            arr = np.asarray(img, np.float32)
            img = Image.fromarray(np.clip(arr + (255 - arr) * g[..., None], 0, 255).astype(np.uint8))
            for i in range(n):
                x, y = quads[i].mean(0)
                washed[i] = max(washed[i], float(g[int(np.clip(y, 0, H - 1)), int(np.clip(x, 0, W - 1))]))
        elif name == "dark":
            arr = np.asarray(img, np.float32) * op["light"] + rng.normal(0, op["noise"], (H, W, 1))
            img = Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8))
            light = [v * op["light"] for v in light]
            noise_sigma = math.hypot(noise_sigma, op["noise"])
        elif name == "noise":
            arr = np.asarray(img, np.float32) + rng.normal(0, op["sigma"], (H, W, 1))
            img = Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8))
            noise_sigma = math.hypot(noise_sigma, op["sigma"])
        elif name == "blur":
            s = op["share"] * W
            img = img.filter(ImageFilter.GaussianBlur(s))
            sigma = math.hypot(sigma, s)
        elif name == "motion":
            length = op["share"] * W
            img = motion_blur(img, length, op["angle"])
            sigma = math.hypot(sigma, length / 3.2)
        elif name == "lowres":
            s = op["scale"] or op["width"] / W
            img = img.resize((max(8, round(W * s)), max(8, round(H * s))), Image.BILINEAR)
            scale_all(s)
            noise_sigma *= 0.7
        elif name == "crop":
            box = (int(W * op["left"]), int(H * op["top"]), int(W * (1 - op["right"])), int(H * (1 - op["bottom"])))
            img = img.crop(box)
            transform(np.array([[1, 0, -box[0]], [0, 1, -box[1]], [0, 0, 1]], float))
        elif name == "flip":
            img = img.transpose(Image.ROTATE_180)
            transform(np.array([[-1, 0, W], [0, -1, H], [0, 0, 1]], float))
        elif name == "jpeg":
            quality = op["quality"]

    if spec["png"] and quality is None:
        path = job["out"] + ".png"
        img.save(path, "PNG", optimize=False)
    else:
        path = job["out"] + ".jpg"
        img.save(path, "JPEG", quality=quality or spec["quality"])
    W, H = img.size
    jpeg_soft = 0 if quality is None or quality > 35 else (0.5 if quality > 20 else 1.0)
    out = {"line": [], "pii": [], "code": None}
    for i, (kind, src, before) in enumerate(items):
        q = quads[i]
        # Size of the letters now: the CSS size, carried through every change of scale.
        height = (np.linalg.norm(q[3] - q[0]) + np.linalg.norm(q[2] - q[1])) / 2
        was = before[3][1] - before[0][1]
        font = src["font"] * k * (height / was if was else 0)
        grid = np.array([q[0] + (q[1] - q[0]) * u + (q[3] - q[0]) * v for u in np.linspace(0, 1, 15) for v in np.linspace(0.15, 0.85, 4)])
        inside = float(np.mean((grid[:, 0] >= -1) & (grid[:, 0] <= W + 1) & (grid[:, 1] >= -1) & (grid[:, 1] <= H + 1)))
        size = font / (1 + 0.75 * (sigma + jpeg_soft))
        ink = 255 * min(1.0, (src["contrast"] - 1) / 5) * light[i] * (1 - washed[i])
        snr = ink / (noise_sigma * 1.1 + 3.5)
        seen = src["seen"]
        if inside < 0.6 or covered[i] > 0.12 or seen < 0.9 or size < 5.5 or snr < 2.2:
            state = "gone"
        elif inside < 0.999 or covered[i] > 0 or seen < 0.99 or size < 8.5 or snr < 4.5 or washed[i] > 0.6:
            state = "marginal"
        else:
            state = "clear"
        row = {"state": state, "size": round(float(size), 1), "quad": [[round(float(x), 1), round(float(y), 1)] for x, y in q]}
        if kind == "line":
            out["line"].append({"l": src["l"], "text": src["text"], "y": round(float(q[:, 1].mean())), "x": round(float(q[:, 0].mean())), **row})
        elif kind == "pii":
            out["pii"].append({"kind": src["kind"], "value": src["value"], **row})
        else:
            out["code"] = row
    data = open(path, "rb").read()
    return {"id": job["id"], "file": path.rsplit("/", 1)[1], "width": W, "height": H, "sha256": hashlib.sha256(data).hexdigest(), "dhash": dhash(img), "lines": out["line"], "pii": out["pii"], "code": out["code"]}


if __name__ == "__main__":
    jobs = json.load(open(sys.argv[1]))
    done = []
    for i, job in enumerate(jobs):
        done.append(spoil(job))
        if (i + 1) % 100 == 0:
            print(f"spoiled {i + 1}/{len(jobs)}", flush=True)
    json.dump(done, open(sys.argv[2], "w"))
