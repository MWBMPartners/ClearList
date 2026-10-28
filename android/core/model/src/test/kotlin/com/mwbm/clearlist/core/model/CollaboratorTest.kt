package com.mwbm.clearlist.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Ports of iOS CollaboratorAvatarColorTests (Cycle2CollabTests) and NumericCrashSafetyTests' palette index. */
class CollaboratorTest {
    @Test
    fun `stable hash matches published FNV-1a vectors`() {
        assertEquals(0xcbf29ce484222325uL.toLong(), Collaborator.stableHash(""))
        assertEquals(0xaf63dc4c8601ec8cuL.toLong(), Collaborator.stableHash("a"))
        assertEquals(0x85944171f73967e8uL.toLong(), Collaborator.stableHash("foobar"))
    }

    /** Pinned values: the same key gets the same colour on every launch and on iOS. */
    @Test
    fun `same key always gets the same colour`() {
        val userId = "3f2504e0-4f89-11d3-9a0c-0305e82c3301"
        assertEquals(0, Collaborator.avatarPaletteIndex(Collaborator.stableHash(userId)))
        assertEquals("#2DD4BF", Collaborator.avatarColorHex(userId))
        assertEquals("#AF52DE", Collaborator.avatarColorHex("Alex"))
        assertEquals("#AF52DE", Collaborator.avatarColorHex(String(charArrayOf('A', 'l', 'e', 'x'))))
        val member = Collaborator(id = userId, name = "Sam", isCurrentUser = false)
        assertEquals(Collaborator.avatarColorHex(userId), member.avatarColorHex)
        // Non-ASCII keys hash their UTF-8 bytes, as Swift's `utf8` view does.
        assertEquals(
            0xcbf29ce484222325uL
                .let {
                    ((it xor 0xC3uL) * 0x100000001b3uL xor 0xA9uL) * 0x100000001b3uL
                }.toLong(),
            Collaborator.stableHash("é"),
        )
    }

    @Test
    fun `every key maps inside the palette`() {
        val indices = (0 until 200).map { Collaborator.avatarPaletteIndex(Collaborator.stableHash("user-$it")) }
        assertTrue(indices.all { it in Collaborator.avatarPalette.indices })
        assertEquals(Collaborator.avatarPalette.size, indices.toSet().size)
    }

    @Test
    fun `avatar palette index is safe for every hash`() {
        val count = Collaborator.avatarPalette.size.toULong()
        for (hash in listOf(Long.MIN_VALUE, Long.MIN_VALUE + 1, -7L, -1L, 0L, 1L, 7L, Long.MAX_VALUE)) {
            val index = Collaborator.avatarPaletteIndex(hash)
            assertTrue(index in Collaborator.avatarPalette.indices, "$hash")
            val magnitude = if (hash == Long.MIN_VALUE) 1uL shl 63 else kotlin.math.abs(hash).toULong()
            assertEquals((magnitude % count).toInt(), index, "$hash")
        }
        assertEquals(3, Collaborator.avatarPaletteIndex(-3))
        // 2^63 % 7 = 1, so Long.MIN_VALUE isn't treated as 0 or negative.
        assertEquals(1, Collaborator.avatarPaletteIndex(Long.MIN_VALUE))
    }
}
