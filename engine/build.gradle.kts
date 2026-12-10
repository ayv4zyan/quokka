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
    implementation(libs.serialization.protobuf)
    compileOnly(libs.jspecify)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform {
        excludeTags("corpus")
    }
}

val corpusTest by tasks.registering(Test::class) {
    description = "Converts every EPUB in corpus/ and checks the result."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("corpus")
    }
    systemProperty("quokka.corpus", rootProject.file("corpus").absolutePath)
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
