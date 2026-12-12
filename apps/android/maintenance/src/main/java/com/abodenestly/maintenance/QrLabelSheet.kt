package com.abodenestly.maintenance

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.print.PrintHelper
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.Tokens

/** What the QR sheet does with the label picture: hand it to the platform print sheet, or store it as an image. Tests fake it; the app uses [AndroidLabelActions]. */
interface LabelActions {
    /** Opens the platform print sheet with [label] (AC2). */
    fun print(label: Bitmap, jobName: String)

    /** Stores [label] as an image on the device (AC3); true when it was stored. */
    fun save(label: Bitmap, fileName: String): Boolean
}

/** Print through [PrintHelper]; save into the Pictures collection (Android 10 and later) or the app's own Pictures folder. */
class AndroidLabelActions(private val context: Context) : LabelActions {
    override fun print(label: Bitmap, jobName: String) {
        PrintHelper(context).apply { scaleMode = PrintHelper.SCALE_MODE_FIT }.printBitmap(jobName, label)
    }

    override fun save(label: Bitmap, fileName: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/AbodeNestly")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri == null) false else {
                val written = try {
                    resolver.openOutputStream(uri)?.use { label.compress(Bitmap.CompressFormat.PNG, 100, it) } == true
                } catch (_: Exception) {
                    false
                }
                // A failed write must not leave an empty picture behind.
                if (!written) runCatching { resolver.delete(uri, null, null) }
                written
            }
        } else {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            dir != null && java.io.File(dir, fileName).outputStream().use { label.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    } catch (_: Exception) {
        false
    }
}

/**
 * DESIGN E10: the QR label of one asset, drawn on the device so it works offline (AC5). It shows the code and the asset name (AC1)
 * with Print (AC2) and Save image (AC3). The code holds the asset id ([QrLabel.payload]); scanning it opens the asset.
 */
@Composable
internal fun QrLabelSheet(assetId: String, assetName: String, actions: LabelActions, onClose: () -> Unit) {
    val tokens = LocalTokens.current
    val modules = remember(assetId) { QrLabel.matrix(QrLabel.payload(assetId)) }
    // The count makes a repeated result a new node, so a screen reader announces it again.
    var status by remember { mutableStateOf<Pair<Int, String>?>(null) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Tokens.ScreenPadding).testTag("qr.sheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "QR label", style = MaterialTheme.typography.titleLarge, color = tokens.text,
            modifier = Modifier.semantics { heading() }.testTag("qr.title"),
        )
        Text(assetName, style = MaterialTheme.typography.titleMedium, color = tokens.text, modifier = Modifier.testTag("qr.name"))
        Canvas(
            Modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(1f)
                .semantics { contentDescription = "QR code for $assetName" }.testTag("qr.code"),
        ) {
            drawRect(Color.White)
            val quiet = 4
            val cell = size.width / (modules.size + 2 * quiet)
            modules.forEachIndexed { y, row ->
                row.forEachIndexed { x, dark ->
                    if (dark) drawRect(Color.Black, Offset((x + quiet) * cell, (y + quiet) * cell), Size(cell + 0.5f, cell + 0.5f))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = {
                    actions.print(QrLabel.bitmap(modules, assetName), "$assetName label")
                    status = null
                },
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("qr.print"),
            ) { Text("Print", color = tokens.accent) }
            Button(
                onClick = {
                    val ok = actions.save(QrLabel.bitmap(modules, assetName), QrLabel.fileName(assetName))
                    status = (status?.first ?: 0) + 1 to (if (ok) "Saved to your pictures." else "Could not save the image. Try again.")
                },
                colors = ButtonDefaults.buttonColors(containerColor = tokens.accent, contentColor = tokens.surface),
                modifier = Modifier.weight(1f).heightIn(min = Tokens.MinTouchTarget).testTag("qr.save"),
            ) { Text("Save image") }
        }
        status?.let { (count, text) ->
            key(count) {
                Text(
                    text, color = if (text.startsWith("Saved")) tokens.text else tokens.danger, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("qr.status").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("qr.close")) {
            Text("Close", color = tokens.accent)
        }
    }
}
