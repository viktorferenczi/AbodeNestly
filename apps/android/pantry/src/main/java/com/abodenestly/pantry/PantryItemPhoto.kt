package com.abodenestly.pantry

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.abodenestly.core.api.ApiService
import com.abodenestly.core.attachments.AttachmentEntity
import com.abodenestly.core.attachments.AttachmentLoader
import com.abodenestly.core.attachments.AttachmentPickerSection
import com.abodenestly.core.attachments.PickedFile
import com.abodenestly.core.attachments.rememberPhotoFilePicker
import com.abodenestly.sync.PantryItemRecord
import java.util.UUID

/**
 * PANT-10: what the D2 sheet needs to show an item's photo: the API that signs and records the upload, the loader that
 * shows what is stored, and who is signed in. The app builds it once; `null` leaves the photo out of the sheet.
 */
data class PantryPhotoSetup(
    val api: ApiService,
    val loader: AttachmentLoader,
    val userId: UUID?,
)

/**
 * The photo control of an existing item: the shared attachment control, photos only, with Remove. It reads the local
 * database and queues a picked photo there, so it works offline; the upload waits for the item row to be pushed.
 */
@Composable
internal fun PantryItemPhoto(
    viewModel: PantryViewModel,
    item: PantryItemRecord,
    setup: PantryPhotoSetup,
    modifier: Modifier = Modifier,
    /** The system photo chooser; tests pass a stand-in. */
    photoPicker: @Composable (onPicked: (PickedFile?) -> Unit) -> (() -> Unit) = { onPicked -> rememberPhotoFilePicker(onPicked) },
) {
    val picker = remember(viewModel, item.id, setup) { viewModel.photoPicker(item.id, setup) }
    val ui by viewModel.state.collectAsState()
    AttachmentPickerSection(
        picker = picker,
        registry = viewModel.registry,
        householdId = viewModel.household,
        entity = AttachmentEntity.PantryItem,
        entityId = UUID.fromString(item.id),
        enabled = true,
        isOnline = ui.online,
        loader = setup.loader,
        modifier = modifier,
        photoOnly = true,
        removable = true,
        photoPicker = photoPicker,
    )
}
