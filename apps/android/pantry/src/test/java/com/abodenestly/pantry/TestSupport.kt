package com.abodenestly.pantry

import com.abodenestly.sync.CategoryEntity
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LocationEntity
import com.abodenestly.sync.PantryItemEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.UUID

fun uuid(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

/** Polls [condition] for up to [timeoutMs]; the database and the engine answer on other threads. */
suspend fun awaitUntil(timeoutMs: Long = 5_000, condition: suspend () -> Boolean) {
    withTimeout(timeoutMs) { while (!condition()) delay(10) }
}

/** The three places the server seeds for every household (CORE-02-db), as a pull brings them. */
fun seedDefaults(registry: DatabaseRegistry, householdId: String) = runBlocking {
    registry.withSearchDao { dao ->
        dao.upsertLocation(LocationEntity("l1", householdId, "Fridge", kind = "fridge"))
        dao.upsertLocation(LocationEntity("l2", householdId, "Freezer", kind = "freezer"))
        dao.upsertLocation(LocationEntity("l3", householdId, "Pantry", kind = "pantry"))
    }
}

/** A live `pantry_item` as a pull brings it (PANT-02); the columns the tests do not name stay unset. */
fun seedItem(
    registry: DatabaseRegistry,
    householdId: String,
    id: String,
    name: String,
    locationId: String? = null,
    unit: String? = null,
    quantity: Double? = 1.0,
    addedAt: String? = "2026-11-20",
    expiresAt: String? = null,
    note: String? = null,
    deletedAt: String? = null,
    lowThreshold: Double? = null,
    autoAdd: Boolean? = null,
    categoryId: String? = null,
) = runBlocking {
    registry.withSearchDao { dao ->
        dao.upsertPantryItem(
            PantryItemEntity(
                id, householdId, name, deletedAt, locationId = locationId, quantity = quantity, unit = unit,
                addedAt = addedAt, expiresAt = expiresAt, note = note, lowThreshold = lowThreshold, autoAdd = autoAdd, categoryId = categoryId,
            ),
        )
    }
}

/** The ten categories the server seeds for every household (PANT-08-db), as a pull brings them. Dairy keeps 7 days and Other has no shelf life. */
fun seedCategories(registry: DatabaseRegistry, householdId: String) {
    val shelf = listOf(
        "Dairy" to 7, "Meat" to 3, "Fish" to 2, "Fruit & veg" to 5, "Bakery" to 3,
        "Frozen" to 180, "Dry goods" to 365, "Tins & jars" to 730, "Drinks" to 180, "Other" to null,
    )
    shelf.forEachIndexed { index, (name, days) -> seedCategory(registry, householdId, "c${index + 1}", name, days) }
}

/** One `category` row as a pull brings it. */
fun seedCategory(registry: DatabaseRegistry, householdId: String, id: String, name: String, days: Int?, deletedAt: String? = null) = runBlocking {
    registry.withSearchDao { dao -> dao.upsertCategory(CategoryEntity(id, householdId, name, days, deletedAt = deletedAt)) }
}
