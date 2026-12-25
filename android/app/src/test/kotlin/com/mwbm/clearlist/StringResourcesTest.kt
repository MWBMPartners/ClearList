package com.mwbm.clearlist

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Comment
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The strings audit (M14b), over every module's `res/values/strings*.xml`:
 * - each string is iOS's text, found in the Swift file its comment cites with a line (`ViewsHomeView.swift:289`),
 *   unless it is one of [ANDROID_ONLY], each with its reason;
 * - format arguments are numbered (`%1$s`), so a translation can reorder them;
 * - no string is a piece meant to be joined to another (a leading or trailing space or separator);
 * - a count iOS doesn't pluralise says so (`tools:ignore="PluralsCandidate"`), and a `<plurals>` has one and other
 *   with the same arguments;
 * - a string with nothing to translate (emoji, digits, the brand alone, a key's shape) is `translatable="false"`,
 *   and only those are.
 */
class StringResourcesTest {
    private val root = File(checkNotNull(System.getProperty("clearlist.androidRoot")))
    private val ios = IosSources.inputDir()

    /**
     * Words whose iPhone screens aren't in ios/ on this branch: each file is compared once its Swift file is (what a list
     * is for, and one thing in several lists, are being written on v2/uni-ios-lists; OWNER REVIEW).
     */
    private val awaited =
        listOf(
            "strings_list_smart.xml" to "Clearlist/ViewsListPurpose.swift",
            "strings_places.xml" to "Clearlist/ViewsItemPlaces.swift",
            "strings_when_where.xml" to "Clearlist/ViewsWhenWhere.swift",
            "strings_calendar.xml" to "Clearlist/ServicesInboxCalendar.swift",
        )

    private val resources: List<StringResource> by lazy {
        root
            .walkTopDown()
            .onEnter { it.name != "build" && !it.name.startsWith(".") }
            .filter { it.isFile && it.parentFile?.name == "values" && it.name.startsWith("strings") && it.extension == "xml" }
            .filter { it.path.contains("/src/main/res/values/") }
            .sortedBy { it.path }
            .flatMap(::read)
            .toList()
    }

    /** The values of the Xcode project's `INFOPLIST_KEY_…` build settings, which Xcode writes into Info.plist at build. */
    private val infoPlistSettings: Set<String> by lazy {
        val project = File(checkNotNull(System.getProperty("clearlist.iosProject")), "project.pbxproj").readText()
        Regex("""INFOPLIST_KEY_\w+ = "((?:[^"\\]|\\.)*)";""").findAll(project).map { it.groupValues[1].replace("\\\"", "\"") }.toSet()
    }

    private val swiftFiles: Map<String, File> by lazy {
        // The app's own files first, so its Info.plist is the one cited (each extension and the Watch app has another).
        listOf("Clearlist", "ClearlistShare", "ClearlistWidget", "ClearlistWatch Watch App")
            .flatMap {
                File(ios, it)
                    .walkTopDown()
                    .filter { file -> file.isFile }
                    .sortedBy { file -> file.path }
                    .toList()
            }.plus(File(ios, "Clearlist.xcodeproj/project.pbxproj"))
            .groupBy { it.name }
            .mapValues { it.value.first() }
    }

    private val swiftTexts = mutableMapOf<String, String>()

    /**
     * A Swift file's code, its comment lines blanked (a string quoted in a comment isn't one the app shows), its
     * `\u{201C}` escapes written out, and its automatic grammar agreement (`^[\(n) item](inflect: true)`) read as the
     * text it inflects (`\(n) item`), whose plural Android's `<plurals>` gives.
     */
    private fun swift(name: String): String? =
        swiftFiles[name]?.let { file ->
            swiftTexts.getOrPut(name) {
                file
                    .readLines()
                    .joinToString("\n") { line -> if (line.trimStart().startsWith("//")) "" else line }
                    .replace(Regex("""\\u\{([0-9A-Fa-f]{1,6})\}""")) { String(Character.toChars(it.groupValues[1].toInt(16))) }
                    .replace(INFLECTED) { it.groupValues[1] }
            }
        }

    @Test
    fun `every module's strings were read`() {
        val modules = resources.map { it.module }.toSet()
        for (module in listOf("app", "core/designsystem", "core/platform", "feature/home", "feature/settings", "widget")) {
            check(module in modules) { "$module's strings weren't found under $root" }
        }
        check(resources.size > 1000) { "only ${resources.size} strings" }
    }

    @Test
    fun `every string is iOS's text, from the Swift file its comment cites`() {
        val problems =
            resources.filter { it.name !in ANDROID_ONLY && !awaitsIos(it) }.mapNotNull { resource ->
                val sources = resource.sources
                when {
                    !cited(resource.comment, resource.sources) ->
                        "${resource.where}: its comment cites no iOS file and line, or names a function that file doesn't declare"
                    sources.isEmpty() -> "${resource.where}: its comment names no Swift file"
                    sources.any { swift(it) == null } -> "${resource.where}: ${sources.filter { swift(it) == null }} isn't in ios/"
                    !found(resource, sources) -> "${resource.where}: ${resource.values.first().quoted()} isn't in $sources"
                    else -> null
                }
            }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    /**
     * Ask ClearList's words cite the iPhone files of v2/ask-ios. Until those are in ios/ there's nothing to compare
     * them with; once merged, every one is checked like any other.
     */
    private fun awaitsIos(resource: StringResource): Boolean =
        awaited.any { (xml, swift) -> resource.file.endsWith(xml) && !File(ios, swift).exists() }

    /**
     * A line number, or `File.swift functionName` where that file declares `func functionName`.
     * A name that is not a function in the cited file does not count.
     */
    private fun cited(
        comment: String,
        sources: List<String>,
    ): Boolean {
        if (CITED_LINE.containsMatchIn(comment)) return true
        val function = Regex("""\.swift\s+([A-Za-z_][A-Za-z0-9_]*)""").find(comment)?.groupValues?.get(1) ?: return false
        return sources.any { file ->
            val text = swift(file) ?: return@any false
            Regex("""\bfunc\s+${Regex.escape(function)}\b""").containsMatchIn(text)
        }
    }

    /**
     * The words a screen shows or TalkBack reads come from strings.xml: no Android module sets them in Kotlin. (Text the
     * JVM modules build, as iOS builds it in Swift, is listed in docs/LOCALISATION.md.)
     */
    @Test
    fun `no screen sets its words in Kotlin`() {
        val problems =
            listOf("app", "widget", "core/designsystem", "core/platform")
                .plus(File(root, "feature").listFiles().orEmpty().map { "feature/${it.name}" })
                .map { File(root, "$it/src/main/kotlin") }
                .filter { it.isDirectory }
                .flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" }.toList() }
                .flatMap { file ->
                    val code = withoutComments(file.readText())
                    WORDS_IN_KOTLIN
                        .findAll(code)
                        .mapNotNull { match ->
                            val text = match.groupValues[1].replace(Regex("""\$\{[^}]*\}|\$\w+"""), "")
                            if (text.none { it.isLetter() }) {
                                null
                            } else {
                                "${file.relativeTo(
                                    root,
                                ).path}:${code.substring(0, match.range.first).count { it == '\n' } + 1}: ${match.value}"
                            }
                        }.toList()
                }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    /**
     * The phone app merges every module's resources into one table, one value per name, so two modules giving a name
     * different words show one module's words on the other's screen (the share target read "Share List" for "Add to
     * Clearlist", Analytics' Store Comparison "Store Locations"). The Wear OS app ships as an APK of its own.
     */
    @Test
    fun `no two modules give one name different words`() {
        val problems =
            resources
                .filter { it.module != "wear" }
                .groupBy { it.kind to it.name }
                .filterValues { same -> same.map { it.values }.distinct().size > 1 }
                .map { (key, same) -> "${key.second}: " + same.joinToString(" / ") { "${it.module} ${it.values.first().quoted()}" } }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    @Test
    fun `the Android-only strings are all the app's`() {
        val names = resources.map { it.name }.toSet()
        assertEquals(emptySet<String>(), ANDROID_ONLY.keys - names)
    }

    @Test
    fun `format arguments are numbered`() {
        val problems =
            resources.flatMap { resource ->
                resource.values.flatMap { value ->
                    FORMAT
                        .findAll(value)
                        .filter { it.groupValues[1].isEmpty() }
                        .map { "${resource.where}: ${it.value} in ${value.quoted()}" }
                        .toList()
                }
            }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    @Test
    fun `no string is a piece to be joined to another`() {
        val problems =
            resources.filter { it.name !in SET_BESIDE_ANOTHER }.flatMap { resource ->
                resource.values
                    .filter { value ->
                        value.length > 1 &&
                            (value.first().isWhitespace() || value.last().isWhitespace() || value.startsWith("·") || value.startsWith(","))
                    }.map { "${resource.where}: ${it.quoted()}" }
            }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    @Test
    fun `a count is pluralised, or marked as one iOS doesn't pluralise`() {
        val problems =
            resources.filter { it.kind == "string" && "PluralsCandidate" !in it.ignore }.mapNotNull { resource ->
                val value = resource.values.single()
                COUNT_BEFORE_WORD.find(value)?.let { "${resource.where}: ${value.quoted()} counts \"${it.value}\"" }
            }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    @Test
    fun `plurals have one and other, with the same arguments`() {
        val problems =
            resources.filter { it.kind == "plurals" }.mapNotNull { resource ->
                val forms = resource.quantities
                val arguments = forms.values.map { value -> FORMAT.findAll(value).map { it.value }.toSortedSet() }.toSet()
                when {
                    forms.keys != setOf("one", "other") -> "${resource.where}: quantities ${forms.keys}"
                    arguments.size != 1 -> "${resource.where}: arguments differ: $arguments"
                    else -> null
                }
            }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    @Test
    fun `strings with nothing to translate are marked untranslatable, and only those`() {
        val problems =
            resources.mapNotNull { resource ->
                val nothing = resource.values.all { it.nothingToTranslate() || it in BRAND } || resource.name in UNTRANSLATABLE
                when {
                    nothing && resource.translatable -> "${resource.where}: ${resource.values.first().quoted()} has nothing to translate"
                    !nothing && !resource.translatable -> "${resource.where}: ${resource.values.first().quoted()} is marked untranslatable"
                    else -> null
                }
            }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    private fun found(
        resource: StringResource,
        sources: List<String>,
    ): Boolean {
        ASSEMBLED[resource.name]?.let { swiftText -> return sources.any { swift(it)!!.contains(swiftText) } }

        // A Swift string literal, or an Info.plist `<string>` (the permission prompts' words), which Xcode may keep as the
        // target's `INFOPLIST_KEY_…` build settings instead.
        fun inSources(value: String) =
            sources.any { source ->
                if (source.endsWith(
                        ".plist",
                    )
                ) {
                    swift(source)!!.contains(">$value<") || infoPlistSettings.contains(value)
                } else {
                    swiftLiteral(value).containsMatchIn(swift(source)!!)
                }
            }
        return when (resource.kind) {
            "string-array" -> resource.values.all(::inSources)
            "plurals" -> resource.values.any(::inSources) || pluralFound(resource, sources)
            else -> inSources(resource.values.single())
        }
    }

    /** A `<plurals>` whose forms iOS writes as one, the count's ending chosen inline (`item\(n == 1 ? "" : "s")`). */
    private fun pluralFound(
        resource: StringResource,
        sources: List<String>,
    ): Boolean {
        val one = resource.quantities["one"] ?: return false
        val other = resource.quantities["other"] ?: return false
        val prefix = one.commonPrefixWith(other)
        val suffix = one.removePrefix(prefix).commonSuffixWith(other.removePrefix(prefix))
        val pattern = Regex(QUOTE + swiftPattern(prefix).pattern + "[^\\n]{0,160}?" + swiftPattern(suffix).pattern + QUOTE)
        if (sources.any { pattern.containsMatchIn(swift(it)!!) }) return true
        // Or the noun chosen whole: `"\(n) \(n == 1 ? "item" : "items")"`.
        val before = prefix.substring(0, prefix.lastIndexOf(' ') + 1)
        val rest = one.removePrefix(before).commonSuffixWith(other.removePrefix(before))
        val after = rest.substring(rest.indexOfFirst { !it.isLetter() }.let { if (it < 0) rest.length else it })
        val singular = one.removePrefix(before).removeSuffix(after)
        val plural = other.removePrefix(before).removeSuffix(after)
        if (' ' in singular || ' ' in plural) return false
        val ternary =
            Regex(
                QUOTE + swiftPattern(before).pattern + """\\\([^\n]*?"""" + Regex.escape(singular) + """"\s*:\s*"""" +
                    Regex.escape(plural) + """"\)""" + swiftPattern(after).pattern + QUOTE,
            )
        return sources.any { ternary.containsMatchIn(swift(it)!!) }
    }

    private fun read(file: File): Sequence<StringResource> {
        val document =
            DocumentBuilderFactory
                .newInstance()
                .apply { isNamespaceAware = true }
                .newDocumentBuilder()
                .parse(file)
        val module = file.relativeTo(root).path.substringBefore("/src/main/")
        // The comment over a group of strings, and the Swift file the last comment naming one was about, its first
        // (for a `:308` in a comment after it).
        var comment = ""
        var lastFile: String? = null
        var sources = emptyList<String>()
        val out = mutableListOf<StringResource>()
        val nodes = document.documentElement.childNodes
        for (index in 0 until nodes.length) {
            val node = nodes.item(index)
            if (node is Comment) {
                comment = node.nodeValue
                val named = SOURCE_FILE.findAll(comment).map { it.value }.toList()
                sources = named.ifEmpty { listOfNotNull(lastFile.takeIf { CITED_LINE.containsMatchIn(comment) }) }
                named.firstOrNull()?.let { lastFile = it }
                continue
            }
            if (node !is Element || node.tagName !in setOf("string", "plurals", "string-array")) continue
            val quantities =
                if (node.tagName == "plurals") node.items().associate { it.getAttribute("quantity") to android(it) } else emptyMap()
            val values =
                when (node.tagName) {
                    "string" -> listOf(android(node))
                    "plurals" -> quantities.values.toList()
                    else -> node.items().map(::android)
                }
            out +=
                StringResource(
                    module = module,
                    file = file.relativeTo(root).path,
                    name = node.getAttribute("name"),
                    kind = node.tagName,
                    values = values,
                    quantities = quantities,
                    comment = comment,
                    sources = sources,
                    translatable = node.getAttribute("translatable") != "false",
                    ignore = node.getAttributeNS(TOOLS, "ignore"),
                )
        }
        return out.asSequence()
    }

    private fun Element.items(): List<Element> {
        val children = childNodes
        return (0 until children.length).map(children::item).filterIsInstance<Element>().filter { it.tagName == "item" }
    }

    data class StringResource(
        val module: String,
        val file: String,
        val name: String,
        val kind: String,
        val values: List<String>,
        val quantities: Map<String, String>,
        val comment: String,
        val sources: List<String>,
        val translatable: Boolean,
        val ignore: String,
    ) {
        val where: String get() = "$file $name"
    }

    private companion object {
        const val TOOLS = "http://schemas.android.com/tools"

        /** Foundation's automatic grammar agreement in a Swift string: group 1 is the text it inflects. */
        val INFLECTED = Regex("""\^\[([^\]\n]*)\]\(inflect: true\)""")

        /** A file of the iOS app a comment cites. */
        val SOURCE_FILE = Regex("""[A-Za-z][\w+-]*\.(?:swift|plist|pbxproj)""")

        /** A cited line: `ViewsHomeView.swift:289`, or `:308` after a file named earlier. */
        val CITED_LINE = Regex("""(?:\.(?:swift|plist|pbxproj)|\s|\(|,):\d+""")

        /** An Android format specifier; group 1 is its position (`1$`), empty when it isn't numbered. */
        val FORMAT = Regex("""%(\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[sdfxXc]""")

        /** A literal given as a text to show or a label for TalkBack: group 1 is its text. */
        val WORDS_IN_KOTLIN =
            Regex(
                """(?:\b(?:BasicText|Text)\(\s*(?:text\s*=\s*)?|""" +
                    """\b(?:contentDescription|stateDescription|onClickLabel|paneTitle)\s*=\s*|""" +
                    """\bCustomAccessibilityAction\(\s*(?:label\s*=\s*)?)"((?:[^"\\\n]|\\.)*)"""",
            )

        /** A number followed by a word: "%1$d items", which lint's PluralsCandidate looks for too. */
        val COUNT_BEFORE_WORD = Regex("""%\d+\${'$'}d\s+\p{L}+""")

        /**
         * Texts iOS sets as views of their own beside another, the gap or separator in the text (not strings joined to
         * another): Ledger's "Suggested: " before its suggestion links (ViewsComponentsQuickAddChips.swift:49), and
         * Analytics' "· Tesco" and "· Every 7 days" after a name (ViewsAnalyticsView.swift:1031, :1478), and an item row's
         * due date and note beside who's getting it (ViewsComponentsItemRow.swift:193, :207).
         */
        val SET_BESIDE_ANOTHER =
            setOf(
                "chips_suggested",
                "household_store",
                "frequency_every",
                "item_due_beside_person",
                "item_note_beside_due",
                // Bills: VoiceOver's value for a line adds what is unclaimed after who has what (UtilitiesBillText.swift:397).
                "bill_line_value_unclaimed",
                // Import Booking: the row's spoken label adds ", already in the trip" after the rest (ServicesBookingImportService.swift:839).
                "booking_duplicate_label",
                // The same, for the badge only drawn (ServicesBookingImportService.swift:840, M9b T8).
                "booking_zone_guessed_label",
                // And ", near Cape Town: check the stop" for a hotel near another stop than its dates (ServicesBookingImportService.swift:843, F8 §2).
                "booking_near_stop_label",
            )

        /**
         * Strings iOS builds rather than writes whole, each with the Swift that builds it, found in the file cited:
         * Android has one string a translation can reorder where iOS joins pieces, and TalkBack's own "Double-tap to"
         * starts what VoiceOver's hints spell out.
         */
        val ASSEMBLED: Map<String, String> =
            mapOf(
                // The folder suggestion's title: iOS puts one list's name, or "N lists", where [what] is.
                "home_suggest_move_one" to "Move \\(what) to \\(suggestion.name)?",
                "home_suggest_move_many" to "Move \\(what) to \\(suggestion.name)?",
                "home_suggest_new_one" to "Put \\(what) in a “\\(suggestion.name)” folder?",
                "home_suggest_new_many" to "Put \\(what) in a “\\(suggestion.name)” folder?",
                "list_unlock_shared" to "Other people's words are on this list too. ",
                // Three parts in Swift, the middle one only where item names are sent; ListAboutSourcesTest joins them.
                "lists_about_notice" to "To suggest the right list, ClearList shares the names of your lists, ",
                "list_unlock_sensitive" to "It looks like it is about health, identity, bank or legal matters. ",
                "purpose_note_seen_everyone" to " Everyone on the list can read it.",
                "lists_about_limit" to " This month's readings are used up. The rest are read later.",
                // The recipe pages. iOS joins the count of recipes and what you can cook, two sentences of the editor's note,
                // and "Remove" with the row's name.
                "recipes_count_ready" to ", \\(ready) you can likely cook now",
                "editor_details_footer" to "People on a shared plan see dietary and allergen notes only if you choose to share them.",
                "editor_remove_ingredient" to "\"Remove \\(label)\"",
                "editor_remove_step" to "\"Remove \\(label)\"",
                "import_text_footer" to "Paste the whole recipe. It's read on this device; nothing is sent. ",
                "import_remove_page" to "\"Remove \\(label)\"",
                "lists_about_paused" to " AI reading is paused. ClearList tries again another day.",
                "lists_about_unavailable" to " Reading isn't available just now.",
                "lists_about_failed" to " Some lists couldn't be read. ClearList tries again another day.",
                "lists_about_edit_spoken" to "\"\\(ListAboutText.ownWords): \\(list.name)\"",
                // iOS adds this after the sentence before it, with the space in the same literal (ServicesListAbout.swift `learned`).
                "lists_about_more" to "\" More to read: \\(waiting).\"",
                // Ask ClearList and dinner words iOS builds from a table of labels, a ternary or two pieces (UtilitiesAskCards.swift:287-292,
                // ServicesAskBooking.swift:40-83, ViewsDinnerReview.swift:205-246). "ClearList" is what Android's settings call the app.
                "ask_dinner_on" to "On \\(AskDays.day(day, locale: locale))",
                "ask_dinner_on_at" to " at \\(AskDays.time(",
                // iOS writes the bullet in the same literal (ViewsAskSheet.swift:196); Android puts ask_bullet round it.
                "ask_earlier" to "• Your earlier question: “\\(earlier)”",
                "ask_dinner_menu" to "(\"Menu\", \"menu\")",
                "ask_dinner_shopping" to "(\"Shopping\", \"shopping\")",
                "ask_dinner_preparation" to "(\"Preparation\", \"preparation\")",
                "ask_booking_others_see" to "\"Others on \\(to.name) will see it\"",
                "ask_booking_others_see_with" to "\", with its \\(",
                "ask_booking_to" to "\", to \\(trip.name)\"",
                "ask_booking_shared" to "\" (shared)\"",
                "ask_booking_moved_no_day" to "\". Its date isn't one of the trip's days, so it has no day there\"",
                // Android needs one permission to dictate where iOS needs two.
                "ask_dictate_denied" to "\"To dictate, allow Microphone and Speech Recognition for ClearList in Settings.\"",
                "dinner_unpriced" to "\"item has\" : \"items have\"",
                "dinner_remove_dish" to "\"Remove this \\(what)\"",
                "dinner_remove_item" to "\"Remove this \\(what)\"",
                "dinner_remove_step" to "\"Remove this \\(what)\"",
                // Joined to what the notice says (ViewsInboxFiledNotice.swift:62).
                "inbox_filed_undo_available" to ". Undo is available.",
                // The watch puts "Cooking · " before the phone's "Step 3 of 8" (WatchHomeView.swift:119), and "this iPhone"
                // is "this phone" (AppIntentsShowTodayIntent.swift:42).
                "watch_cooking" to "Cooking · \\(cooking.position)",
                "shortcut_gone" to "That list isn't on this iPhone any more.",
                "list_private_footer" to
                    "A private list's name and items are left out when the AI suggests a list. " +
                    "It still gets suggestions from what you file there, worked out on this iPhone.",
                // iOS joins the estimate's two sentences, broken mid-sentence, with +, and lists the names inside the interpolation.
                "kitchen_about" to "PageNote(\"About \\(",
                "kitchen_estimate_detail" to "price on your receipts, one of each as last paid. Oldest price from ",
                "kitchen_uses" to "Uses more of the \\(shared.formatted",
                // Cooking writes these around a count, a list of names or two pieces of equipment (UtilitiesCookSession.swift:470,
                // ViewsCookingEntry.swift:340, ViewsCookingScreen.swift:366).
                "cooking_sharing_one" to "steps need the \\(name) and there",
                "cooking_sharing_many" to "steps need the \\(name) and there",
                "cooking_cooks" to "\"Cooking: \" + cooks",
                // A timer strip read aloud: its step's name, paused or not, and the time left.
                "cooking_strip" to "\"\\(row.name), \\(row.now.status == .paused",
                "cooking_strip_paused" to "\"\\(row.name), \\(row.now.status == .paused",
                "cooking_and" to "joined(separator: \" and \")",
                // The trip hub: iOS builds these counts from a word pair (UtilitiesTripHubText.swift:226-270).
                "trip_copy_plans" to "\"plan\", \"plans\"",
                "trip_copy_ideas" to "\"idea\", \"ideas\"",
                "trip_copy_list_items" to "\"list item\", \"list items\"",
                "trip_copy_notes" to "\"note\", \"notes\"",
                "trip_copy_budgets" to "\"budget\", \"budgets\"",
                "trip_copy_reminders" to "\"reminder\", \"reminders\"",
                "trip_copy_lists" to "\"list\", \"lists\"",
                "trip_copy_references_count" to "\"booking reference\", \"booking references\"",
                "trip_copy_prices" to "\"price\", \"prices\"",
                "trip_copy_photos" to "\"photo\", \"photos\"",
                "trip_copy_votes" to "\"vote\", \"votes\"",
                "trip_copy_assignments" to "\"assignment\", \"assignments\"",
                "trip_copy_ticks" to "\"tick\", \"ticks\"",
                "trip_copy_links" to "\"link\", \"links\"",
                "trip_copy_people" to "\"person\", \"people\"",
                "trip_copy_bills" to "\"bill\", \"bills\"",
                // A cancel-by names its zone in brackets, and says when it was assumed (UtilitiesTripHubText.swift:34).
                "trip_hub_zone" to "(\\(zoneName(stored.by.zone))",
                "trip_hub_zone_assumed" to "\", assumed\"",
                // The home card words a cancel-by as the trip hub does (UtilitiesTripHubText.swift:35-40).
                "dashboard_cancel_zone" to "\\(moment) \\(zone)",
                "dashboard_cancel_zone_assumed" to "\", assumed\"",
                "dashboard_cancel_one_day" to "\\(mention.daysLeft == 1 ? \"1 day\"",
                "dashboard_cancel_days" to "\"\\(mention.daysLeft) days\") left",
                // The pantry joins what was noted to the day, and the words start with a capital under a name (UtilitiesPantry.swift:80-94).
                "pantry_noted_first" to "noted.prefix(1).uppercased() + noted.dropFirst()",
                "pantry_noted_first_old" to "noted.prefix(1).uppercased() + noted.dropFirst()",
                "pantry_may_have" to "\"You may have this: \" +",
                // A step's order names one step or a list of them (UtilitiesStepOrder.swift:145-150).
                "step_starts_one" to "\"Starts after step\\(numbers.count > 1 ? \"s\" : \"\") \\(list(numbers))\"",
                "step_starts_many" to "\"Starts after step\\(numbers.count > 1 ? \"s\" : \"\") \\(list(numbers))\"",
                "step_also_one" to "\"Also wait for step\\(numbers.count > 1 ? \"s\" : \"\") \\(list(numbers))\"",
                "step_also_many" to "\"Also wait for step\\(numbers.count > 1 ? \"s\" : \"\") \\(list(numbers))\"",
                // A project's page joins these to the count or words before them (ViewsProjectPage.swift:82, :201, :339;
                // ViewsListDetailView.swift:672).
                "project_progress_waiting" to "\" · \\(progress.waiting) waiting for approval\"",
                "project_person_overdue" to "\" · \\(person.overdue) overdue\"",
                "project_link_device_only" to "\" · on this device only\"",
                "project_clear_collected" to "\" This is a project: they also leave its progress.\"",
                // The Today widget's summary joins its parts with " · " (TodayWidget.swift:104).
                "widget_today_summary" to "joined(separator: \" · \")",
                // The Chores row's screen-reader label ends with the waiting count (ChoresWidget.swift:428).
                "widget_chores_waiting" to "\\(waiting) waiting for approval",
                // The not-admin notice names the list, or "this list" (AppIntentsApproveTicksIntent.swift:76).
                "widget_notice_not_admin" to "\"You can't approve ticks on \\(list ?? \"this list\") any more.\"",
                "widget_this_list" to "list ?? \"this list\"",
                // A-04: Delete Smart Inbox Data's message is iOS's word for word but for "this iPhone" (ViewsInboxSettingsSection.swift:31).
                "inbox_settings_delete_message" to
                    "on our servers and on this iPhone: what you sent, what ClearList read, proposals and learned rules. " +
                    "Records already filed into your lists and trips stay. This can't be undone.",
                // Bills: TalkBack's "Double-tap to" starts the hint (ViewsComponentsBillLineRow.swift:75), and the summary text's
                // pieces are joined as iOS joins them (UtilitiesBillText.swift:200-205).
                "bill_line_hint" to ".accessibilityHint(\"Double-tap to claim one more.\")",
                // M9.9: Who Had What's row hint, after TalkBack's "Double-tap to" (ViewsBillEditorView.swift:346).
                "bill_assign_hint" to ".accessibilityHint(\"Double-tap to choose who had it.\")",
                // M8: a Settle Up row's hint, after TalkBack's "Double-tap to" (ViewsBalancesView.swift:401).
                "balances_row_hint" to "\"Double-tap to settle up.\"",
                // M9.10: iOS appends " <amount> that nobody had stays unclaimed." to Split the Rest's message (UtilitiesBillText.swift:440).
                "bill_split_rest_stays" to "that nobody had stays unclaimed.\"",
                "bill_summary_total_paid_by" to "total += \" · paid by \\(names.name(payer))\"",
                "bill_summary_put_in" to "row += \" (put in \\(money(cash, currency, locale)))\"",
                // TalkBack's "Double-tap to" starts the hint (ViewsComponentsItemRow.swift:389).
                "checkbox_action_collect" to "\"Double-tap to collect\"",
                "checkbox_action_uncollect" to "\"Double-tap to uncollect\"",
                // VoiceOver's hints, worded to follow TalkBack's "Double-tap to" (M14a).
                "archive_row_hint" to ".accessibilityHint(\"Shows the list's items\")",
                // Answers from the receipts: iOS puts them together from these pieces.
                "ask_receipts_none" to "\"No receipts\\(about)\"",
                "ask_receipts_spent" to "\"\\(total.asCurrency) spent\\(about)\"",
                "ask_receipts_bought" to "\"Bought\\(about)\"",
                "ask_receipts_at" to "\" at \\(quoted(question.store))\"",
                "ask_receipts_on" to "? \"on\" : \"for\"",
                "ask_receipts_for" to "? \"on\" : \"for\"",
                "ask_receipts_when" to "\" \\(${'$'}0.words)\"",
                "ask_receipts_paid" to "(\"Paid with\", receipt.paymentMethod)",
                "ask_receipts_address" to "(\"Address\", receipt.storeAddress)",
                "ask_receipts_notes" to "(\"Notes\", receipt.notes)",
                // A receipt's card as one line (FL2-S7): iOS interpolates the verified tail, TalkBack takes it whole.
                "receipt_spoken" to
                    "\\(receipt.storeName), \\(receipt.receiptDate.formatted(date: .long, time: .omitted)), \\(items(receipt)), " +
                    "\\(receipt.total.asCurrency)",
                "receipt_spoken_verified" to "\\(receipt.isFullyVerified ? \", verified\" : \"\")",
                "receipt_shows_hint" to ".accessibilityHint(\"Shows the receipt\")",
                "event_card_hint" to ".accessibilityHint(\"Shows the event details\")",
                "event_place_hint" to ".accessibilityHint(\"Changes the place\")",
                "weather_day_hint" to ".accessibilityHint(\"Shows the day's weather\")",
                // Import Booking's row label: the range's second time is itself an interpolation (ServicesBookingImportService.swift:820).
                "booking_time_range" to "\"\\(from) to \\(TripText.time(",
                // F8 §2: iOS appends the near stop to the row's spoken label (ServicesBookingImportService.swift:843); Android has one
                // string around the label.
                "booking_near_stop_label" to "text += \", near \\(nearStop): check the stop\"",
                // The import's toast: iOS inflects the count alone and puts the trip's name around it, outside the Markdown
                // (ServicesBookingImportService.swift:288-289).
                "booking_added" to "\"Added \\(plans) to \\(trip)\"",
                // Save Receipt's check-off message: the count inflected alone, the list's name outside the Markdown
                // (ViewsReceiptReviewView.swift:130-131).
                "review_check_off_message" to "\"Found \\(found) in \\(checkOffListName).\"",
                // Trips (ViewsTripOverviewView.swift, ViewsStopAgendaView.swift): hints worded to follow TalkBack's "Double-tap to".
                "stop_card_hint" to ".accessibilityHint(\"Opens the stop\")",
                "day_chip_hint" to ".accessibilityHint(\"Shows the day\")",
                "stop_chip_ideas_hint" to "hint: \"Shows the ideas\"",
                "stop_chip_all_hint" to "hint: \"Shows the full itinerary\"",
                "trip_today_hint" to ".accessibilityHint(\"Opens today's stop\")",
                "stay_confirm_hint" to ".accessibilityHint(\"Confirms the suggested stop\")",
                // F8 §4: Undo after a stop is confirmed (ViewsStopDetailsSheet.swift:291).
                "stay_undo_hint" to ".accessibilityHint(\"Makes the stop a suggestion again\")",
                // New List's trip rows (F2 §1.1, F5 §1; ViewsNewListSheet.swift:193-249): hints worded to follow TalkBack's
                // "Double-tap to".
                "new_trip_place_hint" to ".accessibilityHint(\"Finds the trip's place\")",
                "new_trip_dates_hide" to "\"Hides the calendar\"",
                "new_trip_dates_show" to "\"Shows the calendar\"",
                "new_trip_add_another_place_hint" to ".accessibilityHint(\"Adds a stop to the trip\")",
                "new_trip_change_place_hint" to ".accessibilityHint(\"Changes the place\")",
                "new_trip_days_hint" to "\"Changes the place's days\"",
                // The percentage is its own string (weather_rain_percent), as "%% " would read as a format flag.
                "weather_rain_chance" to "\"\\(day.precipChance)% chance of rain\"",
                "weather_temperatures" to
                    "\"\\(TemperatureText.degrees(day.highC, fahrenheit: fahrenheit)) / \\(TemperatureText.degrees(day.lowC, fahrenheit: fahrenheit))\"",
                "item_link_preview_hint" to ".accessibilityHint(\"Opens the page\")",
                // M9e: iOS joins the starting price's line from its pieces (UtilitiesLinkPrice.swift:170); Android has one string.
                "item_link_price_when_added" to
                    "\"Price when added: \\(MinorUnits.text(was.amountMinor, code: was.currency, locale: locale)) on \"",
                // M9e: the amount is the line's own part (UtilitiesLinkPrice.swift:207).
                "item_link_price_was" to "when added on \\(date(\$0.at, locale: locale, timeZone: timeZone)).\"",
                "header_share_hint" to ".accessibilityHint(\"Manage who it's shared with\")",
                "assign_hint" to ".accessibilityHint(\"Choose who's getting it\")",
                // Home's headers, each count's noun worded inline (ViewsHomeView.swift:717-759).
                "home_summary" to "\"\\(total.left) \\(total.itemWord) to get across \\(total.lists) \\(total.listWord)\"",
                "home_ledger_summary" to "\"\\(total.itemWord) to get\\nacross \\(total.lists) \\(total.listWord)\"",
                "home_tint_summary" to "\"\\(total.left) \\(total.itemWord) left across \\(total.lists) \\(total.listWord)\"",
                "home_items" to "var itemWord: String { left == 1 ? \"item\" : \"items\" }",
                "home_item_word" to "var itemWord: String { left == 1 ? \"item\" : \"items\" }",
                "home_lists" to "var listWord: String { lists == 1 ? \"list\" : \"lists\" }",
                // A Home row's line, iOS's suffixes as parts (ViewsComponentsListCard.swift:245-265).
                "home_row_join" to "\" · \\(yours) yours\"",
                "home_yours" to "\" · \\(yours) yours\"",
                "home_with_member" to "\" · with \\($0)\"",
                "home_shared_part" to "\" · shared\"",
                "home_to_do_count" to "case .todo: return \"to do\"",
                "home_left_count" to "case .general: return \"left\"",
                "home_ledger_shared" to "(isShared ? \"Shared · \" : \"\") + list.updatedAt.relativeFormatted",
                "share_remove_title_unnamed" to "\"Remove \\(memberPendingRemoval?.displayName ?? \"Member\")?\"",
                // An item row's note (ViewsComponentsItemRow.swift:207) and a people chip's spoken label (ViewsListDetailView.swift:2092).
                "item_note" to "(item.dueDate == nil ? \"\" : \"· \") + \"💬 \" + note",
                "item_note_beside_due" to "(item.dueDate == nil ? \"\" : \"· \") + \"💬 \" + note",
                "filter_chip_leader" to "replacingOccurrences(of: \"👑 \", with: \"Leader, \")",
                "filter_chip_stars" to "replacingOccurrences(of: \"⭐️\", with: \"stars \")",
                // The scanners' camera notice, finished with the barcode scanner's purpose (ViewsComponentsScannerCamera.swift:40-42,
                // ViewsBarcodeScannerSheet.swift:78; BarcodeScannerTest reads each in full).
                "barcode_denied_message" to "\"Allow camera access in Settings to \\(purpose).\"",
                "barcode_restricted_message" to "\"Camera access is restricted on this device, so you can't \\(purpose) here.\"",
                "barcode_unavailable_message" to "\"This device has no camera to \\(purpose).\"",
            )

        /** The brand, alone in a string, isn't translated; iOS writes it both ways. */
        val BRAND = setOf("Clearlist", "ClearList")

        /** Other strings with letters that aren't translated: an API key's shape. */
        val UNTRANSLATABLE = setOf("settings_key_placeholder")

        /** The reason every string of `:feature:groups` is here: new copy awaiting the owner's review, with no iOS line to cite yet. */
        private const val ASK_ASSEMBLED_COPY: String =
            "Ask ClearList: iOS's words, built in Swift from ternaries, joins and quoting helpers (the lines strings_ask.xml cites)"
        private const val NEW_GROUPS_COPY: String =
            "New copy for list groups and item rules, OWNER REVIEW (docs/groups/DESIGN.md section 5.6); iOS's screens are built in parallel"

        /**
         * "Code for a Watch" in the share sheet (docs/widgets/DESIGN.md §8.6, W37): new copy awaiting the owner's review, which iOS's
         * twin (P3-I4) words in its own file. The button is hidden while the switch for standalone watches is off (DESIGN §13).
         */
        private const val NEW_WATCH_CODE_COPY: String =
            "New copy for Code for a Watch, OWNER REVIEW (docs/widgets/DESIGN.md section 8.6); hidden while standalone watches are off"

        /** The Wear OS app's new copy (docs/widgets/DESIGN.md §8, §9, W40-W42), OWNER REVIEW: iOS's Watch app has no strings for these yet. */
        private const val NEW_WEAR_COPY: String =
            "New Wear OS copy, OWNER REVIEW (docs/widgets/DESIGN.md section 9); iOS's Watch app has no string for it yet"

        /** The reason the widget's Style row copy is here: new copy awaiting the owner's review (docs/widgets/DESIGN.md §4.8), which iOS words the same in its own edit menu. */
        private const val NEW_WIDGET_STYLE_COPY: String =
            "New copy for the widget Style row and Hide on Lock Screen, OWNER REVIEW (docs/widgets/DESIGN.md section 4.8); iOS words them in its edit menu"

        /**
         * Strings iOS doesn't have, each with its reason: Android's names for Android's own things (its notification
         * channels, Google Assistant where iOS has Siri, Google's sign-in, words iOS's system controls say for
         * themselves), and owner decisions recorded in STATUS.md where they were made.
         */
        val ANDROID_ONLY: Map<String, String> =
            mapOf(
                "reminders_list_footer" to "the iPhone's sentence names the iPhone",
                "purpose_note" to "the iPhone's sentence names the iPhone",
                "purpose_note_shared" to "the iPhone's sentence names the iPhone",
                "filing_footer" to "the iPhone's sentence names the iPhone",
                "filing_remove" to "the iPhone's button to remove a rule is a bin icon",
                "place_search" to "the button that searches the typed name; the iPhone pushes its search page",
                "details_mark_read" to "the iPhone shows no mark for a value read by AI",
                "details_mark_code" to "the iPhone names only a code's link (ViewsItemDetails.swift:154)",
                "details_role_past" to "the iPhone's role picker leaves the past out",
                "details_per" to "the iPhone builds a rate in Swift",
                "details_range" to "the iPhone builds a range in Swift",
                "details_look" to "the label of the look in Android's list of found details",
                "details_concepts" to "the label of the related words in Android's list of found details",
                "details_section" to "the heading of Android's card on the item page",
                "details_open_link" to "TalkBack's action; the iPhone's label carries the address",
                "details_open_map" to "TalkBack's action; the iPhone's label carries the address",
                "details_unit" to "Android's editor has the unit in its own box",
                "details_choose_date" to "Android's date button before a date is chosen",
                "details_invalid" to "the iPhone builds this from its storage error",
                "details_undo" to "Android's card offers Undo in place; the iPhone announces each change",
                "details_add_time" to "Android's time picker button; the iPhone has a Time switch",
                "details_no_time" to "Android's time picker button; the iPhone has a Time switch",
                "item_action_save_to" to "the heading over Android's ranked places",
                "item_action_more" to "Android's row that shows the other places",
                "item_action_dismiss" to "the button on Android's item card",
                "item_action_yours" to "Android says why the line is not ticked",
                "item_action_gone" to "the iPhone's sentence names the iPhone",
                "item_action_view_only" to "Android says it on the card; the iPhone answers it after the tap",
                "item_action_kept_why" to "Android's second line on the Kept for later row",
                "passed_expanded" to "TalkBack's state for the open Passed or Expired section (iOS's section speaks its own)",
                "passed_collapsed" to "TalkBack's state for the folded Passed or Expired section (iOS's section speaks its own)",
                "item_action_edit" to "Android edits a found detail in place",
                "item_action_keep_value" to "Android edits a found detail in place",
                "ask_change_first_day" to ASK_ASSEMBLED_COPY,
                "ask_change_last_day" to ASK_ASSEMBLED_COPY,
                "ask_change_name" to ASK_ASSEMBLED_COPY,
                "ask_change_note" to ASK_ASSEMBLED_COPY,
                "ask_change_place" to ASK_ASSEMBLED_COPY,
                "ask_day_at" to ASK_ASSEMBLED_COPY,
                "ask_days" to ASK_ASSEMBLED_COPY,
                "ask_due" to ASK_ASSEMBLED_COPY,
                "ask_due_row" to ASK_ASSEMBLED_COPY,
                "ask_due_row_when" to ASK_ASSEMBLED_COPY,
                "ask_give_to" to ASK_ASSEMBLED_COPY,
                "ask_kind_group" to ASK_ASSEMBLED_COPY,
                "ask_kind_list" to ASK_ASSEMBLED_COPY,
                "ask_kind_project" to ASK_ASSEMBLED_COPY,
                "ask_kind_recipe" to ASK_ASSEMBLED_COPY,
                "ask_kind_trip" to ASK_ASSEMBLED_COPY,
                "ask_list_and" to ASK_ASSEMBLED_COPY,
                "ask_new_list" to ASK_ASSEMBLED_COPY,
                "ask_new_project" to ASK_ASSEMBLED_COPY,
                "ask_nothing_due" to ASK_ASSEMBLED_COPY,
                "ask_notifications_off_after" to ASK_ASSEMBLED_COPY,
                "ask_on_day" to ASK_ASSEMBLED_COPY,
                "ask_on_day_at" to ASK_ASSEMBLED_COPY,
                "ask_option" to ASK_ASSEMBLED_COPY,
                "ask_option_detail" to ASK_ASSEMBLED_COPY,
                "ask_option_shared" to ASK_ASSEMBLED_COPY,
                "ask_partly_server" to ASK_ASSEMBLED_COPY,
                "ask_quote" to ASK_ASSEMBLED_COPY,
                "ask_quote_in" to ASK_ASSEMBLED_COPY,
                "ask_reminder_for" to ASK_ASSEMBLED_COPY,
                "ask_tick_off_on" to ASK_ASSEMBLED_COPY,
                "ask_tick_off_quoted" to ASK_ASSEMBLED_COPY,
                "ask_ticked" to ASK_ASSEMBLED_COPY,
                "ask_untick_on" to ASK_ASSEMBLED_COPY,
                "ask_untick_quoted" to ASK_ASSEMBLED_COPY,
                "ask_unticked" to ASK_ASSEMBLED_COPY,
                "ask_weeks" to ASK_ASSEMBLED_COPY,
                "ask_weeks_and_days" to ASK_ASSEMBLED_COPY,
                // Choosing where a Smart Inbox item is saved (V2 phase 4; OWNER REVIEW).
                "inbox_dest_calendar" to "the owner's wording is Phone calendar (UtilitiesInboxDestination.swift:220)",
                "inbox_phone_calendar" to "the owner's wording is Phone calendar (ViewsInboxDestination.swift:274)",
                "inbox_dest_place_missing" to "iOS says iPhone (UtilitiesInboxDestination.swift:224)",
                "inbox_dest_and" to "iOS joins the parts with \" and \" (UtilitiesInboxDestination.swift:226)",
                "inbox_save_to" to "iOS builds it from the verb and the place (ViewsInboxDestination.swift:151)",
                "inbox_make_new_trip_to" to "iOS builds it from the verb and the place (ViewsInboxDestination.swift:151)",
                "inbox_finish_here" to "iOS says iPhone (ViewsInboxDestination.swift:382)",
                "inbox_forget_message" to "iOS says iPhone (ViewsInboxAutonomy.swift:44)",
                "inbox_learned_kept" to "iOS says iPhone (ViewsInboxLearned.swift:71)",
                "inbox_no_calendar_app" to "iOS shows its own calendar editor, so it has no such case",
                "plan_copy_to_action" to "iOS builds it from the verb and the stop's name (ViewsPlanCard.swift:404, `ItemMove.verb`)",
                "recipe_fewer" to "TalkBack name of the servings stepper's button, which iOS's Stepper names itself",
                "recipe_more_servings" to "TalkBack name of the servings stepper's button, which iOS's Stepper names itself",
                // List groups, item rules, List Rules and the history (docs/groups/DESIGN.md §5.6): new copy, marked OWNER REVIEW in
                // feature/groups/src/main/res/values/strings.xml, which iOS words the same once its screens are built in parallel.
                "watch_to_approve" to NEW_WEAR_COPY,
                "watch_my_chores" to NEW_WEAR_COPY,
                "watch_next_stop" to NEW_WEAR_COPY,
                "watch_tick_next" to NEW_WEAR_COPY,
                "watch_shop" to NEW_WEAR_COPY,
                "watch_add_item" to NEW_WEAR_COPY,
                "watch_skip" to NEW_WEAR_COPY,
                "watch_approve" to NEW_WEAR_COPY,
                "watch_reject" to NEW_WEAR_COPY,
                "watch_by" to NEW_WEAR_COPY,
                "watch_approvals_title" to NEW_WEAR_COPY,
                "watch_chores_title" to NEW_WEAR_COPY,
                "watch_nothing_to_approve" to NEW_WEAR_COPY,
                "watch_no_chores" to NEW_WEAR_COPY,
                "watch_chores_left" to NEW_WEAR_COPY,
                "watch_left" to NEW_WEAR_COPY,
                "watch_left_caption" to NEW_WEAR_COPY,
                "watch_waiting_for_approval" to NEW_WEAR_COPY,
                "watch_not_tickable" to NEW_WEAR_COPY,
                "watch_queued" to NEW_WEAR_COPY,
                "watch_add_prompt" to NEW_WEAR_COPY,
                "watch_leave_in" to NEW_WEAR_COPY,
                "tile_tick" to NEW_WEAR_COPY,
                "tile_approve" to NEW_WEAR_COPY,
                "tile_to_approve" to NEW_WEAR_COPY,
                "tile_chores_left" to NEW_WEAR_COPY,
                "tile_chores_waiting" to NEW_WEAR_COPY,
                "tile_all_chores_done" to NEW_WEAR_COPY,
                "chores_tile_label" to NEW_WEAR_COPY,
                "chores_tile_description" to NEW_WEAR_COPY,
                "complication_list_ring" to NEW_WEAR_COPY,
                "complication_next_items" to NEW_WEAR_COPY,
                "complication_next_stop" to NEW_WEAR_COPY,
                "complication_count" to NEW_WEAR_COPY,
                "complication_left_text" to NEW_WEAR_COPY,
                "complication_done" to NEW_WEAR_COPY,
                "complication_none" to NEW_WEAR_COPY,
                "standalone_sign_in_title" to NEW_WEAR_COPY,
                "standalone_sign_in_body" to NEW_WEAR_COPY,
                "standalone_sign_in" to NEW_WEAR_COPY,
                "standalone_signing_in" to NEW_WEAR_COPY,
                "standalone_sign_in_failed" to NEW_WEAR_COPY,
                "standalone_sign_out" to NEW_WEAR_COPY,
                "standalone_settings" to NEW_WEAR_COPY,
                "standalone_use_without_phone" to NEW_WEAR_COPY,
                "standalone_join_title" to NEW_WEAR_COPY,
                "standalone_join_hint" to NEW_WEAR_COPY,
                "standalone_join" to NEW_WEAR_COPY,
                "standalone_join_invalid" to NEW_WEAR_COPY,
                "standalone_join_rate_limited" to NEW_WEAR_COPY,
                "standalone_join_off" to NEW_WEAR_COPY,
                "standalone_join_failed" to NEW_WEAR_COPY,
                "widget_style" to NEW_WIDGET_STYLE_COPY,
                "widget_style_description" to NEW_WIDGET_STYLE_COPY,
                "widget_style_footer" to NEW_WIDGET_STYLE_COPY,
                "widget_style_match_app" to NEW_WIDGET_STYLE_COPY,
                "widget_style_material_you" to NEW_WIDGET_STYLE_COPY,
                "widget_style_native" to NEW_WIDGET_STYLE_COPY,
                "widget_style_ledger" to NEW_WIDGET_STYLE_COPY,
                "widget_style_tint" to NEW_WIDGET_STYLE_COPY,
                "widget_style_soft" to NEW_WIDGET_STYLE_COPY,
                "widget_style_compact" to NEW_WIDGET_STYLE_COPY,
                "widget_hide_on_lock_screen" to NEW_WIDGET_STYLE_COPY,
                "share_code_for_watch" to NEW_WATCH_CODE_COPY,
                "share_watch_code_note" to NEW_WATCH_CODE_COPY,
                "share_watch_code_expires" to NEW_WATCH_CODE_COPY,
                "share_watch_code_expired" to NEW_WATCH_CODE_COPY,
                "share_watch_code_new" to NEW_WATCH_CODE_COPY,
                "share_error_watch_code" to NEW_WATCH_CODE_COPY,
                // Widgets P2 (docs/widgets/DESIGN.md W23, W25, §4.8; OWNER REVIEW): Android's own words.
                "widget_today_next_line" to "iOS draws the plan's name and its phase in one row (TodayWidget.swift:274, :277)",
                "widget_chores_approve_item" to
                    "a screen reader's label; iOS builds it from the verb and the item's name (ChoresWidget.swift:305)",
                "widget_hidden" to "what a screen reader hears for names hidden on a lock screen host (iOS: privacySensitive)",
                "tile_add_item" to "Quick Settings tile label, W23 (iOS's Control says Add to List)",
                "tile_start_shopping" to "Quick Settings tile label, W23",
                "tile_open_clearlist" to "the unavailable Quick Settings tile's subtitle, W23",
                "groups_list_count" to NEW_GROUPS_COPY,
                "groups_card_collapse" to NEW_GROUPS_COPY,
                "groups_card_expand" to NEW_GROUPS_COPY,
                "groups_menu_open" to NEW_GROUPS_COPY,
                "groups_menu_rename" to NEW_GROUPS_COPY,
                "groups_menu_share" to NEW_GROUPS_COPY,
                "groups_menu_archive" to NEW_GROUPS_COPY,
                "groups_menu_delete" to NEW_GROUPS_COPY,
                "groups_empty_card" to NEW_GROUPS_COPY,
                "groups_new_title" to NEW_GROUPS_COPY,
                "groups_new_name" to NEW_GROUPS_COPY,
                "groups_new_name_hint" to NEW_GROUPS_COPY,
                "groups_new_emoji" to NEW_GROUPS_COPY,
                "groups_new_accent" to NEW_GROUPS_COPY,
                "groups_new_create" to NEW_GROUPS_COPY,
                "groups_cancel" to NEW_GROUPS_COPY,
                "groups_done" to NEW_GROUPS_COPY,
                "groups_add_lists_title" to NEW_GROUPS_COPY,
                "groups_add_lists_footer" to NEW_GROUPS_COPY,
                "groups_add_lists_empty" to NEW_GROUPS_COPY,
                "groups_add_lists_add" to NEW_GROUPS_COPY,
                "groups_skip" to NEW_GROUPS_COPY,
                "groups_page_lists" to NEW_GROUPS_COPY,
                "groups_page_new_list" to NEW_GROUPS_COPY,
                "groups_page_add_lists" to NEW_GROUPS_COPY,
                "groups_page_people" to NEW_GROUPS_COPY,
                "groups_page_rules" to NEW_GROUPS_COPY,
                "groups_page_share" to NEW_GROUPS_COPY,
                "groups_page_other_items" to NEW_GROUPS_COPY,
                "groups_page_other_items_footer" to NEW_GROUPS_COPY,
                "groups_page_activity" to NEW_GROUPS_COPY,
                "groups_page_remove_list" to NEW_GROUPS_COPY,
                "groups_move_title" to NEW_GROUPS_COPY,
                "groups_move_confirm_visible" to NEW_GROUPS_COPY,
                "groups_move_confirm_owner" to NEW_GROUPS_COPY,
                "groups_move_confirm_remove" to NEW_GROUPS_COPY,
                "groups_move_button" to NEW_GROUPS_COPY,
                "groups_remove_button" to NEW_GROUPS_COPY,
                "groups_delete_title" to NEW_GROUPS_COPY,
                "groups_delete_keep" to NEW_GROUPS_COPY,
                "groups_delete_with_lists" to NEW_GROUPS_COPY,
                "groups_share_choice_title" to NEW_GROUPS_COPY,
                "groups_share_group" to NEW_GROUPS_COPY,
                "groups_share_group_detail" to NEW_GROUPS_COPY,
                "groups_share_list_only" to NEW_GROUPS_COPY,
                "groups_share_list_only_detail" to NEW_GROUPS_COPY,
                "groups_people_through" to NEW_GROUPS_COPY,
                "groups_people_through_plain" to NEW_GROUPS_COPY,
                "groups_people_role_owner" to NEW_GROUPS_COPY,
                "groups_people_role_admin" to NEW_GROUPS_COPY,
                "groups_people_role_editor" to NEW_GROUPS_COPY,
                "groups_people_role_viewer" to NEW_GROUPS_COPY,
                "rules_title" to NEW_GROUPS_COPY,
                "rules_preset_everyday" to NEW_GROUPS_COPY,
                "rules_preset_chores" to NEW_GROUPS_COPY,
                "rules_preset_custom" to NEW_GROUPS_COPY,
                "rules_preset_everyday_detail" to NEW_GROUPS_COPY,
                "rules_preset_chores_detail" to NEW_GROUPS_COPY,
                "rules_preset_custom_detail" to NEW_GROUPS_COPY,
                "rules_members_add" to NEW_GROUPS_COPY,
                "rules_members_tick" to NEW_GROUPS_COPY,
                "rules_tick_approval" to NEW_GROUPS_COPY,
                "rules_members_clear" to NEW_GROUPS_COPY,
                "rules_members_delete_own" to NEW_GROUPS_COPY,
                "rules_toggles_header" to NEW_GROUPS_COPY,
                "rules_toggles_footer" to NEW_GROUPS_COPY,
                "rules_set_by" to NEW_GROUPS_COPY,
                "rules_following_group" to NEW_GROUPS_COPY,
                "rules_customise" to NEW_GROUPS_COPY,
                "rules_reset_to_group" to NEW_GROUPS_COPY,
                "rules_customised" to NEW_GROUPS_COPY,
                "rules_saving" to NEW_GROUPS_COPY,
                "rules_error" to NEW_GROUPS_COPY,
                "rules_presets_header" to NEW_GROUPS_COPY,
                "pending_waiting" to NEW_GROUPS_COPY,
                "pending_waiting_by" to NEW_GROUPS_COPY,
                "pending_banner" to NEW_GROUPS_COPY,
                "pending_review" to NEW_GROUPS_COPY,
                "pending_approve" to NEW_GROUPS_COPY,
                "pending_reject" to NEW_GROUPS_COPY,
                "pending_approve_all" to NEW_GROUPS_COPY,
                "pending_withdraw" to NEW_GROUPS_COPY,
                "pending_sheet_title" to NEW_GROUPS_COPY,
                "pending_sheet_empty" to NEW_GROUPS_COPY,
                "pending_ticked_by" to NEW_GROUPS_COPY,
                "history_title" to NEW_GROUPS_COPY,
                "history_restore" to NEW_GROUPS_COPY,
                "history_empty_action" to NEW_GROUPS_COPY,
                "history_empty_title" to NEW_GROUPS_COPY,
                "history_empty_message" to NEW_GROUPS_COPY,
                "history_footer" to NEW_GROUPS_COPY,
                "history_none" to NEW_GROUPS_COPY,
                "history_added_by" to NEW_GROUPS_COPY,
                "history_ticked_by" to NEW_GROUPS_COPY,
                "history_ticked_by_on" to NEW_GROUPS_COPY,
                "history_removed_by_on" to NEW_GROUPS_COPY,
                "history_cleared_by_on" to NEW_GROUPS_COPY,
                "history_not_added" to NEW_GROUPS_COPY,
                "history_someone" to NEW_GROUPS_COPY,
                "history_restore_error" to NEW_GROUPS_COPY,
                "history_empty_error" to NEW_GROUPS_COPY,
                "rules_only_admins_delete" to NEW_GROUPS_COPY,
                "rules_only_admins_add" to NEW_GROUPS_COPY,
                "rules_only_admins_clear" to NEW_GROUPS_COPY,
                "cleared_toast" to NEW_GROUPS_COPY,
                // The Smart Inbox's original is shown by Quick Look on iOS, which has its own Done and page words.
                // The Smart Inbox's push (CONTRACT 16.6): its words are the server's (inbox-worker/notify.ts), which iOS shows as the system's alert.
                "channel_cooking_now" to "Android notification channel for the step in hand; iOS shows it as a Live Activity",
                "channel_cooking_now_description" to "Android notification channel's description (cooking now)",
                "channel_cooking_timers" to "Android notification channel for cooking timers: iOS has no per-kind notification settings",
                "channel_cooking_timers_description" to "Android notification channel's description (cooking timers)",
                "channel_smart_inbox" to "Android notification channel (A-05): iOS has no per-kind notification settings",
                "channel_smart_inbox_description" to "Android notification channel's description (A-05)",
                "inbox_notify_title" to "The push's title, written by the server (inbox-worker/notify.ts) and shown by APNs on iOS",
                "inbox_notify_body" to
                    "The push's count sentence, written by the server (inbox-worker/notify.ts); Android re-words it so only the count is shown",
                "inbox_notify_body_generic" to "The count sentence when a push carries no readable count (A-05)",
                "push_generic_title" to
                    "The generic alert Google carries for an end-to-end sealed push that won't open (docs/gdpr/PUSH_E2E.md section 5.2); iOS's is the server's",
                "push_generic_body" to "The generic alert's text, the server's own (docs/gdpr/PUSH_E2E.md section 5.2)",
                // Settings ▸ Smart Inbox ▸ Capture Shortcuts (A-04): iOS's steps are the Action Button, Back Tap, Siri and Shortcuts, Control
                // Center and Safari, which Android hasn't. These say what ClearList really has there: the share sheet and the Assistant.
                "inbox_help_intro" to
                    "Capture Shortcuts' own words for Android's ways to save (iOS's are its Action Button, Back Tap and Siri)",
                "inbox_help_share_title" to "Android's share sheet, which is iOS's Share button",
                "inbox_help_share_note" to "Where the share sheet works on Android",
                "inbox_help_share_1" to "The share sheet's steps on Android",
                "inbox_help_share_2" to "The share sheet's steps on Android",
                "inbox_help_share_3" to "The share sheet's steps on Android",
                "inbox_help_pin_title" to "Pinning an app in Android's share sheet, which iOS has no counterpart for",
                "inbox_help_pin_note" to "Where pinning works on Android",
                "inbox_help_pin_1" to "Pinning's steps on Android",
                "inbox_help_pin_2" to "Pinning's steps on Android",
                "inbox_help_assistant_title" to "Google Assistant and Gemini, where iOS has Siri",
                "inbox_help_assistant_note" to "Which assistants the topic covers",
                "inbox_help_assistant_1" to "What ClearList's own Assistant phrases do and don't cover",
                "inbox_help_assistant_2" to "Where to go instead, on Android",
                "inbox_help_footer" to "Capture Shortcuts' footer: what ClearList has no Android counterpart for, said plainly",
                // The digest's time: iOS's compact date picker has its own Cancel and time wheel; Android's dialog needs these two words.
                "inbox_settings_digest_time_title" to "The digest time dialog's title; iOS's compact date picker has none",
                "inbox_settings_digest_time_save" to "The digest time dialog's button; iOS's compact date picker saves as it changes",
                "inbox_original_close" to "Quick Look's own Done button, which Android's viewer needs from the app",
                "inbox_original_page" to "Quick Look's page label, which Android's viewer needs for TalkBack",
                // A combined shop's current list is always in: iOS's row says "Selected" as its value and "Always included" as its
                // hint (ViewsCombineShoppingSheet.swift:222-224), which TalkBack has no hint for, so it says both as the state.
                "start_shopping_always_included" to "iOS's value and hint for the locked row, said together as TalkBack's state",
                // Words iOS's system controls say for themselves, which Android's own controls need from the app.
                // Import Booking's Paste button reads the clipboard; iOS's system PasteButton labels itself (M9b design §1.3).
                "booking_paste" to "The Paste button over the booking text, which iOS's PasteButton labels itself",
                // Import into a Trip: iOS shows the system's own description of why its inbox couldn't be written.
                "share_booking_not_saved" to "iOS's AppGroupInboxError text for an inbox that couldn't be written is the system's own",
                // Android asks before a smart-filing share writes the Smart Inbox outbox. iOS still saves with no prompt.
                "share_inbox_confirm_title" to "Android's confirm title before a smart-filing share writes the Smart Inbox outbox",
                "share_inbox_confirm_count" to "Android's item count on that confirm sheet",
                "share_inbox_confirm_save" to "Android's Save button on that confirm sheet",
                "item_link_paste" to "The Paste button beside the link field, which iOS's PasteButton labels itself for VoiceOver",
                "sheet_grabber" to "A sheet's grabber, which UIKit's grabber labels itself for VoiceOver",
                "sheet_expand" to "TalkBack's action on a sheet's grabber (UIKit's grabber offers its own)",
                "archive_back" to "The back button, which UIKit's navigation bar labels \"Back\" itself",
                "list_back" to "The back button, which UIKit's navigation bar labels \"Back\" itself",
                "bills_back_receipts" to "The back button, which UIKit's navigation bar labels with the screen before it (Receipts)",
                "bill_claim_unit_more" to
                    "TalkBack's custom action for VoiceOver's adjust gesture (accessibilityAdjustableAction), a bill line by whole units",
                "bill_claim_unit_fewer" to
                    "TalkBack's custom action for VoiceOver's adjust gesture (accessibilityAdjustableAction), a bill line by whole units",
                "bill_currency_no_results" to "iOS's ContentUnavailableView.search(text:), whose words are the system's",
                "currency_back" to "The back button, which UIKit's navigation bar labels \"Back\" itself",
                "back" to "The back button, which UIKit's navigation bar labels \"Back\" itself",
                "ai_sheet_back" to "The data preview's back button, which UIKit's navigation bar labels \"Back\" itself (AI trips A3)",
                "currency_close_search" to "iOS 26's search field ends a search with its own button",
                "share_cancel" to "iOS's confirmationDialog adds its own Cancel",
                "stores_delete" to "iOS's onDelete swipe labels itself \"Delete\"",
                "reorder_item" to "UIKit's reorder control reads \"Reorder\" and the row itself",
                "mic_tip_symbol" to "VoiceOver reads the tip's mic from the SF Symbol itself",
                "receipt_share" to "VoiceOver reads ShareLink's symbol itself",
                "settings_name_saved" to "TalkBack's word for the tick after saving the name, a symbol iOS leaves unlabelled",
                "ai_shortcuts_expanded" to "TalkBack's state for an expanded card (iOS's DisclosureGroup speaks its own)",
                "chart_point" to "TalkBack's reading of a chart, where Swift Charts read each mark to VoiceOver themselves",
                "chart_points" to "TalkBack's reading of a chart, where Swift Charts read each mark to VoiceOver themselves",
                "chart_no_points" to "TalkBack's reading of a chart, where Swift Charts read each mark to VoiceOver themselves",
                "credits_library_caption" to "Android's open-source notices in Credits (M12d)",
                "app_name" to "The app's name, ClearList (owner decision 2026-11-06); iOS's product name is Clearlist",
                "channel_reminders" to "Android notification channel (M13e): iOS has no per-kind notification settings",
                "channel_shared_lists" to "Android notification channel (M13e)",
                "channel_shopping" to "Android notification channel (M13e): iOS's Live Activity has none",
                // iOS's `"Leave in "` and `"Starts in "` end in a space (UtilitiesAppGroup.swift:425, :427), which a string can't carry.
                "now_next_leave_in" to "iOS's \"Leave in \" without its trailing space; WidgetSourcesTest pins both words",
                "now_next_starts_in" to "iOS's \"Starts in \" without its trailing space; WidgetSourcesTest pins both words",
                // The Day map's MapLibre map (M9a §3.1): OpenFreeMap's terms ask for its attribution, iOS's MapKit carries Apple's.
                "day_map_attribution" to "OpenFreeMap's requested attribution over the map; iOS's MapKit shows Apple's own",
                "day_map_fallback" to "The note when MapLibre's tiles can't load and the schematic stands in; MapKit has no such state",
                "day_map_description" to "TalkBack's description of the map as a count of stops; iOS's pins carry their own labels",
                "credits_map_data" to "The credit for OpenStreetMap's data and OpenFreeMap's tiles; MapKit's legal link is built in",
                // iOS's words for iCloud, Siri and Apple Shortcuts, worded for Android (each an owner decision where made).
                "settings_sign_out_message" to "Android wording: personal data stays on this device (iOS: \"…and iCloud\")",
                "settings_account_footer" to "Android wording: iOS says \"belong to your device and iCloud\"",
                "settings_resume_deletion_note" to "Android wording: iOS ends \"personal iCloud data remains available\"",
                "settings_receipt_ai_footer" to
                    "Android wording: \"on your phone\", \"stored encrypted on this device\" (iOS: iPhone, Keychain)",
                "settings_ai_adding_items" to "Android wording: Assistant and shortcuts for Siri and Apple Shortcuts",
                "settings_ai_footer_on" to "Android wording: Google Assistant and shortcuts for Siri and Apple Shortcuts",
                "settings_ai_footer_off" to "Android wording: Google Assistant and shortcuts for Siri and Apple Shortcuts",
                "share_redirected" to "Android has no Siri: the share sheet's own notice",
                "ai_shortcuts_open_assistant" to "Android has no Shortcuts app (iOS: \"Open Shortcuts App\"), M12o owner decision",
                "ai_shortcuts_share_data" to "The AI export made on demand (iOS's Shortcuts action returns it), M12o owner decision",
                "ai_meal_step_1" to "AI Meal Planner's steps worded for Android's share sheet (M12o owner decision)",
                "ai_meal_step_3" to "AI Meal Planner's steps worded for Android's share sheet (M12o owner decision)",
                "ai_meal_step_4" to "AI Meal Planner's steps worded for Android's share sheet (M12o owner decision)",
                "ai_meal_step_5" to "AI Meal Planner's steps worded for Android's share sheet (M12o owner decision)",
                "ai_meal_step_6" to "AI Meal Planner's steps worded for Android's share sheet (M12o owner decision)",
                "ai_export_step_2" to "The AI export's steps worded for Android (M12o owner decision)",
                "ai_export_step_3" to "The AI export's steps worded for Android (M12o owner decision)",
                "ai_export_step_5" to "The AI export's steps worded for Android (M12o owner decision)",
                "ai_trip_step_1" to "Google Assistant's phrases (M13c owner decision)",
                "ai_trip_step_2" to "Google Assistant's phrases (M13c owner decision)",
                "ai_trip_step_3" to "Google Assistant's phrases (M13c owner decision)",
                "ai_trip_step_4" to "Google Assistant's phrases (M13c owner decision)",
                "ai_weekly_description" to "Google Assistant's phrases (M13c owner decision)",
                "ai_weekly_step_1" to "Google Assistant's phrases (M13c owner decision)",
                "ai_weekly_step_2" to "Google Assistant's phrases (M13c owner decision)",
                "ai_weekly_step_3" to "Android's launcher shortcut (M13c owner decision)",
                "ai_budget_step_1" to "Google Assistant's phrases (M13c owner decision)",
                "ai_budget_step_2" to "Google Assistant's phrases (M13c owner decision)",
                "stores_alerts_off_message" to "Android wording: Android's \"Allow all the time\" for iOS's \"Always\"",
                "stores_problem_needs_always" to "Android wording: Android's \"Allow all the time\" for iOS's \"Always\"",
                "stores_background_title" to "Google Play's background-location disclosure (M12i owner decision); iOS has none",
                "stores_background_message" to "Google Play's background-location disclosure (M12i owner decision); iOS has none",
                "stores_background_continue" to "Google Play's background-location disclosure (M12i owner decision); iOS has none",
                "stores_background_not_now" to "Google Play's background-location disclosure (M12i owner decision); iOS has none",
                "watch_waiting_for_phone" to "Android wording: \"your phone\" for iOS's \"your iPhone\" (WatchListDetailView.swift:23)",
                "watch_empty" to "Android wording: \"your phone\" for iOS's \"your iPhone\" (WatchHomeView.swift:71)",
                "sheet_collapse" to "TalkBack's action on a sheet's grabber (iOS's sheets collapse by VoiceOver's own escape gesture)",
                "channel_due_items" to "Android notification channel (M13e): iOS has no per-kind notification settings",
                "channel_store_arrival" to "Android notification channel (M13e, M12i)",
                "channel_reminders_description" to "Android notification channel's description (M13e owner decision)",
                "channel_due_items_description" to "Android notification channel's description (M13e owner decision)",
                "channel_shared_lists_description" to "Android notification channel's description (M13e owner decision)",
                "channel_store_arrival_description" to "Android notification channel's description (M13e owner decision)",
                "channel_shopping_description" to "Android notification channel's description (M13e owner decision)",
                "flip_clock_spoken_days" to
                    "The flip clock read aloud with its units spelled out; iOS uses the system's wide duration units",
                "flip_clock_spoken_hours" to
                    "The flip clock read aloud with its units spelled out; iOS uses the system's wide duration units",
                "flip_clock_spoken_minutes" to
                    "The flip clock read aloud with its units spelled out; iOS uses the system's wide duration units",
                "flip_clock_spoken_seconds" to
                    "The flip clock read aloud with its units spelled out; iOS uses the system's wide duration units",
                "channel_event_countdown" to "Android notification channel (M3): iOS's event Live Activity has none",
                "channel_event_countdown_description" to "Android notification channel's description (M3)",
                "channel_trip_now_next" to "Android notification channel (M9a): iOS's Now and next Live Activity has none",
                "channel_trip_now_next_description" to "Android notification channel's description (M9a)",
                "channel_trip_leave" to "Android notification channel (M9a): iOS's leave reminders have none",
                "channel_trip_leave_description" to "Android notification channel's description (M9a)",
                "ai_hint_analytics" to "Google Assistant for iOS's Siri (M12o owner decision)",
                "ai_hint_list" to "Google Assistant for iOS's Siri (M12o owner decision)",
                "auth_sign_in_with_google" to "Google's sign-in button text (its branding guidelines); Android signs in with Google only",
                "delete_account_heading_google" to "Delete Account confirms with Google (M12e): iOS confirms with Apple only",
                "delete_account_body_google" to "Delete Account confirms with Google (M12e), without iOS's iCloud",
                "delete_account_continue_google" to "Google's branding guidelines' button text (M12e)",
                "settings_delete_message_google" to "Delete Account confirms with Google (M12e), without iOS's iCloud",
                "camera_take_picture" to "Android's camera screen is the app's own: iOS's UIImagePickerController's buttons",
                "camera_retake" to "Android's camera screen is the app's own: iOS's UIImagePickerController's buttons",
                "camera_use_photo" to "Android's camera screen is the app's own: iOS's UIImagePickerController's buttons",
                "reorder_up" to "TalkBack's actions for moving a row (VoiceOver drags with its own gestures)",
                "reorder_down" to "TalkBack's actions for moving a row (VoiceOver drags with its own gestures)",
                "currency_clear" to "The search field's clear button, which iOS's searchable draws itself",
                "home_search_clear" to "Home's search field's clear button, which iOS's searchable draws itself",
                "currency_no_results" to "iOS's ContentUnavailableView.search, the system's own words",
                "currency_no_results_hint" to "iOS's ContentUnavailableView.search, the system's own words",
                "ai_shortcuts_collapsed" to "TalkBack's state for a collapsed card (iOS's DisclosureGroup speaks its own)",
                "credits_built_with" to "Android's frameworks in Credits (M12d)",
                "credits_icons" to "Android's icons in Credits (M12d)",
                "credits_ocr" to "Android's text recognition in Credits (M12d)",
                "credits_voice" to "Android's speech recognition in Credits (M12d)",
                "credits_live_updates" to "Android's ongoing notifications in Credits (M12d)",
                "credits_licenses" to "Android's open-source notices in Credits (M12d)",
                "credits_libraries" to "Android's open-source notices in Credits (M12d)",
            )
    }
}

/** A resource's text as Android shows it: surrounding quotes and escapes resolved, unquoted spaces collapsed. */
private fun android(node: Node): String {
    val raw = node.textContent
    val text =
        if (raw.length >= 2 && raw.startsWith('"') && raw.endsWith('"')) {
            raw.substring(1, raw.length - 1)
        } else {
            raw.trim().replace(Regex("\\s+"), " ")
        }
    val out = StringBuilder()
    var index = 0
    while (index < text.length) {
        val char = text[index]
        if (char == '\\' && index + 1 < text.length) {
            when (val next = text[index + 1]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'u' -> {
                    out.append(text.substring(index + 2, index + 6).toInt(16).toChar())
                    index += 4
                }
                else -> out.append(next)
            }
            index += 2
        } else {
            out.append(char)
            index++
        }
    }
    return out.toString()
}

/** [text] as Swift writes it in a string literal: `\"` for a quote, `\n` for a new line, `\(…)` for each argument. */
private fun swiftPattern(text: String): Regex {
    val pattern = StringBuilder()
    var last = 0

    fun literal(part: String) {
        // Runs of plain text are escaped whole, so an emoji's two UTF-16 halves stay one code point.
        val run = StringBuilder()

        fun flush() {
            if (run.isNotEmpty()) pattern.append(Regex.escape(run.toString()))
            run.clear()
        }
        for (char in part) {
            when (char) {
                '"' -> {
                    flush()
                    pattern.append("\\\\?\"")
                }
                '\n' -> {
                    flush()
                    pattern.append("(?:\\\\n|\\n\\s*)")
                }
                else -> run.append(char)
            }
        }
        flush()
    }
    for (match in SWIFT_ARGUMENT.findAll(text)) {
        literal(text.substring(last, match.range.first))
        if (match.value == "%%") literal("%") else pattern.append(INTERPOLATION)
        last = match.range.last + 1
    }
    literal(text.substring(last))
    return Regex(pattern.toString())
}

/** [text] as a whole Swift string literal, from its opening quote to its closing one. */
private fun swiftLiteral(text: String) = Regex(QUOTE + swiftPattern(text).pattern + QUOTE)

/** A quote that opens or closes a Swift string literal (not an escaped `\"` inside one). */
private const val QUOTE = """(?<!\\)""""

private val SWIFT_ARGUMENT = Regex("""%(\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[sdfxXc]|%%""")

/** Swift's string interpolation, with up to two levels of parentheses inside: `\(n)`, `\((total).asCurrency)`. */
private const val INTERPOLATION = """\\\((?:[^()\n]|\((?:[^()\n]|\([^()\n]*\))*\))*\)"""

private fun String.quoted() = "\"" + replace("\n", "\\n") + "\""

/** Kotlin [code] without its comments, lines kept (a string's `//` stays: a comment starts outside one). */
private fun withoutComments(code: String): String {
    val out = StringBuilder()
    var index = 0
    var inString = false
    while (index < code.length) {
        val char = code[index]
        when {
            inString -> {
                out.append(char)
                if (char == '\\' && index + 1 < code.length) {
                    out.append(code[index + 1])
                    index++
                } else if (char == '"') {
                    inString = false
                }
            }
            code.startsWith("//", index) -> {
                while (index < code.length && code[index] != '\n') index++
                continue
            }
            code.startsWith("/*", index) -> {
                val end = code.indexOf("*/", index + 2).let { if (it < 0) code.length else it + 2 }
                out.append(code.substring(index, end).filter { it == '\n' })
                index = end
                continue
            }
            // A character literal, '"' or '\'' among them.
            char == '\'' -> {
                val end = if (code.getOrNull(index + 1) == '\\') code.indexOf('\'', index + 3) else code.indexOf('\'', index + 2)
                val stop = if (end < 0 || end - index > 8) index + 1 else end + 1
                out.append(code, index, stop)
                index = stop
                continue
            }
            else -> {
                if (char == '"') inString = true
                out.append(char)
            }
        }
        index++
    }
    return out.toString()
}

/**
 * Nothing a translation would change: emoji, digits and symbols. Arguments with punctuation ("%1$s · %2$s", "%1$s%%")
 * stay translatable, as a language may order them or set its percent sign apart.
 */
private fun String.nothingToTranslate() = isNotEmpty() && none { it.isLetter() } && !contains('%')
