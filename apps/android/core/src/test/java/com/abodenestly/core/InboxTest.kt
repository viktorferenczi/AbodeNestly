package com.abodenestly.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.abodenestly.core.Fixtures.id
import com.abodenestly.core.inbox.Inbox
import com.abodenestly.core.inbox.InboxEvent
import com.abodenestly.core.inbox.InboxViewModel
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.NoticeRecord
import com.abodenestly.sync.PUSHABLE_TABLES
import com.abodenestly.sync.SyncPullPage
import com.abodenestly.sync.applyPull
import com.abodenestly.sync.markNoticesRead
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

private val NOW: Instant = Instant.parse("2027-01-15T12:00:00Z")

/** A `notification` row as a pull delivers it. */
internal fun noticeRow(
    id: String, household: UUID, title: String = "Milk expires soon", body: String = "Use it by Friday", type: String = "eat_soon",
    item: String? = null, created: String = "2027-01-15T08:00:00.000Z", read: String? = null, seq: Int = 1,
): JsonObject = buildJsonObject {
    put("id", JsonPrimitive(id))
    put("household_id", JsonPrimitive(household.toString()))
    put("user_id", JsonPrimitive(UUID.randomUUID().toString()))
    put("type", JsonPrimitive(type))
    put("title", JsonPrimitive(title))
    put("body", JsonPrimitive(body))
    put("data", if (item == null) buildJsonObject { } else buildJsonObject { put("pantry_item_id", JsonPrimitive(item)) })
    put("created_at", JsonPrimitive(created))
    put("sent_at", JsonPrimitive(created))
    put("read_at", if (read == null) JsonNull else JsonPrimitive(read))
    put("updated_at", JsonPrimitive(created))
    put("sync_seq", JsonPrimitive(seq))
}

private fun record(type: String = "eat_soon", item: String? = "item-1", read: Instant? = null) =
    NoticeRecord("n", type, "t", "b", item, NOW, read)

/** PANT-16 unit tests: the inbox rules, and the local reads and writes behind B10, over a real Room file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val registry = DatabaseRegistry(context)
    private val household = id(1)
    private val sync = FakeSyncEngine()

    @After
    fun closeDatabase() = runBlocking { registry.close() }

    private fun pull(vararg rows: JsonObject) = runBlocking {
        registry.open(household)
        registry.applyPull(household, SyncPullPage(cursor = rows.size.toLong(), changes = mapOf("notification" to rows.toList())))
    }

    private fun model(pantryOn: Boolean = true) = InboxViewModel(
        registry.noticeRows(household), pantryOn,
        markRead = { ids, now -> registry.markNoticesRead(household, ids, now) }, sync,
        permissionMissing = { false }, onOpen = { opened += it }, now = { NOW }, scope = CoroutineScope(Dispatchers.Unconfined),
    )

    private val opened = mutableListOf<Inbox.Target>()

    /** The view model follows Room on another thread, so a read or a write shows up a moment later. */
    private suspend fun settle(condition: () -> Boolean) {
        repeat(3_000) { if (condition()) return; delay(5) }
    }

    @Test
    fun `PANT-16 notification is a pushable table`() {
        assertTrue("notification" in PUSHABLE_TABLES)
    }

    @Test
    fun `PANT-16 the unread count ignores read notices`() {
        assertEquals(2, Inbox.unreadCount(listOf(record(), record(read = NOW), record())))
        assertEquals(0, Inbox.unreadCount(emptyList()))
    }

    @Test
    fun `PANT-16 AC2 an eat-soon notice opens its item, with Pantry off or no item it opens nothing`() {
        assertEquals(Inbox.Target.PantryItem("item-1"), Inbox.target(record(), pantryOn = true))
        assertNull(Inbox.target(record(), pantryOn = false))
        assertNull(Inbox.target(record(item = null), pantryOn = true))
        assertNull(Inbox.target(record(type = "activity"), pantryOn = true))
    }

    @Test
    fun `PANT-16 time text and the bell label`() {
        assertEquals("Just now", Inbox.timeText(NOW, NOW))
        assertEquals("5 min ago", Inbox.timeText(NOW.minusSeconds(300), NOW))
        assertEquals("2 h ago", Inbox.timeText(NOW.minusSeconds(7_200), NOW))
        assertEquals("Yesterday", Inbox.timeText(NOW.minusSeconds(100_000), NOW))
        assertEquals("1 Jan", Inbox.timeText(Instant.parse("2027-01-01T10:00:00Z"), NOW, ZoneOffset.UTC, java.util.Locale.ENGLISH))
        assertEquals("Notifications", Inbox.bellLabel(0))
        assertEquals("Notifications, 3 unread", Inbox.bellLabel(3))
    }

    @Test
    fun `PANT-16 AC5 notices pulled earlier are read from the local file, newest first`() = runBlocking {
        pull(
            noticeRow(id(10).toString(), household, title = "Old", created = "2027-01-10T08:00:00.000Z", seq = 1),
            noticeRow(id(11).toString(), household, title = "New", created = "2027-01-15T08:00:00.000Z", seq = 2),
        )
        val rows = registry.noticeRows(household).first()
        assertEquals(listOf("New", "Old"), rows.map { it.title })
        assertTrue(rows.all { it.isUnread })
    }

    @Test
    fun `PANT-16 a notice carries the pantry item its data names`() = runBlocking {
        pull(noticeRow(id(10).toString(), household, item = "item-9"))
        assertEquals("item-9", registry.noticeRows(household).first().single().pantryItemId)
    }

    @Test
    fun `PANT-16 AC3 mark all read sets read_at on each unread row and queues one read_at upsert per row`() = runBlocking {
        pull(
            noticeRow(id(10).toString(), household, seq = 1),
            noticeRow(id(11).toString(), household, seq = 2),
            noticeRow(id(12).toString(), household, read = "2027-01-14T08:00:00.000Z", seq = 3),
        )
        val vm = model()
        settle { vm.state.value.unread == 2 }
        assertEquals(2, vm.state.value.unread)
        val before = registry.outboxForTesting().size

        vm.onEvent(InboxEvent.MarkAllRead)
        settle { vm.state.value.unread == 0 && sync.kicks.get() == 1 }
        assertEquals(0, vm.state.value.unread)
        val queued = registry.outboxForTesting().drop(before)
        assertEquals(2, queued.size)
        queued.forEach {
            assertEquals("notification", it.tableName)
            assertEquals("upsert", it.op)
            assertTrue(it.data, it.data.contains("read_at") && !it.data.contains("title"))
        }
        assertEquals(setOf(id(10).toString(), id(11).toString()), queued.map { it.rowId }.toSet())
        assertEquals(1, sync.kicks.get())
    }

    @Test
    fun `PANT-16 AC2 a tap marks the row read and opens its item, a second tap writes nothing`() = runBlocking {
        pull(noticeRow(id(10).toString(), household, item = "item-1"))
        val vm = model()
        settle { vm.state.value.rows.size == 1 }
        val before = registry.outboxForTesting().size
        val notice = vm.state.value.rows.single()

        vm.onEvent(InboxEvent.Open(notice))
        assertEquals(listOf<Inbox.Target>(Inbox.Target.PantryItem("item-1")), opened)
        settle { vm.state.value.unread == 0 }
        assertEquals(before + 1, registry.outboxForTesting().size)
        assertEquals(0, vm.state.value.unread)

        vm.onEvent(InboxEvent.Open(vm.state.value.rows.single()))
        assertEquals(2, opened.size)
        assertEquals(before + 1, registry.outboxForTesting().size)
    }

    @Test
    fun `PANT-16 with Pantry off a tap only marks the notice read`() = runBlocking {
        pull(noticeRow(id(10).toString(), household, item = "item-1"))
        val vm = model(pantryOn = false)
        settle { vm.state.value.rows.size == 1 }
        vm.onEvent(InboxEvent.Open(vm.state.value.rows.single()))
        settle { vm.state.value.unread == 0 }
        assertTrue(opened.isEmpty())
        assertEquals(0, vm.state.value.unread)
    }

    @Test
    fun `PANT-16 marking a notice that is already read changes nothing`() = runBlocking {
        pull(noticeRow(id(10).toString(), household, read = "2027-01-14T08:00:00.000Z"))
        val before = registry.outboxForTesting().size
        assertEquals(0, registry.markNoticesRead(household, listOf(id(10).toString()), NOW))
        assertEquals(before, registry.outboxForTesting().size)
    }
}
