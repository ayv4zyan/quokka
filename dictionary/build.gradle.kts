import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

// The build-time compiler that turns Open English WordNet into the binary dictionary.
// It shares the format code in `main` but never ships in the app.
val compiler: SourceSet = sourceSets.create("compiler")
kotlin.target.compilations.getByName("compiler").associateWith(kotlin.target.compilations.getByName("main"))

dependencies {
    testImplementation(kotlin("test"))
}

/** Downloads a file once, checks its SHA-256 and keeps it in the Gradle user home, so later builds work offline. */
abstract class DownloadPinned : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:OutputFile abstract val file: RegularFileProperty

    @TaskAction
    fun download() {
        val target = file.get().asFile.toPath()
        if (Files.isRegularFile(target) && sha256Of(target) == sha256.get()) return
        Files.createDirectories(target.parent)
        val part = Files.createTempFile(target.parent, target.fileName.toString(), ".part")
        try {
            URI(url.get()).toURL().openStream().use { input -> Files.newOutputStream(part).use { input.copyTo(it) } }
            val actual = sha256Of(part)
            if (actual != sha256.get()) throw GradleException("${url.get()} has SHA-256 $actual, expected ${sha256.get()}")
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(part)
        }
    }

    private fun sha256Of(path: java.nio.file.Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

// Open English WordNet 2025+ (CC BY 4.0): the 2025 release plus its curated proper nouns.
val downloadWordNet = tasks.register<DownloadPinned>("downloadWordNet") {
    description = "Downloads the pinned Open English WordNet release."
    url.set("https://github.com/globalwordnet/english-wordnet/releases/download/2025-edition/english-wordnet-2025-plus.xml.gz")
    sha256.set("31f4af16c54b532fd5484d4cc33aee588a31bb5b70683ae8197842fde5b586bc")
    file.set(File(gradle.gradleUserHomeDir, "caches/quokka/english-wordnet-2025-plus.xml.gz"))
}

// The release's license files, from the commit its tag names: Open English WordNet's, and the
// Princeton WordNet license whose notice must appear on all copies of the data. They ship with it.
val wordNetLicenses = listOf(
    "LICENSE.md" to "672cc8b5663e8dc74c4b07a9dcf477193853575b119908fd3dc0aeeb60a9dbbb",
    "WNDB_License.txt" to "df30ec18fbabcdaf031b79ea026d3e6b959010cffe6dd7be9ac137822175b904",
).map { (name, sha) ->
    tasks.register<DownloadPinned>("downloadWordNet${name.substringBefore('.').replace("_", "")}") {
        description = "Downloads the pinned Open English WordNet release's $name."
        url.set("https://raw.githubusercontent.com/globalwordnet/english-wordnet/dc343f2683279ecbb13fab4e2fd778d7b162d287/$name")
        sha256.set(sha)
        file.set(File(gradle.gradleUserHomeDir, "caches/quokka/english-wordnet-2025/$name"))
    }
}

val dictionaryFile = layout.buildDirectory.file("dictionary/dictionary.bin")

class CompileDictionaryArgs(
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val wordNet: Provider<RegularFile>,
    @get:OutputFile val output: Provider<RegularFile>,
) : CommandLineArgumentProvider {
    override fun asArguments() = listOf(wordNet.get().asFile.path, output.get().asFile.path)
}

class DictionaryJvmArg(
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val dictionary: Provider<RegularFile>,
) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("-Dquokka.dictionary=${dictionary.get().asFile.path}")
}

val compileDictionary = tasks.register<JavaExec>("compileDictionary") {
    description = "Compiles Open English WordNet into the binary dictionary the app ships."
    classpath = compiler.runtimeClasspath
    mainClass.set("app.quokka.dictionary.compiler.MainKt")
    maxHeapSize = "1g"
    val wordNet = downloadWordNet.flatMap { it.file }
    outputs.cacheIf { true }
    argumentProviders.add(CompileDictionaryArgs(wordNet, dictionaryFile))
}

// The app consumes the compiled file through this configuration and packages it as an asset.
val dictionaryElements = configurations.consumable("dictionaryElements") {
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, "quokka-dictionary"))
}
artifacts.add(dictionaryElements.name, dictionaryFile) { builtBy(compileDictionary) }

// And the release's license files, through this one.
val dictionaryLicenseElements = configurations.consumable("dictionaryLicenseElements") {
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, "quokka-dictionary-licenses"))
}
for (download in wordNetLicenses) {
    artifacts.add(dictionaryLicenseElements.name, download.flatMap { it.file }) { builtBy(download) }
}

// Tests and tools read the generated file, never a checked-in copy.
val readsDictionary = DictionaryJvmArg(dictionaryFile)

tasks.test {
    maxHeapSize = "1g"
    useJUnitPlatform()
    dependsOn(compileDictionary)
    jvmArgumentProviders.add(readsDictionary)
    testLogging {
        showStandardStreams = true
    }
}

tasks.register<JavaExec>("define") {
    description = "Prints what the dictionary finds for each selection: --args=\"running geese 'ice cream'\""
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.quokka.dictionary.tools.DefineKt")
    dependsOn(compileDictionary)
    jvmArgumentProviders.add(readsDictionary)
}
