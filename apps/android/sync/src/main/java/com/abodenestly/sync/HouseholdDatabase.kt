package com.abodenestly.sync

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** `meta` key/value rows; today only `cursor` (SPEC §6.1). */
@Entity(tableName = "meta")
data class MetaEntity(
    @PrimaryKey val key: String,
    val value: String,
)

/** A queued write in the SPEC §6.2 envelope. `id` is the client-generated mutation id the server dedupes on. */
@Entity(tableName = "outbox", indices = [Index(value = ["id"], unique = true)])
data class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val id: String,
    @ColumnInfo(name = "table_name") val tableName: String,
    val op: String,
    @ColumnInfo(name = "row_id") val rowId: String,
    val data: String,
    @ColumnInfo(name = "client_ts") val clientTs: String,
)

/**
 * The server's `shopping_list` columns (SHOP-08 widened the CORE-era placeholder, like iOS v6 and web). Everything
 * past `deleted_at` is nullable: rows written before a pull carry no server stamps yet.
 */
@Entity(tableName = "shopping_list")
data class ShoppingListEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "store_id") val storeId: String? = null,
    @ColumnInfo(name = "is_template") val isTemplate: Boolean? = null,
    @ColumnInfo(name = "share_token") val shareToken: String? = null,
    @ColumnInfo(name = "archived_at") val archivedAt: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/**
 * The server's `activity` columns (CORE-08), so the Home feed reads offline. Timestamps are fixed-width UTC text
 * (`DatabaseRegistry.stamp`), so ordering by the column is ordering by time. Web twin: Dexie `activity`.
 */
@Entity(tableName = "activity", indices = [Index(value = ["household_id", "created_at"])])
data class ActivityEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "actor_id") val actorId: String?,
    val module: String,
    val entity: String,
    @ColumnInfo(name = "entity_id") val entityId: String,
    val action: String,
    val summary: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String?,
    @ColumnInfo(name = "sync_seq") val syncSeq: Int,
)


/**
 * CORE-09: the minimal local copies the household search reads (id, household, name, tombstone). The module stories
 * (SHOP-*, PANT-*, MAINT-*) widen them to the full server columns; SHOP-08 did `list_item`, `store` and `location`.
 * Web twin: Dexie tables of the same names.
 */
@Entity(tableName = "list_item", indices = [Index(value = ["household_id"])])
data class ListItemEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "list_id") val listId: String,
    val name: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "name_key") val nameKey: String? = null,
    val quantity: Double? = null,
    val unit: String? = null,
    val note: String? = null,
    val barcode: String? = null,
    val checked: Boolean? = null,
    @ColumnInfo(name = "checked_at") val checkedAt: String? = null,
    @ColumnInfo(name = "checked_by") val checkedBy: String? = null,
    @ColumnInfo(name = "manual_position") val manualPosition: Int? = null,
    val source: String? = null,
    @ColumnInfo(name = "pantry_item_id") val pantryItemId: String? = null,
    @ColumnInfo(name = "maint_task_id") val maintTaskId: String? = null,
    @ColumnInfo(name = "created_by") val createdBy: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/**
 * The server's `pantry_item` columns (PANT-02, widened in v8 like [LocationEntity]); every added column is nullable, so rows
 * written before v8 read null until a pull replaces them. `quantity` is read-only here: it is never sent (see [NEVER_SENT]).
 * Dates are `YYYY-MM-DD` text, as the server's `date` columns.
 */
@Entity(tableName = "pantry_item", indices = [Index(value = ["household_id"]), Index(value = ["household_id", "location_id"])])
data class PantryItemEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "location_id") val locationId: String? = null,
    @ColumnInfo(name = "category_id") val categoryId: String? = null,
    val quantity: Double? = null,
    val unit: String? = null,
    @ColumnInfo(name = "low_threshold") val lowThreshold: Double? = null,
    @ColumnInfo(name = "auto_add") val autoAdd: Boolean? = null,
    val barcode: String? = null,
    @ColumnInfo(name = "added_at") val addedAt: String? = null,
    @ColumnInfo(name = "expires_at") val expiresAt: String? = null,
    val note: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

@Entity(tableName = "recipe", indices = [Index(value = ["household_id"])])
data class RecipeEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    // The server's other columns (PANT-12); v12 adds them. Null on a row stored before the column existed.
    val instructions: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/**
 * The server's `recipe_ingredient` columns (PANT-12; SPEC §8): one ingredient of a recipe. `quantity` is null for "some". Pulled and
 * pushed; v12 adds it. `name_key` is the server's, or the client's own until the next pull. Twin: iOS v12.
 */
@Entity(tableName = "recipe_ingredient", indices = [Index(value = ["household_id", "recipe_id"])])
data class RecipeIngredientEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "recipe_id") val recipeId: String,
    val name: String,
    @ColumnInfo(name = "name_key") val nameKey: String? = null,
    val quantity: Double? = null,
    val unit: String? = null,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/**
 * The server's `notification` columns (PANT-16; SPEC §8): one inbox row. Pulled for the household, and `read_at` is the only column a
 * client pushes (the server rejects the rest). `data` is the payload as JSON text (`{"pantry_item_id": …}` for eat soon). v13 adds it.
 * Twin: iOS v13.
 */
@Entity(tableName = "notification", indices = [Index(value = ["household_id", "created_at"])])
data class NotificationEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "user_id") val userId: String? = null,
    val type: String,
    val title: String,
    val body: String,
    val data: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "sent_at") val sentAt: String? = null,
    @ColumnInfo(name = "read_at") val readAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/** The list "Add missing to list" writes to (PANT-12): id and name of the oldest live list that is neither archived nor a template. */
data class RecipeListRow(val id: String, val name: String)

@Entity(tableName = "asset", indices = [Index(value = ["household_id"])])
data class AssetEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    // MAINT-02 (v15): the full asset. Dates are `YYYY-MM-DD` text; `purchase_price` is exact decimal text, like `item_price.price`.
    @ColumnInfo(name = "house_id") val houseId: String? = null,
    val kind: String? = null,
    val brand: String? = null,
    val model: String? = null,
    val serial: String? = null,
    val room: String? = null,
    @ColumnInfo(name = "purchase_date") val purchaseDate: String? = null,
    @ColumnInfo(name = "purchase_price") val purchasePrice: String? = null,
    @ColumnInfo(name = "warranty_until") val warrantyUntil: String? = null,
    @ColumnInfo(name = "qr_code") val qrCode: String? = null,
    val notes: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

@Entity(tableName = "maint_task", indices = [Index(value = ["household_id"])])
data class MaintTaskEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val title: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    // MAINT-03 (v16): the full task. `next_due` is `YYYY-MM-DD` text; `rrule` is RFC 5545, null for a one-off.
    @ColumnInfo(name = "house_id") val houseId: String? = null,
    @ColumnInfo(name = "asset_id") val assetId: String? = null,
    val description: String? = null,
    val rrule: String? = null,
    @ColumnInfo(name = "next_due") val nextDue: String? = null,
    @ColumnInfo(name = "assigned_to") val assignedTo: String? = null,
    val season: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/** MAINT-01: the household's house profile. Pulled and pushed; `build_year` is a four-digit year when set. */
@Entity(tableName = "house", indices = [Index(value = ["household_id"])])
data class HouseEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    val address: String? = null,
    @ColumnInfo(name = "build_year") val buildYear: Int? = null,
    val notes: String? = null,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

@Entity(tableName = "store", indices = [Index(value = ["household_id"])])
data class StoreEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

@Entity(tableName = "location", indices = [Index(value = ["household_id"])])
data class LocationEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    val kind: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

@Entity(tableName = "contractor", indices = [Index(value = ["household_id"])])
data class ContractorEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    // MAINT-09 (v17): the full contractor.
    val trade: String? = null,
    val phone: String? = null,
    val email: String? = null,
    val notes: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/**
 * MAINT-05 (v18): a completed run of a maintenance task. `cost` is canonical digit text (never a Double, AGENTS.md §4); `done_at` is
 * a `YYYY-MM-DD` day; `done_by` is the member who did it, `contractor_id` the contractor when one did.
 */
@Entity(tableName = "maint_log", indices = [Index(value = ["household_id"]), Index(value = ["task_id"])])
data class MaintLogEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "asset_id") val assetId: String? = null,
    @ColumnInfo(name = "done_at") val doneAt: String,
    @ColumnInfo(name = "done_by") val doneBy: String? = null,
    @ColumnInfo(name = "contractor_id") val contractorId: String? = null,
    val cost: String? = null,
    val notes: String? = null,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/**
 * CORE-11: the server's `attachment` columns, so a household's photos and PDFs list offline. Web twin: Dexie `attachment`.
 */
@Entity(tableName = "attachment", indices = [Index(value = ["entity", "entity_id"])])
data class AttachmentEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val entity: String,
    @ColumnInfo(name = "entity_id") val entityId: String,
    @ColumnInfo(name = "storage_path") val storagePath: String,
    val mime: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Int,
    @ColumnInfo(name = "created_by") val createdBy: String?,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String?,
    @ColumnInfo(name = "sync_seq") val syncSeq: Int,
)

/**
 * CORE-12: one notification switch of one person in one household. The server's PK is (user_id, household_id, type);
 * there is no `id`, no soft delete and no row until the first change (a missing row means enabled). Web twin: Dexie `notification_pref`.
 */
@Entity(
    tableName = "notification_pref",
    primaryKeys = ["user_id", "household_id", "type"],
    indices = [Index(value = ["household_id"])],
)
data class NotificationPrefEntity(
    @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val type: String,
    val enabled: Boolean,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Int? = null,
)

/**
 * CORE-11: a pick made offline, waiting to upload. Separate from `outbox` on purpose: /sync carries rows, not bytes,
 * and nothing drains `outbox` yet (SHOP-08). `file_path` is relative to the app's files folder and holds the bytes.
 */
@Entity(tableName = "attachment_outbox")
data class AttachmentOutboxEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val entity: String,
    @ColumnInfo(name = "entity_id") val entityId: String,
    val filename: String,
    val mime: String,
    val size: Int,
    @ColumnInfo(name = "file_path") val filePath: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
)

/**
 * A change the server turned down (SPEC §6.3), kept so the sync sheet can offer Retry and Discard. `seq` is the old
 * `outbox.seq`, so Retry puts the row back at its place in the queue. Local-only: never pulled, never pushed.
 */
@Entity(tableName = "outbox_failed")
data class OutboxFailedEntity(
    @PrimaryKey val seq: Long,
    val id: String,
    @ColumnInfo(name = "table_name") val tableName: String,
    val op: String,
    @ColumnInfo(name = "row_id") val rowId: String,
    val data: String,
    @ColumnInfo(name = "client_ts") val clientTs: String,
    val reason: String,
    val detail: String?,
    @ColumnInfo(name = "failed_at") val failedAt: String,
)

/** Pull-only copies of the core tables (SPEC §6.3), same columns as the server. Screens still read their DataStore caches. */
@Entity(tableName = "household")
data class HouseholdEntity(
    @PrimaryKey val id: String,
    val name: String? = null,
    @ColumnInfo(name = "created_by") val createdBy: String? = null,
    @ColumnInfo(name = "module_shopping") val moduleShopping: Boolean? = null,
    @ColumnInfo(name = "module_pantry") val modulePantry: Boolean? = null,
    @ColumnInfo(name = "module_maintenance") val moduleMaintenance: Boolean? = null,
    val currency: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

@Entity(tableName = "member", primaryKeys = ["household_id", "user_id"])
data class MemberEntity(
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "user_id") val userId: String,
    val role: String? = null,
    @ColumnInfo(name = "joined_at") val joinedAt: String? = null,
    @ColumnInfo(name = "left_at") val leftAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

@Entity(tableName = "invite", indices = [Index(value = ["household_id"])])
data class InviteEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val code: String? = null,
    val role: String? = null,
    @ColumnInfo(name = "created_by") val createdBy: String? = null,
    @ColumnInfo(name = "expires_at") val expiresAt: String? = null,
    @ColumnInfo(name = "max_uses") val maxUses: Int? = null,
    val uses: Int? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/** The learned aisle order of one store (SHOP-06 reads it offline). */
@Entity(tableName = "store_item_order", primaryKeys = ["store_id", "name_key"], indices = [Index(value = ["household_id"])])
data class StoreItemOrderEntity(
    @ColumnInfo(name = "store_id") val storeId: String,
    @ColumnInfo(name = "name_key") val nameKey: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "mean_position") val meanPosition: Double? = null,
    val samples: Int? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/**
 * One observed price of an item at a store (SHOP-12; SPEC §8 `ItemPrice`). [price] is TEXT: the canonical plain decimal
 * digits ("1.1", never a binary float), converted to and from `BigDecimal` at the edge (AGENTS.md §4). Stamps are
 * fixed-width UTC text, so comparing the text compares the time.
 */
@Entity(tableName = "item_price", indices = [Index(value = ["store_id", "name_key"]), Index(value = ["household_id"])])
data class ItemPriceEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "store_id") val storeId: String,
    @ColumnInfo(name = "name_key") val nameKey: String,
    val price: String,
    @ColumnInfo(name = "seen_at") val seenAt: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/**
 * One stock movement of a pantry item (PANT-07; SPEC §8 `PantryMovement`), pulled only: clients write a movement as a `delta`
 * mutation, never as a row, so `pantry_movement` is not in [PUSHABLE_TABLES]. [delta] is REAL like `pantry_item.quantity`.
 * Stamps are fixed-width UTC text, so comparing the text compares the time. Twin: iOS v9.
 */
@Entity(tableName = "pantry_movement", indices = [Index(value = ["pantry_item_id", "created_at"])])
data class PantryMovementEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "pantry_item_id") val pantryItemId: String,
    val delta: Double,
    val reason: String,
    @ColumnInfo(name = "actor_id") val actorId: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/**
 * The server's `category` columns (PANT-08; SPEC §8), pulled and pushed like [LocationEntity]. [defaultShelfDays] is null for a
 * category with no shelf life. Local only: v10 adds it, with no server change. Twin: iOS v10.
 */
@Entity(tableName = "category", indices = [Index(value = ["household_id"])])
data class CategoryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "household_id") val householdId: String,
    val name: String,
    @ColumnInfo(name = "default_shelf_days") val defaultShelfDays: Int? = null,
    @ColumnInfo(name = "created_at") val createdAt: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "deleted_at") val deletedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

/**
 * The server's `unit_conversion` columns (PANT-13; SPEC §8): "1 [fromUnit] = [factor] [toUnit]". The table has no `id` (its key is
 * household, from-unit, to-unit), so it is pulled but never queued: a save is a direct write (SPEC §7). Local only: v11 adds it,
 * with no server change. Twin: iOS v11.
 */
@Entity(tableName = "unit_conversion", primaryKeys = ["household_id", "from_unit", "to_unit"])
data class UnitConversionEntity(
    @ColumnInfo(name = "household_id") val householdId: String,
    @ColumnInfo(name = "from_unit") val fromUnit: String,
    @ColumnInfo(name = "to_unit") val toUnit: String,
    val factor: Double,
    @ColumnInfo(name = "updated_at") val updatedAt: String? = null,
    @ColumnInfo(name = "sync_seq") val syncSeq: Long? = null,
)

@Dao
interface MetaDao {
    @Query("SELECT value FROM meta WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: MetaEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun putIfAbsent(entity: MetaEntity)
}

@Dao
interface OutboxDao {
    @Query("SELECT COUNT(*) FROM outbox")
    suspend fun count(): Int

    @Insert
    suspend fun insert(entity: OutboxEntity)

    @Query("SELECT * FROM outbox ORDER BY seq")
    suspend fun all(): List<OutboxEntity>

    @Query("SELECT * FROM outbox_failed ORDER BY seq")
    suspend fun failed(): List<OutboxFailedEntity>

    /** The next batch for /sync: only the tables the server accepts; held-back rows stay queued. */
    @Query("SELECT * FROM outbox WHERE table_name IN (:tables) ORDER BY seq LIMIT :limit")
    suspend fun pushable(tables: List<String>, limit: Int): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE id = :id")
    suspend fun byId(id: String): OutboxEntity?

    @Query("DELETE FROM outbox WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("SELECT COUNT(*) FROM outbox WHERE table_name = :table AND row_id = :rowId")
    suspend fun countTargeting(table: String, rowId: String): Int

    /** PANT-10: how many queued changes still name this row (any table), read once. */
    @Query("SELECT COUNT(*) FROM outbox WHERE row_id = :rowId")
    suspend fun countForRow(rowId: String): Int

    /** The same count, re-emitted whenever the outbox changes. */
    @Query("SELECT COUNT(*) FROM outbox WHERE row_id = :rowId")
    fun observeCountForRow(rowId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM outbox WHERE table_name IN (:tables)")
    fun observePending(tables: List<String>): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFailed(row: OutboxFailedEntity)

    @Query("SELECT * FROM outbox_failed WHERE seq = :seq")
    suspend fun failedBySeq(seq: Long): OutboxFailedEntity?

    @Query("DELETE FROM outbox_failed WHERE seq = :seq")
    suspend fun deleteFailed(seq: Long)

    @Query("SELECT COUNT(*) FROM outbox_failed WHERE table_name = :table AND row_id = :rowId")
    suspend fun countFailedTargeting(table: String, rowId: String): Int

    @Query("SELECT COUNT(*) FROM outbox_failed")
    fun observeFailedCount(): Flow<Int>

    @Query("SELECT * FROM outbox_failed ORDER BY seq")
    fun observeFailed(): Flow<List<OutboxFailedEntity>>
}

/** D2's History reads (PANT-07). Each query names its own table, so a pull or a queued write re-emits it. */
@Dao
interface PantryMovementDao {
    @Query("SELECT * FROM pantry_movement WHERE pantry_item_id = :itemId AND deleted_at IS NULL")
    fun observeMovements(itemId: String): Flow<List<PantryMovementEntity>>

    @Query("SELECT * FROM outbox WHERE table_name = 'pantry_item' AND op = 'delta' AND row_id = :itemId ORDER BY seq")
    fun observeQueued(itemId: String): Flow<List<OutboxEntity>>

    @Query("SELECT * FROM outbox_failed WHERE table_name = 'pantry_item' AND op = 'delta' AND row_id = :itemId ORDER BY seq")
    fun observeFailed(itemId: String): Flow<List<OutboxFailedEntity>>

    /** PANT-11's Usage reads every item's movements at once. */
    @Query("SELECT * FROM pantry_movement WHERE deleted_at IS NULL")
    fun observeAllMovements(): Flow<List<PantryMovementEntity>>

    @Query("SELECT * FROM outbox WHERE table_name = 'pantry_item' AND op = 'delta' ORDER BY seq")
    fun observeAllQueued(): Flow<List<OutboxEntity>>

    @Query("SELECT * FROM outbox_failed WHERE table_name = 'pantry_item' AND op = 'delta' ORDER BY seq")
    fun observeAllFailed(): Flow<List<OutboxFailedEntity>>
}

@Dao
interface ShoppingListDao {
    @Query("SELECT * FROM shopping_list WHERE deleted_at IS NULL ORDER BY name")
    suspend fun all(): List<ShoppingListEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ShoppingListEntity)

    /** The household's live lists, archived and templates included (SHOP-01; the screen splits them). */
    @Query("SELECT * FROM shopping_list WHERE household_id = :householdId AND deleted_at IS NULL")
    fun observeLive(householdId: String): Flow<List<ShoppingListEntity>>

    /** Live items per list: how many are checked and how many there are. A list with no live items has no row. */
    @Query(
        "SELECT list_id, COALESCE(SUM(checked = 1), 0) AS checked, COUNT(*) AS all_count FROM list_item " +
            "WHERE household_id = :householdId AND deleted_at IS NULL GROUP BY list_id",
    )
    fun observeCounts(householdId: String): Flow<List<ListCountRow>>

    @Query("SELECT * FROM store WHERE household_id = :householdId AND deleted_at IS NULL ORDER BY name")
    fun observeStores(householdId: String): Flow<List<StoreEntity>>

    /** SHOP-05: the live stores with the number of items whose aisle position was learned for each (C4). */
    @Query(
        "SELECT s.id AS id, s.name AS name, COUNT(o.name_key) AS learned FROM store s " +
            "LEFT JOIN store_item_order o ON o.store_id = s.id " +
            "WHERE s.household_id = :householdId AND s.deleted_at IS NULL GROUP BY s.id, s.name ORDER BY s.name",
    )
    fun observeStoreRows(householdId: String): Flow<List<StoreRow>>

    /** One list in any deleted state (SHOP-02): the detail screen tells a missing or deleted list from a live one. */
    @Query("SELECT * FROM shopping_list WHERE household_id = :householdId AND id = :id")
    fun observeList(householdId: String, id: String): Flow<ShoppingListEntity?>

    /** SHOP-13: sets (or clears) the server-owned token on a live-or-deleted list row; returns how many rows it changed. */
    @Query("UPDATE shopping_list SET share_token = :token WHERE household_id = :householdId AND id = :id")
    suspend fun setShareToken(householdId: String, id: String, token: String?): Int

    /** The live items of one list. */
    @Query("SELECT * FROM list_item WHERE household_id = :householdId AND list_id = :listId AND deleted_at IS NULL")
    fun observeItems(householdId: String, listId: String): Flow<List<ListItemEntity>>

    /** The live items of one list, read once (SHOP-11 copies them). */
    @Query("SELECT * FROM list_item WHERE household_id = :householdId AND list_id = :listId AND deleted_at IS NULL")
    suspend fun liveItems(householdId: String, listId: String): List<ListItemEntity>

    /** SHOP-12: the household's live price observations, re-emitted on any change so a price written offline shows at once. */
    @Query("SELECT * FROM item_price WHERE household_id = :householdId AND deleted_at IS NULL")
    fun observePrices(householdId: String): Flow<List<ItemPriceEntity>>

    /** SHOP-17: all task rows, soft-deleted too: a deleted task still names the job a line was sent for. */
    @Query("SELECT * FROM maint_task WHERE household_id = :householdId")
    fun observeTaskTitles(householdId: String): Flow<List<MaintTaskEntity>>

    /** SHOP-15: the household row's `module_shopping`, read once; null when the row is not pulled yet or the flag is empty. */
    @Query("SELECT module_shopping FROM household WHERE id = :householdId")
    suspend fun moduleShopping(householdId: String): Boolean?

    /** SHOP-15: the household's live lists, read once (the assistant has no screen to observe from). */
    @Query("SELECT * FROM shopping_list WHERE household_id = :householdId AND deleted_at IS NULL")
    suspend fun liveLists(householdId: String): List<ShoppingListEntity>

    /** SHOP-12: the household's currency (CORE-05); null until the household row has been pulled. */
    @Query("SELECT currency FROM household WHERE id = :householdId")
    fun observeCurrency(householdId: String): Flow<String?>

    /** The household's item history for autocomplete: live rows, and rows checked before they were cleared or deleted. */
    @Query("SELECT * FROM list_item WHERE household_id = :householdId AND (deleted_at IS NULL OR checked = 1)")
    fun observeHistory(householdId: String): Flow<List<ListItemEntity>>
}

/** One row of [ShoppingListDao.observeCounts]. */
data class ListCountRow(
    @ColumnInfo(name = "list_id") val listId: String,
    val checked: Int,
    @ColumnInfo(name = "all_count") val allCount: Int,
)

@Dao
interface ActivityDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<ActivityEntity>)

    /** Newest live rows of one household; the screen applies the 30-day / 20-row window, the cap only keeps the flow small. */
    @Query("SELECT * FROM activity WHERE household_id = :householdId AND deleted_at IS NULL ORDER BY created_at DESC, id DESC LIMIT :limit")
    fun observeFeed(householdId: String, limit: Int): Flow<List<ActivityEntity>>
}

@Dao
interface NotificationPrefDao {
    @Query("SELECT * FROM notification_pref WHERE household_id = :householdId AND user_id = :userId")
    fun observe(householdId: String, userId: String): Flow<List<NotificationPrefEntity>>

    /** An upsert that keeps the pulled `updated_at` / `sync_seq` of an existing row. */
    @Query(
        "INSERT INTO notification_pref (user_id, household_id, type, enabled) VALUES (:userId, :householdId, :type, :enabled) " +
            "ON CONFLICT(user_id, household_id, type) DO UPDATE SET enabled = excluded.enabled",
    )
    suspend fun setEnabled(userId: String, householdId: String, type: String, enabled: Boolean)
}

@Dao
interface AttachmentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: AttachmentEntity)

    @Query("SELECT * FROM attachment WHERE household_id = :householdId AND entity = :entity AND entity_id = :entityId AND deleted_at IS NULL ORDER BY created_at, id")
    fun observe(householdId: String, entity: String, entityId: String): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM attachment WHERE household_id = :householdId AND entity = :entity AND entity_id = :entityId AND deleted_at IS NULL ORDER BY created_at, id")
    suspend fun list(householdId: String, entity: String, entityId: String): List<AttachmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueue(row: AttachmentOutboxEntity)

    @Query("SELECT * FROM attachment_outbox WHERE household_id = :householdId ORDER BY created_at, id")
    suspend fun pending(householdId: String): List<AttachmentOutboxEntity>

    /** PANT-10: the server accepted the soft delete, so the row goes from this device's lists. */
    @Query("UPDATE attachment SET deleted_at = :at, updated_at = :at WHERE id = :id")
    suspend fun markDeleted(id: String, at: String)

    @Query("SELECT file_path FROM attachment_outbox WHERE id = :id")
    suspend fun filePath(id: String): String?

    @Query("DELETE FROM attachment_outbox WHERE id = :id")
    suspend fun remove(id: String)
}

/**
 * One query per searchable table (CORE-09): the household's live rows. The name match is `Search.group` in `:core`
 * (locale-insensitive); SQLite `LIKE` only folds ASCII case, so it is not used. These tables hold names only, so the scan is the household.
 */
@Dao
interface SearchDao {
    /** MAINT-02: the live assets, by name. */
    @Query("SELECT * FROM asset WHERE household_id = :householdId AND deleted_at IS NULL ORDER BY name COLLATE NOCASE, id")
    fun observeAssets(householdId: String): Flow<List<AssetEntity>>

    /** MAINT-09: the live contractors by name. */
    @Query("SELECT * FROM contractor WHERE household_id = :householdId AND deleted_at IS NULL ORDER BY name COLLATE NOCASE, id")
    fun observeContractors(householdId: String): Flow<List<ContractorEntity>>

    /** MAINT-05: the live completion logs, newest first. */
    @Query("SELECT * FROM maint_log WHERE household_id = :householdId AND deleted_at IS NULL ORDER BY done_at DESC, created_at DESC, id")
    fun observeLogs(householdId: String): Flow<List<MaintLogEntity>>

    /** MAINT-03: the live tasks, soonest due first (undated last). */
    @Query("SELECT * FROM maint_task WHERE household_id = :householdId AND deleted_at IS NULL ORDER BY next_due IS NULL, next_due, title COLLATE NOCASE, id")
    fun observeTasks(householdId: String): Flow<List<MaintTaskEntity>>

    /** MAINT-01: the live houses, oldest first. */
    @Query("SELECT * FROM house WHERE household_id = :householdId AND deleted_at IS NULL ORDER BY created_at, id")
    fun observeHouses(householdId: String): Flow<List<HouseEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHouse(row: HouseEntity)

    @Query("SELECT * FROM list_item WHERE household_id = :householdId AND deleted_at IS NULL")
    fun listItems(householdId: String): Flow<List<ListItemEntity>>

    @Query("SELECT * FROM pantry_item WHERE household_id = :householdId AND deleted_at IS NULL")
    fun pantryItems(householdId: String): Flow<List<PantryItemEntity>>

    @Query("SELECT * FROM recipe WHERE household_id = :householdId AND deleted_at IS NULL")
    fun recipes(householdId: String): Flow<List<RecipeEntity>>

    @Query("SELECT * FROM asset WHERE household_id = :householdId AND deleted_at IS NULL")
    fun assets(householdId: String): Flow<List<AssetEntity>>

    @Query("SELECT * FROM maint_task WHERE household_id = :householdId AND deleted_at IS NULL")
    fun maintTasks(householdId: String): Flow<List<MaintTaskEntity>>

    @Query("SELECT * FROM store WHERE household_id = :householdId AND deleted_at IS NULL")
    fun stores(householdId: String): Flow<List<StoreEntity>>

    @Query("SELECT * FROM location WHERE household_id = :householdId AND deleted_at IS NULL")
    fun locations(householdId: String): Flow<List<LocationEntity>>

    @Query("SELECT * FROM contractor WHERE household_id = :householdId AND deleted_at IS NULL")
    fun contractors(householdId: String): Flow<List<ContractorEntity>>

    /** Every category of the household, soft-deleted ones too: D2 keeps naming a category that was deleted elsewhere (PANT-08). */
    @Query("SELECT * FROM category WHERE household_id = :householdId")
    fun categories(householdId: String): Flow<List<CategoryEntity>>

    /** The household's live recipe ingredients, in the order they were written (PANT-12). */
    @Query("SELECT * FROM recipe_ingredient WHERE household_id = :householdId AND deleted_at IS NULL ORDER BY created_at, id")
    fun recipeIngredients(householdId: String): Flow<List<RecipeIngredientEntity>>

    /** The household's inbox, newest first (PANT-16, DESIGN B10). */
    @Query("SELECT * FROM notification WHERE household_id = :householdId ORDER BY created_at DESC, id")
    fun notifications(householdId: String): Flow<List<NotificationEntity>>

    /** The list Add missing writes to (PANT-12, D7): the oldest live list that is neither archived nor a template. */
    @Query(
        "SELECT id, name FROM shopping_list WHERE household_id = :householdId AND deleted_at IS NULL AND archived_at IS NULL " +
            "AND COALESCE(is_template, 0) = 0 ORDER BY COALESCE(created_at, ''), id LIMIT 1",
    )
    fun recipeTargetList(householdId: String): Flow<RecipeListRow?>

    /** Every unit conversion of the household (PANT-13). */
    @Query("SELECT * FROM unit_conversion WHERE household_id = :householdId")
    fun unitConversions(householdId: String): Flow<List<UnitConversionEntity>>

    /** Every learned aisle position of the household (SHOP-06). */
    @Query("SELECT * FROM store_item_order WHERE household_id = :householdId AND mean_position IS NOT NULL")
    fun storeItemOrders(householdId: String): Flow<List<StoreItemOrderEntity>>

    /** One store's learned positions as they are now, for planning a move (SHOP-06). */
    @Query("SELECT * FROM store_item_order WHERE store_id = :storeId AND mean_position IS NOT NULL")
    suspend fun storeItemOrdersOf(storeId: String): List<StoreItemOrderEntity>

    /** Forgets every learned position of one store, after the server has (SHOP-06 "Reset learning"). */
    @Query("DELETE FROM store_item_order WHERE store_id = :storeId")
    suspend fun deleteStoreItemOrders(storeId: String)

    /** The names and creation stamps of the household's items, for C5. */
    @Query("SELECT name, created_at FROM list_item WHERE household_id = :householdId")
    suspend fun itemNames(householdId: String): List<ItemNameRow>

    /** A conversion the server has just accepted (PANT-13), or as a pull would bring it; the same pair is replaced. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUnitConversion(row: UnitConversionEntity)

    /** One row by id, deleted or not (SHOP-10's queued lookups check the name before renaming). */
    @Query("SELECT * FROM list_item WHERE household_id = :householdId AND id = :id")
    suspend fun listItem(householdId: String, id: String): ListItemEntity?

    /** One row by id, deleted or not (PANT-09's queued lookups check the name before renaming). */
    @Query("SELECT * FROM pantry_item WHERE household_id = :householdId AND id = :id")
    suspend fun pantryItem(householdId: String, id: String): PantryItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertListItem(row: ListItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPantryItem(row: PantryItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecipe(row: RecipeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAsset(row: AssetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMaintTask(row: MaintTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStore(row: StoreEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLocation(row: LocationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContractor(row: ContractorEntity)

    /** Test seam (PANT-08): a category, as a pull would bring it. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategory(row: CategoryEntity)

    /** Test seam (SHOP-05): a learned aisle position, as a pull would bring it. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStoreItemOrder(row: StoreItemOrderEntity)
}

/**
 * One query per restorable table (CORE-10): the household's soft-deleted rows, and the local half of a restore. Same
 * table set as [SearchDao]. A table name cannot be a Room parameter, so each table has its own pair of statements;
 * `DatabaseRegistry.restore` picks by name.
 */
@Dao
interface DeletedDao {
    @Query("SELECT * FROM list_item WHERE household_id = :householdId AND deleted_at IS NOT NULL")
    fun listItems(householdId: String): Flow<List<ListItemEntity>>

    @Query("UPDATE list_item SET deleted_at = NULL WHERE id = :id AND deleted_at IS NOT NULL")
    suspend fun clearListItem(id: String): Int

    @Query("SELECT * FROM pantry_item WHERE household_id = :householdId AND deleted_at IS NOT NULL")
    fun pantryItems(householdId: String): Flow<List<PantryItemEntity>>

    @Query("UPDATE pantry_item SET deleted_at = NULL WHERE id = :id AND deleted_at IS NOT NULL")
    suspend fun clearPantryItem(id: String): Int

    @Query("SELECT * FROM recipe WHERE household_id = :householdId AND deleted_at IS NOT NULL")
    fun recipes(householdId: String): Flow<List<RecipeEntity>>

    @Query("UPDATE recipe SET deleted_at = NULL WHERE id = :id AND deleted_at IS NOT NULL")
    suspend fun clearRecipe(id: String): Int

    @Query("SELECT * FROM asset WHERE household_id = :householdId AND deleted_at IS NOT NULL")
    fun assets(householdId: String): Flow<List<AssetEntity>>

    @Query("UPDATE asset SET deleted_at = NULL WHERE id = :id AND deleted_at IS NOT NULL")
    suspend fun clearAsset(id: String): Int

    @Query("SELECT * FROM maint_task WHERE household_id = :householdId AND deleted_at IS NOT NULL")
    fun maintTasks(householdId: String): Flow<List<MaintTaskEntity>>

    @Query("UPDATE maint_task SET deleted_at = NULL WHERE id = :id AND deleted_at IS NOT NULL")
    suspend fun clearMaintTask(id: String): Int

    @Query("SELECT * FROM store WHERE household_id = :householdId AND deleted_at IS NOT NULL")
    fun stores(householdId: String): Flow<List<StoreEntity>>

    @Query("UPDATE store SET deleted_at = NULL WHERE id = :id AND deleted_at IS NOT NULL")
    suspend fun clearStore(id: String): Int

    @Query("SELECT * FROM location WHERE household_id = :householdId AND deleted_at IS NOT NULL")
    fun locations(householdId: String): Flow<List<LocationEntity>>

    @Query("UPDATE location SET deleted_at = NULL WHERE id = :id AND deleted_at IS NOT NULL")
    suspend fun clearLocation(id: String): Int

    @Query("SELECT * FROM contractor WHERE household_id = :householdId AND deleted_at IS NOT NULL")
    fun contractors(householdId: String): Flow<List<ContractorEntity>>

    @Query("UPDATE contractor SET deleted_at = NULL WHERE id = :id AND deleted_at IS NOT NULL")
    suspend fun clearContractor(id: String): Int
}

/** Append-only (kotlin-android skill): v2 adds the CORE-08 `activity` table. */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_1_2_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/2.json for `activity`.
internal val MIGRATION_1_2_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `activity` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `actor_id` TEXT, `module` TEXT NOT NULL, `entity` TEXT NOT NULL, `entity_id` TEXT NOT NULL, `action` TEXT NOT NULL, `summary` TEXT NOT NULL, `created_at` TEXT NOT NULL, `updated_at` TEXT NOT NULL, `deleted_at` TEXT, `sync_seq` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_activity_household_id_created_at` ON `activity` (`household_id`, `created_at`)",
)

/** v3 adds the CORE-09 search tables. */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_2_3_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/3.json for the search tables.
internal val MIGRATION_2_3_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `list_item` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `list_id` TEXT NOT NULL, `name` TEXT NOT NULL, `deleted_at` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_list_item_household_id` ON `list_item` (`household_id`)",
    "CREATE TABLE IF NOT EXISTS `pantry_item` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `name` TEXT NOT NULL, `deleted_at` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_pantry_item_household_id` ON `pantry_item` (`household_id`)",
    "CREATE TABLE IF NOT EXISTS `recipe` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `name` TEXT NOT NULL, `deleted_at` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_recipe_household_id` ON `recipe` (`household_id`)",
    "CREATE TABLE IF NOT EXISTS `asset` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `name` TEXT NOT NULL, `deleted_at` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_asset_household_id` ON `asset` (`household_id`)",
    "CREATE TABLE IF NOT EXISTS `maint_task` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `title` TEXT NOT NULL, `deleted_at` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_maint_task_household_id` ON `maint_task` (`household_id`)",
    "CREATE TABLE IF NOT EXISTS `store` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `name` TEXT NOT NULL, `deleted_at` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_store_household_id` ON `store` (`household_id`)",
    "CREATE TABLE IF NOT EXISTS `location` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `name` TEXT NOT NULL, `deleted_at` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_location_household_id` ON `location` (`household_id`)",
    "CREATE TABLE IF NOT EXISTS `contractor` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `name` TEXT NOT NULL, `deleted_at` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_contractor_household_id` ON `contractor` (`household_id`)",
)

/** v4 adds the CORE-11 attachment table and its offline upload queue. */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_3_4_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/4.json for the attachment tables.
internal val MIGRATION_3_4_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `attachment` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `entity` TEXT NOT NULL, `entity_id` TEXT NOT NULL, `storage_path` TEXT NOT NULL, `mime` TEXT NOT NULL, `size_bytes` INTEGER NOT NULL, `created_by` TEXT, `created_at` TEXT NOT NULL, `updated_at` TEXT NOT NULL, `deleted_at` TEXT, `sync_seq` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_attachment_entity_entity_id` ON `attachment` (`entity`, `entity_id`)",
    "CREATE TABLE IF NOT EXISTS `attachment_outbox` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `entity` TEXT NOT NULL, `entity_id` TEXT NOT NULL, `filename` TEXT NOT NULL, `mime` TEXT NOT NULL, `size` INTEGER NOT NULL, `file_path` TEXT NOT NULL, `created_at` TEXT NOT NULL, PRIMARY KEY(`id`))",
)

/** v5 adds the CORE-12 notification switches. */
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_4_5_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/5.json for `notification_pref`. Public so the core tests can run them.
val MIGRATION_4_5_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `notification_pref` (`user_id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `type` TEXT NOT NULL, `enabled` INTEGER NOT NULL, `updated_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`user_id`, `household_id`, `type`))",
    "CREATE INDEX IF NOT EXISTS `index_notification_pref_household_id` ON `notification_pref` (`household_id`)",
)

/**
 * v6 (SHOP-08): widens `shopping_list`, `list_item`, `store` and `location` to the server columns, adds the pull-only
 * core tables and `outbox_failed`, and resets the pull cursor. Rule (same as web and iOS): a migration that adds a
 * pulled table must reset the cursor, or the rows already behind it are never pulled.
 */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_5_6_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/6.json.
val MIGRATION_5_6_SQL = listOf(
    "ALTER TABLE `shopping_list` ADD COLUMN `store_id` TEXT",
    "ALTER TABLE `shopping_list` ADD COLUMN `is_template` INTEGER",
    "ALTER TABLE `shopping_list` ADD COLUMN `share_token` TEXT",
    "ALTER TABLE `shopping_list` ADD COLUMN `archived_at` TEXT",
    "ALTER TABLE `shopping_list` ADD COLUMN `created_at` TEXT",
    "ALTER TABLE `shopping_list` ADD COLUMN `updated_at` TEXT",
    "ALTER TABLE `shopping_list` ADD COLUMN `sync_seq` INTEGER",
    "ALTER TABLE `list_item` ADD COLUMN `name_key` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `quantity` REAL",
    "ALTER TABLE `list_item` ADD COLUMN `unit` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `note` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `barcode` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `checked` INTEGER",
    "ALTER TABLE `list_item` ADD COLUMN `checked_at` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `checked_by` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `manual_position` INTEGER",
    "ALTER TABLE `list_item` ADD COLUMN `source` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `pantry_item_id` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `maint_task_id` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `created_by` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `created_at` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `updated_at` TEXT",
    "ALTER TABLE `list_item` ADD COLUMN `sync_seq` INTEGER",
    "ALTER TABLE `store` ADD COLUMN `created_at` TEXT",
    "ALTER TABLE `store` ADD COLUMN `updated_at` TEXT",
    "ALTER TABLE `store` ADD COLUMN `sync_seq` INTEGER",
    "ALTER TABLE `location` ADD COLUMN `kind` TEXT",
    "ALTER TABLE `location` ADD COLUMN `created_at` TEXT",
    "ALTER TABLE `location` ADD COLUMN `updated_at` TEXT",
    "ALTER TABLE `location` ADD COLUMN `sync_seq` INTEGER",
    "CREATE TABLE IF NOT EXISTS `outbox_failed` (`seq` INTEGER NOT NULL, `id` TEXT NOT NULL, `table_name` TEXT NOT NULL, `op` TEXT NOT NULL, `row_id` TEXT NOT NULL, `data` TEXT NOT NULL, `client_ts` TEXT NOT NULL, `reason` TEXT NOT NULL, `detail` TEXT, `failed_at` TEXT NOT NULL, PRIMARY KEY(`seq`))",
    "CREATE TABLE IF NOT EXISTS `household` (`id` TEXT NOT NULL, `name` TEXT, `created_by` TEXT, `module_shopping` INTEGER, `module_pantry` INTEGER, `module_maintenance` INTEGER, `currency` TEXT, `created_at` TEXT, `updated_at` TEXT, `deleted_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `member` (`household_id` TEXT NOT NULL, `user_id` TEXT NOT NULL, `role` TEXT, `joined_at` TEXT, `left_at` TEXT, `updated_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`household_id`, `user_id`))",
    "CREATE TABLE IF NOT EXISTS `invite` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `code` TEXT, `role` TEXT, `created_by` TEXT, `expires_at` TEXT, `max_uses` INTEGER, `uses` INTEGER, `created_at` TEXT, `updated_at` TEXT, `deleted_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_invite_household_id` ON `invite` (`household_id`)",
    "CREATE TABLE IF NOT EXISTS `store_item_order` (`store_id` TEXT NOT NULL, `name_key` TEXT NOT NULL, `household_id` TEXT NOT NULL, `mean_position` REAL, `samples` INTEGER, `updated_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`store_id`, `name_key`))",
    "CREATE INDEX IF NOT EXISTS `index_store_item_order_household_id` ON `store_item_order` (`household_id`)",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v7 (SHOP-12): adds the pulled `item_price` table and resets the pull cursor (same rule as v6), so the prices already
 * on the server are pulled. Twin: web and iOS v7.
 */
val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_6_7_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/7.json.
val MIGRATION_6_7_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `item_price` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `store_id` TEXT NOT NULL, `name_key` TEXT NOT NULL, `price` TEXT NOT NULL, `seen_at` TEXT NOT NULL, `deleted_at` TEXT, `created_at` TEXT, `updated_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_item_price_store_id_name_key` ON `item_price` (`store_id`, `name_key`)",
    "CREATE INDEX IF NOT EXISTS `index_item_price_household_id` ON `item_price` (`household_id`)",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v8 (PANT-02): widens `pantry_item` to the server columns, adds the `(household_id, location_id)` index the location
 * counts read, and resets the pull cursor (same rule as v6), so the items already on the server are pulled again with
 * their new columns. Twin: web and iOS v8.
 */
val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_7_8_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/8.json.
val MIGRATION_7_8_SQL = listOf(
    "ALTER TABLE `pantry_item` ADD COLUMN `location_id` TEXT",
    "ALTER TABLE `pantry_item` ADD COLUMN `category_id` TEXT",
    "ALTER TABLE `pantry_item` ADD COLUMN `quantity` REAL",
    "ALTER TABLE `pantry_item` ADD COLUMN `unit` TEXT",
    "ALTER TABLE `pantry_item` ADD COLUMN `low_threshold` REAL",
    "ALTER TABLE `pantry_item` ADD COLUMN `auto_add` INTEGER",
    "ALTER TABLE `pantry_item` ADD COLUMN `barcode` TEXT",
    "ALTER TABLE `pantry_item` ADD COLUMN `added_at` TEXT",
    "ALTER TABLE `pantry_item` ADD COLUMN `expires_at` TEXT",
    "ALTER TABLE `pantry_item` ADD COLUMN `note` TEXT",
    "ALTER TABLE `pantry_item` ADD COLUMN `created_at` TEXT",
    "ALTER TABLE `pantry_item` ADD COLUMN `updated_at` TEXT",
    "ALTER TABLE `pantry_item` ADD COLUMN `sync_seq` INTEGER",
    "CREATE INDEX IF NOT EXISTS `index_pantry_item_household_id_location_id` ON `pantry_item` (`household_id`, `location_id`)",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v9 (PANT-07): adds the pulled `pantry_movement` table (D2's History) and resets the pull cursor (same rule as v6), so the
 * movements already on the server are pulled. Local only: no server change. Twin: web and iOS v9.
 */
val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_8_9_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/9.json.
val MIGRATION_8_9_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `pantry_movement` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `pantry_item_id` TEXT NOT NULL, `delta` REAL NOT NULL, `reason` TEXT NOT NULL, `actor_id` TEXT, `created_at` TEXT, `updated_at` TEXT, `deleted_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_pantry_movement_pantry_item_id_created_at` ON `pantry_movement` (`pantry_item_id`, `created_at`)",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v10 (PANT-08): adds the pulled and pushed `category` table (D4's Categories, D2's picker) and resets the pull cursor (same
 * rule as v6), so the categories already on the server are pulled. Local only: no server change. Twin: web and iOS v10.
 */
val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_9_10_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/10.json.
val MIGRATION_9_10_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `category` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `name` TEXT NOT NULL, `default_shelf_days` INTEGER, `created_at` TEXT, `updated_at` TEXT, `deleted_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_category_household_id` ON `category` (`household_id`)",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v11 (PANT-13): adds the pulled `unit_conversion` table (D4's Unit conversions, D2's converted figure) and resets the pull cursor
 * (same rule as v6), so the conversions already on the server are pulled. It has no `id` and is never queued. Local only: no server
 * change. Twin: iOS v11.
 */
val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_10_11_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/11.json.
val MIGRATION_10_11_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `unit_conversion` (`household_id` TEXT NOT NULL, `from_unit` TEXT NOT NULL, `to_unit` TEXT NOT NULL, `factor` REAL NOT NULL, `updated_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`household_id`, `from_unit`, `to_unit`))",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v12 (PANT-12): adds the server's `recipe` columns (the v3 table only had the name) and `recipe_ingredient`, both pulled and
 * pushed, and resets the pull cursor (same rule as v6), so the recipes already on the server are pulled again. Local only: no
 * server change. Twin: iOS v12.
 */
val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_11_12_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/12.json.
val MIGRATION_11_12_SQL = listOf(
    "ALTER TABLE `recipe` ADD COLUMN `instructions` TEXT",
    "ALTER TABLE `recipe` ADD COLUMN `created_at` TEXT",
    "ALTER TABLE `recipe` ADD COLUMN `updated_at` TEXT",
    "ALTER TABLE `recipe` ADD COLUMN `sync_seq` INTEGER",
    "CREATE TABLE IF NOT EXISTS `recipe_ingredient` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `recipe_id` TEXT NOT NULL, `name` TEXT NOT NULL, `name_key` TEXT, `quantity` REAL, `unit` TEXT, `deleted_at` TEXT, `created_at` TEXT, `updated_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_recipe_ingredient_household_id_recipe_id` ON `recipe_ingredient` (`household_id`, `recipe_id`)",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v13 (PANT-16): adds the pulled `notification` table (the inbox, DESIGN B10) and resets the pull cursor (same rule as v6), so the
 * notices already on the server are pulled. `read_at` is the only column pushed. Local only: no server change. Twin: iOS v13.
 */
val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_12_13_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/13.json.
val MIGRATION_12_13_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `notification` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `user_id` TEXT, `type` TEXT NOT NULL, `title` TEXT NOT NULL, `body` TEXT NOT NULL, `data` TEXT, `created_at` TEXT, `sent_at` TEXT, `read_at` TEXT, `updated_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_notification_household_id_created_at` ON `notification` (`household_id`, `created_at`)",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v14 (MAINT-01): the `house` table, pulled and pushed, and resets the pull cursor (same rule as v6), so the houses already on the
 * server are pulled again. Local only: no server change. Twin: iOS v14.
 */
val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_13_14_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/14.json.
val MIGRATION_13_14_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `house` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `name` TEXT NOT NULL, `address` TEXT, `build_year` INTEGER, `notes` TEXT, `deleted_at` TEXT, `created_at` TEXT, `updated_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_house_household_id` ON `house` (`household_id`)",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v15 (MAINT-02): the full `asset` row (it was a name-only stub for search), pulled and pushed, and resets the pull cursor (same
 * rule as v6), so the assets already on the server are pulled again with their fields. Local only: no server change. Twin: iOS v15.
 */
val MIGRATION_14_15 = object : Migration(14, 15) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_14_15_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/15.json.
val MIGRATION_14_15_SQL = listOf(
    "ALTER TABLE `asset` ADD COLUMN `house_id` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `kind` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `brand` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `model` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `serial` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `room` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `purchase_date` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `purchase_price` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `warranty_until` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `qr_code` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `notes` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `created_at` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `updated_at` TEXT",
    "ALTER TABLE `asset` ADD COLUMN `sync_seq` INTEGER",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v16 (MAINT-03): the full `maint_task` row (it was a title-only stub for search), pulled and pushed, and resets the pull cursor
 * (same rule as v6), so the tasks already on the server are pulled again with their fields. Local only: no server change. Twin: iOS.
 */
val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_15_16_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/16.json.
val MIGRATION_15_16_SQL = listOf(
    "ALTER TABLE `maint_task` ADD COLUMN `house_id` TEXT",
    "ALTER TABLE `maint_task` ADD COLUMN `asset_id` TEXT",
    "ALTER TABLE `maint_task` ADD COLUMN `description` TEXT",
    "ALTER TABLE `maint_task` ADD COLUMN `rrule` TEXT",
    "ALTER TABLE `maint_task` ADD COLUMN `next_due` TEXT",
    "ALTER TABLE `maint_task` ADD COLUMN `assigned_to` TEXT",
    "ALTER TABLE `maint_task` ADD COLUMN `season` TEXT",
    "ALTER TABLE `maint_task` ADD COLUMN `created_at` TEXT",
    "ALTER TABLE `maint_task` ADD COLUMN `updated_at` TEXT",
    "ALTER TABLE `maint_task` ADD COLUMN `sync_seq` INTEGER",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v17 (MAINT-09): the full `contractor` row (it was a name-only stub for search), pulled and pushed, and resets the pull cursor
 * (same rule as v6), so the contractors already on the server are pulled again with their fields. Local only: no server change.
 */
val MIGRATION_16_17 = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_16_17_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/17.json.
val MIGRATION_16_17_SQL = listOf(
    "ALTER TABLE `contractor` ADD COLUMN `trade` TEXT",
    "ALTER TABLE `contractor` ADD COLUMN `phone` TEXT",
    "ALTER TABLE `contractor` ADD COLUMN `email` TEXT",
    "ALTER TABLE `contractor` ADD COLUMN `notes` TEXT",
    "ALTER TABLE `contractor` ADD COLUMN `created_at` TEXT",
    "ALTER TABLE `contractor` ADD COLUMN `updated_at` TEXT",
    "ALTER TABLE `contractor` ADD COLUMN `sync_seq` INTEGER",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/**
 * v18 (MAINT-05): the `maint_log` table, pulled and pushed, and resets the pull cursor (same rule as v6), so the logs already on
 * the server are pulled again. Local only: no server change.
 */
val MIGRATION_17_18 = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_17_18_SQL.forEach(db::execSQL)
    }
}

// Same statements Room exports in schemas/…/18.json.
val MIGRATION_17_18_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `maint_log` (`id` TEXT NOT NULL, `household_id` TEXT NOT NULL, `task_id` TEXT NOT NULL, `asset_id` TEXT, `done_at` TEXT NOT NULL, `done_by` TEXT, `contractor_id` TEXT, `cost` TEXT, `notes` TEXT, `deleted_at` TEXT, `created_at` TEXT, `updated_at` TEXT, `sync_seq` INTEGER, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_maint_log_household_id` ON `maint_log` (`household_id`)",
    "CREATE INDEX IF NOT EXISTS `index_maint_log_task_id` ON `maint_log` (`task_id`)",
    "UPDATE `meta` SET `value` = '0' WHERE `key` = 'cursor'",
)

/** One Room database per household (SPEC §6.1): own rows, own outbox, own pull cursor. */
@Database(
    entities = [MetaEntity::class, OutboxEntity::class, ShoppingListEntity::class, ActivityEntity::class,
        ListItemEntity::class, PantryItemEntity::class, RecipeEntity::class, AssetEntity::class, MaintTaskEntity::class, StoreEntity::class, LocationEntity::class, ContractorEntity::class,
        AttachmentEntity::class, AttachmentOutboxEntity::class, NotificationPrefEntity::class,
        OutboxFailedEntity::class, HouseholdEntity::class, MemberEntity::class, InviteEntity::class, StoreItemOrderEntity::class,
        ItemPriceEntity::class, PantryMovementEntity::class, CategoryEntity::class, UnitConversionEntity::class,
        RecipeIngredientEntity::class, NotificationEntity::class, HouseEntity::class, MaintLogEntity::class,
    ],
    version = 18,
    exportSchema = true,
)
abstract class HouseholdDatabase : RoomDatabase() {
    abstract fun meta(): MetaDao
    abstract fun outbox(): OutboxDao
    abstract fun shoppingLists(): ShoppingListDao
    abstract fun activity(): ActivityDao
    abstract fun search(): SearchDao
    abstract fun deleted(): DeletedDao
    abstract fun attachments(): AttachmentDao
    abstract fun notificationPrefs(): NotificationPrefDao
    abstract fun pantryMovements(): PantryMovementDao
}
