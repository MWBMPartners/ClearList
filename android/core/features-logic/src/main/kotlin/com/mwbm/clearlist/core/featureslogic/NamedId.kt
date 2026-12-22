package com.mwbm.clearlist.core.featureslogic

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/**
 * An id worked out from a name: a UUID (version 5 layout) from the name's SHA-256. Every device and iOS (`NamedID`) make the
 * same one, so a write that is repeated, or made on two phones, makes one record.
 */
public object NamedId {
    public fun uuid(name: String): UUID {
        val bytes = MessageDigest.getInstance("SHA-256").digest(name.toByteArray(Charsets.UTF_8))
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x50).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()
        val buffer = ByteBuffer.wrap(bytes)
        return UUID(buffer.getLong(), buffer.getLong())
    }
}
