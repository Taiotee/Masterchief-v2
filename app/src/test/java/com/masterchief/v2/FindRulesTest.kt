package com.masterchief.v2

import com.masterchief.v2.docs.Figures
import com.masterchief.v2.docs.FindRules
import com.masterchief.v2.docs.Office
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class FindRulesTest {
    @Test fun `a search keeps the words that count and knows months`() {
        assertEquals(listOf(listOf("bank"), listOf("statement"), listOf("march", "mar")), FindRules.terms("find my latest bank statement for March"))
        assertEquals(listOf(listOf("sept", "september", "sep")), FindRules.terms("sept"))
        assertEquals(listOf(listOf("file")), FindRules.terms("file"))
    }

    @Test fun `the file that fits every word comes first`() {
        val w = FindRules.terms("bank statement march")
        val right = FindRules.score(w, "statement (3).pdf", "/Android/media/com.whatsapp", setOf(0, 1, 2), 5, 300.0)
        assertTrue(right > FindRules.score(w, "notes.txt", "/Download", setOf(0), 900, 0.0))
        assertTrue(right > FindRules.score(w, "Bank details.docx", "/Documents", setOf(0), 9, 1.0))
        assertTrue(FindRules.score(w, "a.pdf", "", setOf(0), 1, 1.0) > FindRules.score(w, "a.pdf", "", setOf(0), 1, 900.0))
    }

    @Test fun `kinds of files, dates and several paths`() {
        assertEquals(FindRules.Type.SPREADSHEET, FindRules.type("Excel")); assertEquals(FindRules.Type.PDF, FindRules.type(".pdf")); assertEquals(FindRules.Type.WORD, FindRules.type("docx")); assertNull(FindRules.type("banana"))
        val a = FindRules.about("[page 1 of 4]\nYour statement\n01 Mar 2026 to 31 Mar 2026\nTesco 12.00")
        assertTrue(a, a.contains("Your statement") && a.contains("dates 01 Mar 2026 … 31 Mar 2026"))
        assertEquals(listOf("Download/a.pdf", "Documents/b c.pdf"), FindRules.paths("Download/a.pdf | \"Documents/b c.pdf\"\nDownload/a.pdf"))
    }

    @Test fun `statements of several months are added up once`() {
        val h = "Date,Description,Paid out,Paid in,Balance\n"
        fun st(s: String) = Figures.statement(Office.csv(h + s))!!
        val jan = st("2026-01-05,Aldi,10.00,,90.00\n2026-01-20,Mum,,50.00,140.00\n2026-01-31,Rent,40.00,,100.00\n")
        val feb = st("2026-02-01,Aldi,20.00,,80.00\n2026-02-09,Aldi,20.00,,60.00\n")
        fun out(s: Figures.Statement) = s.pays.filter { it.out == true }.fold(BigDecimal.ZERO) { a, p -> a + p.amount }.toPlainString()
        val j = Figures.join(listOf("feb" to feb, "jan" to jan))
        assertEquals("90.00", out(j.all)); assertEquals("100.00", j.all.opening!!.toPlainString()); assertEquals("60.00", j.all.closing!!.toPlainString()); assertTrue(j.notes.isEmpty())
        // the same days exported twice
        val over = st("2026-01-31,Rent,40.00,,100.00\n2026-02-01,Aldi,20.00,,80.00\n2026-02-09,Aldi,20.00,,60.00\n")
        assertEquals("90.00", out(Figures.join(listOf("a" to jan, "b" to over)).all)); assertTrue(Figures.join(listOf("a" to jan, "b" to over)).notes[0].startsWith("1 payments"))
        // a month is missing, or another account
        val apr = st("2026-04-01,Aldi,5.00,,500.00\n2026-04-02,Aldi,5.00,,495.00\n")
        val gap = Figures.join(listOf("jan" to jan, "apr" to apr)); assertTrue(gap.notes[0].contains("missing")); assertNull(gap.all.closing)
    }
}
