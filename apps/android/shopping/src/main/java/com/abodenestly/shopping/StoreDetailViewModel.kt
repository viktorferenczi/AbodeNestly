package com.abodenestly.shopping

import androidx.lifecycle.ViewModel
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.ApiService
import com.abodenestly.sync.AisleOrder
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.StoreOrderRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** One learned stop in C5. */
data class AisleRow(val nameKey: String, val name: String, val samples: Int)

/**
 * What the C5 store screen shows (SHOP-06). [loaded] is false until the first read, so the empty state does not flash.
 * [writeFailed] is set when the last change could not be saved (offline or refused). [confirmingReset] is the "Reset learning" dialog.
 */
data class StoreDetailUiState(
    val rows: List<AisleRow> = emptyList(),
    val loaded: Boolean = false,
    val online: Boolean = true,
    val writeFailed: Boolean = false,
    val confirmingReset: Boolean = false,
    val busy: Boolean = false,
)

/**
 * DESIGN C5. Shows the learned aisle order of one store and lets the person move a stop or forget what was learned.
 * `store_item_order` has no `id`, so `/sync` cannot carry it: a change is written straight to the server (SPEC §7, like PANT-13
 * conversions) and, once that succeeds, to the local table so the screen updates at once. Offline nothing is written and the
 * screen says so. A move writes what [AisleOrder.planMove] plans (a position between its new neighbours). Twins: web `StoreDetail.tsx`, iOS `StoreDetailModel`.
 */
class StoreDetailViewModel(
    private val householdId: UUID,
    private val storeId: String,
    private val database: DatabaseRegistry,
    private val api: ApiService?,
    isOnline: StateFlow<Boolean>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {
    private val mutableState = MutableStateFlow(StoreDetailUiState(online = isOnline.value))
    val state: StateFlow<StoreDetailUiState> = mutableState.asStateFlow()

    init {
        scope.launch {
            database.storeOrderRows(householdId).collect { orders ->
                val names = runCatching { AisleOrder.names(database.itemNames(householdId)) }.getOrDefault(emptyMap())
                mutableState.update { s ->
                    s.copy(
                        rows = AisleOrder.rows(orders, storeId).map { AisleRow(it.nameKey, names[it.nameKey] ?: it.nameKey, it.samples) },
                        loaded = true,
                    )
                }
            }
        }
        scope.launch { isOnline.collect { online -> mutableState.update { it.copy(online = online) } } }
    }

    /** Moves the stop at [from] to index [to] (AC4). `true` when the server accepted every write and the local rows were updated. */
    suspend fun move(from: Int, to: Int): Boolean {
        val api = api ?: return fail()
        val rows = mutableState.value.rows
        val target = AisleOrder.moveTarget(from, to, rows.size) ?: return false
        if (mutableState.value.busy) return false
        mutableState.update { it.copy(busy = true) }
        return try {
            val current = runCatching { AisleOrder.rows(database.storeOrdersOf(householdId, storeId), storeId) }.getOrNull() ?: return fail()
            for (write in AisleOrder.planMove(current, from, target)) {
                val result = api.upsertStoreItemOrder(householdId, UUID.fromString(storeId), write.nameKey, write.position, AisleOrder.DRAG_SAMPLES)
                if (result !is ApiResult.Success) return fail()
                runCatching {
                    database.putStoreOrder(householdId, StoreOrderRecord(storeId, write.nameKey, write.position, AisleOrder.DRAG_SAMPLES))
                }.onFailure { return fail() }
            }
            mutableState.update { it.copy(writeFailed = false) }
            true
        } finally {
            mutableState.update { it.copy(busy = false) }
        }
    }

    fun askReset() = mutableState.update { it.copy(confirmingReset = true) }

    fun cancelReset() = mutableState.update { it.copy(confirmingReset = false) }

    /** "Reset learning" after the confirmation (AC5): the server forgets the store's order, then the local table does. */
    suspend fun resetLearning(): Boolean {
        mutableState.update { it.copy(confirmingReset = false) }
        if (mutableState.value.busy) return false
        val api = api ?: return fail()
        mutableState.update { it.copy(busy = true) }
        return try {
            if (api.deleteStoreItemOrders(UUID.fromString(storeId)) !is ApiResult.Success) return fail()
            runCatching { database.deleteStoreOrders(householdId, storeId) }.onFailure { return fail() }
            mutableState.update { it.copy(writeFailed = false) }
            true
        } finally {
            mutableState.update { it.copy(busy = false) }
        }
    }

    private fun fail(): Boolean {
        mutableState.update { it.copy(writeFailed = true) }
        return false
    }
}
