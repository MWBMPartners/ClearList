package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.PhotoLibraryPermissions.READ_EXTERNAL_STORAGE
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryPermissions.READ_MEDIA_IMAGES
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryPermissions.READ_MEDIA_VISUAL_USER_SELECTED
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Find Receipts in Photos' Android side: the permissions that stand for iOS's Photos access, and the photos it reads. */
class ReceiptPhotosTest {
    @Test
    fun `each Android asks for its own media permission, and 14 for picked photos too`() {
        assertEquals(listOf(READ_EXTERNAL_STORAGE), PhotoLibraryPermissions.requested(26))
        assertEquals(listOf(READ_EXTERNAL_STORAGE), PhotoLibraryPermissions.requested(32))
        assertEquals(listOf(READ_MEDIA_IMAGES), PhotoLibraryPermissions.requested(33))
        assertEquals(listOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED), PhotoLibraryPermissions.requested(34))
        assertEquals(listOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED), PhotoLibraryPermissions.requested(37))
    }

    @Test
    fun `granted media is iOS's authorized, picked photos its limited, nothing its denied once asked`() {
        fun access(
            sdk: Int,
            vararg granted: String,
            asked: Boolean = true,
        ) = PhotoLibraryPermissions.access(sdk, granted.toSet(), asked)
        assertEquals(PhotoLibraryAccess.AUTHORIZED, access(37, READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED))
        assertEquals(PhotoLibraryAccess.AUTHORIZED, access(33, READ_MEDIA_IMAGES))
        assertEquals(PhotoLibraryAccess.LIMITED, access(34, READ_MEDIA_VISUAL_USER_SELECTED))
        assertEquals(PhotoLibraryAccess.AUTHORIZED, access(26, READ_EXTERNAL_STORAGE))
        assertEquals(PhotoLibraryAccess.DENIED, access(37))
        assertEquals(PhotoLibraryAccess.NOT_DETERMINED, access(37, asked = false))
        assertEquals(PhotoLibraryAccess.NOT_DETERMINED, access(28, asked = false))
        // Storage doesn't count from 13 on, nor picked photos before 14.
        assertEquals(PhotoLibraryAccess.DENIED, access(33, READ_EXTERNAL_STORAGE))
        assertEquals(PhotoLibraryAccess.DENIED, access(33, READ_MEDIA_VISUAL_USER_SELECTED))
        assertEquals(PhotoLibraryAccess.DENIED, access(32, READ_MEDIA_IMAGES))
        assertTrue(PhotoLibraryAccess.AUTHORIZED.canRead)
        assertTrue(PhotoLibraryAccess.LIMITED.canRead)
        assertFalse(PhotoLibraryAccess.DENIED.canRead)
        assertFalse(PhotoLibraryAccess.NOT_DETERMINED.canRead)
    }

    @Test
    fun `the recent photos are those taken or added since, newest first, twenty at most`() {
        val since = Instant.parse("2026-10-22T21:00:00Z")
        val day = 86_400L
        val rows =
            listOf(
                // Taken long ago, added now: when it was taken counts, as iOS's creation date does.
                MediaRow("old-photo", Instant.parse("2025-01-01T10:00:00Z").toEpochMilli(), since.epochSecond + day),
                // No date taken (a screenshot, a saved picture): when it was added.
                MediaRow("screenshot", null, since.epochSecond + 2 * day),
                MediaRow("zero-taken", 0, since.epochSecond + 3 * day),
                MediaRow("camera", since.plusSeconds(day).toEpochMilli(), since.epochSecond + 4 * day),
                MediaRow("edge", since.toEpochMilli(), since.epochSecond),
                MediaRow("too-old", since.minusSeconds(1).toEpochMilli(), since.epochSecond + day),
            )
        val picked = RecentPhotos.pick(rows, since)
        assertEquals(listOf("zero-taken", "screenshot", "camera", "edge"), picked.map { it.id })
        assertEquals("screenshot", picked[1].uri)
        assertEquals(Instant.ofEpochSecond(since.epochSecond + 2 * day), picked[1].createdAt)
        val many = (1..30).map { MediaRow("p$it", null, since.epochSecond + it) }
        assertEquals((30 downTo 11).map { "p$it" }, RecentPhotos.pick(many, since).map { it.id })
        assertEquals(20, RecentPhotos.LIMIT)
    }
}
