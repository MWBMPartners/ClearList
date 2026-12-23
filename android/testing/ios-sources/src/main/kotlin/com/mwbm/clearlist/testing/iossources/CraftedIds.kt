package com.mwbm.clearlist.testing.iossources

import java.util.UUID

/**
 * The ids iOS's order tests are built on: their strings first differ at a digit against a letter, at the start, at the end
 * and beside a dash (written in either case), so a sort's tie-break meets every comparison. [random] more follow, at random.
 */
public fun craftedIds(random: Int = 0): List<UUID> =
    listOf(
        "00000000-0000-4000-8000-00000000000A",
        "00000000-0000-4000-8000-000000000009",
        "00000000-0000-4000-8000-00000000000b",
        "A0000000-0000-4000-8000-000000000000",
        "90000000-0000-4000-8000-000000000000",
        "b0000000-0000-4000-8000-000000000000",
        "0000000a-0000-4000-8000-000000000000",
        "00000009-0000-4000-8000-000000000000",
        "00000000-a000-4000-8000-000000000000",
        "00000000-9000-4000-8000-000000000000",
        "00000000-0000-4000-F000-000000000000",
        "00000000-0000-4000-8000-F00000000000",
        "00000000-0000-4000-8000-100000000000",
        "FFFFFFFF-FFFF-4FFF-BFFF-FFFFFFFFFFFF",
        "ffffffff-ffff-4fff-bfff-fffffffffffe",
        "00000000-0000-0000-0000-000000000000",
    ).map(UUID::fromString) + List(random) { UUID.randomUUID() }
