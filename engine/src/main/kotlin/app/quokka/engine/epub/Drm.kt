package app.quokka.engine.epub

/**
 * Detects DRM. Font obfuscation (IDPF and Adobe) is not DRM: it only scrambles embedded fonts,
 * which Quokka discards anyway.
 */
internal object Drm {
    private val fontObfuscation = setOf(
        "http://www.idpf.org/2008/embedding",
        "http://ns.adobe.com/pdf/enc#RC",
    )

    /** Returns the DRM scheme protecting the book, or null if the book is free to read. */
    fun detect(archive: EpubArchive): String? {
        if (archive.exists("META-INF/sinf.xml")) return "Apple FairPlay"
        val bytes = archive.read("META-INF/encryption.xml") ?: return null
        val document = parseDocument(bytes)
        val protectsContent = document.descendantsNamed("encrypteddata").any { data ->
            val algorithm = data.descendantsNamed("encryptionmethod").firstOrNull()?.attrLocal("algorithm")
            algorithm !in fontObfuscation
        }
        if (!protectsContent) return null
        return when {
            archive.exists("META-INF/rights.xml") -> "Adobe ADEPT"
            else -> "unknown"
        }
    }
}
