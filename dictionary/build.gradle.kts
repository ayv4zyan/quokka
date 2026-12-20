import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

plugins {
    alias(libs.plugins.kotlin.jvm)
}

val encoderBundle = providers.gradleProperty("encoderBundle").orNull?.let { rootProject.file(it) }

kotlin {
    sourceSets.getByName("main").kotlin.srcDir(if (encoderBundle == null) "encoder/standard" else "encoder/runtime")
    sourceSets.getByName("test").kotlin.srcDir("encoder/compiler")
    if (encoderBundle != null) sourceSets.getByName("test").kotlin.srcDir("encoder/bench")
    jvmToolchain(21)
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

// The build-time compiler that turns Open English WordNet into the binary dictionary.
// It shares the format code in `main` but never ships in the app.
val compiler: SourceSet = sourceSets.create("compiler")
kotlin.target.compilations.getByName("compiler").associateWith(kotlin.target.compilations.getByName("main"))

kotlin.target.compilations.getByName("test").associateWith(kotlin.target.compilations.getByName("compiler"))

dependencies {
    testImplementation(kotlin("test"))
    if (encoderBundle != null) {
        compileOnly("com.microsoft.onnxruntime:onnxruntime:1.23.2")
        testImplementation("com.microsoft.onnxruntime:onnxruntime:1.23.2")
    }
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

// SemCor 3.0, distributed as XML by NLTK. Its notices ship in assets/licenses/semcor.
val downloadSemCor = tasks.register<DownloadPinned>("downloadSemCor") {
    description = "Downloads the tagged concordance used to train and evaluate the offline dictionary."
    url.set("https://raw.githubusercontent.com/nltk/nltk_data/gh-pages/packages/corpora/semcor.zip")
    sha256.set("126fa2e829ab63edd5b3fd9de45ef1d60d6880e01e25abc55b5ac7918a824655")
    file.set(File(gradle.gradleUserHomeDir, "caches/quokka/semcor-3.0.zip"))
}

// Stanford GloVe 6B, distributed in word2vec text format by Gensim (PDDL 1.0).
val downloadGlove = tasks.register<DownloadPinned>("downloadGlove") {
    description = "Downloads the word vectors used to build the sentence and meaning index."
    url.set("https://github.com/piskvorky/gensim-data/releases/download/glove-wiki-gigaword-100/glove-wiki-gigaword-100.gz")
    sha256.set("4934d4708bf3d65f28fc984dbbfa18af9cbd2505d166a7258a1a957808559b43")
    file.set(File(gradle.gradleUserHomeDir, "caches/quokka/glove-wiki-gigaword-100.gz"))
}

// Princeton WordNet Gloss Corpus, split by part of speech in this archive mirror.
val glosses = listOf(
    "noun" to "c5d032b566e3b5476dec61fed28dbac9c81e432fe1a1f5ebffb6b4f6748f769d",
    "verb" to "3d6efae22324a73008e84f16d9dc9086cb98d415aee01275fffedb69c8963d20",
    "adj" to "54ac5182bc8a4e141d3180252f14d20aa6913c714774cece8ca8ea5adbbf2937",
    "adv" to "d21a0dc560269c61109dccf19bd3d810a50342a2c8c37fded55aa6d919bead95",
).map { (part, sha) ->
    tasks.register<DownloadPinned>("downloadGloss${part.replaceFirstChar(Char::uppercaseChar)}") {
        val revision = "8264605de582388e82b2dfc9b8af1c6497643c9e"
        url.set("https://raw.githubusercontent.com/sgjimenezv/wordnet_3_0_glosstag/$revision/$part.zip")
        sha256.set(sha)
        file.set(File(gradle.gradleUserHomeDir, "caches/quokka/glosstag/$part.zip"))
    }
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
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val semCor: Provider<RegularFile>,
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val glove: Provider<RegularFile>,
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) val glosses: FileCollection,
    @get:OutputFile val output: Provider<RegularFile>,
) : CommandLineArgumentProvider {
    override fun asArguments() = listOf(wordNet.get().asFile.path, semCor.get().asFile.path, output.get().asFile.path, glove.get().asFile.path) +
        glosses.files.sortedBy { it.name }.map { it.path }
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
    val archives = files(glosses.map { task -> task.flatMap { it.file } })
    argumentProviders.add(CompileDictionaryArgs(wordNet, downloadSemCor.flatMap { it.file }, downloadGlove.flatMap { it.file }, archives, dictionaryFile))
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
    if (encoderBundle != null) systemProperty("encoderBundle", encoderBundle.absolutePath)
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

tasks.register<JavaExec>("contextBenchmark") {
    description = "Measures definition accuracy on the held-out SemCor documents."
    group = "verification"
    classpath = compiler.runtimeClasspath
    mainClass.set("app.quokka.dictionary.compiler.ContextBenchmarkKt")
    maxHeapSize = "1g"
    dependsOn(compileDictionary)
    argumentProviders.add(object : CommandLineArgumentProvider {
        @get:InputFile val wordNet = downloadWordNet.flatMap { it.file }
        @get:InputFile val semCor = downloadSemCor.flatMap { it.file }
        @get:InputFile val dictionary = dictionaryFile
        override fun asArguments() = listOf(wordNet, semCor, dictionary).map { it.get().asFile.path }
    })
}

// These two files are evaluation inputs only. No app build or training task consumes them.
val independentData = listOf(
    "ALL.data.xml" to "27a9da01b6d4a1e4dc7c76d15148a38eaa56cc0df371cae4416d04e541b6fe36",
    "ALL.gold.key.txt" to "0bf2ffc38f572587c72b59ea928da676423b99b5a54bd1a83eb4848b517d3170",
).map { (name, sha) ->
    tasks.register<DownloadPinned>(if (name.endsWith("xml")) "downloadEvaluationTexts" else "downloadEvaluationKeys") {
        val revision = "697cb66cf7ba874c276c863f2e9e2ea32b6c52d9"
        url.set("https://raw.githubusercontent.com/akranlu/wsd-data/$revision/data/ALL/$name")
        sha256.set(sha)
        file.set(File(gradle.gradleUserHomeDir, "caches/quokka/evaluation/$name"))
    }
}

tasks.register<JavaExec>("independentBenchmark") {
    description = "Compares the hybrid and previous rankings on the five Senseval and SemEval test sets."
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.quokka.dictionary.tools.IndependentBenchmarkKt")
    maxHeapSize = "1g"
    dependsOn(compileDictionary)
    val evaluationFiles = listOf(downloadWordNet.flatMap { it.file }, downloadSemCor.flatMap { it.file }, dictionaryFile) +
        (independentData + glosses).map { task -> task.flatMap { it.file } }
    argumentProviders.add(object : CommandLineArgumentProvider {
        @get:InputFiles val data = evaluationFiles
        override fun asArguments() = data.map { it.get().asFile.path }
    })
}

tasks.register<JavaExec>("readerBenchmark") {
    description = "Checks broad intended meanings in paired reading examples, separate from the exact-sense benchmarks."
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.quokka.dictionary.tools.ReaderBenchmarkKt")
    dependsOn(compileDictionary)
    argumentProviders.add(object : CommandLineArgumentProvider {
        @get:InputFile val dictionary = dictionaryFile
        override fun asArguments() = listOf(dictionary.get().asFile.path)
    })
}

val encoderCache = File(gradle.gradleUserHomeDir, "caches/quokka")
tasks.register<JavaExec>("exportEncoder") {
    group = "build"
    description = "Exports WordNet and training selections for the offline contextual encoder."
    dependsOn(downloadWordNet, downloadSemCor, glosses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.quokka.dictionary.encoder.ExportKt")
    maxHeapSize = "1g"
    args(encoderCache, layout.buildDirectory.dir("encoder").get().asFile)
}

if (encoderBundle != null) {
    tasks.register<JavaExec>("evaluateEncoder") {
        group = "verification"
        description = "Compares the quantized encoder with the shipping dictionary."
        dependsOn(compileDictionary, independentData)
        classpath = sourceSets.test.get().runtimeClasspath
        mainClass.set("app.quokka.dictionary.encoder.EvaluateKt")
        maxHeapSize = "1g"
        args(encoderCache, encoderBundle, dictionaryFile.get().asFile)
    }
}
