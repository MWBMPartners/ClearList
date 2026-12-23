package com.mwbm.clearlist.core.featureslogic

// Lists the AI may see (ClearList V2 A13, docs/clearlist-v2/AI_LISTS.md; iOS UtilitiesListAccess.swift): which lists are
// private and why, and what a list's entry in the menu says. Pure: no I/O, no clock.

/** Why a list is private. */
public enum class ListLockReason { PERSON, SHARED, SENSITIVE, ONLY_HERE, RENAMED }

/** A list's lock, as the person sees it. */
public data class ListLock(
    /** Private, as far as the server has it. A lock the person asked for that isn't saved yet doesn't count. */
    val isOn: Boolean,
    /** Why it is private; for an open one, why it would have been (the person allowed it). Null: an ordinary open list. */
    val reason: ListLockReason?,
    /** The person's last tap hasn't reached the server. */
    val isUnsaved: Boolean = false,
    /** It goes in nothing this phone sends. */
    val isLeftOut: Boolean = isOn,
) {
    /** It can't be unlocked. */
    val isFixed: Boolean get() = reason == ListLockReason.ONLY_HERE

    public companion object {
        public const val PRIVATE: String = "private"
        public const val OPEN: String = "open"
        public const val AUTO: String = "auto"

        /**
         * [saved]: what the server has, "private" or "open"; null: automatic. [pending]: still to be saved, "auto" too.
         * [renamed]: a shared list no longer has the name it was unlocked under, so "open" doesn't count.
         */
        public fun of(
            onlyHere: Boolean,
            shared: Boolean,
            sensitive: Boolean,
            saved: String?,
            pending: String?,
            renamed: Boolean = false,
        ): ListLock {
            if (onlyHere) return ListLock(true, ListLockReason.ONLY_HERE)
            val automatic =
                when {
                    shared -> ListLockReason.SHARED
                    sensitive -> ListLockReason.SENSITIVE
                    else -> null
                }
            val isRenamed = renamed && shared
            val isOn = saved == PRIVATE || (saved != OPEN || isRenamed) && automatic != null
            val reason =
                when {
                    saved == PRIVATE -> ListLockReason.PERSON
                    isRenamed -> ListLockReason.RENAMED
                    else -> automatic
                }
            return ListLock(isOn, reason, pending != null, isOn || pending == PRIVATE)
        }

        /** What to tell the server for the person's tap. */
        public fun state(
            locked: Boolean,
            shared: Boolean,
            sensitive: Boolean,
        ): String =
            when {
                locked -> PRIVATE
                shared || sensitive -> OPEN
                else -> AUTO
            }
    }
}

/** The words that go with a list in the menu. */
public object MenuWords {
    public const val MAX: Int = 6
    private const val MAX_LENGTH = 40
    private val spaces = Regex("[\\s\\u00A0\\u2000-\\u200A\\u202F\\u3000]+")

    /**
     * The person's own words for the list first, then what a reading said, then what filing has taught: each once, short,
     * and none the sensitive check holds.
     */
    public fun of(
        purpose: String?,
        about: List<String>,
        learned: List<String>,
    ): List<String> {
        val seen = HashSet<String>()
        return (listOf(purpose.orEmpty()) + about + learned)
            .asSequence()
            .map { words -> words.split(spaces).filter { it.isNotEmpty() }.joinToString(" ") }
            .filter {
                it.isNotEmpty() &&
                    it.codePointCount(0, it.length) <= MAX_LENGTH &&
                    !SensitiveWords.isHeld(it) &&
                    seen.add(it.lowercase())
            }.take(MAX)
            .toList()
    }
}
