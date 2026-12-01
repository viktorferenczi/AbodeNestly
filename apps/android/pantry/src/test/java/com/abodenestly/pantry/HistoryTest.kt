package com.abodenestly.pantry

import com.abodenestly.core.api.MemberProfile
import com.abodenestly.core.api.MemberRow
import com.abodenestly.contract.models.Member
import com.abodenestly.sync.PantryMovementRecord
import com.abodenestly.sync.QueuedDeltaRecord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

/** PANT-07 logic: the merge, the order, who, and the labels (same cases as web `History.ts` and iOS `PantryItems.historyRows`). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HistoryTest {
    private val me = uuid(1)
    private val anna = uuid(2)
    private val ghost = uuid(3)
    private val names = mapOf(anna to "Anna")
    private lateinit var savedLocale: Locale

    @Before
    fun pinLocale() {
        savedLocale = Locale.getDefault()
        Locale.setDefault(Locale.UK)
    }

    @After
    fun restoreLocale() = Locale.setDefault(savedLocale)

    private fun at(text: String) = Instant.parse(text)

    private fun pulled(id: String, date: String, delta: Double = 1.0, reason: String = "added", actor: UUID? = null, seq: Long = 1) =
        PantryMovementRecord(id, at(date), delta, reason, actor?.toString(), seq)

    private fun queued(id: String, date: String, delta: Double = -1.0, reason: String = "used") = QueuedDeltaRecord(id, at(date), delta, reason)

    private fun ids(rows: List<HistoryRow>) = rows.map { it.id }

    @Test
    fun `PANT-07 AC4 the newest movement comes first`() {
        val rows = PantryHistory.rows(
            listOf(pulled("a", "2026-11-27T10:00:00Z"), pulled("c", "2026-11-29T10:00:00Z"), pulled("b", "2026-11-28T10:00:00Z")),
            emptyList(),
        )
        assertEquals(listOf("c", "b", "a"), ids(rows))
    }

    @Test
    fun `PANT-07 AC4 dates compare as instants and not as text`() {
        // As text "…T10:00:00.5Z" sorts before "…T10:00:00Z", as instants it is the later one.
        val rows = PantryHistory.rows(
            listOf(pulled("whole", "2026-11-28T10:00:00Z"), pulled("half", "2026-11-28T10:00:00.500Z")), emptyList(),
        )
        assertEquals(listOf("half", "whole"), ids(rows))
    }

    @Test
    fun `PANT-07 AC4 equal dates go to the higher sync_seq, queued rows count as newest, then to the higher id`() {
        val same = "2026-11-28T10:00:00Z"
        val rows = PantryHistory.rows(
            listOf(pulled("x1", same, seq = 5), pulled("x2", same, seq = 9), pulled("a", same, seq = 5)),
            listOf(queued("q", same)),
        )
        assertEquals(listOf("q", "x2", "x1", "a"), ids(rows))
    }

    @Test
    fun `PANT-07 AC3 queued deltas show as pending, from You`() {
        val rows = PantryHistory.rows(listOf(pulled("m1", "2026-11-28T09:00:00Z", actor = anna)), listOf(queued("q1", "2026-11-28T10:00:00Z")), me, names)
        assertEquals(listOf("q1", "m1"), ids(rows))
        assertEquals(HistoryRow("q1", at("2026-11-28T10:00:00Z"), -1.0, "used", "You", pending = true), rows[0])
        assertEquals(false, rows[1].pending)
    }

    @Test
    fun `PANT-07 a pulled movement with the same id replaces its queued twin`() {
        val rows = PantryHistory.rows(
            listOf(pulled("m1", "2026-11-28T10:00:00.250Z", delta = -1.0, reason = "used", actor = me)),
            listOf(queued("m1", "2026-11-28T10:00:00Z"), queued("m2", "2026-11-28T11:00:00Z")),
            me, names,
        )
        assertEquals(listOf("m2", "m1"), ids(rows))
        assertEquals(false, rows.single { it.id == "m1" }.pending)
        assertEquals(at("2026-11-28T10:00:00.250Z"), rows.single { it.id == "m1" }.date)
    }

    @Test
    fun `PANT-07 who is You for me, the cached name for a member, and Member otherwise`() {
        val rows = PantryHistory.rows(
            listOf(
                pulled("mine", "2026-11-28T10:00:00Z", actor = me), pulled("anna", "2026-11-28T09:00:00Z", actor = anna),
                pulled("ghost", "2026-11-28T08:00:00Z", actor = ghost), pulled("system", "2026-11-28T07:00:00Z", actor = null),
            ),
            emptyList(), me, names,
        )
        assertEquals(listOf("You", "Anna", "Member", "Member"), rows.map { it.who })
        // Without the cache and the user id nobody is known.
        assertEquals(listOf("Member", "Member"), PantryHistory.rows(listOf(pulled("a", "2026-11-28T10:00:00Z", actor = me), pulled("b", "2026-11-28T09:00:00Z", actor = anna)), emptyList()).map { it.who })
    }

    @Test
    fun `PANT-07 people come from the cached members, a hidden profile reads Member`() {
        fun row(id: UUID, name: String?) = MemberRow(
            Member(uuid(9), id, Member.Role.member, OffsetDateTime.of(2026, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC), null, OffsetDateTime.of(2026, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC), syncSeq = 1),
            name?.let { MemberProfile(id, it) },
        )
        val people = PantryPeople.of(me, listOf(row(anna, " Anna "), row(ghost, null)))
        assertEquals(me, people.meId)
        assertEquals(mapOf(anna to "Anna", ghost to "Member"), people.names)
        assertEquals(PantryPeople(me), PantryPeople.of(me, null))
    }

    @Test
    fun `PANT-07 the reason is a word`() {
        assertEquals(
            listOf("Added", "Used", "Restocked", "Discarded", "Adjusted", "Spilled"),
            listOf("added", "used", "restocked", "discarded", "adjusted", "spilled").map(PantryHistory::reasonWord),
        )
    }

    @Test
    fun `PANT-07 the delta has a sign, a real minus, at most 3 decimals and the unit`() {
        assertEquals("+2 pcs", PantryHistory.deltaLabel(2.0, "pcs"))
        assertEquals("−0.5 kg", PantryHistory.deltaLabel(-0.5, "kg"))
        assertEquals("−0.333 l", PantryHistory.deltaLabel(-0.3333, " l "))
        assertEquals("+1", PantryHistory.deltaLabel(1.0, null))
        assertEquals("+1", PantryHistory.deltaLabel(1.0, "  "))
        assertEquals("+1,234.5", PantryHistory.deltaLabel(1234.5, null))
        assertEquals("−0,5 kg", PantryHistory.deltaLabel(-0.5, "kg", Locale.GERMANY))
    }

    @Test
    fun `PANT-07 the date reads day month and time in the zone`() {
        assertEquals("29 Nov, 14:05", PantryHistory.whenText(at("2026-11-29T14:05:00Z"), Locale.UK, ZoneOffset.UTC))
        assertEquals("29 Nov, 15:05", PantryHistory.whenText(at("2026-11-29T14:05:00Z"), Locale.UK, ZoneOffset.ofHours(1)))
    }

    @Test
    fun `PANT-07 a row reads as one sentence`() {
        val state = HistoryState(emptyList(), "pcs", Locale.UK, ZoneOffset.UTC)
        val row = HistoryRow("a", at("2026-11-29T14:05:00Z"), -1.0, "used", "You", pending = false)
        assertEquals("Used, −1 pcs, You, 29 Nov, 14:05", PantryHistory.summary(row, state))
        assertEquals("Used, −1 pcs, You, 29 Nov, 14:05, waiting to sync", PantryHistory.summary(row.copy(pending = true), state))
    }
}
