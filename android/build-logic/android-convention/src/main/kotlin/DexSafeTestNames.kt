import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper

/**
 * Gives the JVM modules' test classes names dex can hold, for `:compat:device`, which runs them on ART. Their
 * Kotlin test names (`the currency's usual decimals are used`) have spaces, which dex allows only from API 30, and
 * ASCII punctuation, which it never allows. Each such character becomes a look-alike dex takes at any API level:
 * a middle dot for a space (D8 refuses every Unicode space), the full-width form for punctuation (`'` → `＇`). The renaming is the same at every declaration
 * and use, so the tests run as they are and their names still read. Only classes named `…Test…` are rewritten.
 */
abstract class DexSafeTestNames : AsmClassVisitorFactory<DexSafeTestNames.Parameters> {
    interface Parameters : InstrumentationParameters {
        /** [RULES], so that changing them redoes AGP's cached transforms. */
        @get:Input
        val rules: Property<String>
    }

    override fun createClassVisitor(
        classContext: ClassContext,
        nextClassVisitor: ClassVisitor,
    ): ClassVisitor = ClassRemapper(nextClassVisitor, DexSafeNames)

    override fun isInstrumentable(classData: ClassData): Boolean =
        classData.className.startsWith("com.mwbm.clearlist.core.") && "Test" in classData.className

    companion object {
        /** What [DexSafeNames] does, for [Parameters.rules]. */
        const val RULES: String = "space -> U+00B7; ASCII punctuation -> full width (U+FF01-FF5E); keep / \$ - _"
    }
}

/** Class, method and field names with what dex forbids replaced; names dex takes are kept as they are. */
internal object DexSafeNames : Remapper() {
    override fun map(internalName: String): String = safe(internalName)

    override fun mapMethodName(
        owner: String,
        name: String,
        descriptor: String,
    ): String = if (name.startsWith('<')) name else safe(name)

    override fun mapFieldName(
        owner: String,
        name: String,
        descriptor: String,
    ): String = safe(name)

    /** `/` separates packages in an internal name; `$`, `-` and `_` are allowed in dex names. */
    private fun safe(name: String): String {
        if (name.all { it.isLetterOrDigit() || it in "/\$-_" }) return name
        return buildString {
            for (char in name) {
                append(
                    when {
                        char == ' ' -> '\u00B7'
                        char in '!'..'~' && !char.isLetterOrDigit() && char !in "/\$-_" -> char + FULL_WIDTH_OFFSET
                        else -> char
                    },
                )
            }
        }
    }

    /** From an ASCII character (U+0021…U+007E) to its full-width form (U+FF01…U+FF5E). */
    private const val FULL_WIDTH_OFFSET = 0xFEE0
}
