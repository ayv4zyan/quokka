package app.quokka.dictionary.compiler

import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals

class GlossCorpusTest {
    @Test
    fun `use only unique manual single-word labels and keep examples separate from definitions`() {
        val xml = """
            <!DOCTYPE wordnet SYSTEM "unavailable.dtd">
            <wordnet><synset>
              <gloss desc="orig"><orig>a bank</orig></gloss>
              <gloss desc="wsd">
                <def><wf tag="ignore">a</wf><wf tag="man"><id sk="bank%1:14:00::"/>bank</wf></def>
                <ex><cf><glob><id sk="river_bank%1:17:00::"/></glob>river</cf><cf>bank</cf>
                  <wf tag="man"><id sk="collapse%2:38:00::"/>collapsed</wf></ex>
                <ex><wf tag="auto"><id sk="miss%2:31:00::"/>missed</wf>
                  <wf tag="man"><id sk="one"/><id sk="two"/>both</wf></ex>
                <ex><wf>They</wf><wf tag="man"><id sk="run%2:38:00::"/>ran</wf></ex>
              </gloss>
            </synset></wordnet>
        """.trimIndent()
        val path = Files.createTempFile("gloss", ".zip")
        try {
            ZipOutputStream(Files.newOutputStream(path)).use {
                it.putNextEntry(ZipEntry("fixture.xml"))
                it.write(xml.toByteArray())
            }
            val examples = mutableListOf<String>()
            val duplicates = readGlosses(listOf(path), setOf(passageKey("they RAN!"))) { text, start, word, key ->
                assertEquals(word, text.substring(start, start + word.length))
                examples.add("$text | $start | $key")
            }
            assertEquals(1, duplicates)
            assertEquals(listOf("a bank | 2 | oewn-bank__1.14.00..", "river bank collapsed | 11 | oewn-collapse__2.38.00.."), examples)
        } finally {
            Files.deleteIfExists(path)
        }
    }
}
