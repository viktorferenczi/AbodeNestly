package com.abodenestly.maintenance

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.abodenestly.sync.ContractorEntity
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.ui.AbodeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant

/** MAINT-09: the E13 screen on a real Room file (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class ContractorsComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var nextId = 0
    private lateinit var vm: ContractorsViewModel

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun show(online: Boolean = true, seed: suspend (DatabaseRegistry) -> Unit = {}) {
        runBlocking {
            registry.open(household)
            seed(registry)
        }
        vm = ContractorsViewModel(household, registry, kick = { }, isOnline = MutableStateFlow(online), now = { now }, newId = { "n${nextId++}" }, scope = scope)
        rule.setContent { AbodeTheme { ContractorsScreen(vm, onBack = {}) } }
        rule.waitForIdle()
    }

    private fun exists(tag: String, unmerged: Boolean = false) = rule.onAllNodesWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String, unmerged: Boolean = false) = rule.waitUntil(15_000) { exists(tag, unmerged) }

    private fun saveEnabled() = runCatching { rule.onNodeWithTag("contractors.form.save").assertIsEnabled() }.isSuccess

    private fun type(tag: String, text: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).performTextInput(text)

    private fun seedPat(): suspend (DatabaseRegistry) -> Unit = { r ->
        r.withSearchDao { it.upsertContractor(ContractorEntity("c1", hid, "Pat", trade = "Plumber", phone = "+36 1 234 5678", email = "pat@example.com")) }
    }

    @Test
    fun `MAINT-09 empty state shows the prompt and a form with Save off until there is a name`() {
        show()
        await("contractors.first")
        await("contractors.empty")
        rule.onNodeWithTag("contractors.form.save").assertIsNotEnabled()
        type("contractors.form.name", "Pat")
        rule.waitUntil(15_000) { saveEnabled() }
    }

    @Test
    fun `MAINT-09 AC1 a saved contractor shows its name and trade in the list`() {
        show()
        await("contractors.first")
        type("contractors.form.name", "Pat")
        type("contractors.form.trade", "Plumber")
        rule.waitUntil(15_000) { saveEnabled() }
        rule.onNodeWithTag("contractors.form.save").performClick()
        await("contractors.row.Pat")
        await("contractors.row.trade", unmerged = true)
        rule.onNodeWithTag("contractors.row.trade", useUnmergedTree = true).assertTextEquals("Plumber")
        assertEquals(1, runBlocking { registry.outboxForTesting().count { it.tableName == "contractor" } })
    }

    @Test
    fun `MAINT-09 AC2 tapping the phone opens the dialer with that number`() {
        show(seed = seedPat())
        await("contractors.row.c1.phone", unmerged = true)
        rule.onNodeWithTag("contractors.row.c1.phone", useUnmergedTree = true).performClick()
        val started: Intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_DIAL, started.action)
        assertEquals("tel:+3612345678", started.data.toString())
    }

    @Test
    fun `MAINT-09 AC3 tapping the email opens the mail composer`() {
        show(seed = seedPat())
        await("contractors.row.c1.email", unmerged = true)
        rule.onNodeWithTag("contractors.row.c1.email", useUnmergedTree = true).performClick()
        val started: Intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_SENDTO, started.action)
        assertEquals("mailto:pat@example.com", started.data.toString())
    }

    @Test
    fun `MAINT-09 a contractor with no phone or email has no call or mail links`() {
        show(seed = { r -> r.withSearchDao { it.upsertContractor(ContractorEntity("c2", hid, "Sam")) } })
        await("contractors.row.Sam")
        assertEquals(false, exists("contractors.row.c2.phone", unmerged = true))
        assertEquals(false, exists("contractors.row.c2.email", unmerged = true))
    }

    @Test
    fun `MAINT-09 a bad email shows an inline message and keeps Save off`() {
        show()
        await("contractors.first")
        type("contractors.form.name", "Pat")
        type("contractors.form.email", "nope")
        await("contractors.form.problem", unmerged = true)
        rule.onNodeWithTag("contractors.form.problem", useUnmergedTree = true).assertTextEquals("Use an email like name@example.com")
        rule.onNodeWithTag("contractors.form.save").assertIsNotEnabled()
    }

    @Test
    fun `MAINT-09 AC4 offline the screen still works and says changes will sync`() {
        show(online = false)
        await("contractors.first")
        rule.onNodeWithText("You're offline. Changes will sync when you reconnect.").assertExists()
    }
}
