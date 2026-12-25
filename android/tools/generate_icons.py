#!/usr/bin/env python3
"""Regenerate core/designsystem's icons: every SF Symbol the iOS app draws, as an Android vector drawable.

Usage: tools/generate_icons.py path/to/@material-symbols/svg-400/package

The package is the npm release of Google's Material Symbols (Apache License 2.0), pinned below. Get it with
`curl -O https://registry.npmjs.org/@material-symbols/svg-400/-/svg-400-<version>.tgz && tar xzf svg-400-*.tgz`.
SF Symbols themselves are never copied (Apple's licence doesn't allow them on Android): each SF name maps to the
Material Symbol (Rounded, weight 400) that means the same thing. Where Material has no circled form of a glyph,
the drawable is drawn here from Material parts: the glyph inside Material's own ring (`ring:`), or knocked out of
its filled disc (`disc:`).

SYMBOLS lists every SF Symbol named in ios/Clearlist, ios/ClearlistWidget and ios/ClearlistShare: each string
literal in those sources that AppKit resolves as an SF Symbol (words that only happen to be symbol names, such as
list-kind keywords, left out), plus the currency `.fill` names ViewsListDetailView.swift:606 builds. The Watch app
is left for Wear OS. NOT_DRAWN lists the symbols left out on purpose, each with why: `apple.logo` (Sign in with Apple
is iPhone-only), and those only the iPhone Duo's half-folded layouts and vertical bars draw, which Android doesn't have.

Writes res/drawable/ic_sym_*.xml and SfSymbolDrawables.kt. Deletes drawables it no longer writes.
"""
import math
import re
import sys
from pathlib import Path

MATERIAL_SYMBOLS_VERSION = "0.48.2"

# The SF Symbols whose drawables mirror right to left (`android:autoMirrored`, M14b): those that point the way a line
# reads or stand for lines of text, as Material mirrors its own (its auto-mirrored icons: keyboard_arrow_right, undo,
# format_list_bulleted, list_alt, assignment, open_in_new, logout, directions_run, help, manage_search, menu_book,
# library_books, call_split; checklist's mirror image is Material's checklist_rtl). Carts, clocks, charts and
# up-and-down arrows stay as drawn. RightToLeftComponentsTest checks this list.
MIRRORED = {
    "chevron.backward",
    "chevron.forward",
    "chevron.right",
    "chevron.left",
    "chevron.right.circle",
    "arrow.right.circle",
    "arrow.right.square",
    "text.badge.checkmark",
    "arrow.right.to.line",
    "arrow.uturn.backward",
    "arrow.uturn.backward.circle",
    "arrow.uturn.backward.circle.fill",
    "arrow.uturn.left",
    "list.bullet",
    "list.bullet.rectangle",
    "list.bullet.clipboard",
    "checklist",
    "arrow.up.right.square",
    "receipt": "receipt_long",
    "rectangle.portrait.and.arrow.right",
    "figure.run",
    "questionmark.circle.fill",
    "text.magnifyingglass",
    "book",
    "books.vertical",
    "arrow.triangle.branch",
}
MIRROR_AFTER = '    android:height="24dp"\n'

# SF Symbol → Material Symbol: "name" (outlined), "name:fill" (filled), "ring:name" (glyph in a ring),
# "disc:name" (glyph cut out of a filled disc; uses the glyph's filled form), or "draw:name" (drawn below, where
# Material has nothing that means the same: its "toys" is a toy car).
SYMBOLS = {
    "airplane": "flight",
    "alarm": "alarm",
    "applewatch": "watch",
    "archivebox": "archive",
    "arrow.down": "arrow_downward",
    "arrow.down.app": "mobile_arrow_down",
    "arrow.down.right": "south_east",
    "arrow.triangle.2.circlepath": "sync",
    "arrow.triangle.branch": "call_split",
    "arrow.triangle.swap": "swap_horiz",
    "arrow.triangle.turn.up.right.diamond": "directions",
    "arrow.triangle.turn.up.right.diamond.fill": "directions:fill",
    "arrow.right.circle": "arrow_circle_right",
    "arrow.right.to.line": "keyboard_tab",
    "arrow.up": "arrow_upward",
    "arrow.left.arrow.right": "swap_horiz",
    "arrow.up.arrow.down": "swap_vert",
    "arrow.up.arrow.down.circle": "swap_vertical_circle",
    "arrow.up.right": "north_east",
    "arrow.up.right.square": "open_in_new",
    "arrow.up.to.line": "vertical_align_top",
    "arrow.uturn.backward": "undo",
    "arrow.uturn.backward.circle": "ring:undo",
    "arrow.uturn.backward.circle.fill": "disc:undo",
    "arrow.uturn.left": "undo",
    "backpack": "backpack",
    "bag": "shopping_bag",
    "banknote": "payments",
    "banknote.fill": "payments:fill",
    "barcode.viewfinder": "barcode_scanner",
    "basket": "shopping_basket",
    "basket.fill": "shopping_basket:fill",
    "beach.umbrella": "beach_access",
    "bed.double": "king_bed",
    "bed.double.fill": "king_bed:fill",
    "bell": "notifications",
    "bell.badge": "notifications_unread",
    "bell.fill": "notifications:fill",
    "bell.slash": "notifications_off",
    "bicycle": "pedal_bike",
    "bird": "raven",
    "birthday.cake": "cake",
    "bolt.fill": "bolt:fill",
    "book": "menu_book",
    "book.closed": "book_2",
    "books.vertical": "library_books",
    "briefcase": "work",
    "bus.fill": "directions_bus:fill",
    "bubbles.and.sparkles": "cleaning_services",
    "building.2.fill": "location_city:fill",
    "calendar": "calendar_month",
    "calendar.badge.clock": "calendar_clock",
    "calendar.badge.plus": "calendar_add_on",
    "camera": "photo_camera",
    "camera.fill": "photo_camera:fill",
    "camera.macro": "local_florist",
    # The scanners' camera notice (ViewsComponentsScannerCamera.swift:391): Material's camera, without SF's brackets.
    "camera.viewfinder": "photo_camera",
    "car": "directions_car",
    "car.fill": "directions_car:fill",
    "carrot": "nutrition",
    "cart": "shopping_cart",
    "cart.badge.plus": "add_shopping_cart",
    "cart.badge.questionmark": "shopping_cart_off",
    "cart.fill": "shopping_cart:fill",
    "character.cursor.ibeam": "text_fields",
    "chart.bar": "bar_chart",
    "chart.bar.fill": "bar_chart:fill",
    "chart.bar.xaxis": "insert_chart",
    "chart.line.uptrend.xyaxis": "monitoring",
    "chart.pie": "pie_chart",
    "chart.pie.fill": "pie_chart:fill",
    "checklist": "checklist",
    "bubble.left.and.text.bubble.right": "forum",
    "stop.circle.fill": "stop_circle:fill",
    "checkmark": "check",
    "checkmark.circle": "check_circle",
    "checkmark.circle.badge.xmark": "remove_done",
    "checkmark.circle.fill": "check_circle:fill",
    "checkmark.icloud.fill": "cloud_done:fill",
    "checkmark.seal.fill": "verified:fill",
    "checkmark.square": "check_box",
    "chevron.backward": "chevron_left",
    "chevron.down": "keyboard_arrow_down",
    "chevron.forward": "chevron_right",
    "chevron.left": "chevron_left",
    "chevron.right": "chevron_right",
    "chevron.right.circle": "ring:chevron_right",
    "chevron.up": "keyboard_arrow_up",
    "chevron.up.chevron.down": "unfold_more",
    "circle": "circle",
    "circle.dotted": "pending",
    "clock": "schedule",
    "clock.arrow.circlepath": "history",
    "clock.badge.checkmark": "pending_actions",
    "cpu": "memory",
    "creditcard": "credit_card",
    "creditcard.fill": "credit_card:fill",
    "cross.case": "medical_services",
    "cup.and.saucer": "coffee",
    "dollarsign.circle": "ring:attach_money",
    "divide.circle": "ring:call_split",
    "dollarsign.circle.fill": "disc:attach_money",
    "doc.on.clipboard": "content_paste",
    "doc.on.doc": "content_copy",
    "doc.text": "description",
    "doc.text.fill": "description:fill",
    "doc.text.magnifyingglass": "find_in_page",
    "doc.text.viewfinder": "document_scanner",
    "doc.viewfinder": "document_scanner",
    "dumbbell": "fitness_center",
    "ellipsis": "more_horiz",
    "ellipsis.circle": "ring:more_horiz",
    "envelope": "mail",
    "eurosign.circle": "ring:euro_symbol",
    "eurosign.circle.fill": "disc:euro_symbol",
    "exclamationmark.circle": "error",
    "exclamationmark.circle.fill": "error:fill",
    "exclamationmark.triangle": "warning",
    "exclamationmark.triangle.fill": "warning:fill",
    "eye": "visibility",
    "eye.slash": "visibility_off",
    "face.smiling": "mood",
    "figure.and.child.holdinghands": "family_restroom",
    "figure.run": "directions_run",
    "figure.walk": "directions_walk",
    "film": "movie",
    "flag": "flag",
    "flame": "local_fire_department",
    "flame.fill": "local_fire_department:fill",
    "folder": "folder",
    "folder.badge.minus": "playlist_remove",
    "folder.badge.plus": "create_new_folder",
    "folder.fill": "folder:fill",
    "ferry.fill": "directions_boat:fill",
    "fork.knife": "restaurant",
    "fork.knife.circle": "ring:restaurant",
    "frying.pan": "skillet",
    "gamecontroller": "sports_esports",
    # The camera notice's Open Settings (ViewsComponentsScannerCamera.swift:393).
    "gear": "settings",
    "gift": "redeem",
    "globe.europe.africa": "globe_uk",
    "graduationcap": "school",
    "hammer": "handyman",
    "hand.raised": "back_hand",
    "hand.raised.fill": "back_hand:fill",
    "hand.thumbsup": "thumb_up",
    "hand.thumbsup.fill": "thumb_up:fill",
    "heart": "favorite",
    "heart.circle": "ring:favorite",
    "house": "home",
    "house.fill": "home:fill",
    "indianrupeesign.circle": "ring:currency_rupee",
    "indianrupeesign.circle.fill": "disc:currency_rupee",
    "info.circle": "info",
    "iphone": "mobile",
    "iphone.slash": "mobile_off",
    "laptopcomputer": "laptop_mac",
    "leaf": "eco",
    "leaf.fill": "eco:fill",
    "lightbulb": "lightbulb",
    "link": "link",
    "link.badge.plus": "add_link",
    "list.bullet": "format_list_bulleted",
    "list.bullet.clipboard": "assignment",
    "list.bullet.rectangle": "list_alt",
    "location": "near_me",
    "location.slash": "near_me_disabled",
    "lock.fill": "lock:fill",
    "lock": "lock",
    "lock.open.fill": "lock_open_right:fill",
    "lock.open": "lock_open_right",
    "magnifyingglass": "search",
    "map": "map",
    "mappin.and.ellipse": "pin_drop",
    "mappin.circle": "ring:location_on",
    "mappin.circle.fill": "disc:location_on",
    "megaphone.fill": "campaign:fill",
    "mic": "mic",
    "mic.fill": "mic:fill",
    "minus.circle": "do_not_disturb_on",
    "minus.circle.fill": "do_not_disturb_on:fill",
    "mug": "sports_bar",
    "music.note": "music_note",
    "note.text": "sticky_note_2",
    "number": "tag",
    "paintpalette": "palette",
    "party.popper": "celebration",
    "party.popper.fill": "celebration:fill",
    "pause.circle": "pause_circle",
    "pawprint": "pets",
    "pencil": "edit",
    "pencil.circle.fill": "disc:edit",
    "person.2": "group",
    "person.2.badge.gearshape": "manage_accounts",
    "person.2.circle": "supervised_user_circle",
    "person.2.crop.square.stack": "receipt_long",
    "person.2.fill": "group:fill",
    "person.2.slash": "group_off",
    "person.3": "groups",
    "person.3.fill": "groups:fill",
    "person.badge.minus": "person_remove",
    "person.badge.plus": "person_add",
    "person.crop.circle": "account_circle",
    "person.crop.circle.badge.checkmark": "how_to_reg",
    "person.crop.circle.badge.minus": "person_remove",
    "person.crop.circle.badge.xmark": "person_cancel",
    "person.fill": "person:fill",
    "person.slash": "person_off",
    "photo.on.rectangle.angled": "photo_library",
    "pills": "pill",
    "pin.fill": "keep:fill",
    "pin.slash.fill": "keep_off:fill",
    "plus": "add",
    "plus.circle": "add_circle",
    "plus.circle.fill": "add_circle:fill",
    "plus.rectangle.on.rectangle": "library_add",
    "plus.square.on.square": "library_add",
    "popcorn": "theaters",
    "questionmark.circle.fill": "help:fill",
    "safari": "explore",
    "rectangle.portrait.and.arrow.right": "logout",
    "repeat": "repeat",
    "rectangle.badge.plus": "playlist_add",
    "rectangle.stack.badge.plus": "library_add",
    "shippingbox": "package_2",
    "shoeprints.fill": "steps:fill",
    "slider.horizontal.3": "tune",
    "snowflake": "ac_unit",
    "sofa": "weekend",
    "signpost.right.and.left": "signpost",
    "sparkles": "star_shine",
    "sparkles.rectangle.stack": "auto_awesome_motion",
    "square.and.arrow.up": "share",
    "square.and.pencil": "edit_square",
    "square.grid.2x2": "grid_view",
    "square.on.square": "filter_none",
    "star": "star",
    "star.fill": "star:fill",
    "strikethrough": "format_strikethrough",
    "sterlingsign.circle": "ring:currency_pound",
    "sterlingsign.circle.fill": "disc:currency_pound",
    "stethoscope": "stethoscope",
    "stroller": "stroller",
    "suitcase": "luggage",
    "suitcase.fill": "luggage:fill",
    "sun.max": "sunny",
    "tablecells.fill": "table:fill",
    "teddybear": "draw:teddy_bear",
    "tent": "camping",
    "text.alignleft": "format_align_left",
    "text.magnifyingglass": "manage_search",
    "text.viewfinder": "scan",
    "theatermasks": "theater_comedy",
    "ticket": "confirmation_number",
    "ticket.fill": "confirmation_number:fill",
    "timer": "timer",
    "tram.fill": "tram:fill",
    "trash": "delete",
    "tray": "inbox",
    "tray.full": "all_inbox",
    "arrow.right.square": "move_item",
    "line.3.horizontal.decrease.circle": "ring:filter_list",
    "text.badge.checkmark": "playlist_add_check",
    "clock.badge.exclamationmark": "pending_actions",
    "checkmark.seal": "verified",
    "checkmark.square.fill": "check_box:fill",
    "moon.zzz": "bedtime",
    "questionmark.circle": "help",
    "slider.horizontal.below.rectangle": "display_settings",
    "tree": "park",
    "trophy": "trophy",
    "tshirt": "apparel",
    "wand.and.sparkles": "wand_shine",
    "wand.and.stars": "wand_stars",
    "wave.3.right": "contactless",
    "wifi.slash": "wifi_off",
    "wineglass": "wine_bar",
    "wrench.and.screwdriver": "build",
    "xmark": "close",
    "xmark.circle": "cancel",
    "xmark.circle.fill": "cancel:fill",
    "yensign.circle": "ring:currency_yen",
    "yensign.circle.fill": "disc:currency_yen",
    # Weather (M4, WeatherConditions in UtilitiesWeather.swift:12-71, the rain drop and Settings' Temperature row).
    "cloud.bolt.fill": "thunderstorm:fill",
    "cloud.bolt.rain.fill": "thunderstorm:fill",
    "cloud.drizzle.fill": "rainy_light:fill",
    "cloud.fill": "cloud:fill",
    "cloud.fog.fill": "foggy:fill",
    "cloud.hail.fill": "weather_hail:fill",
    "cloud.heavyrain.fill": "rainy_heavy:fill",
    "cloud.moon.fill": "partly_cloudy_night:fill",
    "cloud.rain.fill": "rainy:fill",
    "cloud.sleet.fill": "rainy_snow:fill",
    "cloud.snow.fill": "weather_snowy:fill",
    "cloud.sun.bolt.fill": "storm:fill",
    "cloud.sun.fill": "partly_cloudy_day:fill",
    "cloud.sun.rain.fill": "weather_mix:fill",
    "drop.fill": "water_drop:fill",
    "heart.fill": "favorite:fill",
    "hurricane": "cyclone",
    "minus": "remove",
    "moon.stars.fill": "bedtime:fill",
    "smoke.fill": "blur_on:fill",
    "square": "check_box_outline_blank",
    "sun.dust.fill": "grain:fill",
    "sun.haze.fill": "mist:fill",
    "sun.max.fill": "sunny:fill",
    "sun.snow.fill": "sunny_snowing:fill",
    "thermometer.medium": "thermostat",
    "thermometer.snowflake": "severe_cold:fill",
    "thermometer.sun.fill": "heat:fill",
    "tropicalstorm": "tornado",
    "wind": "air",
    "wind.snow": "snowing",
}

# Drawn by something other than this design system, with the reason (kept in the Kotlin table too).
NOT_DRAWN = {
    "apple.logo": "Sign in with Apple, its only use on iOS, is iPhone-only: Android signs in with Google only (2026-11-06)",
    # The iPhone Duo's half-folded layouts and the outer display's vertical bars (FoldArrangement, BarButton), which
    # Android doesn't have.
    "arrow.counterclockwise": "Rescan's icon, which iOS shows only down a vertical bar (BarButton); Android's is the word",
    "arrow.triangle.2.circlepath.camera": "'Turn the Camera Around', shown only half-folded with no camera facing away",
    "location.fill": "The half-folded Shopping Mode's focus panel (ViewsShoppingModeView.swift:626)",
    "photo": "The half-folded scanners' photo area (ViewsComponentsScannerCamera.swift:439); Choose Photo uses another symbol",
    # Import Booking (M9b, ViewsBookingImportView.swift, ViewsTripRootView.swift:353, ShareView.swift:214): Android draws the nearest
    # symbol it has, so the icon sheet is unchanged. A later pass may add these, with the sheet's one deliberate re-record.
    "doc": "Import Booking's chosen-file icon (ViewsBookingImportView.swift:241): Android draws doc.text",
    "doc.richtext": "Choose PDF's icon (ViewsBookingImportView.swift:265): Android draws doc.text",
    "envelope.open": "Trip ▸ More ▸ Import Booking… (ViewsTripRootView.swift:353): Android draws envelope",
    "suitcase.rolling": "Share ▸ Import into a Trip (ShareView.swift:214): Android draws suitcase",
    "tray.and.arrow.down": "Settings ▸ Smart Filing (ViewsInboxSettingsSection.swift): Android draws tray",
    "bolt.horizontal": "Settings ▸ Smart Inbox ▸ Capture Shortcuts (ViewsInboxCaptureHelp.swift): Android draws bolt.fill",
}

# How large a glyph sits inside a ring or disc, as a share of the icon (Material's circled icons use about this).
INNER_SCALE = 0.55

ROOT = Path(__file__).resolve().parent.parent / "core/designsystem/src/main"
DRAWABLES = ROOT / "res/drawable"
KOTLIN = ROOT / "kotlin/com/mwbm/clearlist/core/designsystem/icon/SfSymbolDrawables.kt"
PREFIX = "ic_sym_"

TOKEN = re.compile(r"[MmLlHhVvCcSsQqTtAaZz]|[-+]?(?:\d*\.\d+|\d+\.?)(?:[eE][-+]?\d+)?")
ARGS = {"M": 2, "L": 2, "H": 1, "V": 1, "C": 6, "S": 4, "Q": 4, "T": 2, "A": 7, "Z": 0}


def svg_path(package, name):
    text = (package / "rounded" / f"{name}.svg").read_text()
    assert 'viewBox="0 -960 960 960"' in text, name
    paths = re.findall(r'<path d="([^"]+)"', text)
    assert len(paths) == 1, f"{name}: expected one path, found {len(paths)}"
    return paths[0]


def tokens(data):
    """Splits path data into commands and numbers; arc flags may run together ("a5 5 0 0110 10")."""
    out = []
    pos = 0
    command = None
    arg_index = 0
    while pos < len(data):
        if data[pos] in " ,\n\t":
            pos += 1
            continue
        if data[pos].isalpha():
            command = data[pos]
            out.append(command)
            arg_index = 0
            pos += 1
            continue
        if command in "Aa" and arg_index % 7 in (3, 4):
            out.append(data[pos])
            pos += 1
        else:
            match = TOKEN.match(data, pos)
            assert match and not match.group().isalpha(), f"bad path data at {pos}: {data[pos:pos + 20]}"
            out.append(match.group())
            pos = match.end()
        arg_index += 1
    return out


def fmt(value):
    text = f"{value:.2f}".rstrip("0").rstrip(".")
    return "0" if text in ("-0", "") else text


def transform(data, scale, dx, dy):
    """Path data with every point scaled about the origin, then moved by (dx, dy)."""
    out = []
    items = tokens(data)
    i = 0
    while i < len(items):
        command = items[i]
        i += 1
        upper = command.upper()
        relative = command.islower()
        # A path that opens with "m" moves to an absolute point; the pairs after it are relative lines (SVG 1.1 §8.3.2).
        opening_move = i == 1 and command == "m"
        out.append("M" if opening_move else command)
        count = ARGS[upper]
        if count == 0:
            continue
        while i < len(items) and not items[i].isalpha():
            args = [float(items[i + k]) for k in range(count)]
            i += count
            if opening_move:
                out.append(f"{fmt(args[0] * scale + dx)} {fmt(args[1] * scale + dy)}")
                if i < len(items) and not items[i].isalpha():
                    out.append("l")
                opening_move = False
                relative = True
                continue
            if upper == "H":
                args = [args[0] * scale + (0 if relative else dx)]
            elif upper == "V":
                args = [args[0] * scale + (0 if relative else dy)]
            elif upper == "A":
                rx, ry, rotation, large, sweep, x, y = args
                args = [rx * scale, ry * scale, rotation, large, sweep,
                        x * scale + (0 if relative else dx), y * scale + (0 if relative else dy)]
            else:
                args = [v * scale + (0 if relative else (dx if k % 2 == 0 else dy)) for k, v in enumerate(args)]
            out.append(" ".join(fmt(v) if not (upper == "A" and k in (3, 4)) else str(int(v))
                                for k, v in enumerate(args)))
    return " ".join(out)


def vector(paths, even_odd=False):
    fill_type = '\n        android:fillType="evenOdd"' if even_odd else ""
    body = "\n".join(
        f'    <path\n        android:fillColor="#FF000000"{fill_type}\n        android:pathData="{p}" />' for p in paths
    )
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        f"<!-- Generated by tools/generate_icons.py from Material Symbols {MATERIAL_SYMBOLS_VERSION} (Apache-2.0). -->\n"
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:width="24dp"\n'
        '    android:height="24dp"\n'
        '    android:viewportWidth="960"\n'
        '    android:viewportHeight="960">\n'
        f"{body}\n"
        "</vector>\n"
    )


def ellipse(cx, cy, rx, ry):
    return f"M {fmt(cx - rx)} {fmt(cy)} a {fmt(rx)} {fmt(ry)} 0 1 0 {fmt(2 * rx)} 0 a {fmt(rx)} {fmt(ry)} 0 1 0 {fmt(-2 * rx)} 0 Z"


def visible_arcs(circle, in_front):
    """Path data for the parts of a circle (cx, cy, r) not covered by the circles in front of it."""
    cx, cy, r = circle
    breaks = []
    for ox, oy, orad in in_front:
        d = math.hypot(cx - ox, cy - oy)
        if d >= r + orad or d <= abs(r - orad):
            continue
        toward = math.atan2(oy - cy, ox - cx)
        half = math.acos((r * r + d * d - orad * orad) / (2 * r * d))
        breaks += [(toward - half) % (2 * math.pi), (toward + half) % (2 * math.pi)]
    point = lambda t: (cx + r * math.cos(t), cy + r * math.sin(t))
    shown = lambda t: all(math.hypot(point(t)[0] - ox, point(t)[1] - oy) > orad for ox, oy, orad in in_front)
    if not breaks:
        return ellipse(cx, cy, r, r) if shown(0) else ""
    breaks.sort()
    spans = [(a, b if b > a else b + 2 * math.pi) for a, b in zip(breaks, breaks[1:] + breaks[:1])]
    spans = [(a, b) for a, b in spans if shown((a + b) / 2)]
    # Join spans that meet, so each visible stretch is one arc (y points down: increasing angle sweeps clockwise).
    merged = []
    for a, b in spans:
        if merged and abs(merged[-1][1] - a) < 1e-9:
            merged[-1] = (merged[-1][0], b)
        else:
            merged.append((a, b))
    if len(merged) > 1 and abs(merged[-1][1] - 2 * math.pi - merged[0][0]) < 1e-9:
        merged[0] = (merged[-1][0], merged[0][1] + 2 * math.pi)
        merged.pop()
    out = []
    for a, b in merged:
        (x1, y1), (x2, y2) = point(a), point(b)
        out.append(f"M {fmt(x1)} {fmt(y1)} A {fmt(r)} {fmt(r)} 0 {1 if b - a > math.pi else 0} 1 {fmt(x2)} {fmt(y2)}")
    return " ".join(out)


def teddy_bear():
    """A seated teddy bear in outline (SF `teddybear`): head and ears over a body, paws and feet in front of it,
    and a face with eyes, a muzzle and a nose."""
    head = (480, 320, 195)
    ears = [(318, 175, 72), (642, 175, 72)]
    body = (480, 655, 185)
    paws = [(305, 610, 60), (655, 610, 60)]
    feet = [(370, 808, 78), (590, 808, 78)]
    outline = " ".join(
        [visible_arcs(head, [])]
        + [visible_arcs(ear, [head]) for ear in ears]
        + [visible_arcs(body, [head] + paws + feet)]
        + [visible_arcs(part, []) for part in paws + feet]
        + [ellipse(480, 382, 76, 50)]
    )
    stroke = (
        '    <path\n        android:strokeColor="#FF000000"\n        android:strokeWidth="60"\n'
        '        android:strokeLineCap="round"\n'
        f'        android:pathData="{outline}" />'
    )
    face = " ".join([ellipse(415, 288, 27, 27), ellipse(545, 288, 27, 27), ellipse(480, 370, 26, 18)])
    return vector([face]).replace("</vector>", stroke + "\n</vector>")


DRAWINGS = {"teddy_bear": teddy_bear}


def drawable(package, spec):
    """(resource name, vector XML) for one spec."""
    if spec.startswith("draw:"):
        name = spec.split(":")[1]
        return f"{PREFIX}{name}", DRAWINGS[name]()
    if spec.startswith(("ring:", "disc:")):
        kind, glyph = spec.split(":")
        inner = svg_path(package, glyph if kind == "ring" else f"{glyph}-fill")
        offset = 480 * (1 - INNER_SCALE)
        # Material draws in y from -960 to 0; the drawable's viewport runs 0…960.
        glyph_data = transform(inner, INNER_SCALE, offset, offset + 960 * INNER_SCALE)
        if kind == "ring":
            ring = transform(svg_path(package, "circle"), 1, 0, 960)
            return f"{PREFIX}{glyph}_ring", vector([ring, glyph_data])
        disc = transform(svg_path(package, "circle-fill"), 1, 0, 960)
        return f"{PREFIX}{glyph}_disc", vector([disc + " " + glyph_data], even_odd=True)
    name, _, fill = spec.partition(":")
    data = transform(svg_path(package, f"{name}-fill" if fill else name), 1, 0, 960)
    return f"{PREFIX}{name}{'_fill' if fill else ''}", vector([data])


def kotlin(resources):
    rows = "\n".join(f'        "{sf}" to R.drawable.{res},' for sf, res in sorted(resources.items()))
    excluded = "\n".join(f'        "{sf}" to "{why}",' for sf, why in sorted(NOT_DRAWN.items()))
    return f"""package com.mwbm.clearlist.core.designsystem.icon

import com.mwbm.clearlist.core.designsystem.R

// Generated by tools/generate_icons.py from Material Symbols {MATERIAL_SYMBOLS_VERSION}. Don't edit by hand.

/** Every SF Symbol the iOS app, widget and share extension draw, and its Android drawable. */
internal val sfSymbolDrawables: Map<String, Int> =
    mapOf(
{rows}
    )

/** SF Symbols the iOS app uses that this design system deliberately doesn't draw, and why. */
internal val sfSymbolsNotDrawn: Map<String, String> =
    mapOf(
{excluded}
    )
"""


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    package = Path(sys.argv[1])
    version = re.search(r'"version": "([^"]+)"', (package / "package.json").read_text()).group(1)
    if version != MATERIAL_SYMBOLS_VERSION:
        sys.exit(f"Expected @material-symbols/svg-400 {MATERIAL_SYMBOLS_VERSION}, found {version}")
    DRAWABLES.mkdir(parents=True, exist_ok=True)
    written = {}
    resources = {}
    for sf, spec in SYMBOLS.items():
        name, xml = drawable(package, spec)
        written[name] = xml
        resources[sf] = name
    # Right to left, the symbols that point along a line turn round with it (M14b, MIRRORED).
    for name in sorted({resources[sf] for sf in MIRRORED}):
        written[name] = written[name].replace(MIRROR_AFTER, MIRROR_AFTER + '    android:autoMirrored="true"\n', 1)
    for old in DRAWABLES.glob(f"{PREFIX}*.xml"):
        if old.stem not in written:
            old.unlink()
    for name, xml in written.items():
        (DRAWABLES / f"{name}.xml").write_text(xml)
    KOTLIN.parent.mkdir(parents=True, exist_ok=True)
    KOTLIN.write_text(kotlin(resources))
    print(f"{len(SYMBOLS)} SF Symbols → {len(written)} drawables; {len(NOT_DRAWN)} not drawn")


if __name__ == "__main__":
    main()
