package io.github.mrlarkyy.exposedshift.testing

/** The type affinity SQLite derives from the declared type of a column (section 3.1 of its datatype documentation). */
internal enum class SqliteAffinity {
    INTEGER,
    TEXT,
    BLOB,
    REAL,
    NUMERIC,

    /** `ANY` of a STRICT table: the value is stored as it is, without conversion. */
    ANY,
    ;

    /** Whether a text value stored in such a column is converted to a number when it is a well-formed number. */
    val isNumeric: Boolean
        get() = this == INTEGER || this == REAL || this == NUMERIC

    companion object {
        /** The affinity of a column declared as [declaredType], by the rules in the order SQLite applies them. */
        fun of(declaredType: String): SqliteAffinity {
            val type = declaredType.uppercase()
            return when {
                type.trim() == "ANY" -> ANY
                "INT" in type -> INTEGER
                "CHAR" in type || "CLOB" in type || "TEXT" in type -> TEXT
                "BLOB" in type || type.isBlank() -> BLOB
                "REAL" in type || "FLOA" in type || "DOUB" in type -> REAL
                else -> NUMERIC
            }
        }
    }
}
