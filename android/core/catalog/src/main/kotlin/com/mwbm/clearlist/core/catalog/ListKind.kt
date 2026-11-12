package com.mwbm.clearlist.core.catalog

import com.mwbm.clearlist.core.model.ListType
import java.text.BreakIterator

/**
 * The kinds of list people make (groceries, a party, a wedding, a move), each
 * with its own icon. A kind is stored as the list's emoji and type, so it syncs
 * as before; the app draws the icon. Port of iOS `ListKind`
 * (`ViewsComponentsListKinds.swift`); the table is generated from it.
 *
 * [symbol] is the iOS SF Symbol name, the shared identity of the icon. The
 * design system maps it to an Android drawable.
 */
public data class ListKind(
    val id: String,
    val name: String,
    val symbol: String,
    /** What the list stores (and what widgets and other devices show). */
    val emoji: String,
    /** The behaviour behind it: suggestions, shopping mode, purchase history. */
    val type: ListType,
    /** Its starting colour (one of [AccentColors.presets]). */
    val colorHex: String,
    /** Words in a list's name that suggest this kind. */
    val keywords: List<String>,
) {
    public companion object {
        /** In the order the New List sheet shows them. */
        public val all: List<ListKind> =
            listOf(
                ListKind(
                    "groceries",
                    "Groceries",
                    "cart",
                    "🛒",
                    ListType.GROCERY,
                    "#34C759",
                    listOf(
                        "groceries",
                        "grocery",
                        "food shop",
                        "supermarket",
                        "weekly shop",
                        "tesco",
                        "sainsbury",
                        "asda",
                        "aldi",
                        "lidl",
                        "waitrose",
                    ),
                ),
                ListKind("shopping", "Shopping", "bag", "🛍️", ListType.GROCERY, "#FF9500", listOf("shopping", "to buy", "clothes")),
                ListKind(
                    "todo",
                    "To-do",
                    "checklist",
                    "✅",
                    ListType.TODO,
                    "#007AFF",
                    listOf("to do", "to-do", "todo", "tasks", "errands", "jobs"),
                ),
                ListKind(
                    "activities",
                    "Activities",
                    "map",
                    "🗺️",
                    ListType.TODO,
                    "#FF6B6B",
                    listOf("things to do", "activities", "plans", "bucket list", "days out", "ideas"),
                ),
                ListKind(
                    "date",
                    "Date ideas",
                    "heart",
                    "❤️",
                    ListType.TODO,
                    "#FF2D55",
                    listOf("date", "loml", "anniversary", "valentine", "romantic"),
                ),
                ListKind(
                    "party",
                    "Party",
                    "party.popper",
                    "🎉",
                    ListType.GENERAL,
                    "#AF52DE",
                    listOf("party", "bbq", "barbecue", "celebration", "hosting"),
                ),
                ListKind("birthday", "Birthday", "birthday.cake", "🎂", ListType.GENERAL, "#FF6B6B", listOf("birthday", "bday")),
                ListKind(
                    "dinner",
                    "Dinner party",
                    "wineglass",
                    "🍷",
                    ListType.GROCERY,
                    "#AF52DE",
                    listOf("dinner party", "dinner", "supper", "drinks"),
                ),
                ListKind(
                    "wedding",
                    "Wedding",
                    "heart.circle",
                    "💒",
                    ListType.TODO,
                    "#FF2D55",
                    listOf("wedding", "engagement", "hen do", "stag do", "bride", "groom"),
                ),
                ListKind(
                    "funeral",
                    "Funeral",
                    "bird",
                    "🕊️",
                    ListType.TODO,
                    "#636366",
                    listOf("funeral", "memorial", "wake", "celebration of life"),
                ),
                ListKind(
                    "baby",
                    "Baby",
                    "stroller",
                    "👶",
                    ListType.GENERAL,
                    "#2DD4BF",
                    listOf("baby", "nursery", "newborn", "maternity", "hospital bag"),
                ),
                ListKind(
                    "family",
                    "Family",
                    "figure.and.child.holdinghands",
                    "👨‍👩‍👧",
                    ListType.TODO,
                    "#FF9500",
                    listOf("family", "kids", "children", "school run"),
                ),
                ListKind("christmas", "Christmas", "tree", "🎄", ListType.GIFT, "#34C759", listOf("christmas", "xmas", "advent")),
                ListKind("gifts", "Gift ideas", "gift", "🎁", ListType.GIFT, "#FF2D55", listOf("gift", "gifts", "present", "presents")),
                ListKind("wishlist", "Wish list", "star", "⭐️", ListType.GIFT, "#FFCC00", listOf("wish list", "wishlist", "wants")),
                ListKind(
                    "event",
                    "Event",
                    "calendar",
                    "📅",
                    ListType.TODO,
                    "#5856D6",
                    listOf("event", "conference", "meeting", "concert", "festival"),
                ),
                ListKind("packing", "Packing", "suitcase", "🧳", ListType.PACKING, "#5856D6", listOf("packing", "pack")),
                ListKind("travel", "Travel", "airplane", "✈️", ListType.PACKING, "#007AFF", listOf("trip", "travel", "flight", "abroad")),
                ListKind(
                    "holiday",
                    "Holiday",
                    "beach.umbrella",
                    "🏖️",
                    ListType.PACKING,
                    "#FF9500",
                    listOf("holiday", "vacation", "beach", "getaway"),
                ),
                ListKind("camping", "Camping", "tent", "🏕️", ListType.PACKING, "#34C759", listOf("camping", "camp", "hike", "hiking")),
                // A trip (holiday plan M5; ViewsComponentsListKinds.swift:72-75): created with the itinerary layout. `general`
                // keeps shopping, packing suggestions and purchase history off. Older builds see a General list.
                ListKind(
                    "trip",
                    "Trip",
                    "signpost.right.and.left",
                    "🧭",
                    ListType.GENERAL,
                    "#2DD4BF",
                    listOf("itinerary", "road trip", "city break", "interrail", "tour"),
                ),
                ListKind(
                    "moving",
                    "Moving house",
                    "shippingbox",
                    "📦",
                    ListType.TODO,
                    "#FF9500",
                    listOf("moving", "move house", "removals", "new house", "new flat"),
                ),
                ListKind("home", "Home", "house", "🏠", ListType.TODO, "#007AFF", listOf("home", "house", "flat", "apartment")),
                ListKind(
                    "diy",
                    "DIY",
                    "hammer",
                    "🔨",
                    ListType.TODO,
                    "#636366",
                    listOf("diy", "renovation", "repairs", "decorating", "fix"),
                ),
                ListKind(
                    "cleaning",
                    "Cleaning",
                    "bubbles.and.sparkles",
                    "🧹",
                    ListType.TODO,
                    "#2DD4BF",
                    listOf("cleaning", "clean", "chores", "housework", "laundry"),
                ),
                ListKind("garden", "Garden", "leaf", "🌿", ListType.TODO, "#34C759", listOf("garden", "gardening", "plants", "allotment")),
                ListKind(
                    "pets",
                    "Pets",
                    "pawprint",
                    "🐾",
                    ListType.GENERAL,
                    "#FF9500",
                    listOf("pet", "pets", "dog", "cat", "puppy", "kitten", "vet"),
                ),
                ListKind(
                    "meals",
                    "Meal plan",
                    "fork.knife",
                    "🍽️",
                    ListType.GROCERY,
                    "#FF6B6B",
                    listOf("meal", "meals", "recipes", "cooking", "menu", "lunches"),
                ),
                ListKind(
                    "health",
                    "Health",
                    "cross.case",
                    "🏥",
                    ListType.GENERAL,
                    "#FF2D55",
                    listOf("health", "doctor", "medicine", "pharmacy", "prescription", "hospital"),
                ),
                ListKind("fitness", "Fitness", "dumbbell", "💪", ListType.TODO, "#FF6B6B", listOf("gym", "fitness", "workout", "training")),
                ListKind("work", "Work", "briefcase", "💼", ListType.TODO, "#5856D6", listOf("work", "office", "project", "client")),
                ListKind(
                    "school",
                    "School",
                    "graduationcap",
                    "🎓",
                    ListType.TODO,
                    "#007AFF",
                    listOf("school", "uni", "university", "study", "exam", "exams", "homework"),
                ),
                ListKind("reading", "Reading", "books.vertical", "📚", ListType.GENERAL, "#AF52DE", listOf("books", "reading", "to read")),
                ListKind(
                    "watch",
                    "Watch list",
                    "film",
                    "🎬",
                    ListType.GENERAL,
                    "#636366",
                    listOf("watch list", "watchlist", "movies", "films", "tv", "series", "netflix"),
                ),
                ListKind("car", "Car", "car", "🚗", ListType.TODO, "#007AFF", listOf("car", "mot", "garage")),
                ListKind(
                    "money",
                    "Money",
                    "banknote",
                    "💰",
                    ListType.GENERAL,
                    "#34C759",
                    listOf("budget", "money", "bills", "savings", "finance"),
                ),
                ListKind("general", "General", "list.bullet.clipboard", "📝", ListType.GENERAL, "#636366", listOf()),
            )

        private val byEmoji: Map<String, ListKind> =
            all.fold(LinkedHashMap()) { map, kind -> map.apply { putIfAbsent(ListIcon.normalized(kind.emoji), kind) } }

        // Longest phrase first so "dinner party" beats "party"; the sort is stable, like Swift's.
        private val byKeyword: List<Pair<String, ListKind>> =
            all.flatMap { kind -> kind.keywords.map { it.replace('-', ' ') to kind } }.sortedByDescending { it.first.length }

        /** The kind a list's stored emoji stands for, if it is one. */
        public fun matching(emoji: String): ListKind? = byEmoji[ListIcon.normalized(emoji)]

        /** The kind each list type starts as in the New List sheet. */
        public fun standard(type: ListType): ListKind {
            val id =
                when (type) {
                    ListType.GROCERY -> "groceries"
                    ListType.TODO -> "todo"
                    ListType.PACKING -> "packing"
                    ListType.GIFT -> "gifts"
                    ListType.GENERAL -> "general"
                }
            return all.firstOrNull { it.id == id } ?: all[0]
        }

        /**
         * The kind a list's name suggests ("Sam's wedding" → Wedding), whole words
         * only, longest matching phrase first; null if none.
         */
        public fun suggested(name: String): ListKind? {
            val words = " " + wordsOnly(name.lowercase()) + " "
            return byKeyword.firstOrNull { (keyword, _) -> words.contains(" $keyword ") }?.second
        }

        /** Every grapheme that isn't a letter or number becomes one space, as iOS maps Characters. */
        private fun wordsOnly(text: String): String {
            val clusters = BreakIterator.getCharacterInstance().apply { setText(text) }
            val out = StringBuilder()
            var start = clusters.first()
            var end = clusters.next()
            while (end != BreakIterator.DONE) {
                val first = text.codePointAt(start)
                if (Character.isLetter(first) || isNumber(first)) out.append(text, start, end) else out.append(' ')
                start = end
                end = clusters.next()
            }
            return out.toString()
        }

        // Swift's Character.isNumber includes ½ and Ⅷ, not just decimal digits.
        private fun isNumber(codePoint: Int): Boolean =
            when (Character.getType(codePoint).toByte()) {
                Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
                else -> false
            }
    }
}

/**
 * The icon a list shows: its kind's, else the SF Symbol for its emoji where
 * there's a clear match, else its type's. Lists keep their emoji; only the
 * drawing changes. Port of iOS `ListIcon`.
 */
public object ListIcon {
    public fun symbol(
        emoji: String,
        type: ListType,
    ): String = ListKind.matching(emoji)?.symbol ?: byEmoji[normalized(emoji)] ?: fallback(type)

    public fun fallback(type: ListType): String = ListKind.standard(type).symbol

    /** Emoji compared without variation selectors or joiners (❤️ = ❤). */
    public fun normalized(emoji: String): String =
        emoji
            .codePoints()
            .filter { it != 0xFE0F && it != 0x200D }
            .collect(::StringBuilder, StringBuilder::appendCodePoint, StringBuilder::append)
            .toString()

    /** Other emoji people chose for lists before kinds existed. */
    public val byEmoji: Map<String, String> =
        mapOf(
            "🛒" to "cart",
            "🛍" to "bag",
            "🧺" to "basket",
            "🥦" to "carrot",
            "🥕" to "carrot",
            "🍎" to "carrot",
            "🥬" to "carrot",
            "🧳" to "suitcase",
            "💼" to "briefcase",
            "🎒" to "backpack",
            "✈" to "airplane",
            "🏕" to "tent",
            "⛺" to "tent",
            "🏖" to "beach.umbrella",
            "🌍" to "globe.europe.africa",
            "🗺" to "map",
            "🚗" to "car",
            "🚲" to "bicycle",
            "❤" to "heart",
            "💕" to "heart",
            "💖" to "heart",
            "💗" to "heart",
            "💘" to "heart",
            "😍" to "heart",
            "🥰" to "heart",
            "💍" to "heart",
            "🎁" to "gift",
            "🎉" to "party.popper",
            "🥳" to "party.popper",
            "🎂" to "birthday.cake",
            "🎄" to "tree",
            "🎃" to "sparkles",
            "⭐" to "star",
            "🌟" to "star",
            "✨" to "sparkles",
            "✅" to "checklist",
            "☑" to "checklist",
            "📝" to "list.bullet.clipboard",
            "📋" to "list.bullet.clipboard",
            "🗒" to "note.text",
            "📅" to "calendar",
            "🗓" to "calendar",
            "⏰" to "alarm",
            "🏠" to "house",
            "🏡" to "house",
            "🛋" to "sofa",
            "🛏" to "bed.double",
            "🧹" to "bubbles.and.sparkles",
            "🧼" to "bubbles.and.sparkles",
            "🔧" to "wrench.and.screwdriver",
            "🛠" to "wrench.and.screwdriver",
            "🔨" to "hammer",
            "💡" to "lightbulb",
            "📦" to "shippingbox",
            "🍽" to "fork.knife",
            "🍕" to "fork.knife",
            "🍔" to "fork.knife",
            "🍝" to "fork.knife",
            "🥘" to "fork.knife",
            "🍷" to "wineglass",
            "🍸" to "wineglass",
            "🍺" to "mug",
            "☕" to "cup.and.saucer",
            "🍿" to "popcorn",
            "🐶" to "pawprint",
            "🐱" to "pawprint",
            "🐾" to "pawprint",
            "👶" to "stroller",
            "🍼" to "stroller",
            "🧸" to "teddybear",
            "💊" to "pills",
            "🏥" to "cross.case",
            "🩺" to "stethoscope",
            "💪" to "dumbbell",
            "🏋" to "dumbbell",
            "🏃" to "figure.run",
            "📚" to "books.vertical",
            "📖" to "book",
            "🎓" to "graduationcap",
            "✏" to "pencil",
            "🎨" to "paintpalette",
            "🎮" to "gamecontroller",
            "🎵" to "music.note",
            "🎶" to "music.note",
            "🎬" to "film",
            "🎭" to "theatermasks",
            "🎟" to "ticket",
            "📷" to "camera",
            "💻" to "laptopcomputer",
            "📱" to "iphone",
            "✉" to "envelope",
            "💰" to "banknote",
            "💵" to "banknote",
            "💳" to "creditcard",
            "🏆" to "trophy",
            "🚩" to "flag",
            "🌱" to "leaf",
            "🌿" to "leaf",
            "🌸" to "camera.macro",
            "☀" to "sun.max",
            "❄" to "snowflake",
            "🔥" to "flame",
            "👕" to "tshirt",
            "👗" to "tshirt",
            "👟" to "shoeprints.fill",
            "🧑‍🤝‍🧑" to "person.2",
            "👨‍👩‍👧" to "person.3",
        ).mapKeys { normalized(it.key) }
}
