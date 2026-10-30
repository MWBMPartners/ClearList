package com.mwbm.clearlist.wear

import androidx.core.util.AtomicFile
import com.mwbm.clearlist.core.wear.BlobStore
import java.io.File
import java.io.FileNotFoundException

/** A file written whole, never half (Android's `AtomicFile`): the watch's queue and its kept lists. */
class FileBlobStore(
    file: File,
) : BlobStore {
    private val atomic = AtomicFile(file)

    override fun read(): ByteArray? =
        try {
            atomic.readFully()
        } catch (_: FileNotFoundException) {
            null
        }

    override fun write(bytes: ByteArray) {
        atomic.baseFile.parentFile?.mkdirs()
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
    }
}
