#!/usr/bin/env python3
"""Seeded random inputs for the rules written in both Swift and Kotlin. One JSONL file per engine: {"input": …}."""
import json, random, sys, datetime

# Unicode that twins tend to read differently: marks, dotted I, sigma, ligatures, emoji, direction marks, other
# scripts' digits, astral and private-use letters, look-alike case folds, prepended and Hangul letters.
ODD = ["é", "e\u0301", "\u0301", "İ", "ı", "I", "i", "ß", "ﬁ", "ſ", "K", "\u212a", "Σ", "ς", "σ", "ΟΔΟΣ", "👨‍👩‍👧", "🇬🇧", "👍🏽", "\ufe0f", "✈️", "\u200f", "\u200e",
       "\u202e", "\u200d", "\u2066", "١٢", "１２", "²", "Ⅳ", "½", "万", "𐐀", "𝔸", "Ｚ", "\ue000", "ǅ", "J\u030c", "ǰ", "क\u093f", "का", "\u0d4e", "한국", "\u0600",
       "\u00a0", "\u2009", "\u202f", "\u2003", "\u2028", "\r\n", "\t", "\u0085", "ﷺ", "Ａ", "\u037e", "-", "'", ".", ",", ":", ";", "(", ")", "/", " "]
WORDS = ["Paris", "paris", "Gare du Nord", "London", "O2 Arena", "Île-de-France", "İstanbul", "ISTANBUL", "Straße", "STRASSE",
         "Trip", "trips", "Movies", "movie", "Shops", "Boxes", "beaches", "glass", "the", "list", "Holiday", "Receipts", "New York", "York"]


def pick(r, seq):
    return seq[r.randrange(len(seq))]


def maybe(r, value, p=0.7):
    return value() if r.random() < p else None


def clean(value):
    """Drops absent fields."""
    if isinstance(value, dict):
        return {k: clean(v) for k, v in value.items() if v is not None}
    if isinstance(value, list):
        return [clean(v) for v in value]
    return value


def text(r, odd=0.4):
    n = pick(r, [0, 1, 1, 2, 2, 3, 5])
    out = []
    for _ in range(n):
        out.append(pick(r, ODD) if r.random() < odd else pick(r, WORDS))
    joined = pick(r, ["", " ", " ", " "]).join(out)
    if r.random() < 0.01:
        joined = (joined or "a") * pick(r, [60, 120, 210])
        joined = joined[:700]
    return joined


# Few ids, so they collide and tie. No two are canonically equal: ids are made by the apps.
IDS = ["a", "b", "c", "A", "a1", "a10", "a2", "é", "z", "Ｚ", "\ue000", "𐐀", "👍", "10", "9"]


def ident(r, empty=0.02):
    return "" if r.random() < empty else pick(r, IDS)


ZONES = ["UTC", "Europe/London", "Europe/Paris", "America/New_York", "America/Havana", "America/Santiago", "America/Asuncion",
         "Australia/Lord_Howe", "Pacific/Apia", "Pacific/Kiritimati", "Pacific/Chatham", "Asia/Kathmandu", "Asia/Gaza",
         "Africa/Casablanca", "Europe/Dublin", "America/Godthab", "America/Nuuk", "Asia/Tehran", "Africa/Monrovia",
         "Europe/Amsterdam", "Antarctica/Troll", "Europe/Kyiv", "Asia/Calcutta", "US/Pacific", "Etc/GMT+12", "Etc/GMT-14"]
BAD_ZONES = ["", "GMT", "EST", "PST", "Europe/Nowhere", "europe/london", "Europe/LONDON", "+05:00", "Z", "GMT+2", "UTC+1",
             "Europe/London ", "Japan", "EST5EDT", "utc", "America/New_York/x", "Etc/UTC", "Etc/Unknown", "SystemV/EST5"]


def zone(r):
    return pick(r, BAD_ZONES) if r.random() < 0.15 else pick(r, ZONES)


# Days near clock changes, month ends, leap days and the edges of the accepted years.
ANCHORS = ["2027-03-14", "2027-03-28", "2027-10-31", "2027-11-07", "2027-04-04", "2027-09-05", "2028-02-29", "2027-02-28",
           "2027-12-31", "2028-01-01", "2100-02-28", "2000-02-29", "1900-03-01", "2100-12-31", "1900-01-01", "2011-12-30",
           "1970-01-01", "1937-07-01", "2038-01-19", "2027-06-15"]
BAD_DAYS = ["2027-02-29", "2100-02-29", "2027-13-01", "2027-00-10", "1899-12-31", "2101-01-01", "0000-01-01", "9999-12-31",
            "２０２７-01-01", "2027-1-1", "", "2027/01/01", "+2027-01-01", "-027-01-01", "2027-01-01 ", "２027-01-01", "tomorrow"]


def day(r, base=None, spread=6, bad=0.06):
    if r.random() < bad:
        return pick(r, BAD_DAYS)
    base = base or pick(r, ANCHORS)
    try:
        d = datetime.date.fromisoformat(base) + datetime.timedelta(days=r.randint(-spread, spread))
    except (ValueError, OverflowError):
        return base
    return d.isoformat()


def clock(r):
    if r.random() < 0.05:
        return pick(r, ["24:00", "9:00", "12:60", "１2:00", "", "12.00", "12:00 ", "-1:00"])
    return pick(r, ["00:00", "00:30", "01:00", "01:30", "01:59", "02:00", "02:30", "03:00", "11:59", "12:00", "12:01", "23:00",
                    "23:59", "%02d:%02d" % (r.randrange(24), r.randrange(60))])


def epoch(r, day_text=None):
    try:
        d = datetime.date.fromisoformat(day_text or pick(r, ANCHORS))
    except ValueError:
        d = datetime.date(2027, 3, 28)
    return (d - datetime.date(1970, 1, 1)).days * 86400 + pick(r, [0, 3600, 5400, 7200, 43200, 86399, r.randrange(86400)])


EXTREME = [0, 1, -1, 59, 2**31 - 1, -2**31, 2**31, 10**12, 10**15, 10**18, 2**63 - 1, -2**63]


def shape(r):
    anchor = pick(r, ANCHORS)

    def moment():
        return {"date": maybe(r, lambda: day(r, anchor, 2), 0.85), "time": maybe(r, lambda: clock(r), 0.6),
                "zone": maybe(r, lambda: zone(r), 0.4)}

    def place():
        return {"name": maybe(r, lambda: text(r)), "city": maybe(r, lambda: text(r, 0.2))}

    def trip():
        start = day(r, anchor, 4, 0.03)
        return {"id": ident(r), "start": start, "end": day(r, start, 4, 0.03),
                "places": maybe(r, lambda: [text(r, 0.3) for _ in range(r.randrange(3))])}

    count = pick(r, [0, 0, 1, 2, 3, 5, 8]) if r.random() > 0.003 else 510
    return {"type": pick(r, ["flight", "train", "coach", "ferry", "hotel", "carHire", "concert", "theatre", "sport", "cinema",
                             "restaurant", "appointment", "delivery", "other", "", "Flight", "x"]),
            "title": maybe(r, lambda: text(r)), "start": maybe(r, moment, 0.95), "end": maybe(r, moment, 0.7),
            "place": maybe(r, place), "endPlace": maybe(r, place, 0.3),
            "trips": maybe(r, lambda: [trip() for _ in range(count)], 0.8)}


def stay(r):
    big = r.random() < 0.01
    first = day(r, bad=0)
    nights = pick(r, [1, 1, 2, 2, 3, 3, 4, 5, 6, 0, 31]) if not big else pick(r, [20, 30])
    days = [(datetime.date.fromisoformat(first) + datetime.timedelta(days=i)).isoformat() for i in range(nights + 1)]
    if r.random() < 0.02:
        days = days + [pick(r, BAD_DAYS)]
    coords = [(0.0, 0.0), (0.0, -0.0), (1.0, 1.0), (1.0, 1.0), (2.0, 2.0), (90.0, 5.0), (90.0, -5.0), (0.0, 180.0), (0.0, -180.0),
              (51.5, -0.12), (48.85, 2.35), (-33.9, 151.2)]

    def point():
        if r.random() < 0.01:
            return (pick(r, [91.0, -90.5, 0.0]), pick(r, [181.0, 0.0]))
        return pick(r, coords)

    def price():
        return {"minor": pick(r, [0, 1, 99, 5000, 10000, 1000000000, 1000000001, -1]) if r.random() < 0.3 else r.randrange(100) * 100,
                "currency": pick(r, ["GBP", "GBP", "GBP", "EUR", "gbp", "GB", "ＧＢＰ"] if r.random() < 0.1 else ["GBP", "GBP", "EUR" if r.random() < 0.2 else "GBP"])}

    place_ids = ["p", "q", "r", "s", "é", "Ｚ", "𐐀", "\ue000", "P", "p1", "p10"]
    base_ids = ["H", "I", "J", "h", "é2", "Ｚ2", "𐐀2", "\ue0002", "H10", "H9", "near:p"]
    nplaces = pick(r, [1, 1, 2, 3, 4, 6]) if not big else 40
    places = []
    for i in range(nplaces):
        x, y = point()
        pid = (place_ids + ["x%d" % k for k in range(60)])[i] if r.random() > 0.01 else pick(r, ["", "p"])
        places.append({"id": pid, "lat": x, "lng": y, "visitMinutes": pick(r, [0, 30, 60, 60, 120, 240, 480, 481, 1440, 1441 if r.random() < 0.05 else 90]),
                       "priority": pick(r, [1, 2, 2, 3] if r.random() > 0.01 else [0, 4]),
                       "fixedDay": maybe(r, lambda: pick(r, days + ["2030-01-01"]), 0.15)})
    r.shuffle(places)
    bases = None
    if r.random() < 0.6:
        n = pick(r, [0, 1, 2, 2, 3, 4]) if not big else 30
        ids = r.sample(base_ids + ["b%d" % k for k in range(30)], n)
        priced = r.random() < 0.6
        bases = []
        for i in ids:
            x, y = point()
            bases.append({"id": i, "lat": x, "lng": y, "price": price() if priced and r.random() < 0.95 else None})
    bookings = []
    for _ in range(pick(r, [0, 0, 0, 1, 1, 2]) if nights else 0):
        x, y = point()
        a = r.randint(-2, max(nights, 1))
        checkin = (datetime.date.fromisoformat(first) + datetime.timedelta(days=a)).isoformat()
        checkout = (datetime.date.fromisoformat(first) + datetime.timedelta(days=a + pick(r, [1, 1, 2, 3, 0]))).isoformat()
        bid = pick(r, ["K", "L"] + [b["id"] for b in (bases or [])][:2])
        same = [b for b in (bases or []) if b["id"] == bid]
        if same and r.random() < 0.9:
            x, y = same[0]["lat"], same[0]["lng"]
        bookings.append({"id": bid, "lat": x, "lng": y, "checkIn": checkin, "checkOut": checkout, "price": maybe(r, price, 0.6)})
    names = [p["id"] for p in places] + [b["id"] for b in (bases or [])] + [b["id"] for b in bookings] + ["nobody"]
    travel = []
    density = pick(r, [0.0, 0.3, 0.7, 1.0])
    ties = r.random() < 0.5
    for a in names:
        for b in names:
            if a != b and r.random() < density:
                travel.append({"from": a, "to": b, "kind": pick(r, ["known", "known", "known", "estimated", "missing"]),
                               "minutes": pick(r, [10, 10, 20]) if ties else pick(r, [0, 1, 240, 100000, r.randrange(300)])})
                if r.random() < 0.05:
                    travel.append(dict(travel[-1], kind=pick(r, ["known", "estimated"]), minutes=r.randrange(50)))
    if r.random() < 0.01 and travel:
        travel[0]["kind"] = "guess"
    r.shuffle(travel)
    weights = None
    if r.random() < 0.5:
        weights = {"unknownLegMinutes": pick(r, [240, 0, 20, 100000, 100001 if r.random() < 0.05 else 5]), "transferMinutes": pick(r, [90, 0, 10, 100000]),
                   "leftOutMinutes": pick(r, [600, 0, 100000]), "minorPerMinute": maybe(r, lambda: pick(r, [1, 10, 100, 1000000000, 0 if r.random() < 0.05 else 7]))}
    return {"days": days, "places": places, "bases": bases, "travel": travel, "bookings": bookings or None, "weights": weights,
            "dayVisitMinutes": maybe(r, lambda: pick(r, [1, 60, 120, 240, 480, 1440, 0 if r.random() < 0.05 else 90]), 0.3)}


UNITS = ["g", "gram", "Grams", "kg", "KG", "mg", "oz", "lb", "lbs", "ml", "cl", "l", "L", "tsp", "tbsp", "tbs", "cup", "cups",
         "fl oz", "fluid ounces", "floz", "pint", "pt", "clove", "cloves", "can", "tin", "tins", "pinch", "T", "t", "c", "x", "cm", "inch", "\u212ag"]
NUMBERS = ["1", "2", "3", "0", "00", "02", "10", "100", "1000", "999999", "1000000", "1.5", "1,5", "0.25", "1,000", "0,001", "1.2345", "1.23456",
           "1/2", "3/4", "1/0", "1001/2", "5/100", "5/101", "½", "⅓", "⅞", "1½", "1 ½", "1 1/2", "1 3/2", "1⁄2", "١", "１", "²", "Ⅳ", "-1", "2.", ".5"]
FOODS = ["egg", "eggs", "Onions", "onion", "flour", "00 flour", "70% chocolate", "5 spice", "tomatoes", "chopped tomatoes", "milk", "salt",
         "Mushrooms", "crème fraîche", "cre\u0301me fraiche", "İzmir pepper", "pepper", "peppers", "ΤΟΜΑΤΟΣ", "τοματος", "ﬁgs", "🍋", "'00' flour"]
EXTRAS = [", chopped", ", finely sliced", ", optional", " (optional)", " (OPTİONAL)", " (optıonal)", " optional", " - optional", " to taste",
          " to taſte", " TO SERVE", " for frying", " (240ml)", " (about 2)", " (the good kind)", ", to serve", ", plus extra", " plus 1 yolk",
          " and a half", " or 2 limes", ",", ";", ".", " (", ")", " \u0301", "\u0301", ", Chopped", " ( chopped )", " ½", " (400g)"]
SEPARATORS = [" ", " ", " ", "", "  ", "\u00a0", "\u2009", "\t", "\u200b", "\u0301", " \u0301", "-", "–", " - ", " to ", "—", " x ", "×", " X ", "."]


def line(r):
    if r.random() < 0.12:
        return "".join(pick(r, NUMBERS + UNITS + FOODS + EXTRAS + SEPARATORS + ODD) for _ in range(r.randrange(1, 9)))
    parts = []
    if r.random() < 0.15:
        parts.append(pick(r, ["- ", "* ", "• ", "· ", "-\u0020\u0301", "Optional: ", "optional ", "OPTİONAL "]))
    if r.random() < 0.85:
        parts.append(pick(r, NUMBERS))
        if r.random() < 0.15:
            parts += [pick(r, ["-", " - ", " to ", "–", "—", " to", "-\u0301"]), pick(r, NUMBERS)]
        if r.random() < 0.08:
            parts += [pick(r, [" x ", "x", "×", " x"]), pick(r, ["400g", "400 g", "(14 oz)", "14oz"])]
    elif r.random() < 0.5:
        parts.append(pick(r, ["a", "an", "A", "An"]))
    if r.random() < 0.7:
        parts += [pick(r, SEPARATORS), pick(r, UNITS)]
        if r.random() < 0.1:
            parts += [pick(r, [" tin", " can", " (400g)", " / 7oz", "/", ".", "𐀨", "𐐀"])]
    if r.random() < 0.1:
        parts.append(" of")
    parts += [pick(r, [" ", " ", " ", "  ", "\u00a0", ""]), pick(r, FOODS + [text(r)])]
    for _ in range(pick(r, [0, 0, 1, 2])):
        parts.append(pick(r, EXTRAS))
    out = "".join(parts)
    if r.random() < 0.004:
        out = out + "a" * pick(r, [480, 500, 600])
    return out


def servings(r):
    return pick(r, [1, 2, 3, 4, 6, 7, 8, 12, 999, 1000, 1001, 0, -1, 2**63 - 1, r.randint(1, 1000)])


def fraction(r):
    if r.random() < 0.35:
        return [pick(r, [0, 1, 2**31, 10**18, 2**63 - 1, 45359237]), pick(r, [1, 2, 3, 8, 2**31, 2**62, 2**63 - 1, 32000000])]
    return [r.randrange(0, 4000), pick(r, [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 16, 24, 100, 1000])]


UNIT_IDS = ["g", "kg", "mg", "oz", "lb", "ml", "cl", "l", "tsp", "tbsp", "cup", "floz", "pint", "clove", "can", "pinch"]
CONVENTIONS = ["uk", "us", "metric"]


def recipe_parse(r):
    return {"line": line(r), "from": servings(r), "to": servings(r)}


def recipe_math(r):
    a, b = fraction(r), fraction(r)
    return {"a": a, "b": b, "from": pick(r, UNIT_IDS), "to": pick(r, UNIT_IDS), "stated": maybe(r, lambda: pick(r, CONVENTIONS), 0.5),
            "assumed": pick(r, CONVENTIONS), "unit": maybe(r, lambda: pick(r, UNIT_IDS), 0.8)}


def recipe_combine(r):
    foods = r.sample(FOODS, pick(r, [1, 2, 3]))
    units = r.sample(["g", "kg", "oz", "cup", "cups", "ml", "tsp", "tbsp", "pint", "fl oz", "clove", "can", "pinch", ""], 4)

    def plain():
        if r.random() < 0.2:
            return line(r)
        amount = pick(r, ["1", "2", "1/2", "200", "2-3", "999999", "1000000", ""])
        pack = pick(r, ["", "", "", "400g "]) if amount else ""
        return "%s %s%s %s%s" % (amount, pack, pick(r, units), pick(r, foods), pick(r, ["", "", ", chopped", " (optional)", "."]))

    n = pick(r, [1, 2, 3, 4, 6, 10]) if r.random() > 0.005 else 200
    sources = [{"recipe": pick(r, ["A", "B", "C"]), "line": plain(), "convention": maybe(r, lambda: pick(r, CONVENTIONS), 0.4)} for _ in range(n)]
    existing = [{"id": ident(r), "line": pick(r, sources)["line"] if r.random() < 0.6 else plain(), "edited": r.random() < 0.5} for _ in range(r.randrange(4))]
    stated = [maybe(r, lambda: pick(r, ["milk", "nuts", "é", "e\u0301", " milk ", "Contains\u00a0egg", "", " "]), 0.85) for _ in range(r.randrange(5))]
    return {"sources": sources, "assumed": pick(r, CONVENTIONS), "existing": existing, "stated": stated}


def cook(r):
    big = r.random() < 0.004
    n = pick(r, [0, 1, 2, 3, 4, 5, 7, 10, 14]) if not big else pick(r, [60, 201])
    names = ["s%d" % i for i in range(n)]
    if r.random() < 0.05 and n:
        names[r.randrange(n)] = pick(r, ["", "s0", "é", "𐐀"])
    cooks = r.sample(["a", "b", "é", "Ｚ", "\ue000", "𐐀", "c"], pick(r, [0, 1, 1, 2, 2, 3]))
    if r.random() < 0.02 and cooks:
        cooks.append(cooks[0])
    if r.random() < 0.003:
        cooks = ["c%d" % i for i in range(21)]
    equipment = {k: pick(r, [1, 1, 2, 3, 0, 101 if r.random() < 0.05 else 1, -1 if r.random() < 0.02 else 2]) for k in r.sample(["oven", "hob", "é", "Ｚ", "𐐀"], pick(r, [0, 1, 2, 3]))}
    ties = r.random() < 0.6
    steps = []
    for i, name in enumerate(names):
        after = [names[j] for j in range(i) if r.random() < (0.2 if not big else 0.02)]
        if r.random() < 0.02:
            after.append(pick(r, names + ["ghost"]))
        needs = [k for k in equipment for _ in range(pick(r, [0, 0, 0, 1, 1, 2]))] if r.random() < 0.96 else ["sous vide"]
        minutes = pick(r, [5, 10, 10, 20]) if ties else pick(r, [1, 60, 10080, r.randint(1, 90)])
        if r.random() < 0.01:
            minutes = pick(r, [0, 10081, -5, 2**31 - 1])
        steps.append({"id": name, "minutes": minutes, "handsOn": r.random() < 0.65, "after": after, "equipment": needs})
    r.shuffle(steps)
    serve = pick(r, [600000, 600000, 0, -100000000000, 100000000000, 100000000001, 2**63 - 1 if r.random() < 0.1 else 36000])
    before = serve - pick(r, [0, 60, 600, 3600, 100000, -600, -100000]) if abs(serve) < 10**12 else 0
    events = []
    for _ in range(pick(r, [0, 2, 5, 10, 20])):
        events.append([pick(r, ["started", "paused", "resumed", "finished"]), pick(r, names + ["ghost"]),
                       before + pick(r, [0, 0, 60, 120, 600]) if r.random() > 0.02 else pick(r, [100000000000, 100000000001, -2**63]),
                       pick(r, cooks + ["x"])])
    now = before + pick(r, [0, 60, 300, 1200, 100000]) if r.random() > 0.02 else pick(r, [2**63 - 1, -2**63, 0])
    return {"steps": steps, "cooks": cooks, "equipment": equipment, "serveAt": serve, "notBefore": before, "events": events, "now": now}


def container(r, ids=None):
    name = pick(r, ["", "Paris", "Shopping", "Trip", "My Trips", "Movies", "Holiday List", "Gare du Nord", "O2 Arena", "Receipts", "the", "A", "Events",
                    "London Trip", "Straße", "STRASSE", "İstanbul"]) if r.random() < 0.6 else text(r)
    return {"id": ident(r) if not ids else pick(r, ids), "name": name, "kind": pick(r, ["list", "list", "group", "project", "trip", "trip", "folder"]),
            "groupId": maybe(r, lambda: ident(r), 0.2), "editable": r.random() < 0.9, "archived": r.random() < 0.1,
            "shared": maybe(r, lambda: r.random() < 0.5, 0.4), "lastUsed": maybe(r, lambda: pick(r, [0, 1, 100, 100, -5, 2**62, -2**63, 2**63 - 1]), 0.6)}


SENDERS = ["Trainline", "trainline", "The Trainline", "İKEA", "ikea", "Straße", "O2", "Boxes", "box", "", "🚆", "ΟΔΟΣ", "οδος", "Ticketmaster"]
TYPES = ["travel", "event", "appointment", "shopping", "receipt", "recipe", "link", "document", "notSure", "", "Travel"]


def destination_choice(r):
    kind = pick(r, [None, "list", "trip", "group", "project", "newTrip"])
    return {"calendar": r.random() < 0.5, "kind": kind, "id": pick(r, IDS[:5]) if kind not in (None, "newTrip") else None}


def learning_state(r, today, typed):
    keys = []
    for t in [typed, pick(r, TYPES)]:
        t = t if t in TYPES[:9] else "notSure"
        keys += ["type:" + t, "sender:%s:trainline" % t, "sender:%s:ikea" % t]
    entries = []
    for key in r.sample(keys, pick(r, [0, 1, 2, 3])):
        choice = destination_choice(r)
        d = today - pick(r, [0, 0, 1, 179, 180, 181, -5])
        entries.append({"key": key, "events": [{"choice": choice if r.random() < 0.95 else maybe(r, lambda: destination_choice(r), 0.5), "day": d} for _ in range(pick(r, [1, 2, 3, 3, 4, 5]))]})
    return {"version": 1, "entries": entries}


def destination(r):
    today = day(r, "2027-01-10", 3, 0.02)
    try:
        number = (datetime.date.fromisoformat(today) - datetime.date(1970, 1, 1)).days
    except ValueError:
        number = 0
    typed = pick(r, TYPES)
    containers = [container(r, IDS[:8] if r.random() < 0.5 else None) for _ in range(pick(r, [0, 1, 2, 3, 5, 8, 12]) if r.random() > 0.002 else 2005)]
    trips = [c["id"] for c in containers if c["kind"] == "trip"] + ["a", "nobody"]
    result = None
    if r.random() < 0.5:
        calendar = {"title": maybe(r, lambda: text(r)), "startDate": day(r), "allDay": True, "endKnown": False, "place": maybe(r, lambda: text(r))}
        result = {"decision": pick(r, ["joinTrip", "newTrip", "event", "ask"]), "reason": pick(r, ["daysAndPlace", "daysCover", "multiDay", "nearTrip"]),
                  "tripId": maybe(r, lambda: pick(r, trips), 0.6), "problems": [],
                  "choices": maybe(r, lambda: [{"kind": pick(r, ["joinTrip", "newTrip", "event"]), "tripId": pick(r, trips)} for _ in range(r.randrange(4))], 0.5),
                  "calendar": calendar if r.random() < 0.7 else None}
    return {"type": typed, "title": maybe(r, lambda: pick(r, WORDS) + " " + text(r)), "place": maybe(r, lambda: text(r, 0.2), 0.4),
            "sender": maybe(r, lambda: pick(r, SENDERS) if r.random() < 0.8 else text(r), 0.6), "startDate": maybe(r, lambda: day(r), 0.4),
            "shape": result, "containers": containers, "learning": maybe(r, lambda: learning_state(r, number, typed), 0.5), "today": today}


def learning(r):
    start = day(r, "2027-01-10", 0, 0)
    typed = [pick(r, TYPES) for _ in range(2)]
    senders = [pick(r, SENDERS + [text(r)]) for _ in range(2)]
    choices = [destination_choice(r) for _ in range(2)]
    ops = []
    at = datetime.date.fromisoformat(start)
    for _ in range(pick(r, [1, 3, 4, 6, 10, 20]) if r.random() > 0.003 else 130):
        op = pick(r, ["record"] * 8 + ["undo", "correct", "reset", "resetAll", "prune"])
        at += datetime.timedelta(days=pick(r, [0, 0, 0, 1, 30, 180, 181, -1]))
        step = {"op": op, "type": pick(r, typed), "sender": pick(r, senders), "choice": pick(r, choices), "day": at.isoformat()}
        if op == "correct":
            step["to"] = pick(r, choices)
        if op == "reset":
            step["key"] = "type:" + step["type"]
        if op == "prune":
            step["containers"] = [container(r, IDS[:5]) for _ in range(r.randrange(6))]
        ops.append(step)
    return {"today": (at + datetime.timedelta(days=pick(r, [0, 0, 179, 180, 181]))).isoformat(), "ops": ops}


def calendar(r):
    start = day(r)
    entry = {"title": maybe(r, lambda: text(r)), "startDate": start, "startTime": maybe(r, lambda: clock(r)), "startZone": maybe(r, lambda: zone(r), 0.6),
             "endDate": maybe(r, lambda: day(r, start, 2) if r.random() < 0.95 else "2029-01-01"), "endTime": maybe(r, lambda: clock(r), 0.6),
             "endZone": maybe(r, lambda: zone(r), 0.4), "place": maybe(r, lambda: text(r)), "allDay": r.random() < 0.2, "endKnown": r.random() < 0.5}
    return {"calendar": entry, "deviceZone": zone(r), "fallbackTitle": maybe(r, lambda: text(r), 0.5),
            "reference": maybe(r, lambda: "Ref " + text(r), 0.5), "includeReference": maybe(r, lambda: r.random() < 0.5, 0.5)}


REFERENCES = ["ABC123", "abc-123", "AB 12", "XK9Q2", "WT71204", "wt 71204", "ＡＢ１２３", "١٢٣٤٥", "Ⅳ12345", "ééééé", "e\u0301e\u0301e", "ß1234", "SS1234", "12345", "क\u093f1234", "𐐀𐐀𐐀", "✈️", ""]


def trip_item(r, anchor, z):
    d = maybe(r, lambda: day(r, anchor, 3, 0.05), 0.7)
    start = maybe(r, lambda: epoch(r, d), 0.5)
    place = {"name": text(r), "address": maybe(r, lambda: text(r)), "latitude": maybe(r, lambda: pick(r, [0.0, 51.5, -33.25]), 0.5),
             "longitude": maybe(r, lambda: pick(r, [0.0, -0.5, 180.0]), 0.5), "zone": maybe(r, lambda: zone(r), 0.3), "providerID": maybe(r, lambda: "pid", 0.4)}
    ref = maybe(r, lambda: pick(r, REFERENCES), 0.25)

    def words():
        return pick(r, ["", text(r), "Your ref " + pick(r, REFERENCES), "https://x.test/b/" + pick(r, REFERENCES).replace(" ", "%20"), "abc 123"])

    wild = r.random() < 0.004
    return {"id": ident(r), "name": text(r), "emoji": maybe(r, lambda: "✈️", 0.2), "quantity": maybe(r, lambda: pick(r, [1.0, 2.5, 0.0]), 0.2),
            "unit": maybe(r, lambda: "kg", 0.1), "category": maybe(r, lambda: text(r), 0.1), "notes": maybe(r, words, 0.3), "link": maybe(r, words, 0.2),
            "day": d, "start": pick(r, EXTREME) if wild else start,
            "end": maybe(r, lambda: (start or 0) + pick(r, [0, 60, 3600, -60, 90000]), 0.6) if not wild else pick(r, EXTREME),
            "durationMinutes": maybe(r, lambda: pick(r, [0, 60, -1, 2**31 - 1]), 0.3), "travelModeToNext": maybe(r, lambda: "walk", 0.1),
            "place": maybe(r, lambda: place, 0.3), "sortOrder": maybe(r, lambda: pick(r, [0, 1, 1, 2, -1]), 0.7),
            "due": maybe(r, lambda: epoch(r, d), 0.3) if not wild else pick(r, EXTREME), "bookingRef": ref, "costMinor": maybe(r, lambda: pick(r, [0, 100, 10**15]), 0.2),
            "attachments": maybe(r, lambda: pick(r, [0, 1, 3]), 0.2), "assigned": maybe(r, lambda: r.random() < 0.5, 0.2),
            "ticked": maybe(r, lambda: r.random() < 0.5, 0.2), "crossedOut": maybe(r, lambda: r.random() < 0.3, 0.2), "votes": maybe(r, lambda: pick(r, [0, 2]), 0.2)}


def tripcopy(r):
    anchor = pick(r, ANCHORS)
    z = zone(r)
    ids = ["root", "a", "b", "c", "d", "é", "Ｚ", "𐐀", "\ue000"]
    big = r.random() < 0.003
    n = pick(r, [1, 2, 3, 4, 6]) if not big else 56
    lists = []
    for i in range(n):
        lid = "root" if i == 0 else (pick(r, ids) if not big else "l%d" % i)
        kind = pick(r, ["general", "general", "packing", "todo", "grocery", "gift", None])
        lists.append({"id": lid, "name": text(r), "parentID": None if i == 0 and r.random() < 0.9 else (pick(r, ["root", "root", "a", "b", "c", "é", "gone"]) if not big else "root"),
                      "emoji": maybe(r, lambda: "🧳", 0.2), "type": kind, "itinerary": maybe(r, lambda: r.random() < 0.75, 0.9),
                      "order": maybe(r, lambda: pick(r, [0, 1, 1, 2]), 0.5), "place": maybe(r, lambda: {"name": text(r), "zone": maybe(r, lambda: zone(r)), "providerID": maybe(r, lambda: "p", 0.3)}, 0.4),
                      "firstDay": maybe(r, lambda: day(r, anchor, 3, 0.04), 0.5), "lastDay": maybe(r, lambda: day(r, anchor, 5, 0.04), 0.5),
                      "budgetMinor": maybe(r, lambda: pick(r, [0, 50000, 10**15]), 0.2), "currency": maybe(r, lambda: pick(r, ["GBP", "EUR"]), 0.3),
                      "items": maybe(r, lambda: [trip_item(r, anchor, z) for _ in range(r.randrange(5))], 0.85)})
    r.shuffle(lists)
    return {"rootID": "root" if r.random() < 0.97 else "none", "newStartDay": day(r, bad=0.05), "deviceZone": z, "now": epoch(r),
            "parts": [p for p in ["plans", "places", "lists", "notes", "budget", "x"] if r.random() < 0.7], "lists": lists,
            "members": maybe(r, lambda: pick(r, [0, 1, 4]), 0.5), "bills": maybe(r, lambda: pick(r, [0, 2]), 0.5)}


def cancel_by(r, anchor):
    value = day(r, anchor, 8, 0.05)
    if r.random() < 0.7:
        value += " " + clock(r)
    value += " " + zone(r)
    if r.random() < 0.05:
        value = pick(r, [value.replace(" ", "  "), " " + value, value + " x", "soon", value.replace(" ", "\u00a0"), value.replace(" ", " \u0301", 1)])
    return value


def triphub(r):
    anchor = pick(r, ANCHORS)
    today = day(r, anchor, 3, 0.03)
    now = epoch(r, today) if r.random() > 0.004 else pick(r, EXTREME)
    ids = IDS[:6] + ["Ｚ", "\ue000", "𐐀", "é"]

    def money():
        return {"minor": maybe(r, lambda: pick(r, [0, 100, 5000, -100, 10**15]) if r.random() > 0.01 else pick(r, EXTREME), 0.85),
                "currency": maybe(r, lambda: pick(r, ["GBP", "GBP", "EUR", "gbp", "é", "Ｚ", "𐐀", "\ue000"]), 0.9)}

    def plan():
        name = pick(r, ["Check in: Inn", "Check out: Inn", "Check out: é", "Check in: e\u0301", "Flight", "Dinner", "Check out: \u0301x", "Check in: \u0301x"]) if r.random() < 0.6 else text(r)
        d = maybe(r, lambda: day(r, today, 4, 0.04), 0.8)
        m = money()
        return {"id": pick(r, ids), "name": name, "day": d, "start": maybe(r, lambda: (epoch(r, d) if r.random() < 0.5 else now + pick(r, [0, -1, 1, 3600, 3600])) if abs(now) < 10**12 else now, 0.6),
                "booking": maybe(r, lambda: r.random() < 0.6, 0.5), "bookingRef": maybe(r, lambda: pick(r, REFERENCES), 0.4), "hasPlace": maybe(r, lambda: r.random() < 0.5, 0.5),
                "confirmed": maybe(r, lambda: r.random() < 0.5, 0.4), "done": maybe(r, lambda: r.random() < 0.3, 0.4), "cancelled": maybe(r, lambda: r.random() < 0.2, 0.4),
                "cancelBy": maybe(r, lambda: cancel_by(r, today), 0.3), "costMinor": m["minor"], "currency": m["currency"]}

    n = pick(r, [0, 1, 2, 4, 6, 9]) if r.random() > 0.003 else 300
    plans = [plan() for _ in range(n)]
    clashes = [{"planID": pick(r, ids), "day": day(r, today, 3, 0.04), "planName": "x", "otherName": "y"} for _ in range(pick(r, [0, 0, 1, 2, 5]))]
    return {"today": today, "now": now, "startDay": maybe(r, lambda: day(r, today, 5, 0.04), 0.85), "endDay": maybe(r, lambda: day(r, today, 7, 0.04), 0.75),
            "plans": maybe(r, lambda: plans, 0.95), "clashes": maybe(r, lambda: clashes, 0.6), "packing": maybe(r, lambda: {"left": pick(r, [0, 1, 5, -1]), "total": 5}, 0.5),
            "budgets": maybe(r, lambda: [money() for _ in range(r.randrange(4))], 0.5), "bills": maybe(r, lambda: [money() for _ in range(r.randrange(4))], 0.5)}


def facts(r, anchor, base=None):
    def moment_date():
        return maybe(r, lambda: day(r, anchor, 2, 0.04), 0.7)

    new = {"type": maybe(r, lambda: pick(r, ["hotel", "flight", "other", "hotel"]), 0.6), "provider": maybe(r, lambda: pick(r, ["Harbour Inn", "harbour", "Inn", "क\u093f", "का", "क", "é", "e\u0301", "✈️", "𝔸𝔸", "Ⅳ", text(r)]), 0.5),
           "reference": maybe(r, lambda: pick(r, REFERENCES), 0.7), "number": maybe(r, lambda: pick(r, ["BA 12", "ba12", "BA13", "क\u093f1", "का1", "𐐀1", "²", "2", text(r)]), 0.5),
           "title": maybe(r, lambda: pick(r, ["Stay", "STAY", "Straße", "strasse", "का", "क\u093f", text(r)]), 0.5), "startDate": moment_date(), "startTime": maybe(r, lambda: clock(r), 0.6),
           "startZone": maybe(r, lambda: zone(r), 0.4), "endDate": moment_date(), "endTime": maybe(r, lambda: clock(r), 0.5), "endZone": maybe(r, lambda: zone(r), 0.3),
           "place": maybe(r, lambda: pick(r, ["Whitby", "WHITBY!", "काशी", "कशी", "é", "✈️", "🏨", text(r)]), 0.5), "costMinor": maybe(r, lambda: pick(r, [0, 30000, 31000, 2**63 - 1, -5]), 0.5),
           "currency": maybe(r, lambda: pick(r, ["GBP", "EUR", "GBP", ""]), 0.5), "cancelBy": maybe(r, lambda: cancel_by(r, anchor), 0.3)}
    if base:
        for key in new:
            if r.random() < 0.6:
                new[key] = base.get(key)
    return new


def change(r):
    anchor = pick(r, ANCHORS)
    existing = facts(r, anchor)
    return {"existing": existing, "captured": facts(r, anchor, existing), "lastSaid": maybe(r, lambda: facts(r, anchor, existing), 0.5),
            "existingAt": maybe(r, lambda: pick(r, [100, 200, -2**63]), 0.7), "capturedAt": maybe(r, lambda: pick(r, [99, 100, 200, 2**63 - 1]), 0.7),
            "cancelled": maybe(r, lambda: r.random() < 0.3, 0.5), "cancels": maybe(r, lambda: r.random() < 0.3, 0.5)}


ENGINES = {"shape": (shape, 20000), "stay": (stay, 6000), "recipe_parse": (recipe_parse, 40000), "recipe_math": (recipe_math, 20000),
           "recipe_combine": (recipe_combine, 10000), "cook": (cook, 12000), "destination": (destination, 15000), "learning": (learning, 8000),
           "calendar": (calendar, 20000), "tripcopy": (tripcopy, 10000), "triphub": (triphub, 12000), "change": (change, 20000)}

if __name__ == "__main__":
    out, seed, scale = sys.argv[1], int(sys.argv[2]), float(sys.argv[3])
    only = sys.argv[4].split(",") if len(sys.argv) > 4 else list(ENGINES)
    for name in only:
        make, count = ENGINES[name]
        r = random.Random("%s/%d" % (name, seed))
        with open("%s/%s.jsonl" % (out, name), "w", encoding="utf-8") as f:
            for _ in range(max(1, int(count * scale))):
                f.write(json.dumps(clean(make(r)), ensure_ascii=False).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029").replace("\u0085", "\\u0085") + "\n")
