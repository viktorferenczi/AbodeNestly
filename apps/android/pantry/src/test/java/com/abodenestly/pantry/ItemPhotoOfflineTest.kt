package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.core.api.FakeApiService.Call
import com.abodenestly.core.api.SignedUpload
import com.abodenestly.core.attachments.AttachmentPickerState
import com.abodenestly.core.attachments.NoAttachmentLoader
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.LiveSyncEngine
import com.abodenestly.sync.SyncFailure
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

/** What the network does: refuses (as `HttpApiService` reports an `IOException`) or accepts everything. */
private class PhotoTransport : SyncTransport {
    @Volatile var offline = true

    override suspend fun push(body: SyncPushBody): SyncResult<SyncPushResult> =
        if (offline) SyncResult.Failure(SyncFailure.Network) else SyncResult.Success(SyncPushResult(applied = body.mutations.map { it.id }))

    override suspend fun pull(householdId: String, since: Long, limit: Int): SyncResult<SyncPullPage> =
        if (offline) SyncResult.Failure(SyncFailure.Network) else SyncResult.Success(SyncPullPage(cursor = since))

    override suspend fun refreshSession() = Unit
}

/** TESTING §6 for PANT-10: the network fails, a photo is picked, and the next drain uploads exactly that photo. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ItemPhotoOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val item = uuid(2)
    private val api = FakeApiService()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    @Test
    fun `PANT-10 a photo picked while the network fails is queued and uploads on the next drain`() = runBlocking<Unit> {
        registry.open(household)
        val online = MutableStateFlow(true)
        val vm = PantryViewModel(
            household, registry, kick = {}, isOnline = online,
            now = { Instant.parse("2026-11-28T08:00:00Z") }, delayer = { CompletableDeferred<Unit>().await() }, today = { LocalDate.of(2026, 11, 28) }, scope = scope,
        )
        val picker = vm.photoPicker(item.toString(), PantryPhotoSetup(api, NoAttachmentLoader, uuid(9)))

        // Connectivity says online but the request fails with an IOException, which the API reports as Network.
        api.signResult = ApiResult.Failure(ApiFailure.Network)
        picker.pick(JPEG, "milk.jpg", "image/jpeg")
        assertEquals(AttachmentPickerState.Queued, picker.state.value)
        assertEquals(1, registry.pendingAttachmentUploads(household).size)

        api.signResult = ApiResult.Success(SignedUpload(UUID.randomUUID(), "https://upload.test/o", "households/h/pantry_item/e/a.jpg"))
        picker.drain()

        assertTrue(registry.pendingAttachmentUploads(household).isEmpty())
        assertEquals(1, registry.attachments(household, "pantry_item", item).size)
        assertEquals(listOf("SignAttachment", "SignAttachment", "Upload"), api.calls.map { it::class.simpleName })
        assertEquals(2, api.calls.filterIsInstance<Call.SignAttachment>().size)
    }

    @Test
    fun `PANT-10 a photo for an item the network has not accepted waits, and uploads once a sync clears the outbox`() = runBlocking<Unit> {
        registry.open(household)
        val transport = PhotoTransport()
        val engine = LiveSyncEngine(transport, registry, isOnline = { true }, scope = scope)
        val vm = PantryViewModel(
            household, registry, kick = { engine.run() }, isOnline = MutableStateFlow(true),
            now = { Instant.parse("2026-11-28T08:00:00Z") }, newId = { item.toString() }, delayer = { CompletableDeferred<Unit>().await() },
            today = { LocalDate.of(2026, 11, 28) }, scope = scope,
        )
        // The item is saved while the network refuses: its upsert stays in the outbox.
        assertEquals(item.toString(), vm.createItem(ItemDraft(name = "Peas", addedAt = "2026-11-28")))
        assertTrue(registry.hasPendingMutation(household, item))

        val picker = vm.photoPicker(item.toString(), PantryPhotoSetup(api, NoAttachmentLoader, uuid(9)))
        val watcher = scope.launch { picker.observeEntitySync() }
        api.signResult = ApiResult.Success(SignedUpload(UUID.randomUUID(), "https://upload.test/o", "households/h/pantry_item/e/a.jpg"))

        picker.pick(JPEG, "peas.jpg", "image/jpeg")
        assertEquals(AttachmentPickerState.Queued, picker.state.value)
        assertTrue(api.calls.none { it is Call.SignAttachment })

        // Back online: the sync pushes the item, the outbox row goes, and the watcher uploads the photo.
        transport.offline = false
        engine.run()
        awaitUntil { registry.attachments(household, "pantry_item", item).size == 1 && registry.pendingAttachmentUploads(household).isEmpty() }
        watcher.cancel()

        assertEquals(1, api.calls.filterIsInstance<Call.SignAttachment>().size)
    }
}
