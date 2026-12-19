package app.quokka.library

import androidx.annotation.StringRes
import app.quokka.R
import app.quokka.engine.epub.EpubException

/** Why a file can't be read, in the words the reader sees. */
enum class Problem(@param:StringRes val message: Int) {
    FIXED_LAYOUT(R.string.problem_fixed_layout),
    DRM(R.string.problem_drm),
    DAMAGED(R.string.problem_damaged),
    EMPTY(R.string.problem_empty),
    NOT_EPUB(R.string.problem_not_epub),
    STORED(R.string.problem_stored),
    UNREADABLE(R.string.problem_unreadable),
    ;

    companion object {
        fun of(e: EpubException) = when (e) {
            is EpubException.FixedLayout -> FIXED_LAYOUT
            is EpubException.DrmProtected -> DRM
            is EpubException.Empty -> EMPTY
            is EpubException.NotAnEpub -> DAMAGED
        }
    }
}

/** A file the reader tried to open or add that Quokka can't read, by the name the reader knows it by. */
data class CantOpen(val fileName: String, val problem: Problem)
