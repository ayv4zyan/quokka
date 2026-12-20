package app.quokka.dictionary

import java.nio.ByteBuffer

fun bundledDictionary(open: (String) -> ByteBuffer) = Dictionary(open("dictionary.bin"))
