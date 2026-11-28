package com.abodenestly.sync

import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

/**
 * The open household database as [DatabaseRegistry.openAndRun] hands it out: valid only inside that block, which holds
 * the registry lock. Exposes just the reads and the write SHOP-15 needs, so Room stays inside :sync.
 */
class HouseholdScope internal constructor(val householdId: UUID, private val db: HouseholdDatabase) {
    /** The local household row's `module_shopping`; null when not pulled yet (see [DatabaseRegistry.shoppingModuleEnabled]). */
    suspend fun shoppingModuleEnabled(): Boolean? = db.shoppingLists().moduleShopping(householdId.toString())

    /** The household's live lists, read once. */
    suspend fun shoppingListRecords(): List<ListRecord> =
        db.shoppingLists().liveLists(householdId.toString()).map { DatabaseRegistry.toRecord(it) }

    /** [DatabaseRegistry.upsert] without taking the lock again: the local row and its outbox entry in one transaction. */
    fun upsert(table: String, row: JsonObject, now: Instant = Instant.now()) = upsertIn(db, householdId, table, row, now)
}
