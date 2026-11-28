package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import java.util.UUID

/**
 * The list [listId] names as [scope] sees it ([ListStore.observeList]), followed through Stop Sharing: when its id
 * goes and [rekeyed] knows the id it took ([SharedListSyncEngine.rekeyedId]), the new id is followed instead of the
 * list reading as gone, as an iOS screen keeps the same model (ServicesSharedListSyncEngine.swift `stopSharing`). Null once
 * the list has gone for good.
 */
@OptIn(ExperimentalCoroutinesApi::class)
public fun ListStore.observeListFollowingRekeys(
    listId: UUID,
    scope: String,
    rekeyed: (UUID) -> UUID?,
): Flow<ClearList?> =
    flow {
        val followed = MutableStateFlow(listId)
        emitAll(
            followed
                .flatMapLatest { id -> observeList(id, scope).map { id to it } }
                .transform { (id, list) ->
                    val next = if (list == null) rekeyed(id) else null
                    if (next != null) followed.value = next else emit(list)
                },
        )
    }
