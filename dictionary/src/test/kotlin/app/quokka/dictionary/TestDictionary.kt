package app.quokka.dictionary

import java.nio.channels.FileChannel
import java.nio.file.Path

/** The dictionary the build generated, memory-mapped the way the app maps its asset. */
object TestDictionary {
    val dictionary: Dictionary by lazy { open() }

    fun open(): Dictionary {
        val path = Path.of(checkNotNull(System.getProperty("quokka.dictionary")) { "Run through Gradle, which compiles the dictionary first" })
        return FileChannel.open(path).use { Dictionary(it.map(FileChannel.MapMode.READ_ONLY, 0, it.size())) }
    }
}
