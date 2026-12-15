package app.quokka

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class TestSourcesTest {
    @Test
    fun testsWaitForStateAndPaceGesturesExplicitly() {
        val device = File("src/androidTest/kotlin/app/quokka/Device.kt")
        val sleep = Regex("""\b(?:Thread|SystemClock)\s*\.\s*sleep\s*\([^\n)]*\)|\bimport\s+(?:java\.lang\.Thread|android\.os\.SystemClock)\.sleep\b""")
        val helper = Regex("""(?m)^    fun (?:<[^>]+> )?(pace|waitFor|assertStays)\(""")
        val endOfHelper = Regex("""(?m)^    }""")
        val failures = listOf(File("src/androidTest"), File("src/test")).flatMap { root ->
            check(root.isDirectory) { "Missing test source directory: $root" }
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { file ->
                val source = file.readText()
                val allowed = if (file == device) helper.findAll(source).mapNotNull { match ->
                    endOfHelper.find(source, match.range.last)?.let { match.range.first..it.range.last }
                }.toList() else emptyList()
                sleep.findAll(source).filter { match ->
                    allowed.none { match.range.first in it } &&
                        !source.substring(source.lastIndexOf('\n', match.range.first) + 1, match.range.first)
                            .trimStart().startsWith("//")
                }.map { match ->
                    val line = source.take(match.range.first).count { it == '\n' } + 1
                    "${file.name}:$line: ${match.value}. Don't sleep in a device test. " +
                        "Wait for the condition with Device.waitFor { … }, check that something stays true " +
                        "with Device.assertStays(ms, what) { … }, or space injected touches with Device.pace(ms)."
                }.toList()
            }.toList()
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
