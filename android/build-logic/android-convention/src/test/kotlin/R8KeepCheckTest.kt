import R8KeepCheck.InputClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [R8KeepCheck] on hand-made R8 output: each way a missing keep rule shows, and the output that passes. */
class R8KeepCheckTest {
    private val own = "com.mwbm.clearlist."

    private val serializable = "Lkotlinx/serialization/Serializable;"

    /** A route with a companion `serializer()` (a @Serializable class), and a @Serializable object. */
    private val input =
        listOf(
            InputClass("com.mwbm.clearlist.Route", "java.lang.Object", annotations = setOf(serializable), staticFields = setOf("Companion"), fields = mapOf("Companion" to "Lcom/mwbm/clearlist/Route\$Companion;", "id" to "Ljava/lang/String;")),
            InputClass("com.mwbm.clearlist.Route\$Companion", "java.lang.Object", methods = setOf("serializer()Lkotlinx/serialization/KSerializer;")),
            InputClass("com.mwbm.clearlist.Home", "java.lang.Object", annotations = setOf(serializable), staticFields = setOf("INSTANCE"), fields = mapOf("INSTANCE" to "Lcom/mwbm/clearlist/Home;"), methods = setOf("serializer()Lkotlinx/serialization/KSerializer;")),
            InputClass("androidx.room3.RoomDatabase", "java.lang.Object"),
            InputClass("com.mwbm.clearlist.Db", "androidx.room3.RoomDatabase"),
            InputClass("com.mwbm.clearlist.Db_Impl", "com.mwbm.clearlist.Db", methods = setOf("<init>()V")),
            InputClass("androidx.work.ListenableWorker", "java.lang.Object"),
            InputClass("androidx.work.CoroutineWorker", "androidx.work.ListenableWorker"),
            InputClass("com.mwbm.clearlist.Refresh", "androidx.work.CoroutineWorker"),
            InputClass("com.mwbm.clearlist.Toggle", "java.lang.Object", interfaces = listOf("androidx.glance.appwidget.action.ActionCallback")),
            InputClass("com.mwbm.clearlist.MainActivity", "android.app.Activity"),
            InputClass("androidx.datastore.preferences.protobuf.GeneratedMessageLite", "java.lang.Object"),
            InputClass("androidx.datastore.preferences.PreferencesProto\$Value", "androidx.datastore.preferences.protobuf.GeneratedMessageLite", fields = mapOf("valueCase_" to "I", "value_" to "Ljava/lang/Object;", "DEFAULT_INSTANCE" to "L…;"), staticFields = setOf("DEFAULT_INSTANCE")),
        ).associateBy { it.name }

    private val manifest = setOf("com.mwbm.clearlist.MainActivity")

    private val goodMapping =
        """
        # compiler: R8
        com.mwbm.clearlist.Route -> com.mwbm.clearlist.Route:
            com.mwbm.clearlist.Route${'$'}Companion Companion -> Companion
            java.lang.String id -> a
            # {"id":"sourceFile","fileName":"Route.kt"}
        com.mwbm.clearlist.Route${'$'}Companion -> a.a:
            1:1:kotlinx.serialization.KSerializer serializer():12:12 -> serializer
            2:2:void com.other.Inlined.helper():40:40 -> serializer
        com.mwbm.clearlist.Home -> a.b:
            com.mwbm.clearlist.Home INSTANCE -> INSTANCE
            kotlinx.serialization.KSerializer serializer() -> serializer
        com.mwbm.clearlist.Db_Impl -> com.mwbm.clearlist.Db_Impl:
            void <init>() -> <init>
        com.mwbm.clearlist.Refresh -> com.mwbm.clearlist.Refresh:
        com.mwbm.clearlist.Toggle -> com.mwbm.clearlist.Toggle:
        com.mwbm.clearlist.MainActivity -> com.mwbm.clearlist.MainActivity:
        androidx.datastore.preferences.PreferencesProto${'$'}Value -> androidx.datastore.preferences.PreferencesProto${'$'}Value:
            int valueCase_ -> valueCase_
            java.lang.Object value_ -> value_
        """.trimIndent()

    private val goodSeeds =
        """
        com.mwbm.clearlist.Db_Impl
        com.mwbm.clearlist.Db_Impl: Db_Impl()
        com.mwbm.clearlist.Refresh
        com.mwbm.clearlist.Refresh: Refresh(android.content.Context,androidx.work.WorkerParameters)
        com.mwbm.clearlist.Toggle
        com.mwbm.clearlist.Toggle: Toggle()
        """.trimIndent()

    /** What R8 removed: whole classes on their own, members under their class. */
    private val goodUsage =
        """
        com.mwbm.clearlist.Unused
        com.mwbm.clearlist.Route:
            public final java.lang.String component1()
        """.trimIndent()

    private fun check(
        mapping: String = goodMapping,
        seeds: String = goodSeeds,
        usage: String = goodUsage,
    ) = R8KeepCheck.violations(input, R8KeepCheck.Mapping(mapping), R8KeepCheck.Seeds(seeds), R8KeepCheck.Usage(usage), manifest, own)

    @Test
    fun `a member the mapping leaves out kept its name, unless usage lists it as removed`() {
        // R8 leaves members it neither renamed nor retyped out of mapping.txt.
        val identityOmitted = goodMapping.replace("\n    int valueCase_ -> valueCase_", "")
        assertTrue(identityOmitted != goodMapping)
        assertEquals(emptyList(), check(mapping = identityOmitted))
        val removed = "$goodUsage\nandroidx.datastore.preferences.PreferencesProto\$Value:\n    int valueCase_"
        assertEquals(
            listOf("androidx.datastore.preferences.PreferencesProto\$Value: protobuf message's field `valueCase_` was removed"),
            check(mapping = identityOmitted, usage = removed),
        )
    }

    @Test
    fun `a class R8 maps to its removed-class marker counts as removed`() {
        val mapping = R8KeepCheck.Mapping("com.mwbm.clearlist.Toggle\$Companion -> R8\$\$REMOVED\$\$CLASS\$\$1568:")
        assertTrue(!mapping.kept("com.mwbm.clearlist.Toggle\$Companion"))
    }

    @Test
    fun `the report counts what was looked at, so a check of nothing shows`() {
        val coverage = R8KeepCheck.coverage(input, R8KeepCheck.Mapping(goodMapping), manifest, own)
        assertEquals(
            mapOf(
                "@Serializable classes" to 2,
                "Room databases" to 1,
                "workers" to 1,
                "Glance callbacks" to 1,
                "classes the manifest names" to 1,
                "protobuf messages" to 1,
            ),
            coverage,
        )
    }

    @Test
    fun `usage reads removed classes and members`() {
        val usage = R8KeepCheck.Usage(goodUsage)
        assertTrue(usage.removedClass("com.mwbm.clearlist.Unused"))
        assertTrue(usage.removedMember("com.mwbm.clearlist.Route", "component1"))
        assertTrue(!usage.removedMember("com.mwbm.clearlist.Route", "id"))
    }

    @Test
    fun `R8 output that keeps everything reached by name passes`() {
        assertEquals(emptyList(), check())
    }

    @Test
    fun `the mapping reads classes, members and kept names, and skips frames inlined from elsewhere`() {
        val mapping = R8KeepCheck.Mapping(goodMapping)
        assertTrue(mapping.keptName("com.mwbm.clearlist.Route"))
        assertEquals("a.a", mapping.classes["com.mwbm.clearlist.Route\$Companion"])
        assertEquals("a", mapping.memberName("com.mwbm.clearlist.Route", "id"))
        assertEquals("serializer", mapping.memberName("com.mwbm.clearlist.Route\$Companion", "serializer"))
        assertNull(mapping.memberName("com.mwbm.clearlist.Route\$Companion", "helper"))
        assertNull(mapping.memberName("com.mwbm.clearlist.Gone", "x"))
    }

    @Test
    fun `a serializer renamed or removed is reported`() {
        val renamed = goodMapping.replace("serializer():12:12 -> serializer", "serializer():12:12 -> b")
        assertEquals(listOf("com.mwbm.clearlist.Route\$Companion: companion's method `serializer` was renamed to `b`"), check(mapping = renamed))
        val noCompanionField = goodMapping.replace("    com.mwbm.clearlist.Route\$Companion Companion -> Companion\n", "")
        val companionFieldGone = "$goodUsage\n    com.mwbm.clearlist.Route\$Companion Companion"
        assertEquals(
            listOf("com.mwbm.clearlist.Route: @Serializable class's field `Companion` was removed"),
            check(mapping = noCompanionField, usage = companionFieldGone),
        )
        val objectRenamed = goodMapping.replace("Home INSTANCE -> INSTANCE", "Home INSTANCE -> c")
        assertEquals(listOf("com.mwbm.clearlist.Home: @Serializable object's field `INSTANCE` was renamed to `c`"), check(mapping = objectRenamed))
    }

    @Test
    fun `a serializable class R8 removed altogether is fine, as nothing can look it up`() {
        val gone =
            goodMapping
                .lines()
                .filterNot { it.contains("clearlist.Home") || it.trim() == "kotlinx.serialization.KSerializer serializer() -> serializer" }
                .joinToString("\n")
        assertTrue("com.mwbm.clearlist.Home" !in R8KeepCheck.Mapping(gone).classes)
        assertEquals(emptyList(), check(mapping = gone))
    }

    @Test
    fun `Room's generated database renamed, or without its constructor kept, is reported`() {
        val renamed = goodMapping.replace("Db_Impl -> com.mwbm.clearlist.Db_Impl:", "Db_Impl -> a.c:")
        assertEquals(listOf("com.mwbm.clearlist.Db_Impl: Room finds it by name, and it was renamed"), check(mapping = renamed))
        val noConstructor = goodSeeds.replace("com.mwbm.clearlist.Db_Impl: Db_Impl()\n", "")
        assertEquals(listOf("com.mwbm.clearlist.Db_Impl: Room makes it with its no-argument constructor, which no rule keeps"), check(seeds = noConstructor))
    }

    @Test
    fun `a worker or a Glance callback that lost its name or constructor is reported`() {
        val workerRenamed = goodMapping.replace("Refresh -> com.mwbm.clearlist.Refresh:", "Refresh -> a.d:")
        assertEquals(listOf("com.mwbm.clearlist.Refresh: WorkManager stores workers by class name, and it was renamed"), check(mapping = workerRenamed))
        val noWorkerConstructor = goodSeeds.replace("com.mwbm.clearlist.Refresh: Refresh(android.content.Context,androidx.work.WorkerParameters)\n", "")
        assertEquals(listOf("com.mwbm.clearlist.Refresh: WorkManager makes it with (Context, WorkerParameters), which no rule keeps"), check(seeds = noWorkerConstructor))
        val noCallbackConstructor = goodSeeds.replace("\ncom.mwbm.clearlist.Toggle: Toggle()", "")
        assertEquals(listOf("com.mwbm.clearlist.Toggle: Glance makes it with <init>(), which no rule keeps"), check(seeds = noCallbackConstructor))
    }

    @Test
    fun `a class the manifest names that was renamed or removed is reported`() {
        val renamed = goodMapping.replace("MainActivity -> com.mwbm.clearlist.MainActivity:", "MainActivity -> a.e:")
        assertEquals(listOf("com.mwbm.clearlist.MainActivity: the manifest names it, and it was renamed to a.e"), check(mapping = renamed))
        val removed = goodMapping.replace("com.mwbm.clearlist.MainActivity -> com.mwbm.clearlist.MainActivity:\n", "")
        assertEquals(listOf("com.mwbm.clearlist.MainActivity: the manifest names it, and it was removed"), check(mapping = removed))
    }

    @Test
    fun `a protobuf message field renamed or removed is reported, its static fields aside`() {
        val renamed = goodMapping.replace("int valueCase_ -> valueCase_", "int valueCase_ -> a")
        assertEquals(listOf("androidx.datastore.preferences.PreferencesProto\$Value: protobuf message's field `valueCase_` was renamed to `a`"), check(mapping = renamed))
        val removed = goodMapping.replace("\n    java.lang.Object value_ -> value_", "")
        assertTrue(removed != goodMapping)
        val valueGone = "$goodUsage\nandroidx.datastore.preferences.PreferencesProto\$Value:\n    java.lang.Object value_"
        assertEquals(
            listOf("androidx.datastore.preferences.PreferencesProto\$Value: protobuf message's field `value_` was removed"),
            check(mapping = removed, usage = valueGone),
        )
    }

    @Test
    fun `seeds read classes and members, constructors by their simple name`() {
        val seeds = R8KeepCheck.Seeds(goodSeeds)
        assertTrue("com.mwbm.clearlist.Toggle" in seeds.classes)
        assertTrue(seeds.keepsConstructor("com.mwbm.clearlist.Refresh", listOf("android.content.Context", "androidx.work.WorkerParameters")))
        assertTrue(!seeds.keepsConstructor("com.mwbm.clearlist.Refresh", emptyList()))
    }
}
