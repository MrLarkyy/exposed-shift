package io.github.mrlarkyy.exposedshift.build

/** Decides whether a version may be handed to a publishing repository. */
object ReleaseGuard {
    /**
     * Returns the reason publishing [version] must be refused, or null when it may proceed.
     * Only a snapshot may be published unsigned; the message names the variable and the version, never a value.
     */
    fun problem(
        version: String,
        signed: Boolean,
    ): String? =
        if (version.endsWith("-SNAPSHOT") || signed) {
            null
        } else {
            "release version $version needs the SIGNING_KEY environment variable"
        }

    /** Returns [raw] unless it is null or blank: an environment variable that is set but empty counts as unset. */
    fun signingValue(raw: String?): String? = raw?.takeIf { it.isNotBlank() }
}
