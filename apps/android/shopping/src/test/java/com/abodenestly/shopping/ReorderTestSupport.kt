package com.abodenestly.shopping

import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.ListItemEntity
import com.abodenestly.sync.StoreEntity
import java.time.Instant
import java.util.UUID

/** SHOP-07 fixture: list `l1` ("Groceries", at store "Test Market" when [withStore]) with Milk, Eggs and Bread, oldest first. */
internal suspend fun seedReorder(registry: DatabaseRegistry, household: UUID, store: String, withStore: Boolean = true, now: Instant) {
    val hid = household.toString()
    registry.open(household)
    registry.withSearchDao { dao ->
        if (withStore) dao.upsertStore(StoreEntity(store, hid, "Test Market"))
        listOf("Milk", "Eggs", "Bread").forEachIndexed { i, name ->
            dao.upsertListItem(ListItemEntity("i$i", hid, "l1", name, nameKey = name.lowercase(), createdAt = "2026-11-01T10:0$i:00.000Z"))
        }
    }
    createList(registry, household, "Groceries", if (withStore) store else null, now, "l1")
}
