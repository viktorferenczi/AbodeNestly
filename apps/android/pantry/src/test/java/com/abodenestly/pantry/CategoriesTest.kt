package com.abodenestly.pantry

import com.abodenestly.sync.CategoryRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** PANT-08 logic: the pure rules, with the same tables as web `Categories.test.ts` and iOS `CategoriesTests`. */
class CategoriesTest {
    private val seeded = listOf("Dairy", "Meat", "Fish", "Fruit & veg", "Bakery", "Frozen", "Dry goods", "Tins & jars", "Drinks", "Other")
        .mapIndexed { i, name -> CategoryRecord("c${i + 1}", name, if (name == "Other") null else 7) }

    private val dairy = CategoryRecord("c1", "Dairy", 7)
    private val leftovers = CategoryRecord("c11", "Leftovers", 1)
    private val noShelf = CategoryRecord("c10", "Other", null)
    private val gone = CategoryRecord("c12", "Takeaway", 2, isDeleted = true)
    private val goneNoShelf = CategoryRecord("c13", "Odds", null, isDeleted = true)

    @Test
    fun `PANT-08 suggestExpiry adds calendar days across a month end and a leap day`() {
        assertEquals(LocalDate.of(2026, 3, 2), Categories.suggestExpiry(LocalDate.of(2026, 1, 31), 30))
        assertEquals(LocalDate.of(2026, 12, 8), Categories.suggestExpiry(LocalDate.of(2026, 12, 1), 7))
        assertEquals(LocalDate.of(2028, 2, 29), Categories.suggestExpiry(LocalDate.of(2028, 2, 28), 1))
        assertEquals(LocalDate.of(2027, 1, 1), Categories.suggestExpiry(LocalDate.of(2026, 12, 31), 1))
    }

    @Test
    fun `PANT-08 suggestExpiry counts whole days over a daylight saving change`() {
        // The US change is on 8 March 2026 and the EU one on 29 March 2026: a plain date has no hours to lose.
        assertEquals(LocalDate.of(2026, 3, 8), Categories.suggestExpiry(LocalDate.of(2026, 3, 7), 1))
        assertEquals(LocalDate.of(2026, 3, 9), Categories.suggestExpiry(LocalDate.of(2026, 3, 7), 2))
        assertEquals(LocalDate.of(2026, 3, 29), Categories.suggestExpiry(LocalDate.of(2026, 3, 28), 1))
        assertEquals(LocalDate.of(2026, 10, 25), Categories.suggestExpiry(LocalDate.of(2026, 10, 24), 1))
    }

    @Test
    fun `PANT-08 suggestExpiry has no answer without a shelf life or a date`() {
        assertNull(Categories.suggestExpiry(LocalDate.of(2026, 12, 1), null))
        assertNull(Categories.suggestExpiry(null, 7))
        assertNull(Categories.suggestExpiry(null, null))
    }

    @Test
    fun `PANT-08 parseShelfDays reads empty as none and whole days from 1 to 3650`() {
        assertEquals(ShelfDaysParse.None, Categories.parseShelfDays(""))
        assertEquals(ShelfDaysParse.None, Categories.parseShelfDays("   "))
        assertEquals(ShelfDaysParse.Days(1), Categories.parseShelfDays("1"))
        assertEquals(ShelfDaysParse.Days(7), Categories.parseShelfDays(" 7 "))
        assertEquals(ShelfDaysParse.Days(3650), Categories.parseShelfDays("3650"))
        assertEquals(ShelfDaysParse.Days(5), Categories.parseShelfDays("005"))
    }

    @Test
    fun `PANT-08 parseShelfDays refuses zero, too many days, signs, decimals and words`() {
        for (bad in listOf("0", "00", "3651", "99999999999999999999", "-1", "+1", "1.5", "1,5", "1e3", "abc", "7 days", "1 2", "٣")) {
            assertEquals(bad, ShelfDaysParse.Invalid, Categories.parseShelfDays(bad))
        }
    }

    @Test
    fun `PANT-08 shelfLabel says days, one day, or no shelf life`() {
        assertEquals("7 days", Categories.shelfLabel(7))
        assertEquals("1 day", Categories.shelfLabel(1))
        assertEquals("3650 days", Categories.shelfLabel(3650))
        assertEquals("No shelf life", Categories.shelfLabel(null))
    }

    @Test
    fun `PANT-08 rows keeps live categories by name ignoring case and leaves out deleted ones`() {
        val rows = Categories.rows(listOf(CategoryRecord("b", "bakery"), CategoryRecord("a", "Dairy"), CategoryRecord("c", "Apples"), gone))
        assertEquals(listOf("Apples", "bakery", "Dairy"), rows.map { it.name })
        // The id breaks a tie, so the order never flickers.
        assertEquals(listOf("x1", "x2"), Categories.rows(listOf(CategoryRecord("x2", "Fish"), CategoryRecord("x1", "fish"))).map { it.id })
    }

    @Test
    fun `PANT-08 isDefaultsOnly is true for exactly the ten seeded names`() {
        assertTrue(Categories.isDefaultsOnly(seeded))
        assertTrue(Categories.isDefaultsOnly(seeded + gone))
        assertFalse(Categories.isDefaultsOnly(seeded + leftovers))
        assertFalse(Categories.isDefaultsOnly(seeded.drop(1)))
        assertFalse(Categories.isDefaultsOnly(seeded.drop(1) + leftovers))
        assertFalse(Categories.isDefaultsOnly(emptyList()))
        // A renamed default is no longer a default.
        assertFalse(Categories.isDefaultsOnly(seeded.map { if (it.name == "Dairy") it.copy(name = "Milk") else it }))
    }

    @Test
    fun `PANT-08 validate asks for a name and refuses a duplicate ignoring case`() {
        assertEquals(CategoryNameProblem.Empty, Categories.validate("", seeded))
        assertEquals(CategoryNameProblem.Empty, Categories.validate("   ", seeded))
        assertEquals(CategoryNameProblem.Duplicate("dairy"), Categories.validate("  dairy ", seeded))
        assertEquals("You already have a category called dairy", Categories.validate("dairy", seeded)!!.message)
        assertEquals("Enter a name", CategoryNameProblem.Empty.message)
        assertNull(Categories.validate("Leftovers", seeded))
    }

    @Test
    fun `PANT-08 validate lets a category keep its own name and ignores deleted ones`() {
        assertNull(Categories.validate("Dairy", seeded, exceptId = "c1"))
        assertNull(Categories.validate("DAIRY", seeded, exceptId = "c1"))
        assertEquals(CategoryNameProblem.Duplicate("Meat"), Categories.validate("Meat", seeded, exceptId = "c1"))
        assertNull(Categories.validate("Takeaway", seeded + gone))
    }

    @Test
    fun `PANT-08 isOrphan and orphanLabel name a chosen category that is deleted or unknown`() {
        val all = listOf(dairy, gone)
        assertFalse(Categories.isOrphan(null, all))
        assertFalse(Categories.isOrphan("c1", all))
        assertTrue(Categories.isOrphan("c12", all))
        assertTrue(Categories.isOrphan("nope", all))
        assertEquals("Takeaway (deleted)", Categories.orphanLabel("c12", all))
        assertEquals("(deleted)", Categories.orphanLabel("nope", all))
    }

    @Test
    fun `PANT-08 shelfDays reads the chosen category even when it was deleted`() {
        val all = listOf(dairy, noShelf, gone)
        assertEquals(7, Categories.shelfDays("c1", all))
        assertEquals(2, Categories.shelfDays("c12", all))
        assertNull(Categories.shelfDays("c10", all))
        assertNull(Categories.shelfDays("nope", all))
        assertNull(Categories.shelfDays(null, all))
    }

    @Test
    fun `PANT-08 suggestHint says why Suggest is off, or what it will do`() {
        val all = listOf(dairy, noShelf, gone, goneNoShelf, CategoryRecord("c14", "Eggs", 1))
        assertEquals("Pick a category first", Categories.suggestHint(null, all))
        assertEquals("This category has no shelf life", Categories.suggestHint("c10", all))
        assertEquals("This category was deleted", Categories.suggestHint("c13", all))
        assertEquals("This category was deleted", Categories.suggestHint("nope", all))
        assertEquals("Sets Expires 7 days after Added", Categories.suggestHint("c1", all))
        assertEquals("Sets Expires 1 day after Added", Categories.suggestHint("c14", all))
        // A deleted category that is still known with shelf days keeps working.
        assertEquals("Sets Expires 2 days after Added", Categories.suggestHint("c12", all))
    }

    @Test
    fun `PANT-08 an item draft carries its category and a changed category is the only column queued`() {
        val before = com.abodenestly.sync.PantryItemRecord("p1", "Milk", "l1", 1.0, null, "2026-11-20", null, null, categoryId = "c1")
        val draft = PantryItems.draftFor(before, null, LocalDate.of(2026, 11, 28))
        assertEquals("c1", draft.categoryId)
        val same = PantryItems.fields(draft, listOf(LocationRow("l1", "Fridge", LocationKind.FRIDGE)), LocalDate.of(2026, 11, 28))
        assertTrue(PantryItems.changes(before, same).isEmpty())
        val moved = PantryItems.changes(before, same.copy(categoryId = "c2"))
        assertEquals(setOf("category_id"), moved.keys)
        val cleared = PantryItems.changes(before, same.copy(categoryId = null))
        assertEquals(setOf("category_id"), cleared.keys)
        assertEquals("null", cleared.getValue("category_id").toString())
    }
}
