package com.abodenestly.maintenance

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.Locale

/** DESIGN E10 logic. §4 MAINT-14 does not say what the code holds; the proposed default is the asset id, which the app resolves on its own device. Twins: iOS `QrLabel`, web `QrLabel.ts`. */
object QrLabel {
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)
    private val link = Regex("/maintenance/assets/([0-9a-f-]{36})/?(?:[?#].*)?$", RegexOption.IGNORE_CASE)

    /** What the code holds for an asset. */
    fun payload(assetId: String): String = assetId

    /** The asset id a scan names: the bare id, or a link whose path ends in `/maintenance/assets/<id>`. Anything else is null. */
    fun assetIdFromScan(raw: String): String? {
        val text = raw.trim()
        if (text.length == 36 && uuid.matches(text)) return text.lowercase(Locale.ROOT)
        val id = link.find(text)?.groupValues?.get(1) ?: return null
        return id.takeIf { uuid.matches(it) }?.lowercase(Locale.ROOT)
    }

    /** The QR modules for [payload], dark where true, with no quiet zone. Pure Java, so it works offline. */
    fun matrix(payload: String): List<List<Boolean>> {
        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0)
        val bits = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0, hints)
        return List(bits.height) { y -> List(bits.width) { x -> bits.get(x, y) } }
    }

    /** The label's file name: the asset name made safe, then `-qr.png`. */
    fun fileName(name: String): String {
        val stem = name.trim().replace(Regex("[^A-Za-z0-9]+"), "-").trim('-')
        return if (stem.isEmpty()) "asset-qr.png" else "$stem-qr.png"
    }

    /** The label as a picture: the code on white with a four-module quiet zone, and the asset name under it. */
    fun bitmap(modules: List<List<Boolean>>, name: String, moduleSize: Int = 12): Bitmap {
        val quiet = 4
        val side = (modules.size + 2 * quiet) * moduleSize
        val textHeight = moduleSize * 5
        val bitmap = Bitmap.createBitmap(side, side + textHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val ink = Paint().apply { color = Color.BLACK; isAntiAlias = false }
        modules.forEachIndexed { y, row ->
            row.forEachIndexed { x, dark ->
                if (dark) {
                    val left = ((x + quiet) * moduleSize).toFloat()
                    val top = ((y + quiet) * moduleSize).toFloat()
                    canvas.drawRect(left, top, left + moduleSize, top + moduleSize, ink)
                }
            }
        }
        val text = Paint().apply {
            color = Color.BLACK; isAntiAlias = true; textAlign = Paint.Align.CENTER; textSize = moduleSize * 2.2f
        }
        canvas.drawText(name.take(40), side / 2f, side + textHeight * 0.6f, text)
        return bitmap
    }
}
