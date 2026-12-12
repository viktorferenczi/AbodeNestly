package com.abodenestly.maintenance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** MAINT-14: the QR label rules (TESTING §3). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QrLabelTest {
    private val id = "3f2b8c1e-5a47-4d0e-9b6a-1c2d3e4f5a6b"

    @Test
    fun `MAINT-14 AC4 the payload of the code resolves to the asset id`() {
        assertEquals(id, QrLabel.payload(id))
        assertEquals(id, QrLabel.assetIdFromScan(QrLabel.payload(id)))
    }

    @Test
    fun `MAINT-14 AC4 a link to the asset resolves too, and anything else does not`() {
        assertEquals(id, QrLabel.assetIdFromScan("https://app.example/maintenance/assets/$id"))
        assertEquals(id, QrLabel.assetIdFromScan("https://app.example/maintenance/assets/$id/?x=1"))
        assertEquals(id, QrLabel.assetIdFromScan("  ${id.uppercase()}  "))
        assertNull(QrLabel.assetIdFromScan("https://example.com/other"))
        assertNull(QrLabel.assetIdFromScan("12345678"))
        assertNull(QrLabel.assetIdFromScan(""))
    }

    @Test
    fun `MAINT-14 the code is a square of dark and light modules, the same every time`() {
        val a = QrLabel.matrix(id)
        assertTrue(a.size >= 21)
        assertTrue(a.all { it.size == a.size })
        assertTrue(a.flatten().any { it })
        assertTrue(a.flatten().any { !it })
        assertEquals(a, QrLabel.matrix(id))
        assertNotEquals(a, QrLabel.matrix("other"))
    }

    @Test
    fun `MAINT-14 the saved file name is the asset name made safe`() {
        assertEquals("Boiler-cellar-qr.png", QrLabel.fileName("Boiler (cellar)"))
        assertEquals("asset-qr.png", QrLabel.fileName("???"))
    }

    @Test
    fun `MAINT-14 the label picture is the code with its quiet zone and room for the name`() {
        val modules = QrLabel.matrix(id)
        val bitmap = QrLabel.bitmap(modules, "Boiler", moduleSize = 4)
        assertEquals((modules.size + 8) * 4, bitmap.width)
        assertTrue(bitmap.height > bitmap.width)
    }
}
