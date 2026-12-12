package com.abodenestly.maintenance

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.LifecycleOwner
import com.abodenestly.scanner.ScannerDevice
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate

/** MAINT-14 AC4: Scan QR on the asset list opens the asset a label names (TESTING §7). The camera is a fake. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class QrScanComposeTest {
    @get:Rule val rule = createComposeRule()

    private class FakeCamera(var granted: Boolean = true, var grantsOnRequest: Boolean = true) : ScannerDevice {
        @Volatile var stopCount = 0
        @Volatile private var onCode: ((String) -> Unit)? = null
        override val hasCamera = true
        override fun hasPermission() = granted
        override suspend fun requestPermission(): Boolean { if (grantsOnRequest) granted = true; return granted }
        override suspend fun start(owner: LifecycleOwner, onCode: (String) -> Unit) { this.onCode = onCode }
        override fun stop() { stopCount++; onCode = null }
        override val hasTorch = false
        override fun setTorch(on: Boolean) {}
        @Composable
        override fun Preview(modifier: Modifier) { Box(modifier.testTag("qrScan.fake.preview")) }
        fun scan(raw: String) { onCode?.invoke(raw) }
    }

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val hid = household.toString()
    private val now = Instant.parse("2026-12-01T08:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val camera = FakeCamera()
    private val boilerId = uuid(5).toString()

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun show() {
        runBlocking {
            registry.open(household)
            registry.withSearchDao { it.upsertAsset(AssetEntity(boilerId, hid, "Boiler")) }
        }
        val vm = AssetsViewModel(household, registry, kick = { }, isOnline = MutableStateFlow(true), now = { now }, newId = { "n" }, scope = scope)
        rule.setContent {
            AbodeTheme { AssetsScreen(vm, onBack = {}, today = { LocalDate.parse("2026-12-01") }, labels = null, scanner = { camera }) }
        }
        rule.waitForIdle()
        await("assets.scanQr")
    }

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    private fun tap(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).performClick()

    private fun openScanner() {
        tap("assets.scanQr")
        await("qrScan.sheet")
        await("qrScan.fake.preview")
        rule.waitUntil(15_000) { camera.granted }
        Thread.sleep(200)
    }

    @Test
    fun `MAINT-14 AC4 scanning an asset's label opens that asset`() {
        show()
        openScanner()
        camera.scan(QrLabel.payload(boilerId))
        await("assets.form")
        assertEquals(false, exists("qrScan.sheet"))
        assertEquals(1, camera.stopCount)
    }

    @Test
    fun `MAINT-14 a code that is not one of the assets says so and keeps scanning`() {
        show()
        openScanner()
        camera.scan("https://example.com/other")
        await("qrScan.notAsset")
        camera.scan(uuid(99).toString())
        await("qrScan.notAsset")
        camera.scan(QrLabel.payload(boilerId))
        await("assets.form")
    }

    @Test
    fun `MAINT-14 without camera access the sheet says so and Close returns to the list`() {
        camera.granted = false
        camera.grantsOnRequest = false
        show()
        tap("assets.scanQr")
        await("qrScan.denied")
        tap("qrScan.close")
        await("assets.list")
    }
}
