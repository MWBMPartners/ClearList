package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Ports of the assignment rules in iOS ListAssignmentsTests. */
class AssignablePersonTest {
    private fun person(
        name: String,
        userId: String? = null,
        isMe: Boolean = false,
    ) = AssignablePerson(name, userId, "#2DD4BF", isMe)

    @Test
    fun `assigning writes name and account and identity ignores case`() {
        var cake = ListItem(name = "Cake")
        assertNull(cake.assigneeKey)
        cake = cake.assigned(person(" Sam ", userId = "ABC"))
        assertEquals("Sam", cake.assignedTo)
        assertEquals("abc", cake.assignedToUserId)
        assertEquals(person("Samuel", userId = "abc").id, cake.assigneeKey)
        cake = cake.assigned(person("Lily"))
        assertNull(cake.assignedToUserId)
        assertEquals(person("LILY").id, cake.assigneeKey)
        cake = cake.assigned(null)
        assertNull(cake.assignedTo)
        assertNull(cake.assigneeKey)
    }

    @Test
    fun `people read as you, by initial, and by account or name`() {
        assertEquals("You", person("Sam", isMe = true).displayName)
        assertEquals("Sam", person("Sam").displayName)
        assertEquals("S", person("  sam").initial)
        assertEquals("👨‍👩‍👧", person("👨‍👩‍👧 family").initial)
        assertEquals("?", person("   ").initial)
        assertEquals("u:abc", AssignablePerson.key("Anyone", "ABC"))
        assertEquals("n:grandma", AssignablePerson.key("  Grandma ", ""))
        assertEquals(200, ListItem(name = "Cake").assigned(person("x".repeat(300))).assignedTo?.length)
    }
}
