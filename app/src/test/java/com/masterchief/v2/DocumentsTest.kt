package com.masterchief.v2

import com.masterchief.v2.docs.Figures
import com.masterchief.v2.docs.Layout
import com.masterchief.v2.docs.Office
import com.masterchief.v2.docs.Reading
import com.masterchief.v2.docs.Table
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.math.BigDecimal
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.cos
import kotlin.math.sin

class DocumentsTest {
    /** Words as they stand on a page; a negative place means "ends here", like sums do. */
    private class Page(val size: Float = 9f) {
        val words = ArrayList<Layout.Word>(); var y = 50f
        fun line(vararg c: Pair<Int, String>) = apply {
            for ((x, t) in c) {
                var at = if (x < 0) -x - t.length * size / 2 else x.toFloat()
                for (w in t.split(' ')) { words += Layout.Word(w, at, at + w.length * size / 2, y, size); at += (w.length + 1) * size / 2 }
            }
            y += 13
        }
    }
    private fun Statement(vararg p: Page, tilt: Float = 0f): Figures.Statement? {
        val read = p.mapIndexedNotNull { i, q ->
            val w = if (tilt == 0f) q.words else Layout.straighten(q.words.map { val m = (it.x0 + it.x1) / 2; val h = (it.x1 - it.x0) / 2; val x = m * cos(tilt) - it.y * sin(tilt); Layout.Word(it.text, x - h, x + h, m * sin(tilt) + it.y * cos(tilt), it.h) }, listOf(tilt))
            Layout.page(w, "page ${i + 1}")
        }
        return Figures.statement(Reading("Statement 2026 £\n" + read.joinToString("\n") { it.text }, read.flatMap { it.tables }))
    }
    private fun Figures.Statement.sum(out: Boolean) = pays.filter { it.out == out }.fold(BigDecimal.ZERO) { a, p -> a + p.amount }.toPlainString()

    private fun first() = Page().line(40 to "Date", 110 to "Description", -380 to "Paid out", -460 to "Paid in", -550 to "Balance")
        .line(40 to "01 Mar 26", 110 to "BALANCE BROUGHT FORWARD", -550 to "500.00")
        .line(40 to "02 Mar 26", 110 to "TESCO STORES 3021", -380 to "20.50", -550 to "479.50")
        .line(40 to "03 Mar 26", 110 to "J JONES SALARY", -460 to "1,200.00", -550 to "1,679.50")
        .line(110 to "NETFLIX.COM", -380 to "12.99").line(110 to "COUNCIL TAX", -380 to "140.00", -550 to "1,526.51")
    private fun second(sum: String = "26.51") = Page().line(40 to "05 Mar 26", 110 to "SHELL FILLING STN", -380 to sum, -550 to "1,500.00")
        .line(40 to "06 Mar 26", 110 to "TESCO STORES 88", -380 to "100.00", -550 to "1,400.00").line(40 to "07 Mar 26", 110 to "GREGGS PLC", -380 to "4.00", -550 to "1,396.00")

    @Test fun `paid in and paid out stay apart, on a second page without headings too`() {
        for (tilt in listOf(0f, 0.03f)) {
            val s = Statement(first(), second(), tilt = tilt)!!
            assertEquals("304.00", s.sum(true)); assertEquals("1200.00", s.sum(false)); assertEquals(7, s.pays.size)
            assertEquals("500.00", s.opening!!.toPlainString()); assertEquals("1396.00", s.closing!!.toPlainString())
            assertTrue(s.wrong.isEmpty()); assertEquals(6, s.checked)
            assertEquals("2026-03-03", s.pays[2].date.toString())
        }
    }

    @Test fun `a misread sum is noticed and told`() {
        val s = Statement(first(), second("29.51"))!!
        assertEquals(1, s.wrong.size); assertTrue(s.wrong[0].startsWith("2026-03-05"))
        assertTrue(Figures.tell(s) { _, _ -> "Other" }.contains("CHECK FAILED"))
        assertTrue(Figures.tell(Statement(first(), second())!!) { _, _ -> "Other" }.contains("Check: PASSED"))
    }

    @Test fun `exports of banks are understood`() {
        fun of(csv: String) = Figures.statement(Office.csv(csv))!!
        val monzo = of("Transaction ID,Date,Name,Amount,Local amount,Receipt,Money Out,Money In\nt1,01/02/2026,\"Boots, Leeds\",-4.50,-4.50,,-4.50,\nt2,02/02/2026,J Smith,300.00,300.00,,,300.00\nt3,03/02/2026,Aldi,-10.00,-10.00,,-10.00,\n")
        assertEquals("14.50", monzo.sum(true)); assertEquals("300.00", monzo.sum(false)); assertTrue(monzo.pays[0].what.contains("Boots, Leeds"))
        val card = of("Date,Description,Amount\n28/02/2026,Aldi,12.00\n14/02/2026,PAYMENT RECEIVED - THANK YOU,-50.00\n13/02/2026,Shell,30.00\n")
        assertEquals("42.00", card.sum(true)); assertEquals("50.00", card.sum(false)); assertEquals("2026-02-13", card.pays[0].date.toString())
        val word = of("Booking date;Amount;Credit/Debit;Payee\n2026-02-01;5.00;Debit;Aldi\n2026-02-02;9.00;Credit;Mum\n2026-02-03;1.00;Debit;Aldi\n")
        assertEquals("6.00", word.sum(true)); assertEquals("9.00", word.sum(false))
    }

    @Test fun `other lists are not taken for a statement`() {
        assertNull(Figures.statement(Office.csv("Date,Item,Amount\n01/02/2026,Paint,12.00\n02/02/2026,Nails,3.00\n03/02/2026,Wood,30.00\n")))
        val leaflet = Page(); repeat(20) { leaflet.line(40 to "The committee looked at how people travel", 330 to "work and found that most of them would") }
        assertNull(Layout.page(leaflet.words, "p"))
        assertNull(Layout.page(Page().line(40 to "Dear Sam").line(40 to "Thank you for your letter").line(40 to "Kind regards").words, "p"))
    }

    @Test fun `spreadsheets keep names, dates and sums together`() {
        val f = File.createTempFile("sheet", ".xlsx")
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() }
            put("xl/workbook.xml", "<workbook xmlns:r=\"r\"><sheets><sheet name=\"Sales\" sheetId=\"1\" r:id=\"a\"/></sheets></workbook>")
            put("xl/_rels/workbook.xml.rels", "<Relationships><Relationship Id=\"a\" Target=\"worksheets/sheet1.xml\"/></Relationships>")
            put("xl/sharedStrings.xml", "<sst><si><t>Day</t></si><si><t>Shop</t></si><si><t>Sum</t></si><si><r><t>Le</t></r><r><t>eds</t></r></si><si><t>York</t></si></sst>")
            put("xl/styles.xml", "<styleSheet><numFmts><numFmt numFmtId=\"164\" formatCode=\"dd/mm/yyyy\"/></numFmts><cellXfs><xf numFmtId=\"0\"/><xf numFmtId=\"164\"/></cellXfs></styleSheet>")
            val rows = (0 until 4).joinToString("") { "<row r=\"${it + 2}\"><c r=\"A${it + 2}\" s=\"1\"><v>${46023 + it * 20}</v></c><c r=\"B${it + 2}\" t=\"s\"><v>${3 + it % 2}</v></c><c r=\"D${it + 2}\"><v>78.459999999999994</v></c></row>" }
            put("xl/worksheets/sheet1.xml", "<worksheet><sheetData><row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c><c r=\"D1\" t=\"s\"><v>2</v></c></row>$rows</sheetData></worksheet>")
        }
        val r = Office.xlsx(f); f.delete()
        assertEquals(listOf("2026-01-01", "Leeds", "", "78.46"), r.tables[0].rows[1])
        assertTrue(Figures.describe(r.tables).contains("Sum: total 313.84"))
        val a = Figures.ask(r.tables, Figures.Ask(by = "shop", from = "2026-01-15"))
        assertTrue(a, a.contains("3 of 4 rows") && a.contains("York: 2 rows, Sum 156.92") && a.contains("Leeds: 1 row, Sum 78.46"))
        assertTrue(Figures.ask(r.tables, Figures.Ask(by = "month")).contains("2026-01: 2 rows"))
        assertTrue(Figures.ask(r.tables, Figures.Ask(column = "weight")).startsWith("There's no column"))
    }

    @Test fun `a question about a statement is worked out from every payment`() {
        val s = Statement(first(), second())!!
        val a = Figures.ask(listOf(Figures.asTable(s) { w, _ -> if ("TESCO" in w) "Groceries" else "Other" }), Figures.Ask(contains = "tesco"))
        assertTrue(a, a.contains("2 of 7 rows") && a.contains("Money out: total 120.5,"))
        val t = Table("list", listOf(listOf("Name", "Cost"), listOf("a", "1.50"), listOf("b", "2.50"), listOf("c", "3"), listOf("Total", "7")))
        assertTrue("a total isn't added again", Figures.describe(listOf(t)).contains("Cost: total 7, average 2.33"))
    }

    @Test fun `sums and names`() {
        assertEquals("101.94", Figures.work("(1200 - 350.5) * 12 / 100")); assertEquals("12", Figures.work("15% of 80")); assertEquals("96", Figures.work("80 + 20%"))
        assertEquals("3750.3", Figures.work("£1,250.10 x 3")); assertNull(Figures.work("5 apples")); assertNull(Figures.work("1/0")); assertNull(Figures.work(""))
        assertEquals("Tesco Stores", Figures.payee("CARD PAYMENT TO TESCO STORES 3021 ON 04 JAN")); assertEquals("Netflix.com", Figures.payee("VIS NETFLIX.COM"))
        assertNotNull(Figures.date("1st March 2026")); assertEquals("2026-03-04", Figures.date("04/03/26").toString()); assertNull(Figures.date("12.50"))
        assertEquals("-1234.5", Figures.value("(1,234.50)")!!.stripTrailingZeros().toPlainString()); assertNull(Figures.value("12 High Street"))
        assertFalse(Office.rtf("{\\rtf1\\ansi{\\fonttbl{\\f0 Arial;}}\\b Hello\\b0\\par caf\\'e9}").contains("Arial")); assertTrue(Office.rtf("{\\rtf1 caf\\'e9}").contains("café"))
    }
}
