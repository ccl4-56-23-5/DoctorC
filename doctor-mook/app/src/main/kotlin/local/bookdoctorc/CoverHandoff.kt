package local.bookdoctorc

/** A missing image is final only after the selected track has been read. */
internal enum class CoverHandoff {
    HOLD, IMAGE, FALLBACK, CLEAR;

    companion object {
        fun resolve(selected: Boolean, image: Boolean, complete: Boolean, pending: Boolean) = when {
            !selected -> CLEAR
            image -> IMAGE
            complete || !pending -> FALLBACK
            else -> HOLD
        }
    }
}
