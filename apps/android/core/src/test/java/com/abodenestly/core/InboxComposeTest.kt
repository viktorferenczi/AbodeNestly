package com.abodenestly.core

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.abodenestly.core.Fixtures.id
import com.abodenestly.core.inbox.Inbox
import com.abodenestly.core.inbox.InboxContent
import com.abodenestly.core.inbox.InboxEvent
import com.abodenestly.core.inbox.InboxViewModel
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.SyncPullPage
import com.abodenestly.sync.applyPull
import com.abodenestly.sync.markNoticesRead
import com.abodenestly.ui.AbodeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

private val NOW: Instant = Instant.parse("2027-01-15T12:00:00Z")

/** One case per State and Interaction of DESIGN B10 (TESTING §7), over a real Room file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class InboxComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val registry = DatabaseRegistry(context)
    private val household = id(1)
    private val sync = FakeSyncEngine()
    private val opened = mutableListOf<Inbox.Target>()
    private val asked = mutableListOf<InboxEvent>()

    @After
    fun closeDatabase() = runBlocking { registry.close() }

    private fun show(vararg rows: JsonObject, missingPermission: Boolean = false) {
        runBlocking {
            registry.open(household)
            if (rows.isNotEmpty()) registry.applyPull(household, SyncPullPage(cursor = rows.size.toLong(), changes = mapOf("notification" to rows.toList())))
        }
        val vm = InboxViewModel(
            registry.noticeRows(household), pantryOn = true,
            markRead = { ids, now -> registry.markNoticesRead(household, ids, now) }, sync,
            permissionMissing = { missingPermission }, onOpen = { opened += it }, now = { NOW }, scope = CoroutineScope(Dispatchers.Unconfined),
        )
        rule.setContent {
            AbodeTheme {
                val ui by vm.state.collectAsState()
                InboxContent(ui, onEvent = { asked += it; vm.onEvent(it) })
            }
        }
    }

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `PANT-16 AC4 an empty inbox shows the empty state and Mark all read is off`() {
        show()
        rule.waitUntil(15_000) { rule.waitForIdle(); exists("inbox.empty") }
        assertTrue(!exists("inbox.row") && !exists("inbox.row.unread"))
        rule.onNodeWithTag("inbox.markAll").assertIsNotEnabled()
    }

    @Test
    fun `PANT-16 AC3 populated shows unread and read rows`() {
        show(
            noticeRow(id(10).toString(), household, title = "Milk", seq = 1),
            noticeRow(id(11).toString(), household, title = "Old", read = "2027-01-14T08:00:00.000Z", seq = 2),
        )
        rule.waitUntil(15_000) { rule.waitForIdle(); exists("inbox.row.unread") }
        assertTrue(exists("inbox.row") && !exists("inbox.empty"))
        rule.onNodeWithTag("inbox.markAll").assertIsEnabled()
    }

    @Test
    fun `PANT-16 AC2 tapping an eat-soon row opens its item`() {
        show(noticeRow(id(10).toString(), household, item = "item-7"))
        rule.waitUntil(15_000) { rule.waitForIdle(); exists("inbox.row.unread") }
        rule.onNodeWithTag("inbox.row.unread").performClick()
        rule.waitUntil(15_000) { rule.waitForIdle(); opened.isNotEmpty() }
        assertEquals(listOf<Inbox.Target>(Inbox.Target.PantryItem("item-7")), opened)
    }

    @Test
    fun `PANT-16 AC3 Mark all read turns the unread rows into read rows`() {
        show(noticeRow(id(10).toString(), household, seq = 1), noticeRow(id(11).toString(), household, seq = 2))
        rule.waitUntil(15_000) { rule.waitForIdle(); exists("inbox.row.unread") }
        rule.onNodeWithTag("inbox.markAll").performClick()
        rule.waitUntil(15_000) { rule.waitForIdle(); !exists("inbox.row.unread") && exists("inbox.row") }
        assertEquals(1, sync.kicks.get())
    }

    @Test
    fun `PANT-16 Turn on notifications shows only while the permission is missing`() {
        show(missingPermission = true)
        rule.waitUntil(15_000) { rule.waitForIdle(); exists("inbox.enable") }
        rule.onNodeWithTag("inbox.enable").performClick()
        assertTrue(asked.contains(InboxEvent.TurnOn))
    }

    @Test
    fun `PANT-16 no enable button when notifications are allowed`() {
        show()
        rule.waitUntil(15_000) { rule.waitForIdle(); exists("inbox.empty") }
        assertTrue(!exists("inbox.enable"))
    }
}
