package app.quokka.style

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class SheetRulesTest {
    @Test
    fun secondarySurfacesUseQuokkaSheets() {
        val sources = File("src/main/kotlin")
        check(sources.isDirectory) { "Missing app sources: $sources" }
        val wrapper = "app/quokka/style/QuokkaSheet.kt"
        val sheet = Regex(
            """\b(ModalBottomSheet|rememberModalBottomSheetState|rememberBottomSheetState|BottomSheetScaffold)\b|\b(SheetState)\s*\("""
        )
        val unrelatedSurface = Regex("""\b(AlertDialog|Dialog|DatePickerDialog|DropdownMenu|Toast|Snackbar)\b""")
        val failures = sources.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { file ->
            val path = file.relativeTo(sources).invariantSeparatorsPath
            file.readLines().asSequence().flatMapIndexed { index, raw ->
                val line = raw.trimStart()
                if (line.startsWith("//") || line.startsWith("*") || line.startsWith("/*")) return@flatMapIndexed emptySequence()
                val location = "$path:${index + 1}"
                val sheets = if (path == wrapper) emptySequence() else sheet.findAll(line).map { match ->
                    val name = match.groupValues[1].ifEmpty { match.groupValues[2] }
                    "$location: $name used directly. Open sheets with QuokkaSheet(…) and make their state with " +
                        "rememberQuokkaSheetState(…) in style/QuokkaSheet.kt, so every sheet has the same shape, shadow, drag handle and test tag."
                }
                val others = unrelatedSurface.findAll(line).map {
                    "$location: ${it.value}: Quokka has no dialogs, menus or toasts (PRINCIPLES.md #6). Use QuokkaSheet."
                }
                (sheets + others).distinct()
            }
        }.toList()
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
