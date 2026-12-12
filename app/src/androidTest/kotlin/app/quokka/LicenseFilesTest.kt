package app.quokka

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The notices the licenses want carried with what Quokka ships are inside the installed app. */
@RunWith(AndroidJUnit4::class)
class LicenseFilesTest {
    private val assets get() = Device.instrumentation.targetContext.assets

    @Test
    fun eachTypefaceShipsItsOpenFontLicense() {
        for ((face, holder) in listOf("literata" to "The Literata Project Authors", "firasans" to "The Mozilla Foundation", "andika" to "SIL International")) {
            val text = read("licenses/ofl_$face.txt")
            assertTrue("$face's copyright", holder in text)
            assertTrue("$face's license", "SIL OPEN FONT LICENSE Version 1.1" in text)
        }
    }

    @Test
    fun theDictionaryShipsOpenEnglishWordNetsAndPrincetonsNotices() {
        assertTrue("Copyright (c) 2019-present, The Open English WordNet Team." in read("licenses/open_english_wordnet/LICENSE.md"))
        assertTrue("WordNet 3.1 Copyright 2011 by Princeton University." in read("licenses/open_english_wordnet/WNDB_License.txt"))
    }

    private fun read(path: String) = assets.open(path).bufferedReader().use { it.readText() }
}
