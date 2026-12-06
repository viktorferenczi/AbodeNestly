package com.abodenestly.sync

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.util.UUID

/** A live `recipe` row (PANT-12). Local projection, not a contract entity. Twin: iOS `RecipeRecord`. */
data class RecipeRecord(val id: String, val name: String, val instructions: String? = null)

/** A live `recipe_ingredient` row. [quantity] is null for "some". Twin: iOS `RecipeIngredientRecord`. */
data class RecipeIngredientRecord(val id: String, val recipeId: String, val name: String, val quantity: Double? = null, val unit: String? = null)

/** The list "Add missing to list" writes to: the oldest live list that is neither archived nor a template (D7). */
data class RecipeTargetList(val id: String, val name: String)

/** An ingredient as the form hands it to a save: [id] is set when it already exists. */
data class RecipeIngredientInput(val id: String? = null, val name: String, val quantity: Double? = null, val unit: String? = null)

// Writes (SPEC §6.1): the local row and the outbox row in one transaction each. Callers kick sync.

private fun number(value: Double?) = if (value == null) JsonNull else JsonPrimitive(value)
private fun text(value: String?) = if (value == null) JsonNull else JsonPrimitive(value)

private fun ingredientRow(id: String, householdId: UUID, recipeId: String, input: RecipeIngredientInput, stamp: String): JsonObject {
    val name = input.name.trim()
    return buildJsonObject {
        put("id", JsonPrimitive(id))
        put("household_id", JsonPrimitive(householdId.toString()))
        put("recipe_id", JsonPrimitive(recipeId))
        put("name", JsonPrimitive(name))
        put("name_key", JsonPrimitive(NameKey.make(name)))
        put("quantity", number(input.quantity))
        put("unit", text(input.unit))
        put("deleted_at", JsonNull)
        put("created_at", JsonPrimitive(stamp))
        put("updated_at", JsonPrimitive(stamp))
        put("sync_seq", JsonPrimitive(0))
    }
}

/**
 * Creates a recipe ([before] null) or saves the changes of one, and returns its id. The recipe is queued first, so its
 * ingredients never reach the server before it. For an existing recipe only the changed columns are queued, each new
 * ingredient is an upsert and every live ingredient the form dropped gets a soft delete. [newIds] are the ids for new
 * ingredients, in order (a fresh one is made when they run out). Twin: iOS `HouseholdDatabase.saveRecipe`.
 */
suspend fun DatabaseRegistry.saveRecipe(
    householdId: UUID,
    id: String,
    before: RecipeRecord?,
    existing: List<RecipeIngredientRecord>,
    name: String,
    instructions: String?,
    ingredients: List<RecipeIngredientInput>,
    newIds: List<String> = emptyList(),
    now: Instant = Instant.now(),
): String {
    val cleanName = name.trim()
    val cleanInstructions = instructions?.trim()?.takeIf { it.isNotEmpty() }
    val spare = newIds.iterator()
    var written = 0
    // One millisecond apart, so the ingredients keep the order they were written in (they are read by created_at).
    fun nextStamp(): String {
        val offset = written.toLong()
        written += 1
        return syncStamp(now.plusMillis(offset))
    }
    fun nextId() = if (spare.hasNext()) spare.next() else UUID.randomUUID().toString()

    if (before == null) {
        val stamp = syncStamp(now)
        upsert(
            householdId, "recipe",
            buildJsonObject {
                put("id", JsonPrimitive(id))
                put("household_id", JsonPrimitive(householdId.toString()))
                put("name", JsonPrimitive(cleanName))
                put("instructions", text(cleanInstructions))
                put("deleted_at", JsonNull)
                put("created_at", JsonPrimitive(stamp))
                put("updated_at", JsonPrimitive(stamp))
                put("sync_seq", JsonPrimitive(0))
            },
            now,
        )
        for (input in ingredients) upsert(householdId, "recipe_ingredient", ingredientRow(nextId(), householdId, id, input, nextStamp()), now)
        return id
    }

    val changed = buildJsonObject {
        if (cleanName != before.name) put("name", JsonPrimitive(cleanName))
        if (cleanInstructions != before.instructions) put("instructions", text(cleanInstructions))
    }
    if (changed.isNotEmpty()) patch(householdId, "recipe", before.id, changed, now)

    val kept = mutableSetOf<String>()
    for (input in ingredients) {
        val old = input.id?.let { wanted -> existing.firstOrNull { it.id == wanted } }
        if (old == null) {
            upsert(householdId, "recipe_ingredient", ingredientRow(nextId(), householdId, before.id, input, nextStamp()), now)
            continue
        }
        kept += old.id
        val newName = input.name.trim()
        val fields = buildJsonObject {
            if (newName != old.name) put("name", JsonPrimitive(newName))
            if (input.quantity != old.quantity) put("quantity", number(input.quantity))
            if (input.unit != old.unit) put("unit", text(input.unit))
        }
        if (fields.isNotEmpty()) {
            patch(householdId, "recipe_ingredient", old.id, fields, now)
            // The server derives name_key from name; keep the local copy in step until the next pull.
            if ("name" in fields) {
                patch(householdId, "recipe_ingredient", old.id, buildJsonObject { put("name_key", JsonPrimitive(NameKey.make(newName))) }, now, localOnly = true)
            }
        }
    }
    for (old in existing) if (old.id !in kept) remove(householdId, "recipe_ingredient", old.id, now)
    return before.id
}

/** Soft delete of the recipe; its ingredients stay and go with it. */
suspend fun DatabaseRegistry.deleteRecipe(householdId: UUID, id: String, now: Instant = Instant.now()) =
    remove(householdId, "recipe", id, now)

/**
 * D7 "Add missing to list": one manual `list_item` per line (the caller picks the amount, the shortfall), in one transaction.
 * Returns how many were added; nothing is written for no lines. Twin: iOS `addRecipeItems`.
 */
suspend fun DatabaseRegistry.addRecipeItems(
    householdId: UUID,
    listId: String,
    lines: List<RecipeIngredientInput>,
    userId: String?,
    newIds: List<String> = emptyList(),
    now: Instant = Instant.now(),
): Int {
    if (lines.isEmpty()) return 0
    val stamp = syncStamp(now)
    val spare = newIds.iterator()
    val rows = lines.map { line ->
        val name = line.name.trim()
        buildJsonObject {
            put("id", JsonPrimitive(if (spare.hasNext()) spare.next() else UUID.randomUUID().toString()))
            put("household_id", JsonPrimitive(householdId.toString()))
            put("list_id", JsonPrimitive(listId))
            put("name", JsonPrimitive(name))
            put("name_key", JsonPrimitive(NameKey.make(name)))
            put("quantity", number(line.quantity))
            put("unit", text(line.unit))
            put("note", JsonNull)
            put("barcode", JsonNull)
            put("checked", JsonPrimitive(false))
            put("checked_at", JsonNull)
            put("checked_by", JsonNull)
            put("manual_position", JsonNull)
            put("source", JsonPrimitive("manual"))
            put("pantry_item_id", JsonNull)
            put("maint_task_id", JsonNull)
            put("created_by", text(userId))
            put("deleted_at", JsonNull)
            put("created_at", JsonPrimitive(stamp))
            put("updated_at", JsonPrimitive(stamp))
            put("sync_seq", JsonPrimitive(0))
        }
    }
    upsertAll(householdId, "list_item", rows, now)
    return rows.size
}
