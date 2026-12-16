package com.mwbm.clearlist.feature.sharing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.TripAiClient
import com.mwbm.clearlist.core.network.TripAiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject

/** Account-bound online operations; no draft is optimistically promoted to an ordinary item. */
@HiltViewModel
public class TripAiViewModel
    @Inject
    constructor(
        rpc: SupabaseRpc,
        private val auth: AuthClient,
    ) : ViewModel() {
        private val client = TripAiClient(rpc)
        private val lease = auth.accountLease
        private val mutable = MutableStateFlow(TripAiState())
        public val state: kotlinx.coroutines.flow.StateFlow<TripAiState> = mutable.asStateFlow()
        private val working = MutableStateFlow(false)
        public val busy: kotlinx.coroutines.flow.StateFlow<Boolean> = working.asStateFlow()
        private val failure = MutableStateFlow<String?>(null)
        public val error: kotlinx.coroutines.flow.StateFlow<String?> = failure.asStateFlow()
        public var snapshot: JsonObject? = null
        public var afterChange: suspend (TripAiState) -> Unit = {}

        public fun call(
            tripId: String,
            op: String,
            fields: JsonObject = JsonObject(emptyMap()),
            next: ((TripAiState) -> Unit)? = null,
        ) {
            if (working.value && op != "cancel") return
            working.value = true
            failure.value = null
            viewModelScope.launch {
                try {
                    auth.validate(lease)
                    val result =
                        client.call(
                            tripId,
                            op,
                            buildJsonObject {
                                fields.forEach { (k, v) -> put(k, v) }
                                snapshot?.let { put("localSnapshot", it) }
                            },
                        )
                    auth.validate(lease)
                    afterChange(result)
                    mutable.value = result
                    working.value = false
                    next?.invoke(result)
                } catch (cancelled: CancellationException) {
                    mutable.value = TripAiState()
                    throw cancelled
                } catch (e: Exception) {
                    failure.value = e.message ?: "Couldn't update itinerary. Try again."
                } finally {
                    working.value = false
                }
            }
        }
    }
