package app.quokka.dictionary

import java.nio.ByteBuffer

/** The bound rank function keeps the session alive for the lifetime of the app. */
fun bundledDictionary(open: (String) -> ByteBuffer) = ContextualEncoder(open = open).dictionary
