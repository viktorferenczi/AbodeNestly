package com.abodenestly.maintenance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.abodenestly.scanner.ScannerDevice
import com.abodenestly.scanner.ScannerException
import com.abodenestly.sync.AssetRecord
import com.abodenestly.ui.LocalTokens
import com.abodenestly.ui.Tokens
import kotlinx.coroutines.CancellationException

/** What the Scan QR sheet is doing. */
internal enum class QrScanPhase { Scanning, NotAnAsset, PermissionDenied, Unavailable }

/**
 * DESIGN E8 Scan QR (MAINT-14 AC4): reads a QR code with the camera and opens the asset whose id it holds. A code that is not one of
 * this household's assets says so and keeps scanning. Without camera access it says so and offers only Close.
 */
@Composable
internal fun QrScanSheet(device: ScannerDevice, assets: List<AssetRecord>, onOpen: (String) -> Unit, onClose: () -> Unit) {
    val tokens = LocalTokens.current
    val owner = LocalLifecycleOwner.current
    var phase by remember { mutableStateOf(QrScanPhase.Scanning) }
    val latestAssets by rememberUpdatedState(assets)
    val latestOpen by rememberUpdatedState(onOpen)
    LaunchedEffect(device) {
        if (!device.hasCamera) {
            phase = QrScanPhase.Unavailable
            return@LaunchedEffect
        }
        if (!device.hasPermission() && !device.requestPermission()) {
            phase = QrScanPhase.PermissionDenied
            return@LaunchedEffect
        }
        try {
            device.start(owner) { raw ->
                val id = QrLabel.assetIdFromScan(raw)
                val asset = id?.let { wanted -> latestAssets.firstOrNull { it.id.equals(wanted, ignoreCase = true) } }
                if (asset != null) latestOpen(asset.id) else phase = QrScanPhase.NotAnAsset
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: ScannerException) {
            phase = QrScanPhase.Unavailable
        }
    }
    DisposableEffect(device) { onDispose { device.stop() } }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Tokens.ScreenPadding).testTag("qrScan.sheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Scan QR", style = MaterialTheme.typography.titleLarge, color = tokens.text, modifier = Modifier.semantics { heading() }.testTag("qrScan.title"))
        when (phase) {
            QrScanPhase.PermissionDenied -> Message("Camera access is off. Allow it in Settings to scan labels.", "qrScan.denied")
            QrScanPhase.Unavailable -> Message("The camera is not available.", "qrScan.unavailable")
            else -> {
                Box(Modifier.fillMaxWidth().heightIn(min = 240.dp).testTag("qrScan.preview")) { device.Preview(Modifier.fillMaxWidth().heightIn(min = 240.dp)) }
                if (phase == QrScanPhase.NotAnAsset) Message("That code is not one of this household's assets.", "qrScan.notAsset")
                else Message("Point the camera at an asset's QR label.", "qrScan.hint")
            }
        }
        OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = Tokens.MinTouchTarget).testTag("qrScan.close")) {
            Text("Close", color = tokens.accent)
        }
    }
}

@Composable
private fun Message(text: String, tag: String) {
    Text(
        text, color = LocalTokens.current.text2, style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite },
    )
}
