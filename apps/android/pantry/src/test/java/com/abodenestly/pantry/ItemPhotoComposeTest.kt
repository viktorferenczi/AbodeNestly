package com.abodenestly.pantry

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.core.api.FakeApiService.Call
import com.abodenestly.core.api.SignedUpload
import com.abodenestly.core.attachments.NoAttachmentLoader
import com.abodenestly.core.attachments.PickedFile
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.ui.AbodeTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())

/** PANT-10 on D2 (TESTING §7): the photo control inside the item sheet, over a real Room file; the system chooser is a stand-in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class ItemPhotoComposeTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val item = PantryItemRecord(uuid(2).toString(), "Milk", null, 3.0, "pcs", "2026-11-20", null, null)
    private val today = LocalDate.of(2026, 11, 28)
    private val api = FakeApiService()
    private val online = MutableStateFlow(true)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var picks = 0

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private val chooser: @Composable (onPicked: (PickedFile?) -> Unit) -> (() -> Unit) = { onPicked ->
        { picks++; onPicked(PickedFile(JPEG, "milk$picks.jpg", "image/jpeg")) }
    }

    private fun signed() = ApiResult.Success(SignedUpload(UUID.randomUUID(), "https://upload.test/o", "households/h/pantry_item/e/a.jpg"))

    private fun show(sheet: ItemSheetState) {
        runBlocking { registry.open(household) }
        val vm = PantryViewModel(
            household, registry, kick = {}, isOnline = online,
            now = { Instant.parse("2026-11-28T08:00:00Z") }, delayer = { CompletableDeferred<Unit>().await() }, today = { today }, scope = scope,
        )
        val setup = PantryPhotoSetup(api, NoAttachmentLoader, uuid(9))
        rule.setContent {
            AbodeTheme {
                PantryItemSheetContent(
                    sheet, emptyList(), today, onSave = { true }, onDelete = null, onClose = {},
                    photo = { record -> PantryItemPhoto(vm, record, setup, photoPicker = chooser) },
                )
            }
        }
        rule.waitForIdle()
    }

    // 15 s, not 5: the CI android job runs these beside other modules' lint and tests, which can starve the clock.
    private fun until(condition: () -> Boolean) = rule.waitUntil(15_000) { rule.waitForIdle(); condition() }
    private fun count(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().size
    private fun exists(tag: String) = count(tag) > 0

    @Test
    fun `PANT-10 AC1 a pick shows uploading, locks the button, then lists the photo`() {
        api.signResult = signed()
        api.hold()
        show(ItemSheetState.Edit(item))

        rule.onNodeWithTag("attachments.photo").performClick()
        until { exists("attachments.uploading") }
        rule.onNodeWithTag("attachments.uploading").assertTextEquals("Uploading…")
        rule.onNodeWithTag("attachments.photo").assertIsNotEnabled()

        api.release()
        until { count("attachments.item") == 1 }
        until { exists("attachments.idle") }
        rule.onNodeWithTag("attachments.photo").assertIsEnabled()
    }

    @Test
    fun `PANT-10 edit shows the photo control, photos only`() {
        show(ItemSheetState.Edit(item))

        rule.onNodeWithTag("attachments.photo").assertIsEnabled()
        assertFalse(exists("attachments.pdf"))
        assertFalse(exists("photo.hint"))
    }

    @Test
    fun `PANT-10 a new item says to save it first and has no control`() {
        show(ItemSheetState.New(null))

        rule.onNodeWithTag("photo.hint").assertTextEquals("Save the item to add a photo")
        assertFalse(exists("attachments"))
    }

    @Test
    fun `PANT-10 offline a pick is queued and the API is not called`() {
        online.value = false
        show(ItemSheetState.Edit(item))

        rule.onNodeWithTag("attachments.photo").performClick()
        until { exists("attachments.queued") }

        assertEquals(1, picks)
        assertTrue(api.calls.isEmpty())
    }

    @Test
    fun `PANT-10 Keep leaves the photo, Remove asks the server and drops it`() {
        api.signResult = signed()
        show(ItemSheetState.Edit(item))
        rule.onNodeWithTag("attachments.photo").performClick()
        until { count("attachments.item") == 1 }

        rule.onNodeWithTag("attachments.remove").performClick()
        until { exists("attachments.confirm") }
        rule.onAllNodesWithText("Remove this photo?").fetchSemanticsNodes().let { assertEquals(1, it.size) }
        rule.onNodeWithTag("attachments.keep").performClick()
        until { !exists("attachments.confirm") }
        assertEquals(1, count("attachments.item"))

        rule.onNodeWithTag("attachments.remove").performClick()
        until { exists("attachments.removeConfirm") }
        rule.onNodeWithTag("attachments.removeConfirm").performClick()
        until { count("attachments.item") == 0 }

        assertEquals(1, api.calls.filterIsInstance<Call.DeleteAttachment>().size)
        assertFalse(exists("attachments.confirm"))
    }

    @Test
    fun `PANT-10 a failed Remove keeps the photo and says so once`() {
        api.signResult = signed()
        api.deleteAttachmentResult = ApiResult.Failure(ApiFailure.Network)
        show(ItemSheetState.Edit(item))
        rule.onNodeWithTag("attachments.photo").performClick()
        until { count("attachments.item") == 1 }

        rule.onNodeWithTag("attachments.remove").performClick()
        until { exists("attachments.removeConfirm") }
        rule.onNodeWithTag("attachments.removeConfirm").performClick()
        until { exists("attachments.removeError") }

        assertEquals(1, count("attachments.removeError"))
        assertEquals(1, count("attachments.item"))
        assertTrue(exists("attachments.confirm"))
    }

    @Test
    fun `PANT-10 offline Remove is off and the reason shows once, however many photos`() {
        // Two different ids, or the second photo would replace the first.
        api.signResults.add(signed())
        api.signResults.add(signed())
        show(ItemSheetState.Edit(item))
        rule.onNodeWithTag("attachments.photo").performClick()
        until { count("attachments.item") == 1 }
        until { exists("attachments.idle") }
        rule.onNodeWithTag("attachments.photo").performClick()
        until { count("attachments.item") == 2 }

        online.value = false
        until { exists("attachments.removeOffline") }

        assertEquals(1, count("attachments.removeOffline"))
        rule.onAllNodesWithTag("attachments.remove").fetchSemanticsNodes().forEachIndexed { index, _ ->
            rule.onAllNodesWithTag("attachments.remove")[index].assertIsNotEnabled()
        }
    }
}
