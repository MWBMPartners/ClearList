#!/usr/bin/env python3
"""Compares the Swift, Kotlin and TypeScript answers of run.sh and checks what each rule promises, over every answer."""
import json, os, re, sys, unicodedata
from collections import Counter, defaultdict
from datetime import date, timedelta
from fractions import Fraction


def rows(path):
    with open(path, encoding="utf-8") as f:
        return [json.loads(x) for x in f.read().split("\n") if x]


def tidy(v):
    """Absent and null are the same, and so are 1 and 1.0."""
    if isinstance(v, dict):
        return {k: tidy(x) for k, x in v.items() if x is not None}
    if isinstance(v, list):
        return [tidy(x) for x in v]
    if isinstance(v, float) and v.is_integer():
        return int(v)
    return v


# Where Apple's and Java's own time-zone data disagree, so the same local time is an hour apart on the two phones.
ZONES_THAT_DISAGREE = ("america/havana", "america/nuuk", "america/asuncion")


def first_difference(a, b, path="", hour=False):
    """[hour]: two times exactly an hour apart count as the same."""
    if type(a) is not type(b):
        return path, a, b
    if isinstance(a, dict):
        for k in sorted(set(a) | set(b)):
            d = first_difference(a.get(k), b.get(k), path + "." + k, hour)
            if d:
                return d
        return None
    if isinstance(a, list):
        if len(a) != len(b):
            return path + "[len]", len(a), len(b)
        for i, (x, y) in enumerate(zip(a, b)):
            d = first_difference(x, y, "%s[%d]" % (path, i), hour)
            if d:
                return d
        return None
    return None if a == b or hour and isinstance(a, int) and abs(a - b) == 3600 else (path, a, b)


def amount(text):
    ends = text.split("..")
    return Fraction(ends[0]), Fraction(ends[-1])


def controls(text):
    return any(ord(c) < 0x20 or 0x7F <= ord(c) <= 0x9F or 0x2028 <= ord(c) <= 0x202E or 0x2066 <= ord(c) <= 0x2069 for c in text)


def squashed(text):
    return "".join(c for c in unicodedata.normalize("NFD", (text or "").upper()) if unicodedata.category(c)[0] in "LN")


def shape(i, o):
    ids = {t.get("id") for t in i.get("trips", [])}
    choices = [(c["kind"], c.get("tripId")) for c in o.get("choices", [])]
    yield "a choice is offered twice", len(choices) != len(set(choices))
    yield "joins a trip that isn't there", any(t is not None and t not in ids for t in [o.get("tripId")] + [c[1] for c in choices])
    yield "asks with nothing to choose", o["decision"] == "ask" and not choices
    c = o.get("calendar")
    if not c:
        return
    end = i.get("end") or {}
    start = i.get("start") or {}
    yield "an end date was made up", "endDate" in c and "date" not in end and "time" not in end
    yield "a time was made up", ("endTime" in c and "time" not in end) or ("startTime" in c and "time" not in start)
    yield "a zone was made up", ("endZone" in c and "zone" not in end) or ("startZone" in c and "zone" not in start)
    yield "start date changed", c["startDate"] != start.get("date")
    yield "control characters in a calendar field", controls(c.get("title", "") + c.get("place", ""))


def stay(i, o):
    if o["status"] != "ok":
        return
    nights = len(i["days"]) - 1
    places = {p["id"]: p for p in i["places"]}
    limit = i.get("dayVisitMinutes", 480)
    booked = {}
    for b in i.get("bookings", []):
        a = (date.fromisoformat(b["checkIn"]) - date.fromisoformat(i["days"][0])).days
        z = (date.fromisoformat(b["checkOut"]) - date.fromisoformat(i["days"][0])).days
        for n in range(max(0, a), min(nights, z)):
            booked[n] = b["id"]
    for option in o["options"]:
        plan = option.get("plan")
        if not plan:
            continue
        blocks = plan["stays"]
        yield "not the number of stays asked for", len(blocks) != option["stays"]
        yield "nights don't add up", sum(b["nights"] for b in blocks) != nights
        yield "a transfer to the same base", any(a["baseId"] == b["baseId"] for a, b in zip(blocks, blocks[1:]))
        days = [d for b in blocks for d in b["days"]]
        yield "days don't match the trip", [d["date"] for d in days] != i["days"]
        seen = [p for d in days for p in d["places"]] + [x["id"] for x in plan["leftOut"]]
        yield "a place is lost or doubled", sorted(seen) != sorted(places)
        yield "a day is over its visit minutes", any(sum(places[p]["visitMinutes"] for p in d["places"]) > limit for d in days)
        yield "a fixed day is ignored", any(places[p].get("fixedDay", d["date"]) != d["date"] for d in days for p in d["places"])
        n = 0
        for b in blocks:
            for _ in range(b["nights"]):
                yield "a booked night is at another base", n in booked and booked[n] != b["baseId"]
                n += 1
        s = plan["score"]
        yield "score doesn't add up", s["total"] != s["travel"] + s["unknown"] + s["transfers"] + s["leftOut"] + s["price"]
        yield "unknown time not flagged", plan["travel"]["unknownLegs"] > 0 and "unknownTimes" not in plan["flags"]
        yield "estimate not flagged", plan["travel"]["estimatedMinutes"] > 0 and "estimatedTimes" not in plan["flags"]
        yield "costs don't cover the nights", sum(t["nights"] for t in plan["cost"]["totals"]) + plan["cost"]["unpricedNights"] != nights
    plans = [(x["plan"]["score"]["total"], x["stays"]) for x in o["options"] if x.get("plan")]
    yield "not the best option suggested", bool(plans) and o["suggested"]["stays"] != min(plans)[1]


def recipe_parse(i, o):
    yield "original changed", o["original"] != i["line"]
    valid = 1 <= i["from"] <= 1000 and 1 <= i["to"] <= 1000
    yield "scaled with servings out of range", not valid and "scaled" in o
    if "amount" not in o:
        yield "a unit or size without an amount", "unit" in o or "pack" in o
        yield "an unread line was changed by scaling", valid and o.get("scaled") != "-"
        return
    low, high = amount(o["amount"])
    yield "amount not positive and in order", not 0 < low <= high
    yield "scaling back gives another amount", "scaled" in o and o.get("back") != o["amount"]
    if "scaled" in o:
        yield "scaled wrongly", amount(o["scaled"]) != (low * i["to"] / i["from"], high * i["to"] / i["from"])
    yield "a positive amount shows as nothing", o["shown"].split("–")[0] in ("0", "")


def recipe_math(i, o):
    if o.get("bad"):
        return
    a, b = Fraction(*i["a"]), Fraction(*i["b"])
    limit = 2**63 - 1
    fits = lambda x: x.numerator <= limit and x.denominator <= limit
    yield "compare is wrong", o["compare"] != (a > b) - (a < b)
    for key, value in (("add", a + b), ("mul", a * b), ("div", a / b if b else None)):
        yield key + " is wrong", key in o and Fraction(o[key]) != value
    yield "mul refused a result that fits", "mul" not in o and fits(a * b)
    yield "a positive amount shows as nothing", a > 0 and o["shown"].split("–")[0] in ("0", "")


def recipe_combine(i, o):
    yield "a source was lost or doubled", Counter(r for l in o["lines"] for r in l["sources"]) != Counter(s["recipe"] for s in i["sources"])
    edited = defaultdict(list)
    for e in i["existing"]:
        edited[e["id"]].append(e["edited"])
    items = [p["item"] for p in o["proposals"] if "item" in p]
    yield "an item is proposed for twice", len(items) != len(set(items))
    yield "an edited quantity would be replaced", any(p["kind"] == "change" and all(edited[p["item"]]) for p in o["proposals"])
    yield "a statement twice", len(o["statements"]) != len({unicodedata.normalize("NFC", s) for s in o["statements"]})
    yield "allergens known with a silent source", any(not (s or "").strip(" \u00a0") for s in i["stated"]) and not o["unknown"]


def cook(i, o):
    if "error" in o:
        return
    steps = {s["id"]: s for s in i["steps"]}
    planned = {s["id"]: s for s in o["steps"]}
    yield "steps lost or reordered", [s["id"] for s in o["steps"]] != [s["id"] for s in i["steps"]]
    yield "outside the window", o["start"] < i["notBefore"] or o["finish"] != i["serveAt"] + o["lateBy"] or o["lateBy"] < 0
    for s in i["steps"]:
        p = planned[s["id"]]
        yield "a step was resized", p["end"] - p["start"] != s["minutes"] * 60
        yield "ends after the finish", p["end"] > o["finish"]
        yield "cook on the wrong kind of step", ("cook" in p) != s["handsOn"]
        yield "starts before what it needs", any(planned[d]["end"] > p["start"] for d in s["after"])
        now = [n for n, q in planned.items() if q["start"] <= p["start"] < q["end"]]
        cooks = [planned[n]["cook"] for n in now if "cook" in planned[n]]
        yield "a cook does two things", len(cooks) != len(set(cooks))
        used = Counter(e for n in now for e in steps[n]["equipment"])
        yield "equipment over-booked", any(v > i["equipment"].get(k, 0) for k, v in used.items())
    finished = {e[1] for e in i["events"] if e[0] == "finished"}
    started = {e[1] for e in i["events"] if e[0] == "started"}
    yield "done without a person", any(s["status"] == "done" and s["id"] not in finished for s in o["live"]["steps"])
    yield "running without a start", any(s["status"] in ("running", "paused") and s["id"] not in started for s in o["live"]["steps"])


def usable(containers):
    archived = {c["id"] for c in containers if c["kind"] == "group" and c["archived"]}
    blocked = {c["id"] for c in containers if c["archived"] or not c["editable"] or c.get("groupId") in archived}
    return {c["id"] for c in containers[:2000] if c["kind"] in ("list", "group", "project", "trip") and c["id"]} - blocked


def destination(i, o):
    out = o["suggestions"]
    ok = usable(i["containers"])
    yield "more than four", len(out) > 4
    yield "the same destination twice", len({(s["calendar"], s.get("kind"), s.get("id")) for s in out}) != len(out)
    yield "a read-only, archived or missing target", any("id" in s and s["id"] not in ok for s in out)
    shared = {c["id"] for c in i["containers"] if c.get("shared")}
    all_shared = shared - {c["id"] for c in i["containers"] if not c.get("shared")}
    yield "something shared is preselected", o["preselect"] and out[0].get("id") in all_shared
    yield "preselect with nothing", o["preselect"] and not out
    dated = "calendar" in i.get("shape", {}) or "startDate" in i
    yield "calendar without a date", any(s["calendar"] for s in out) and not dated


def learning(i, o):
    yield "a rule on fewer than three choices", any(r["count"] < 3 for r in o["rules"])
    yield "a rule to a new trip", any(r["choice"].get("kind") == "newTrip" for r in o["rules"])


def calendar(i, o):
    if not isinstance(o, dict):
        return
    yield "ends before it starts", o["eventKitEnd"] < o["eventKitStart"] or o["androidEnd"] < o["androidBegin"] or (o["allDay"] and o["lastDate"] < o["startDate"])
    yield "reference not asked for", "notes" in o and not i.get("includeReference")
    yield "control characters", controls(o["title"] + o.get("location", "") + o.get("notes", ""))


def tripcopy(i, o):
    if o["status"] != "ok":
        return
    drafts = o["lists"]
    # Only the references in the copied tree: the first list of each id, reached from the root.
    byid = {}
    for l in i["lists"]:
        byid.setdefault(l["id"], l)
    tree, queue = {}, [i["rootID"]]
    while queue:
        key = queue.pop()
        if key in byid and key not in tree:
            tree[key] = byid[key]
            queue += [c["id"] for c in byid.values() if c.get("parentID") == key]
    copied = {l.get("sourceID") for l in drafts}
    refs = {squashed(x.get("bookingRef")) for k, l in tree.items() if not copied - {None} or k in copied for x in l.get("items", [])}
    refs = {r for r in refs if len(r) >= 5}
    free = [x.get(k, "") for l in drafts for x in l["items"] for k in ("notes", "link")]
    yield "a booking reference in notes or a link", any(r in squashed(t) for r in refs for t in free)
    text = json.dumps(drafts)
    yield "a field that stays behind", any('"%s":' % k in text for k in ("bookingRef", "costMinor", "providerID", "assigned", "ticked", "votes", "attachments"))
    ids = [l["id"] for l in drafts] + [x["id"] for l in drafts for x in l["items"]]
    yield "an id twice", len(ids) != len(set(ids))
    seen = set()
    for l in drafts:
        yield "a child before its parent", "parentID" in l and l["parentID"] not in seen
        seen.add(l["id"])
        for x in l["items"]:
            yield "a reminder in the past", x.get("due", i["now"] + 1) <= i["now"]
            yield "a plan ends before it starts", "end" in x and x["end"] < x["start"] and not backwards(i, x["sourceID"])
    yield "too many lists", len(drafts) > 50
    yield "days out of order", o.get("firstDay", "") > o.get("lastDay", "")


def backwards(i, source):
    return any(x["id"] == source and x.get("end", 0) < x.get("start", 0) for l in i["lists"] for x in l.get("items", []))


def triphub(i, o):
    live = {p["id"] for p in i.get("plans", []) if not p.get("cancelled")}
    yield "over the limit", any(len(o[k]) > 3 for k in ("bookings", "deadlines", "overlaps"))
    yield "a next step for a plan that isn't live", o.get("next", {}).get("planID", None) not in live | {None}
    currencies = [s["currency"] for s in o["spending"]]
    yield "a currency twice", len(currencies) != len({unicodedata.normalize("NFC", c) for c in currencies})
    yield "work left on a trip that is over", o["phase"] == "over" and (o["bookings"] or o["deadlines"] or o["overlaps"] or "packingLeft" in o)


def change(i, o):
    stale = "capturedAt" in i and "existingAt" in i and i["capturedAt"] < i["existingAt"]
    yield "an older message replaces a value", stale and any("old" in c for c in o["changes"])
    yield "an older message replaces a cost", stale and "costMinor" in i["existing"] and i["existing"]["costMinor"] != i["captured"].get("costMinor") and any(c["field"] == "cost" for c in o["changes"])
    yield "an older message cancels", stale and o["verdict"] == "cancellation"
    yield "a cancellation without asking", o["verdict"] == "cancellation" and not o["ask"]
    yield "a hand edit replaced without asking", any(c["byHand"] != "no" for c in o["changes"]) and not o["ask"]


def item_facts(i, o):
    if o["reading"] != "facts":
        return
    yield "more than the limits", any(len((o.get("facts") or {}).get(k, [])) > n for k, n in (("fields", 24), ("dates", 8), ("places", 4), ("links", 5)) if len(i["facts"].get(k) or []) <= n)
    copy = o["shared"]
    yield "where the photo was taken is shared", any(p.get("role") == "taken" for p in copy.get("places", []))
    yield "a quote, a source or an unknown key is shared", "source" in copy or "later" in copy or any("said" in x or "later" in x or "accuracy" in x or "at" in x for k in ("fields", "dates", "places", "links") for x in copy.get(k, []))
    if not i["you"]:
        # The first of an id keeps it.
        mine = {}
        for f in i["facts"].get("fields") or []:
            mine.setdefault(f.get("id"), f)
        after = {}
        for f in (o.get("facts") or {}).get("fields", []):
            after.setdefault(f.get("id"), f)
        yield "a value the person set was replaced", any(f.get("basis") == "you" and k in after and after[k].get("minor") != f.get("minor") for k, f in mine.items() if k and k != "é" and f["kind"] == "money")


def item_dates(i, o):
    yield "one reminder twice", len(o["ids"]) != len(set(o["ids"]))
    yield "a reminder before now", any(t < i["now"] for t in o["times"])
    yield "a reminder that wasn't asked for", bool(o["ids"]) and (not i["settings"]["on"] or i.get("closed") is True)
    yield "still time more than once", o["kinds"].count("soon") > 1
    firm = {"printed", "checked", "you"}
    yield "a guess causes a reminder", bool(o["ids"]) and not any(d.get("basis") in firm for d in i["facts"].get("dates") or [])


def is_day(text):
    try:
        return bool(re.fullmatch("[0-9]{4}-[0-9]{2}-[0-9]{2}", text or "")) and bool(date.fromisoformat(text))
    except ValueError:
        return False


def list_purpose(i, o):
    lists = {}
    for x in i["lists"]:
        if x["kind"] != "odd":
            lists.setdefault(x["id"], x)
    shut = {x["id"] for x in i["lists"] if x["archived"] or not x["editable"]}
    s = o["suggestions"]
    yield "more than four", len(s) > 4
    yield "a closed list is offered", any(x.get("id") in shut for x in s if x.get("id"))
    yield "a shared list is chosen", o["preselect"] and s[0].get("id") in lists and lists[s[0]["id"]].get("shared") is True
    yield "chosen though it is thin", o["preselect"] and not o["clear"] and s[0]["reason"] in ("purpose", "rule")
    yield "chosen though two are close", o["preselect"] and o["check"]["match"] in ("close", "none")
    yield "a guess is chosen by what fits", o["preselect"] and s[0]["reason"] == "purpose" and o["check"]["evidence"] == "guessed"
    over = {n for n, x in lists.items() if x["kind"] == "trip" and is_day(x.get("lastDay")) and "1900" < x["lastDay"] < i["today"]}
    yield "a trip that is over is offered for what fits", any(x.get("id") in over for x in s if x["reason"] in ("purpose", "learned", "nameMatch"))
    yield "chosen by the kind of list", o["preselect"] and s[0]["reason"] == "purpose" and s[0]["field"] == "kind" and len(s[0]["words"]) < 2
    yield "a fit far below the best", any(x["score"] * 4 < o["rank"][0]["score"] for x in o["rank"])
    c = o.get("cluster")
    yield "a group of fewer than three", c is not None and len(set(c["items"])) < 3
    yield "one not confirmed is grouped", c is not None and any(all(not k["confirmed"] for k in i["kept"] if k["id"] == n) for n in c["items"])


def place_match(i, o):
    sign, fix = i["sign"], i["sign"].get("fix")
    if o["verdict"] == "matched":
        yield "matched with no good position", not fix or not 0 < fix["accuracy"] <= 100 or not sign["isCamera"] or sign["isPoster"] or "takenAt" not in sign or abs(sign["takenAt"] - fix["at"]) > 120
        yield "matched too far away", o["options"][0]["meters"] > 160
        yield "matched with no words", not any(x.strip() for x in sign["lines"])
        yield "more than one match", len(o["options"]) != 1
    yield "more than three to choose from", len(o["options"]) > 3


def text_blocks(i, o):
    kept = [" ".join(p[0].split()) for p in i["pieces"] if len(p[1]) == 8 and p[0].strip()]
    yield "words lost, added or twice", sorted(" ".join(kept).split()) != sorted(o["text"].split())
    yield "an empty block", "\n\n\n" in o["text"] or o["text"] != o["text"].strip()


def item_details(i, o):
    rows_ = [p for s in o["sections"].values() for p in s]
    yield "a row twice", len(rows_) != len(set(rows_))
    yield "a half on its own", len(o["half"]) % 2 == 1
    yield "a half at large text", i["largeText"] and bool(o["half"])
    yield "folded before eight", bool(o["folded"]) and len(rows_) - len(o["folded"]) != 8
    yield "a guess that can't be kept", "guess" in o and not o["storable"]
    have = {(f.get("label") or "").lower() for f in i["facts"].get("fields") or []}
    yield "a name the item has", any(x["label"].lower() in have for x in o["labels"] if x["label"].isascii() and o["placed"] and len(o["placed"]) == len(i["facts"].get("fields") or []))
    yield "where a photo was taken is offered", any(x["part"].startswith("places:") and any(p.get("id") == x["part"][7:] and p.get("role") == "taken" for p in i["new"]["places"][:1]) for x in o["offers"])
    count = len(i["items"])
    yield "an item lost or twice in the order", sorted(n for run in o["runs"] for n in run["items"]) != list(range(count))


def main():
    work = sys.argv[1]
    bad = 0
    for name in sorted(f[:-6] for f in os.listdir(work + "/in")):
        inputs = rows("%s/in/%s.jsonl" % (work, name))
        sides = {"swift": rows("%s/swift/%s.jsonl" % (work, name)), "kotlin": rows("%s/kotlin/%s.jsonl" % (work, name))}
        if name == "shape":
            sides["ts"] = rows(work + "/shape-ts.jsonl")
        if name == "learning":
            for answers in sides.values():
                for a in answers:
                    a.get("keys", []).sort()
        differs, broken, examples, failed, known = Counter(), Counter(), {}, Counter(), 0
        for side, answers in sides.items():
            assert len(answers) == len(inputs), (name, side, len(answers), len(inputs))
        for n, i in enumerate(inputs):
            got = {side: tidy(a[n]) for side, a in sides.items()}
            for side, o in got.items():
                if isinstance(o, dict) and ("crash" in o or "undecodable" in o):
                    failed["%s %s" % (side, "crash" if "crash" in o else "undecodable")] += 1
                    examples.setdefault("%s %s" % (side, sorted(o)[0]), (n, str(o.get("crash"))[:200]))
                    continue
                for label, wrong in globals()[name](i, o):
                    if wrong:
                        broken["%s: %s" % (side, label)] += 1
                        examples.setdefault("%s: %s" % (side, label), (n, None))
            for side in list(got)[1:]:
                d = first_difference(got["swift"], got[side])
                if d and any(z in json.dumps(i).lower() for z in ZONES_THAT_DISAGREE):
                    d = first_difference(got["swift"], got[side], hour=True)
                    known += d is None
                if d:
                    key = "%s differs at %s" % (side, "".join(c for c in d[0] if not c.isdigit()))
                    differs[key] += 1
                    examples.setdefault(key, (n, "swift=%s %s=%s" % (json.dumps(d[1], ensure_ascii=False)[:120], side, json.dumps(d[2], ensure_ascii=False)[:120])))
        total = sum(differs.values()) + sum(broken.values()) + sum(failed.values())
        bad += total
        print("%s: %d cases, %d differences, %d broken promises, %d crashes or unread" % (name, len(inputs), sum(differs.values()), sum(broken.values()), sum(failed.values())))
        if known:
            print("    %5d  an hour apart where the two systems' time zones disagree, not counted" % known)
        for key, count in (differs + broken + failed).most_common():
            n, detail = examples.get(key, (None, None))
            print("    %5d  %s  (case %s) %s" % (count, key, n, detail or ""))
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
