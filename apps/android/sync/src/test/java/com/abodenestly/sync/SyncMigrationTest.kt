package com.abodenestly.sync

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** v5 → v6 (SHOP-08): rows and queued writes survive, the new columns read null, the cursor restarts at 0. v6 → v7 (SHOP-12): `item_price`. v7 → v8 (PANT-02): `pantry_item` widened. v8 → v9 (PANT-07): `pantry_movement`. v9 → v10 (PANT-08): `category`. v10 → v11 (PANT-13): `unit_conversion`. v11 → v12 (PANT-12): `recipe` widened and `recipe_ingredient`. v12 → v13 (PANT-16): `notification`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncMigrationTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)

    @After
    fun closeDatabase() = runBlocking { registry.close() }

    @Test
    fun `5 to 6 keeps existing rows and the outbox, adds the columns and resets the cursor`() = runBlocking {
        // A real version-5 file, built from the committed schema export.
        val v5 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/5.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v5["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO shopping_list (id, household_id, name) VALUES ('${uuid(10)}', '$household', 'Groceries')")
            db.execSQL("INSERT INTO list_item (id, household_id, list_id, name) VALUES ('i1', '$household', '${uuid(10)}', 'Milk')")
            db.execSQL("INSERT INTO outbox (id, table_name, op, row_id, data, client_ts) VALUES ('m1', 'list_item', 'upsert', 'i1', '{}', 't')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 5")
        }

        registry.open(household) // Room runs MIGRATION_5_6 and validates the result against the v6 entities.
        assertEquals(listOf("Groceries"), registry.lists().map { it.name })
        assertEquals(1, registry.pendingCount(household))
        assertEquals(0L, registry.readCursor())
        val item = registry.withSearchDao { it.listItems(household.toString()).first() }.single()
        assertEquals("Milk", item.name)
        assertEquals(null, item.quantity)
        assertEquals(null, item.syncSeq)
        // The new tables exist and take rows.
        registry.applyPull(household, SyncPullPage(cursor = 1, changes = mapOf("member" to listOf(kotlinx.serialization.json.buildJsonObject {
            put("household_id", kotlinx.serialization.json.JsonPrimitive(household.toString()))
            put("user_id", kotlinx.serialization.json.JsonPrimitive("u1"))
            put("role", kotlinx.serialization.json.JsonPrimitive("owner"))
        }))))
        assertEquals(1L, registry.readCursor())
    }
    @Test
    fun `6 to 7 adds item_price, keeps rows and the outbox, resets the cursor and stores a pulled number as canonical text`() = runBlocking {
        // A real version-6 file, built from the committed schema export.
        val v6 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/6.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v6["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO shopping_list (id, household_id, name) VALUES ('${uuid(10)}', '$household', 'Groceries')")
            db.execSQL("INSERT INTO outbox (id, table_name, op, row_id, data, client_ts) VALUES ('m1', 'list_item', 'upsert', 'i1', '{}', 't')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 6")
        }

        registry.open(household) // Room runs MIGRATION_6_7 and validates the result against the v7 entities.
        assertEquals(listOf("Groceries"), registry.lists().map { it.name })
        assertEquals(1, registry.pendingCount(household))
        assertEquals(0L, registry.readCursor())
        assertEquals(emptyList<ItemPriceRecord>(), registry.observeListDetail(household, "l1").first().prices)
        // The new table takes a pulled row; the JSON number 1.20 lands as the canonical text "1.2", not a binary float.
        val row = kotlinx.serialization.json.buildJsonObject {
            put("id", JsonPrimitive("p1"))
            put("store_id", JsonPrimitive("s1"))
            put("name_key", JsonPrimitive("milk"))
            put("price", JsonPrimitive(java.math.BigDecimal("1.20")))
            put("seen_at", JsonPrimitive("2026-11-03T10:00:00.000000+00:00"))
        }
        registry.applyPull(household, SyncPullPage(cursor = 1, changes = mapOf("item_price" to listOf(row))))
        val price = registry.observeListDetail(household, "l1").first().prices.single()
        assertEquals("1.2", price.price.toPlainString())
        assertEquals("2026-11-03T10:00:00.000Z", price.seenAt)
        assertEquals(1L, registry.readCursor())
    }

    @Test
    fun `PANT-02 7 to 8 widens pantry_item, keeps its row and the outbox and resets the cursor`() = runBlocking {
        // A real version-7 file, built from the committed schema export.
        val v7 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/7.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v7["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO pantry_item (id, household_id, name) VALUES ('p1', '$household', 'Rice')")
            db.execSQL("INSERT INTO outbox (id, table_name, op, row_id, data, client_ts) VALUES ('m1', 'location', 'upsert', 'l1', '{}', 't')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 7")
        }

        registry.open(household) // Room runs MIGRATION_7_8 and validates the result against the v8 entities.
        val row = registry.pantryItemRows(household).first().single()
        assertEquals("Rice", row.name)
        // The new columns read as unset until a pull replaces the row: no location, quantity 1, no date.
        assertEquals(PantryItemRecord("p1", "Rice", null, 1.0, null, "", null, null), row)
        assertEquals(1, registry.pendingCount(household))
        assertEquals(0L, registry.readCursor())
        // A pulled row with the new columns lands (Room has already checked the table and its two indexes against the v8 entity).
        registry.applyPull(household, SyncPullPage(cursor = 5, changes = mapOf("pantry_item" to listOf(kotlinx.serialization.json.buildJsonObject {
            put("id", JsonPrimitive("p1"))
            put("household_id", JsonPrimitive(household.toString()))
            put("name", JsonPrimitive("Rice"))
            put("location_id", JsonPrimitive("l1"))
            put("quantity", JsonPrimitive(3))
            put("auto_add", JsonPrimitive(true))
            put("expires_at", JsonPrimitive("2026-12-03"))
        }))))
        val pulled = registry.pantryItemRows(household).first().single()
        assertEquals("l1", pulled.locationId)
        assertEquals(3.0, pulled.quantity, 0.0)
        assertEquals("2026-12-03", pulled.expiresAt)
        assertEquals(5L, registry.readCursor())
    }

    @Test
    fun `PANT-07 8 to 9 adds pantry_movement, keeps the rows and the outbox and resets the cursor`() = runBlocking {
        // A real version-8 file, built from the committed schema export.
        val v8 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/8.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v8["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO pantry_item (id, household_id, name) VALUES ('p1', '$household', 'Rice')")
            db.execSQL("INSERT INTO outbox (id, table_name, op, row_id, data, client_ts) VALUES ('m1', 'pantry_item', 'delta', 'p1', '{\"field\":\"quantity\",\"delta\":-1.0,\"reason\":\"used\"}', '2026-11-29T08:00:00Z')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 8")
        }

        registry.open(household) // Room runs MIGRATION_8_9 and validates the table and its index against the v9 entity.
        assertEquals("Rice", registry.pantryItemRows(household).first().single().name)
        assertEquals(1, registry.outboxForTesting().size)
        assertEquals(0L, registry.readCursor())
        // Nothing is pulled yet, so History shows the queued change only.
        val before = registry.pantryHistory(household, "p1").first()
        assertEquals(emptyList<PantryMovementRecord>(), before.pulled)
        assertEquals(listOf("m1"), before.queued.map { it.id })
        // A pulled page with a movement is stored, with a server stamp read as an instant.
        registry.applyPull(household, SyncPullPage(cursor = 7, changes = mapOf("pantry_movement" to listOf(kotlinx.serialization.json.buildJsonObject {
            put("id", JsonPrimitive("m0"))
            put("household_id", JsonPrimitive(household.toString()))
            put("pantry_item_id", JsonPrimitive("p1"))
            put("delta", JsonPrimitive(2))
            put("reason", JsonPrimitive("added"))
            put("actor_id", JsonPrimitive(uuid(2).toString()))
            put("created_at", JsonPrimitive("2026-11-28T09:30:00.123456+00:00"))
            put("sync_seq", JsonPrimitive(6))
        }))))
        val pulled = registry.pantryHistory(household, "p1").first().pulled.single()
        assertEquals(PantryMovementRecord("m0", java.time.Instant.parse("2026-11-28T09:30:00.123Z"), 2.0, "added", uuid(2).toString(), 6L), pulled)
        assertEquals(7L, registry.readCursor())
    }
    @Test
    fun `PANT-08 9 to 10 adds category, keeps the rows and the outbox and resets the cursor`() = runBlocking {
        // A real version-9 file, built from the committed schema export.
        val v9 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/9.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v9["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO pantry_item (id, household_id, name, category_id) VALUES ('p1', '$household', 'Rice', 'gone')")
            db.execSQL("INSERT INTO outbox (id, table_name, op, row_id, data, client_ts) VALUES ('m1', 'pantry_item', 'upsert', 'p1', '{}', 't')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 9")
        }

        registry.open(household) // Room runs MIGRATION_9_10 and validates the table and its index against the v10 entity.
        val item = registry.pantryItemRows(household).first().single()
        assertEquals("Rice", item.name)
        assertEquals("gone", item.categoryId)
        assertEquals(1, registry.outboxForTesting().size)
        assertEquals(0L, registry.readCursor())
        assertEquals(emptyList<CategoryRecord>(), registry.categoryRows(household).first())
        // A pulled category is stored, and a local write on the new table queues.
        registry.applyPull(household, SyncPullPage(cursor = 9, changes = mapOf("category" to listOf(kotlinx.serialization.json.buildJsonObject {
            put("id", JsonPrimitive("c1"))
            put("household_id", JsonPrimitive(household.toString()))
            put("name", JsonPrimitive("Dairy"))
            put("default_shelf_days", JsonPrimitive(7))
        }))))
        assertEquals(listOf(CategoryRecord("c1", "Dairy", 7, false)), registry.categoryRows(household).first())
        assertEquals(9L, registry.readCursor())
        registry.createCategory(household, "Leftovers", 3)
        assertEquals(1, registry.outboxForTesting().count { it.tableName == "category" })
    }

    @Test
    fun `PANT-13 10 to 11 adds unit_conversion, keeps the rows and resets the cursor`() = runBlocking {
        // A real version-10 file, built from the committed schema export.
        val v10 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/10.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v10["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO category (id, household_id, name, default_shelf_days) VALUES ('c1', '$household', 'Dairy', 7)")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 10")
        }

        registry.open(household) // Room runs MIGRATION_10_11 and validates the table against the v11 entity.
        assertEquals(listOf(CategoryRecord("c1", "Dairy", 7, false)), registry.categoryRows(household).first())
        assertEquals(0L, registry.readCursor())
        assertEquals(emptyList<UnitConversionRecord>(), registry.unitConversionRows(household).first())
        // A pulled conversion has no id and the server sends the number as text; the same pair replaces it.
        fun page(cursor: Long, factor: kotlinx.serialization.json.JsonPrimitive) = SyncPullPage(cursor = cursor, changes = mapOf("unit_conversion" to listOf(kotlinx.serialization.json.buildJsonObject {
            put("household_id", JsonPrimitive(household.toString()))
            put("from_unit", JsonPrimitive("kg"))
            put("to_unit", JsonPrimitive("g"))
            put("factor", factor)
            put("sync_seq", JsonPrimitive(3))
        })))
        registry.applyPull(household, page(3, JsonPrimitive("1000")))
        assertEquals(listOf(UnitConversionRecord("kg", "g", 1000.0)), registry.unitConversionRows(household).first())
        registry.applyPull(household, page(4, JsonPrimitive(999.5)))
        assertEquals(listOf(UnitConversionRecord("kg", "g", 999.5)), registry.unitConversionRows(household).first())
        assertEquals(4L, registry.readCursor())
        // A local save stores the row without queueing anything.
        registry.putUnitConversion(household, UnitConversionRecord("lb", "kg", 0.45))
        assertEquals(2, registry.unitConversionRows(household).first().size)
        assertEquals(0, registry.outboxForTesting().size)
    }

    @Test
    fun `PANT-12 11 to 12 widens recipe, adds recipe_ingredient, keeps the rows and resets the cursor`() = runBlocking {
        // A real version-11 file, built from the committed schema export.
        val v11 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/11.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v11["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO recipe (id, household_id, name) VALUES ('r1', '$household', 'Pancakes')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 11")
        }

        registry.open(household) // Room runs MIGRATION_11_12 and validates both tables and the index against the v12 entities.
        assertEquals(listOf(RecipeRecord("r1", "Pancakes", null)), registry.recipeRows(household).first())
        assertEquals(0L, registry.readCursor())
        assertEquals(emptyList<RecipeIngredientRecord>(), registry.recipeIngredientRows(household).first())
        // Pulled rows are stored, the number as the server sends it.
        registry.applyPull(household, SyncPullPage(cursor = 5, changes = mapOf(
            "recipe" to listOf(kotlinx.serialization.json.buildJsonObject {
                put("id", JsonPrimitive("r1"))
                put("household_id", JsonPrimitive(household.toString()))
                put("name", JsonPrimitive("Pancakes"))
                put("instructions", JsonPrimitive("Mix and fry."))
                put("sync_seq", JsonPrimitive(4))
            }),
            "recipe_ingredient" to listOf(kotlinx.serialization.json.buildJsonObject {
                put("id", JsonPrimitive("i1"))
                put("household_id", JsonPrimitive(household.toString()))
                put("recipe_id", JsonPrimitive("r1"))
                put("name", JsonPrimitive("Flour"))
                put("name_key", JsonPrimitive("flour"))
                put("quantity", JsonPrimitive(0.5))
                put("unit", JsonPrimitive("kg"))
                put("sync_seq", JsonPrimitive(5))
            }),
        )))
        assertEquals(listOf(RecipeRecord("r1", "Pancakes", "Mix and fry.")), registry.recipeRows(household).first())
        assertEquals(listOf(RecipeIngredientRecord("i1", "r1", "Flour", 0.5, "kg")), registry.recipeIngredientRows(household).first())
        assertEquals(5L, registry.readCursor())
        // A local save queues on both tables, the recipe first.
        registry.saveRecipe(household, "r2", null, emptyList(), "Soup", null, listOf(RecipeIngredientInput(name = "Leek")))
        assertEquals(listOf("recipe", "recipe_ingredient"), registry.outboxForTesting().map { it.tableName })
    }

    @Test
    fun `PANT-16 12 to 13 adds notification, keeps the rows and resets the cursor`() = runBlocking {
        // A real version-12 file, built from the committed schema export.
        val v12 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/12.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v12["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO recipe (id, household_id, name) VALUES ('r1', '$household', 'Pancakes')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 12")
        }

        registry.open(household) // Room runs MIGRATION_12_13 and validates the table and the index against the v13 entity.
        assertEquals(listOf(RecipeRecord("r1", "Pancakes", null)), registry.recipeRows(household).first())
        assertEquals(0L, registry.readCursor())
        assertEquals(emptyList<NoticeRecord>(), registry.noticeRows(household).first())
        // A pulled notice is stored with its data text, and read_at is the one column a client queues.
        registry.applyPull(household, SyncPullPage(cursor = 3, changes = mapOf(
            "notification" to listOf(kotlinx.serialization.json.buildJsonObject {
                put("id", JsonPrimitive("n1"))
                put("household_id", JsonPrimitive(household.toString()))
                put("type", JsonPrimitive("eat_soon"))
                put("title", JsonPrimitive("Milk expires soon"))
                put("body", JsonPrimitive("Use it by Friday"))
                put("data", kotlinx.serialization.json.buildJsonObject { put("pantry_item_id", JsonPrimitive("p1")) })
                put("created_at", JsonPrimitive("2027-01-15T08:00:00.000Z"))
                put("sync_seq", JsonPrimitive(3))
            }),
        )))
        val notice = registry.noticeRows(household).first().single()
        assertEquals("p1", notice.pantryItemId)
        assertEquals(3L, registry.readCursor())
        assertEquals(1, registry.markNoticesRead(household, listOf("n1")))
        assertEquals(listOf("notification"), registry.outboxForTesting().map { it.tableName })
    }

    @Test
    fun `MAINT-01 13 to 14 adds house, keeps the rows and resets the cursor`() = runBlocking {
        // A real version-13 file, built from the committed schema export.
        val v13 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/13.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v13["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO recipe (id, household_id, name) VALUES ('r1', '$household', 'Pancakes')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 13")
        }

        registry.open(household) // Room runs MIGRATION_13_14 and validates the new table and its index against the v14 entities.
        assertEquals(listOf(RecipeRecord("r1", "Pancakes", null)), registry.recipeRows(household).first())
        assertEquals(0L, registry.readCursor())
        assertEquals(emptyList<HouseRecord>(), registry.observeHouses(household).first())
        // A pulled house is stored, the year as the server sends it.
        registry.applyPull(household, SyncPullPage(cursor = 3, changes = mapOf(
            "house" to listOf(kotlinx.serialization.json.buildJsonObject {
                put("id", JsonPrimitive("h1"))
                put("household_id", JsonPrimitive(household.toString()))
                put("name", JsonPrimitive("Home"))
                put("address", JsonPrimitive("1 Main St"))
                put("build_year", JsonPrimitive(1987))
                put("sync_seq", JsonPrimitive(3))
            }),
        )))
        assertEquals(listOf(HouseRecord("h1", "Home", "1 Main St", 1987, null)), registry.observeHouses(household).first())
        assertEquals(3L, registry.readCursor())
        // A local save queues on the house table.
        registry.upsert(household, "house", kotlinx.serialization.json.buildJsonObject {
            put("id", JsonPrimitive("h2"))
            put("name", JsonPrimitive("Cabin"))
        })
        assertEquals(listOf("house"), registry.outboxForTesting().map { it.tableName })
    }

    @Test
    fun `MAINT-02 14 to 15 widens asset, keeps the rows and resets the cursor`() = runBlocking {
        // A real version-14 file, built from the committed schema export.
        val v14 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/14.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v14["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO asset (id, household_id, name) VALUES ('a1', '$household', 'Boiler')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 14")
        }

        registry.open(household) // Room runs MIGRATION_14_15 and validates the widened table against the v15 entities.
        assertEquals(listOf(AssetRecord("a1", "Boiler")), registry.observeAssets(household).first())
        assertEquals(0L, registry.readCursor())
        // A pulled asset is stored with its fields; the price lands as its canonical digit text, whether it arrives as a number or a string.
        registry.applyPull(household, SyncPullPage(cursor = 3, changes = mapOf(
            "asset" to listOf(kotlinx.serialization.json.buildJsonObject {
                put("id", JsonPrimitive("a1"))
                put("household_id", JsonPrimitive(household.toString()))
                put("name", JsonPrimitive("Boiler"))
                put("kind", JsonPrimitive("boiler"))
                put("serial", JsonPrimitive("SN-1"))
                put("purchase_date", JsonPrimitive("2025-03-01"))
                put("purchase_price", JsonPrimitive("1200.50"))
                put("warranty_until", JsonPrimitive("2027-03-01"))
                put("qr_code", JsonPrimitive("abc123"))
                put("sync_seq", JsonPrimitive(3))
            }),
        )))
        val asset = registry.observeAssets(household).first().single()
        assertEquals("boiler", asset.kind)
        assertEquals("SN-1", asset.serial)
        assertEquals("2025-03-01", asset.purchaseDate)
        assertEquals("1200.5", asset.purchasePrice)
        assertEquals("2027-03-01", asset.warrantyUntil)
        assertEquals("abc123", asset.qrCode)
        assertEquals(3L, registry.readCursor())
        // A local edit queues on the asset table.
        registry.upsert(household, "asset", kotlinx.serialization.json.buildJsonObject {
            put("id", JsonPrimitive("a1"))
            put("serial", JsonPrimitive("SN-2"))
        })
        assertEquals(listOf("asset"), registry.outboxForTesting().map { it.tableName })
    }

    @Test
    fun `MAINT-03 15 to 16 widens maint_task, keeps the rows and resets the cursor`() = runBlocking {
        // A real version-15 file, built from the committed schema export.
        val v15 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/15.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v15["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO maint_task (id, household_id, title) VALUES ('t1', '$household', 'Service boiler')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 15")
        }

        registry.open(household) // Room runs MIGRATION_15_16 and validates the widened table against the v16 entities.
        assertEquals(listOf(TaskRecord("t1", "Service boiler")), registry.observeTasks(household).first())
        assertEquals(0L, registry.readCursor())
        // A pulled task is stored with its fields.
        registry.applyPull(household, SyncPullPage(cursor = 3, changes = mapOf(
            "maint_task" to listOf(kotlinx.serialization.json.buildJsonObject {
                put("id", JsonPrimitive("t1"))
                put("household_id", JsonPrimitive(household.toString()))
                put("title", JsonPrimitive("Service boiler"))
                put("rrule", JsonPrimitive("FREQ=MONTHLY;INTERVAL=3"))
                put("next_due", JsonPrimitive("2027-03-12"))
                put("sync_seq", JsonPrimitive(3))
            }),
        )))
        val task = registry.observeTasks(household).first().single()
        assertEquals("FREQ=MONTHLY;INTERVAL=3", task.rrule)
        assertEquals("2027-03-12", task.nextDue)
        assertEquals(3L, registry.readCursor())
        // A local edit queues on the maint_task table.
        registry.upsert(household, "maint_task", kotlinx.serialization.json.buildJsonObject {
            put("id", JsonPrimitive("t1"))
            put("title", JsonPrimitive("Service the boiler"))
        })
        assertEquals(listOf("maint_task"), registry.outboxForTesting().map { it.tableName })
    }

    @Test
    fun `MAINT-09 16 to 17 widens contractor, keeps the rows and resets the cursor`() = runBlocking {
        // A real version-16 file, built from the committed schema export.
        val v16 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/16.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v16["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO contractor (id, household_id, name) VALUES ('c1', '$household', 'Pat the plumber')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 16")
        }

        registry.open(household) // Room runs MIGRATION_16_17 and validates the widened table against the v17 entities.
        assertEquals(listOf(ContractorRecord("c1", "Pat the plumber")), registry.observeContractors(household).first())
        assertEquals(0L, registry.readCursor())
        registry.applyPull(household, SyncPullPage(cursor = 3, changes = mapOf(
            "contractor" to listOf(kotlinx.serialization.json.buildJsonObject {
                put("id", JsonPrimitive("c1"))
                put("household_id", JsonPrimitive(household.toString()))
                put("name", JsonPrimitive("Pat the plumber"))
                put("trade", JsonPrimitive("Plumber"))
                put("phone", JsonPrimitive("+36 1 234 5678"))
                put("email", JsonPrimitive("pat@example.com"))
                put("sync_seq", JsonPrimitive(3))
            }),
        )))
        val contractor = registry.observeContractors(household).first().single()
        assertEquals(listOf("Plumber", "+36 1 234 5678", "pat@example.com"), listOf(contractor.trade, contractor.phone, contractor.email))
        assertEquals(3L, registry.readCursor())
        registry.upsert(household, "contractor", kotlinx.serialization.json.buildJsonObject {
            put("id", JsonPrimitive("c1"))
            put("trade", JsonPrimitive("Heating"))
        })
        assertEquals(listOf("contractor"), registry.outboxForTesting().map { it.tableName })
    }
    @Test
    fun `MAINT-05 17 to 18 adds maint_log, keeps the rows and resets the cursor`() = runBlocking {
        // A real version-17 file, built from the committed schema export.
        val v17 = Json.parseToJsonElement(File("schemas/com.abodenestly.sync.HouseholdDatabase/17.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(registry.fileName(household)).also { it.parentFile?.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            v17["entities"]!!.jsonArray.forEach { entity ->
                val e = entity.jsonObject
                val table = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            db.execSQL("INSERT INTO maint_task (id, household_id, title) VALUES ('t1', '$household', 'Service the boiler')")
            db.execSQL("INSERT INTO meta (`key`, value) VALUES ('cursor', '42')")
            db.execSQL("PRAGMA user_version = 17")
        }

        registry.open(household) // Room runs MIGRATION_17_18 and validates the new table against the v18 entities.
        assertEquals("t1", registry.observeTasks(household).first().single().id)
        assertEquals(emptyList<LogRecord>(), registry.observeLogs(household).first())
        assertEquals(0L, registry.readCursor())
        registry.applyPull(household, SyncPullPage(cursor = 5, changes = mapOf(
            "maint_log" to listOf(kotlinx.serialization.json.buildJsonObject {
                put("id", JsonPrimitive("l1"))
                put("household_id", JsonPrimitive(household.toString()))
                put("task_id", JsonPrimitive("t1"))
                put("done_at", JsonPrimitive("2026-12-01"))
                put("cost", JsonPrimitive(25.5))
                put("notes", JsonPrimitive("Bled the radiators"))
                put("sync_seq", JsonPrimitive(5))
            }),
        )))
        val log = registry.observeLogs(household).first().single()
        assertEquals(listOf("t1", "2026-12-01", "25.5", "Bled the radiators"), listOf(log.taskId, log.doneAt, log.cost, log.notes))
        assertEquals(5L, registry.readCursor())
        registry.upsert(household, "maint_log", kotlinx.serialization.json.buildJsonObject {
            put("id", JsonPrimitive("l2"))
            put("task_id", JsonPrimitive("t1"))
            put("done_at", JsonPrimitive("2026-12-02"))
        })
        assertEquals(listOf("maint_log"), registry.outboxForTesting().map { it.tableName })
    }
}
