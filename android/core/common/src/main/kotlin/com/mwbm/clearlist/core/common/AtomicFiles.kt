package com.mwbm.clearlist.core.common

import java.io.File
import java.io.IOException

/**
 * The temporary-file-and-rename write the caches, the booking inbox and the bills' files share, so a reader never sees half a
 * file. Each caller keeps its own policy for a failure: it reads [write]'s result, and catches the [IOException] it throws.
 */
public object AtomicFiles {
    /**
     * Writes [bytes] to [target] through a temporary file in its folder (made if missing) and a rename. True when the rename
     * took; false when it didn't, leaving [target] as it was (or, with [retryAfterDelete], tries once more after deleting it).
     * [uniqueTemporary] picks a fresh temporary name, otherwise `<name>.tmp` (a caller that sweeps it). The temporary file is
     * gone afterwards either way. Throws [IOException] when the folder or the temporary file can't be made or written.
     */
    public fun write(
        target: File,
        bytes: ByteArray,
        uniqueTemporary: Boolean = true,
        retryAfterDelete: Boolean = false,
    ): Boolean {
        val directory = target.absoluteFile.parentFile ?: return false
        directory.mkdirs()
        val temporary = if (uniqueTemporary) File.createTempFile(target.name, ".tmp", directory) else File(directory, target.name + ".tmp")
        var moved = false
        try {
            temporary.writeBytes(bytes)
            moved = temporary.renameTo(target)
            if (!moved && retryAfterDelete) {
                target.delete()
                moved = temporary.renameTo(target)
            }
            return moved
        } finally {
            // Only a temporary file that wasn't moved is ours to delete: after a rename, a fixed `<name>.tmp` may already
            // be another writer's.
            if (!moved) temporary.delete()
        }
    }
}
