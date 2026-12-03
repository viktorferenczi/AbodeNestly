package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.core.api.FakeApiService.Call
import com.abodenestly.core.api.SignedUpload
import com.abodenestly.core.attachments.AttachmentPicker
import com.abodenestly.core.attachments.AttachmentPickerState
import com.abodenestly.core.attachments.NoAttachmentLoader
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LiveSyncEngine
import com.abodenestly.sync.SyncPullPage
import com.abodenestly.sync.SyncPushBody
import com.abodenestly.sync.SyncPushResult
import com.abodenestly.sync.SyncResult
import com.abodenestly.sync.SyncTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())

/** A server that accepts every push and has nothing to pull: a sync run clears the outbox. */
private class AcceptingTransport : SyncTransport {
    override suspend fun push(body: SyncPushBody): SyncResult<SyncPushResult> =
        SyncResult.Success(SyncPushResult(applied = body.mutations.map { it.id }))

    override suspend fun pull(householdId: String, since: Long, limit: Int): SyncResult<SyncPullPage> =
        SyncResult.Success(SyncPullPage(cursor = since))

    override suspend fun refreshSession() = Unit
}

/** PANT-10: the photo of a pantry item over a real Room file (Robolectric) and the hand-written fake API. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ItemPhotoTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val item = uuid(2)
    private val api = FakeApiService()
    private val setup = PantryPhotoSetup(api, NoAttachmentLoader, uuid(9))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun viewModel(online: Boolean) = PantryViewModel(
        household, registry, kick = {}, isOnline = MutableStateFlow(online),
        now = { Instant.parse("2026-11-28T08:00:00Z") }, newId = { item.toString() }, delayer = { CompletableDeferred<Unit>().await() },
        today = { LocalDate.of(2026, 11, 28) }, scope = scope,
    )

    private fun signed() = ApiResult.Success(SignedUpload(UUID.randomUUID(), "https://upload.test/o", "households/h/pantry_item/e/a.jpg"))

    private fun pending() = runBlocking { registry.pendingAttachmentUploads(household) }
    private fun stored() = runBlocking { registry.attachments(household, "pantry_item", item) }
    private fun signs() = api.calls.filterIsInstance<Call.SignAttachment>()

    @Test
    fun `PANT-10 a photo picked offline is queued and the API is never called`() = runBlocking<Unit> {
        registry.open(household)
        val picker = viewModel(online = false).photoPicker(item.toString(), setup)

        picker.pick(JPEG, "milk.jpg", "image/jpeg")

        assertEquals(AttachmentPickerState.Queued, picker.state.value)
        assertTrue(api.calls.isEmpty())
        assertEquals(1, pending().size)
    }

    @Test
    fun `PANT-10 a PDF is refused and nothing is queued or signed`() = runBlocking<Unit> {
        registry.open(household)
        val picker = viewModel(online = true).photoPicker(item.toString(), setup)

        picker.pick("%PDF".toByteArray(), "manual.pdf", "application/pdf")

        assertEquals(AttachmentPickerState.Error(AttachmentPicker.PHOTO_REJECTED), picker.state.value)
        assertTrue(api.calls.isEmpty())
        assertTrue(pending().isEmpty())
    }

    @Test
    fun `PANT-10 a photo of an item that is not pushed yet waits, then uploads once it is`() = runBlocking<Unit> {
        registry.open(household)
        val vm = viewModel(online = true)
        assertEquals(item.toString(), vm.createItem(ItemDraft(name = "Peas", addedAt = "2026-11-28")))
        val picker = vm.photoPicker(item.toString(), setup)
        api.signResult = signed()

        // The sign endpoint answers 403 until the item row exists on the server, so the pick must not ask.
        picker.pick(JPEG, "peas.jpg", "image/jpeg")
        assertTrue(signs().isEmpty())
        assertEquals(1, pending().size)

        // The control watches the item's own outbox rows; once the push clears them it uploads by itself.
        val watcher = scope.launch { picker.observeEntitySync() }
        LiveSyncEngine(AcceptingTransport(), registry, isOnline = { true }, scope = scope).run()
        awaitUntil { stored().size == 1 && pending().isEmpty() }
        watcher.cancel()

        assertEquals(1, signs().size)
        assertTrue(pending().isEmpty())
        assertEquals(1, stored().size)
    }

    @Test
    fun `PANT-10 Remove asks the server first, then drops the photo`() = runBlocking<Unit> {
        registry.open(household)
        val picker = viewModel(online = true).photoPicker(item.toString(), setup)
        api.signResult = signed()
        picker.pick(JPEG, "milk.jpg", "image/jpeg")
        val photo = stored().single().id

        picker.askRemove(photo)
        assertEquals(photo, picker.confirmingRemoval.value)
        picker.keepPhoto()
        assertNull(picker.confirmingRemoval.value)
        assertEquals(1, stored().size)

        picker.askRemove(photo)
        picker.remove(photo)

        assertEquals(listOf(Call.DeleteAttachment(photo)), api.calls.filterIsInstance<Call.DeleteAttachment>())
        assertTrue(stored().isEmpty())
        assertTrue(picker.attachments.value.isEmpty())
        assertNull(picker.confirmingRemoval.value)
        assertFalse(picker.removeFailed.value)
    }

    @Test
    fun `PANT-10 a failed Remove keeps the photo and the confirm`() = runBlocking<Unit> {
        registry.open(household)
        val picker = viewModel(online = true).photoPicker(item.toString(), setup)
        api.signResult = signed()
        picker.pick(JPEG, "milk.jpg", "image/jpeg")
        val photo = stored().single().id
        api.deleteAttachmentResult = ApiResult.Failure(ApiFailure.Network)

        picker.askRemove(photo)
        picker.remove(photo)

        assertTrue(picker.removeFailed.value)
        assertEquals(photo, picker.confirmingRemoval.value)
        assertEquals(1, stored().size)
        assertEquals(1, picker.attachments.value.size)
    }
}
