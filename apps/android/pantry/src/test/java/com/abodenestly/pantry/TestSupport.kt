package com.abodenestly.pantry

import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LocationEntity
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
