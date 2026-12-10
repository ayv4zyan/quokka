package app.quokka.reader.selection

/** A place between two characters of the reading stream: before character [offset] of stream block [index]. */
data class TextPoint(val index: Int, val offset: Int) : Comparable<TextPoint> {
    override fun compareTo(other: TextPoint) = if (index != other.index) index.compareTo(other.index) else offset.compareTo(other.offset)
}

/** The stream's text from [start] up to [end]. Offsets are in each block's plain text. */
data class TextRange(val start: TextPoint, val end: TextPoint) {
    val isEmpty get() = start >= end

    operator fun contains(other: TextRange) = start <= other.start && other.end <= end

    /** Whether the two ranges share text or meet end to start. */
    fun touches(other: TextRange) = start <= other.end && other.start <= end

    /** Whether some of this range lies in stream block [index]. */
    fun covers(index: Int) = index in start.index..end.index

    /** Where this range starts in block [index], which it covers. */
    fun startIn(index: Int) = if (index == start.index) start.offset else 0

    /** Where this range ends in block [index], which it covers and whose text is [length] characters long. */
    fun endIn(index: Int, length: Int) = if (index == end.index) end.offset else length

    /** The smallest range holding both. */
    fun union(other: TextRange) = TextRange(minOf(start, other.start), maxOf(end, other.end))
}
