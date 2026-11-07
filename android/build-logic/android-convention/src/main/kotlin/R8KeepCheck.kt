/**
 * What R8 must leave alone in the release app, checked against what it did (its mapping, seeds and usage). Each rule is a
 * way the app or a library reaches code by name at run time, where a missing keep rule compiles, shrinks and installs
 * cleanly and fails only on a phone:
 * - **kotlinx.serialization**: `serializer()` found by reflection (Navigation's type-safe routes look a route's
 *   serializer up from its class): the `Companion` field, an object's `INSTANCE`, and `serializer` keep their names.
 * - **Room**: `RoomDatabase` finds `<Database>_Impl` by name and makes it with its no-argument constructor.
 * - **WorkManager**: a worker is made from the class name stored in WorkManager's database, which outlives an update,
 *   with its `(Context, WorkerParameters)` constructor.
 * - **Glance**: an `ActionCallback` is made from the class name a placed widget's tap carries, with `<init>()`.
 * - **The manifest**: every class it names (components, and the `meta-data` that Firebase and ML Kit discover their
 *   registrars by) keeps its name.
 * - **Protocol buffers (lite)**: a message's fields are read by name; the DataStore preferences file and Glance's
 *   state are parsed that way.
 *
 * Pure, so it is tested without a build (`R8KeepCheckTest`); [VerifyR8KeepsTask] feeds it R8's input and output.
 */
object R8KeepCheck {
    /** One class of R8's input. Names are binary names with dots (`com.example.Outer$Inner`). */
    data class InputClass(
        val name: String,
        val superName: String?,
        val interfaces: List<String> = emptyList(),
        /** Annotation descriptors, visible and invisible (`Lkotlinx/serialization/Serializable;`). */
        val annotations: Set<String> = emptySet(),
        /** Field name to descriptor. */
        val fields: Map<String, String> = emptyMap(),
        /** Field names that are static. */
        val staticFields: Set<String> = emptySet(),
        /** Method names (constructors as `<init>`) with their descriptors: `serializer()Lkotlinx/serialization/KSerializer;`. */
        val methods: Set<String> = emptySet(),
    )

    /** R8's `mapping.txt`: each class kept in the output under its new name, with its members' new names. */
    class Mapping(
        text: String,
    ) {
        /** Original class name to its name in the app. */
        val classes: Map<String, String>

        /** Original class name to its members' original names and new names (fields and methods together). */
        val members: Map<String, Map<String, String>>

        init {
            val classes = LinkedHashMap<String, String>()
            val members = LinkedHashMap<String, MutableMap<String, String>>()
            var current: MutableMap<String, String>? = null
            for (line in text.lineSequence()) {
                if (line.isBlank() || line.startsWith("#")) continue
                if (!line[0].isWhitespace()) {
                    // `com.example.Foo -> a.b:`; a class R8 removed but still names for retracing maps to its marker.
                    val (from, to) = line.removeSuffix(":").split(" -> ", limit = 2).let { it[0].trim() to it.getOrElse(1) { "" }.trim() }
                    if (to.startsWith(REMOVED_CLASS)) {
                        current = null
                        continue
                    }
                    classes[from] = to
                    current = members.getOrPut(from) { LinkedHashMap() }
                    continue
                }
                val member = line.trim()
                if (member.startsWith("#")) continue
                // `int count -> a`, `1:2:void run():10:11 -> b`, `kotlinx.serialization.KSerializer serializer() -> serializer`
                val arrow = member.lastIndexOf(" -> ")
                if (arrow < 0) continue
                val newName = member.substring(arrow + 4).trim()
                val signature = member.substring(0, arrow).replace(Regex("""^\d+:\d+:"""), "").replace(Regex(""":\d+(:\d+)?$"""), "")
                // The member's own name follows its type; a qualified one (`void com.other.Util.run()`) is a frame
                // inlined from another class, not a member of this one.
                val name = signature.substringBefore('(').substringAfterLast(' ')
                if ('.' !in name) current?.putIfAbsent(name, newName)
            }
            this.classes = classes
            this.members = members
        }

        fun kept(className: String): Boolean = className in classes

        fun keptName(className: String): Boolean = classes[className] == className

        /**
         * The member's name in the app as the mapping gives it, or null when it doesn't: R8 leaves out a member it
         * neither renamed nor retyped, so null means kept as it was or removed; [Usage] tells which.
         */
        fun memberName(
            className: String,
            member: String,
        ): String? = members[className]?.get(member)

        private companion object {
            const val REMOVED_CLASS = "R8\$\$REMOVED\$\$CLASS"
        }
    }

    /**
     * R8's `usage.txt` (`-printusage`): what it removed. A whole class on a line of its own; a kept class's removed
     * members indented under `com.example.Foo:` (`public final int count`, `void run(int)`).
     */
    class Usage(
        text: String,
    ) {
        private val classes = HashSet<String>()
        private val members = HashMap<String, MutableSet<String>>()

        init {
            var current: MutableSet<String>? = null
            for (line in text.lineSequence()) {
                if (line.isBlank()) continue
                if (!line[0].isWhitespace()) {
                    val name = line.trim()
                    current =
                        if (name.endsWith(":")) {
                            members.getOrPut(name.removeSuffix(":")) { HashSet() }
                        } else {
                            classes += name
                            null
                        }
                    continue
                }
                val member = line.trim().substringBefore('(').substringAfterLast(' ').removeSuffix(";")
                current?.add(member)
            }
        }

        fun removedClass(className: String): Boolean = className in classes

        fun removedMember(
            className: String,
            member: String,
        ): Boolean = member in members[className].orEmpty()
    }

    /** R8's `seeds.txt`: the classes and members its keep rules matched (`com.example.Foo`, `com.example.Foo: Foo()`). */
    class Seeds(
        text: String,
    ) {
        val classes: Set<String>

        /** Class name to its kept members as R8 prints them (`Foo()`, `void run()`, `int count`). */
        val members: Map<String, Set<String>>

        init {
            val classes = LinkedHashSet<String>()
            val members = LinkedHashMap<String, MutableSet<String>>()
            for (line in text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }) {
                val colon = line.indexOf(": ")
                if (colon < 0) {
                    classes += line
                } else {
                    members.getOrPut(line.substring(0, colon)) { LinkedHashSet() } += line.substring(colon + 2)
                }
            }
            this.classes = classes
            this.members = members
        }

        /** Whether a constructor of [className] taking [parameters] (Java type names) was kept by a rule. */
        fun keepsConstructor(
            className: String,
            parameters: List<String>,
        ): Boolean {
            val simple = className.substringAfterLast('.')
            return "$simple(${parameters.joinToString(",")})" in members[className].orEmpty()
        }
    }

    private const val SERIALIZABLE = "Lkotlinx/serialization/Serializable;"
    private const val ROOM_DATABASE = "androidx.room3.RoomDatabase"
    private const val WORKER = "androidx.work.ListenableWorker"
    private const val ACTION_CALLBACK = "androidx.glance.appwidget.action.ActionCallback"
    private val PROTOBUF_MESSAGES =
        setOf(
            "com.google.protobuf.GeneratedMessageLite",
            "androidx.datastore.preferences.protobuf.GeneratedMessageLite",
            "androidx.glance.appwidget.protobuf.GeneratedMessageLite",
        )

    /** How many classes of each kind [violations] looked at in the output, for the report: a check of nothing passes too. */
    fun coverage(
        input: Map<String, InputClass>,
        mapping: Mapping,
        manifestClassNames: Set<String>,
        ownPackage: String,
    ): Map<String, Int> {
        val kept = input.values.filter { mapping.kept(it.name) }
        val own = kept.filter { it.name.startsWith(ownPackage) }

        fun ancestors(name: String): Sequence<String> = generateSequence(input[name]?.superName) { input[it]?.superName }
        return linkedMapOf(
            "@Serializable classes" to own.count { SERIALIZABLE in it.annotations },
            "Room databases" to own.count { it.name.endsWith("_Impl") && ROOM_DATABASE in ancestors(it.name) },
            "workers" to own.count { WORKER in ancestors(it.name) },
            "Glance callbacks" to own.count { ACTION_CALLBACK in it.interfaces },
            "classes the manifest names" to manifestClassNames.count { it in input },
            "protobuf messages" to kept.count { type -> ancestors(type.name).any(PROTOBUF_MESSAGES::contains) },
        )
    }

    /**
     * Everything R8 broke, as sentences naming the class and member; empty when nothing did. [ownPackage] limits the
     * serialization, Room, worker and Glance checks to the app's own classes (libraries ship their own rules, and
     * their unused classes are rightly removed); the manifest and protobuf checks cover every class that survives.
     */
    fun violations(
        input: Map<String, InputClass>,
        mapping: Mapping,
        seeds: Seeds,
        usage: Usage,
        manifestClassNames: Set<String>,
        ownPackage: String,
    ): List<String> {
        val problems = mutableListOf<String>()
        val own = input.values.filter { it.name.startsWith(ownPackage) }.sortedBy { it.name }

        fun ancestors(name: String): Sequence<String> =
            generateSequence(input[name]?.superName) { input[it]?.superName }

        fun implementsInterface(
            type: InputClass,
            target: String,
        ): Boolean {
            val pending = ArrayDeque(listOf(type.name))
            val seen = HashSet<String>()
            while (pending.isNotEmpty()) {
                val next = input[pending.removeFirst()] ?: continue
                if (!seen.add(next.name)) continue
                if (target in next.interfaces) return true
                pending += next.interfaces
                next.superName?.let(pending::add)
            }
            return false
        }

        fun memberKept(
            className: String,
            member: String,
            what: String,
        ) {
            val renamed = mapping.memberName(className, member)
            when {
                renamed != null && renamed != member -> problems += "$className: $what `$member` was renamed to `$renamed`"
                renamed == null && usage.removedMember(className, member) -> problems += "$className: $what `$member` was removed"
            }
        }

        // kotlinx.serialization
        for (type in own.filter { SERIALIZABLE in it.annotations && mapping.kept(it.name) }) {
            if ("Companion" in type.staticFields) {
                memberKept(type.name, "Companion", "@Serializable class's field")
                val companion = "${type.name}\$Companion"
                if (input[companion]?.methods.orEmpty().any { it.startsWith("serializer(") }) {
                    if (!mapping.kept(companion)) {
                        problems += "$companion: the @Serializable class's companion was removed"
                    } else {
                        memberKept(companion, "serializer", "companion's method")
                    }
                }
            }
            if ("INSTANCE" in type.staticFields && type.methods.any { it.startsWith("serializer(") }) {
                memberKept(type.name, "INSTANCE", "@Serializable object's field")
                memberKept(type.name, "serializer", "@Serializable object's method")
            }
        }

        // Room
        for (type in own.filter { ROOM_DATABASE in ancestors(it.name) && !it.name.endsWith("_Impl") }) {
            val impl = "${type.name}_Impl"
            when {
                impl !in input -> problems += "$impl: Room's generated database isn't in R8's input"
                !mapping.keptName(impl) -> problems += "$impl: Room finds it by name, and it was ${if (mapping.kept(impl)) "renamed" else "removed"}"
                !seeds.keepsConstructor(impl, emptyList()) -> problems += "$impl: Room makes it with its no-argument constructor, which no rule keeps"
            }
        }

        // WorkManager
        for (type in own.filter { WORKER in ancestors(it.name) && mapping.kept(it.name) }) {
            when {
                !mapping.keptName(type.name) -> problems += "${type.name}: WorkManager stores workers by class name, and it was renamed"
                !seeds.keepsConstructor(type.name, listOf("android.content.Context", "androidx.work.WorkerParameters")) ->
                    problems += "${type.name}: WorkManager makes it with (Context, WorkerParameters), which no rule keeps"
            }
        }

        // Glance
        for (type in own.filter { implementsInterface(it, ACTION_CALLBACK) && mapping.kept(it.name) }) {
            when {
                !mapping.keptName(type.name) -> problems += "${type.name}: a widget's tap names its ActionCallback, and it was renamed"
                !seeds.keepsConstructor(type.name, emptyList()) -> problems += "${type.name}: Glance makes it with <init>(), which no rule keeps"
            }
        }

        // The manifest
        for (name in manifestClassNames.filter { it in input }.sorted()) {
            if (!mapping.keptName(name)) {
                problems += "$name: the manifest names it, and it was ${if (mapping.kept(name)) "renamed to ${mapping.classes[name]}" else "removed"}"
            }
        }

        // Protocol buffers (lite)
        for (type in input.values.filter { mapping.kept(it.name) && ancestors(it.name).any(PROTOBUF_MESSAGES::contains) }.sortedBy { it.name }) {
            for (field in type.fields.keys.filter { it.endsWith("_") && it !in type.staticFields }.sorted()) {
                memberKept(type.name, field, "protobuf message's field")
            }
        }
        return problems
    }
}
