package com.mwbm.clearlist.core.wear

/** In memory: tests. */
public class InMemoryBlobStore(
    private var bytes: ByteArray? = null,
) : BlobStore {
    /** How many times it was written (an unchanged transaction mustn't write). */
    public var writes: Int = 0
        private set

    override fun read(): ByteArray? = bytes?.copyOf()

    override fun write(bytes: ByteArray) {
        this.bytes = bytes.copyOf()
        writes++
    }
}
