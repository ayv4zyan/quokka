plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(libs.jsoup)
    implementation(libs.serialization.core)
    compileOnly(libs.jspecify)
    testImplementation(kotlin("test"))
}

val testParallelism = providers.gradleProperty("quokka.testParallelism").orNull?.toIntOrNull()?.coerceIn(1, 8) ?: 4

val corpusDir: File = run {
    val explicit = providers.gradleProperty("quokka.corpus").orElse(providers.environmentVariable("QUOKKA_CORPUS")).orNull
    if (explicit != null) return@run File(explicit)
    val local = rootProject.file("corpus")
    if (local.isDirectory) return@run local
    // In a git worktree, reuse the main checkout's downloaded corpus instead of downloading it again.
    val dotGit = rootProject.file(".git")
    if (dotGit.isFile) {
        val line = dotGit.readText().trim()
        if (line.startsWith("gitdir:")) {
            val raw = line.removePrefix("gitdir:").trim()
            val gitDir = File(raw).let { if (it.isAbsolute) it else File(rootProject.projectDir, raw) }.canonicalFile
            val commonDirFile = File(gitDir, "commondir")
            val mainGitDir = if (commonDirFile.isFile) File(gitDir, commonDirFile.readText().trim()).canonicalFile else gitDir.parentFile?.parentFile
            val shared = mainGitDir?.parentFile?.resolve("corpus")
            if (shared != null && shared.isDirectory) return@run shared
        }
    }
    local
}

tasks.test {
    maxHeapSize = "1g"
    useJUnitPlatform {
        excludeTags("corpus")
    }
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
    systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", testParallelism.toString())
}

val corpusTest by tasks.registering(Test::class) {
    description = "Converts every EPUB in corpus/ and checks the result."
    group = "verification"
    maxHeapSize = "1g"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("corpus")
    }
    systemProperty("quokka.corpus", corpusDir.absolutePath)
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
    systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", testParallelism.toString())
    testLogging {
        showStandardStreams = true
    }
}

tasks.register<JavaExec>("dump") {
    description = "Prints a converted book as readable text: --args=\"path/to/book.epub [chapter]\""
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.quokka.engine.tools.DumpKt")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("searchTimes") {
    description = "Times search on a real book: --args=\"path/to/book.epub query...\""
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.quokka.engine.tools.SearchTimesKt")
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("openTimes") {
    description = "Times converting, storing and loading a real book: --args=\"path/to/book.epub\""
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.quokka.engine.tools.OpenTimesKt")
    workingDir = rootProject.projectDir
}

tasks.register<Jar>("timesJar") {
    description = "Packs searchTimes and openTimes with everything they run on, for scripts to run on a phone."
    group = "verification"
    archiveFileName.set("times.jar")
    from(sourceSets.main.get().output)
    from(sourceSets.test.get().output) { include("app/quokka/engine/tools/*Times*") }
    from({ configurations.runtimeClasspath.get().map { zipTree(it) } }) { exclude("META-INF/**") }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
