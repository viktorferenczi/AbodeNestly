package com.abodenestly.pantry

import com.abodenestly.sync.PantryItemRecord
import com.abodenestly.sync.UsageMovement
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/** PANT-11 logic (same cases as web `Usage.test.ts` and `api/_lib/usage.ts`): the rule, the groups, the bars and the labels. */
class UsageTest {
    private val now = Instant.parse("2026-12-04T12:00:00Z")
    private lateinit var savedLocale: Locale

    @Before
    fun pinLocale() {
        savedLocale = Locale.getDefault()
        Locale.setDefault(Locale.UK)
    }

    @After
    fun restoreLocale() = Locale.setDefault(savedLocale)

    private fun item(id: String, name: String, unit: String? = null) = PantryItemRecord(id, name, null, 1.0, unit, "2026-10-01", null, null)

    private fun daysAgo(days: Double): Instant = now.minusSeconds((days * 86_400).toLong())

    private fun move(id: String, item: String, days: Double, delta: Double, reason: String) = UsageMovement(id, item, daysAgo(days), delta, reason)

    @Test
    fun `PANT-11 AC1 no movements, or under two weeks of them, is insufficient`() {
        assertFalse(Usage.model(listOf(item("p1", "Milk")), emptyList(), now).populated)
        val thirteen = listOf(move("m1", "p1", 13.0, 2.0, "added"), move("m2", "p1", 1.0, -1.0, "used"))
        assertFalse(Usage.model(listOf(item("p1", "Milk")), thirteen, now).populated)
        val fourteen = listOf(move("m1", "p1", 14.0, 2.0, "added"), move("m2", "p1", 1.0, -1.0, "used"))
        assertTrue(Usage.model(listOf(item("p1", "Milk")), fourteen, now).populated)
    }

    @Test
    fun `PANT-11 AC2 per week is consumed over the weeks of history, and last restocked is the newest add`() {
        val moves = listOf(
            move("m1", "p1", 28.0, 6.0, "added"),
            move("m2", "p1", 20.0, -2.0, "used"),
            move("m3", "p1", 10.0, -2.0, "used"),
            move("m4", "p1", 3.0, 4.0, "restocked"),
            move("m5", "p1", 2.0, -1.0, "discarded"),
            move("m6", "p1", 1.0, -3.0, "adjusted"),
        )
        val row = Usage.model(listOf(item("p1", "Milk", "l")), moves, now).rows.single()
        // 4 used over 4 weeks of history; discarded and adjusted do not count.
        assertEquals(1.0, row.perWeek, 0.0)
        assertEquals(LocalDate.of(2026, 12, 1), row.lastRestocked)
        assertEquals("1 l / week", Usage.perWeekLabel(row.perWeek, row.unit))
        assertEquals("Last restocked 1 Dec", Usage.restockedLabel(row.lastRestocked))
    }

    @Test
    fun `PANT-11 history longer than 8 weeks is averaged over 8, and use older than 56 days is not counted`() {
        val moves = listOf(
            move("m1", "p1", 100.0, 5.0, "added"),
            move("m2", "p1", 60.0, -9.0, "used"),
            move("m3", "p1", 30.0, -8.0, "used"),
        )
        assertEquals(1.0, Usage.model(listOf(item("p1", "Milk")), moves, now).rows.single().perWeek, 0.0)
    }

    @Test
    fun `PANT-11 a first movement under a week old is averaged over one week`() {
        val moves = listOf(move("m1", "p1", 20.0, 1.0, "added"), move("m2", "p2", 2.0, 5.0, "added"), move("m3", "p2", 1.0, -3.0, "used"))
        val rows = Usage.model(listOf(item("p1", "Milk"), item("p2", "Rice")), moves, now).rows
        assertEquals(3.0, rows.single { it.name == "Rice" }.perWeek, 0.0)
    }

    @Test
    fun `PANT-11 items of the same name are one row, an item with no use reads 0 and rows go busiest first then by name`() {
        val moves = listOf(
            move("m1", "p1", 30.0, 4.0, "added"),
            move("m2", "p2", 30.0, 4.0, "added"),
            move("m3", "p1", 5.0, -2.0, "used"),
            move("m4", "p2", 5.0, -2.0, "used"),
            move("m5", "p3", 30.0, 1.0, "added"),
            move("m6", "p4", 30.0, 1.0, "added"),
        )
        val items = listOf(item("p1", "Milk"), item("p2", "  milk ", "l"), item("p3", "Salt"), item("p4", "Basil"))
        val rows = Usage.model(items, moves, now).rows
        assertEquals(listOf("milk", "basil", "salt"), rows.map { it.nameKey })
        assertEquals(listOf(0.93, 0.0, 0.0), rows.map { it.perWeek })
        assertEquals("l", rows[0].unit)
    }

    @Test
    fun `PANT-11 AC3 eight bars, oldest first, from used movements in the last 56 days`() {
        val moves = listOf(
            move("m0", "p1", 70.0, 9.0, "added"),
            move("m1", "p1", 55.0, -1.0, "used"),
            move("m2", "p1", 40.0, -2.0, "used"),
            move("m3", "p1", 1.0, -4.0, "used"),
            move("m4", "p1", 1.0, 3.0, "restocked"),
            move("m5", "p1", 57.0, -7.0, "used"),
        )
        val row = Usage.model(listOf(item("p1", "Milk")), moves, now).rows.single()
        assertEquals(8, row.bars.size)
        assertEquals(listOf(1.0, 0.0, 2.0, 0.0, 0.0, 0.0, 0.0, 4.0), row.bars)
        assertEquals(listOf(25, 0, 50, 0, 0, 0, 0, 100), Usage.barPercents(row.bars))
        assertEquals(List(8) { 0 }, Usage.barPercents(List(8) { 0.0 }))
    }

    @Test
    fun `PANT-11 never restocked, no unit and the locale shape the labels`() {
        assertEquals("Never restocked", Usage.restockedLabel(null))
        assertEquals("2.5 / week", Usage.perWeekLabel(2.5, null))
        assertEquals("0.33 kg / week", Usage.perWeekLabel(0.333, " kg "))
        assertEquals("2,5 / week", Usage.perWeekLabel(2.5, null, Locale.GERMANY))
        assertTrue(Usage.barsDescription(listOf(1.0, 0.5, 0.0, 0.0, 0.0, 0.0, 0.0, 2.0)).startsWith("Used per week over the last 8 weeks, oldest first: 1, 0.5, 0,"))
    }

    @Test
    fun `PANT-11 a movement dated in the future is ignored`() {
        val moves = listOf(move("m1", "p1", 20.0, 1.0, "added"), move("m2", "p1", -1.0, -5.0, "used"))
        assertEquals(0.0, Usage.model(listOf(item("p1", "Milk")), moves, now).rows.single().perWeek, 0.0)
    }
}
