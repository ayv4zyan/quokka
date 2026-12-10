package app.quokka

/** Corpus books that `scripts/e2e.sh` puts in the emulator's Downloads, by file name and title. */
object Books {
    const val FRANKENSTEIN = "pg84.epub3.epub"
    const val FRANKENSTEIN_TITLE = "Frankenstein"

    /** An IDPF sample with pictures, a table and footnotes. */
    const val GEORGIA = "georgia-cfi.epub"
    const val GEORGIA_TITLE = "Georgia"

    /** A French guide to wines, with no definitions to look up. */
    const val FRENCH = "GhV-oeb-page.epub"
    const val FRENCH_TITLE = "Guide Hachette"

    /** Not a book at all: bytes that only claim to be an EPUB. */
    const val DAMAGED = "damaged.epub"
}
