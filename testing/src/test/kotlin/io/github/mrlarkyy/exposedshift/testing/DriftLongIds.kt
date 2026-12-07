package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.dao.id.LongIdTable

/** A table whose auto increment key comes from the entity id column type. */
object DriftLongIds : LongIdTable("drift_long_ids") {
    val name = varchar("name", 20)
}
