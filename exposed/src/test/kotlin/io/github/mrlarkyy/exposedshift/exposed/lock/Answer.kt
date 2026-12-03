package io.github.mrlarkyy.exposedshift.exposed.lock

/** What a scripted statement answers: one row holding [value] (which may be null), no row at all, or a failure. */
internal sealed interface Answer {
    data class Row(
        val value: Any?,
    ) : Answer

    data object NoRow : Answer

    data class Failure(
        val sqlState: String = "08006",
    ) : Answer
}
