import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.w3c.dom.Element
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Fails the release build when R8 broke something the app reaches by name ([R8KeepCheck]): it reads R8's input (every
 * class of the variant, the app's and its libraries'), its mapping and seeds, and the merged manifest. Registered for
 * each minified variant by [R8KeepCheckPlugin], which makes `assemble<Variant>` and `bundle<Variant>` depend on it.
 */
@CacheableTask
abstract class VerifyR8KeepsTask : DefaultTask() {
    @get:Classpath
    abstract val allJars: ListProperty<RegularFile>

    @get:Classpath
    abstract val allDirectories: ListProperty<Directory>

    /** R8's mapping.txt; its seeds.txt and usage.txt are written beside it. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mapping: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:Input
    abstract val ownPackage: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val classes = HashMap<String, R8KeepCheck.InputClass>()
        for (jar in allJars.get()) {
            ZipFile(jar.asFile).use { zip ->
                for (entry in zip.entries()) {
                    if (entry.name.endsWith(".class") && !entry.name.startsWith("META-INF/")) {
                        zip.getInputStream(entry).use { read(it)?.let { type -> classes[type.name] = type } }
                    }
                }
            }
        }
        for (directory in allDirectories.get()) {
            directory.asFile.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.forEach { file ->
                file.inputStream().use { read(it)?.let { type -> classes[type.name] = type } }
            }
        }
        val mappingFile = mapping.get().asFile
        val seedsFile = File(mappingFile.parentFile, "seeds.txt")
        val usageFile = File(mappingFile.parentFile, "usage.txt")
        for (file in listOf(seedsFile, usageFile)) {
            if (!file.exists()) throw GradleException("R8 wrote no ${file.name} beside $mappingFile")
        }
        val mapping = R8KeepCheck.Mapping(mappingFile.readText())
        val manifestClasses = manifestClassNames(mergedManifest.get().asFile, classes.keys)
        val problems =
            R8KeepCheck.violations(
                input = classes,
                mapping = mapping,
                seeds = R8KeepCheck.Seeds(seedsFile.readText()),
                usage = R8KeepCheck.Usage(usageFile.readText()),
                manifestClassNames = manifestClasses,
                ownPackage = ownPackage.get(),
            )
        val checked =
            R8KeepCheck
                .coverage(classes, mapping, manifestClasses, ownPackage.get())
                .entries
                .joinToString("\n", postfix = "\n") { (kind, count) -> "  $count $kind" }
        val text =
            if (problems.isEmpty()) {
                "R8 kept everything reached by name. Checked, of ${classes.size} input classes:\n$checked"
            } else {
                problems.joinToString("\n", postfix = "\n")
            }
        report.get().asFile.apply { parentFile.mkdirs() }.writeText(text)
        if (problems.isNotEmpty()) {
            throw GradleException(
                "R8 removed or renamed code the app reaches by name; add keep rules to app/proguard-rules.pro:\n" +
                    problems.joinToString("\n") { "  - $it" },
            )
        }
    }

    /** One class file, or null for a module descriptor. */
    private fun read(stream: InputStream): R8KeepCheck.InputClass? {
        val reader = ClassReader(stream)
        var result: R8KeepCheck.InputClass? = null
        reader.accept(
            object : ClassVisitor(Opcodes.ASM9) {
                private var name = ""
                private var superName: String? = null
                private var interfaces = emptyList<String>()
                private val annotations = HashSet<String>()
                private val fields = LinkedHashMap<String, String>()
                private val staticFields = HashSet<String>()
                private val methods = LinkedHashSet<String>()

                override fun visit(
                    version: Int,
                    access: Int,
                    name: String,
                    signature: String?,
                    superName: String?,
                    interfaces: Array<out String>?,
                ) {
                    this.name = name.replace('/', '.')
                    this.superName = superName?.replace('/', '.')
                    this.interfaces = interfaces.orEmpty().map { it.replace('/', '.') }
                }

                override fun visitAnnotation(
                    descriptor: String,
                    visible: Boolean,
                ): AnnotationVisitor? {
                    annotations += descriptor
                    return null
                }

                override fun visitField(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    value: Any?,
                ): FieldVisitor? {
                    fields[name] = descriptor
                    if (access and Opcodes.ACC_STATIC != 0) staticFields += name
                    return null
                }

                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor? {
                    methods += name + descriptor
                    return null
                }

                override fun visitEnd() {
                    if (name == "module-info") return
                    result = R8KeepCheck.InputClass(name, superName, interfaces, annotations, fields, staticFields, methods)
                }
            },
            ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
        return result
    }

    /**
     * The classes the merged manifest names: each component and the application (relative names resolved against the
     * package), and each `meta-data` name that is a class of the input.
     */
    private fun manifestClassNames(
        manifest: File,
        known: Set<String>,
    ): Set<String> {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val document = factory.newDocumentBuilder().parse(manifest)
        val root = document.documentElement
        val packageName = root.getAttribute("package")
        val android = "http://schemas.android.com/apk/res/android"
        val names = HashSet<String>()

        fun resolve(name: String): String = if (name.startsWith(".")) packageName + name else name
        for (tag in listOf("application", "activity", "activity-alias", "service", "receiver", "provider")) {
            val nodes = document.getElementsByTagName(tag)
            for (i in 0 until nodes.length) {
                val element = nodes.item(i) as Element
                element.getAttributeNS(android, "name").takeIf { it.isNotEmpty() }?.let { names += resolve(it) }
            }
        }
        // Classes found by a meta-data name: Firebase's and ML Kit's registrars (`com.google.firebase.components:<class>`)
        // and androidx.startup's initializers (`<class>` with the value `androidx.startup`). The values are markers.
        val metaData = document.getElementsByTagName("meta-data")
        for (i in 0 until metaData.length) {
            val name = (metaData.item(i) as Element).getAttributeNS(android, "name").substringAfter(':')
            if (name in known) names += name
        }
        return names
    }
}
