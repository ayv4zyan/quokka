package app.quokka.engine.epub

/**
 * Why a book can't be opened. Each case has its own type so the app can explain it kindly.
 */
sealed class EpubException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The file isn't an EPUB at all, or it is damaged beyond repair. */
    class NotAnEpub(message: String, cause: Throwable? = null) : EpubException(message, cause)

    /** A fixed-layout book (comics, picture books). Page-based by nature; Quokka doesn't open these. */
    class FixedLayout : EpubException("Fixed-layout books are not supported")

    /** The book is protected by DRM, so it isn't the reader's own file. */
    class DrmProtected(val scheme: String) : EpubException("DRM-protected book ($scheme)")

    /** The EPUB is valid but has nothing to read. */
    class Empty : EpubException("The book has no readable content")
}
