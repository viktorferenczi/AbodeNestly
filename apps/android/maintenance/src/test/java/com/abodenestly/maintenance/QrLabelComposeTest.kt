package com.abodenestly.maintenance

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.abodenestly.sync.AssetEntity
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate

/** MAINT-14: the E10 QR sheet on a real Room file, offline (TESTING §7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class QrLabelComposeTest {
    @get:Rule val rule = createComposeRule()

    private class FakeLabels(var saves: Boolean = true) : LabelActions {
        val printed = mutableListOf<String>()
        val saved = mutableListOf<String>()
        override fun print(label: Bitmap, jobName: String) { printed += jobName }
        override fun save(label: Bitmap, fileName: String): Boolean { saved += fileName; return saves }
    }

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val labels = FakeLabels()

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    /** Offline (AC5): the asset is already on the device and no network is involved. */
    private fun show() {
        runBlocking {
            registry.open(household)
            registry.withSearchDao { it.upsertAsset(AssetEntity("a1", hid, "Boiler")) }
        }
        val vm = AssetsViewModel(household, registry, kick = { }, isOnline = MutableStateFlow(false), now = { now }, newId = { "n" }, scope = scope)
        rule.setContent { AbodeTheme { AssetsScreen(vm, onBack = {}, today = { LocalDate.parse("2026-12-01") }, labels = labels) } }
        rule.waitForIdle()
        await("assets.list")
        tap("assets.row.Boiler")
        await("assets.qr")
    }

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun tap(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).performClick()

    @Test
    fun `MAINT-14 AC1 and AC5 offline the sheet shows the code and the asset name`() {
        show()
        tap("assets.qr")
        await("qr.sheet")
        await("qr.code")
        rule.onNodeWithTag("qr.name", useUnmergedTree = true).assertTextEquals("Boiler")
    }

    @Test
    fun `MAINT-14 AC2 Print hands the label to the platform print sheet`() {
        show()
        tap("assets.qr")
        await("qr.print")
        tap("qr.print")
        rule.waitUntil(15_000) { labels.printed.isNotEmpty() }
        assertEquals(listOf("Boiler label"), labels.printed)
    }

    @Test
    fun `MAINT-14 AC3 Save image stores the label and says so`() {
        show()
        tap("assets.qr")
        await("qr.save")
        tap("qr.save")
        await("qr.status")
        rule.onNodeWithTag("qr.status", useUnmergedTree = true).assertTextEquals("Saved to your pictures.")
        assertEquals(listOf("Boiler-qr.png"), labels.saved)
    }

    @Test
    fun `MAINT-14 a failed save says so`() {
        labels.saves = false
        show()
        tap("assets.qr")
        await("qr.save")
        tap("qr.save")
        await("qr.status")
        rule.onNodeWithTag("qr.status", useUnmergedTree = true).assertTextEquals("Could not save the image. Try again.")
    }

    @Test
    fun `MAINT-14 Close returns to the asset form`() {
        show()
        tap("assets.qr")
        await("qr.close")
        tap("qr.close")
        await("assets.form")
        assertTrue(!exists("qr.sheet"))
    }
}
