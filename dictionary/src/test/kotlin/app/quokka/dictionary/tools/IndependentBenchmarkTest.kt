package app.quokka.dictionary.tools

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class IndependentBenchmarkTest {
    @Test
    fun `the scorer reconstructs the displayed sentence at the labelled occurrence without using gold grammar`() {
        val xml = """
            <corpus><text>
              <sentence><wf>the</wf><wf>river_bank</wf><wf>and</wf><wf>the</wf>
              <instance id="one" pos="NOUN">bank</instance><wf>.</wf></sentence>
              <sentence><instance id="two" pos="VERB">Bank</instance><wf>left</wf></sentence>
            </text></corpus>
        """.trimIndent()
        val file = Files.createTempFile("instances", ".xml")
        try {
            Files.writeString(file, xml)
            val samples = mutableListOf<Pair<String, List<Instance>>>()
            readInstances(file) { text, instances -> samples += text to instances }
            assertEquals(
                listOf(
                    "the river bank and the bank ." to listOf(Instance("one", "bank", 23)),
                    "Bank left" to listOf(Instance("two", "Bank", 0)),
                ),
                samples,
            )
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
