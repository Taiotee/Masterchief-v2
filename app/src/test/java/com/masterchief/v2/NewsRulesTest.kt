package com.masterchief.v2

import com.masterchief.v2.skills.SkillRules
import com.masterchief.v2.web.NewsRules
import com.masterchief.v2.web.WebRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** News must be today's, and told as news. */
class NewsRulesTest {
    private val now = NewsRules.time("Tue, 29 Dec 2026 12:00:00 GMT")!!
    private fun item(title: String, date: String, body: String = "", url: String = "https://news.google.com/rss/articles/${title.length}") = WebRules.Item(title, url, "", date, body)

    @Test fun whenTheDaysHeadlinesAreWanted() {
        listOf("general news", "latest world news headlines today", "Top UK news 29 December 2026", "What's the latest news?", "breaking news stories from the last 24 hours").forEach { assertTrue(it, NewsRules.general(it)) }
        listOf("Leeds United news", "bitcoin news today", "latest iPhone update", "news about Ukraine", "how to boil an egg").forEach { assertFalse(it, NewsRules.general(it)) }
    }

    @Test fun oldAndUndatedStoriesAreLeftOut() {
        val l = NewsRules.stories(listOf(item("Storm closes the northern bridge - BBC", "Tue, 29 Dec 2026 09:00:00 GMT"), item("Minister resigns over budget - Sky", "Wed, 02 Dec 2026 09:00:00 GMT"), item("Undated thing happened here - X", "")), emptyList(), now)
        assertEquals(listOf("Storm closes the northern bridge"), l.map { it.title }); assertEquals(listOf("BBC"), l[0].outlets)
    }

    @Test fun oneStoryIsToldOnceWithEveryoneWhoReportsIt() {
        val body = "&lt;ol&gt;&lt;li&gt;&lt;a href=\"u\"&gt;Storm closes the northern bridge&lt;/a&gt;&amp;nbsp;&amp;nbsp;&lt;font color=\"#6f6f6f\"&gt;BBC&lt;/font&gt;&lt;/li&gt;" +
            "&lt;li&gt;&lt;a href=\"v\"&gt;Thousands stranded by storm&lt;/a&gt;&amp;nbsp;&amp;nbsp;&lt;font&gt;Sky News&lt;/font&gt;&lt;/li&gt;&lt;/ol&gt;"
        val l = NewsRules.stories(
            listOf(item("Quiet day at the village market - Post", "Tue, 29 Dec 2026 10:00:00 GMT"), item("Storm closes the northern bridge - BBC", "Tue, 29 Dec 2026 09:00:00 GMT", body), item("Northern bridge closes after storm - Metro", "Tue, 29 Dec 2026 08:00:00 GMT")),
            listOf("The Guardian" to item("Storm forces northern bridge to close", "Tue, 29 Dec 2026 08:30:00 GMT", "&lt;p&gt;Engineers say it will take a week.&lt;/p&gt;", "https://g.test/1")), now)
        assertEquals(2, l.size)
        assertEquals("the widely reported one first", listOf("The Guardian", "BBC", "Sky News"), l[0].outlets)
        assertEquals("Engineers say it will take a week.", l[0].detail); assertEquals(listOf("Thousands stranded by storm"), l[0].also)
        val t = NewsRules.text(l, now)
        assertTrue(t, t.contains("1. Storm closes the northern bridge (Tue 29 Dec 09:00; The Guardian, BBC, Sky News)") && t.contains("https://g.test/1"))
    }

    @Test fun theStoryIsReadFromItsPage() {
        val p = "<html><nav><p>Home, World, Business, Sport and everything else on this long menu</p></nav><script>var a = '<p>not this one, it is only a piece of code on the page</p>'</script>" +
            "<p class=\"x\">Engineers have closed the <a href='u'>northern bridge</a> after the storm damaged two of its supports.</p><p>Share</p>" +
            "<p>Sign up for our newsletter to get the most important stories every morning.</p><p>It is expected to stay shut for a week, the council said on Tuesday.</p></html>"
        assertEquals("Engineers have closed the northern bridge after the storm damaged two of its supports. It is expected to stay shut for a week, the council said on Tuesday.", NewsRules.article(p))
        assertEquals("Engineers have closed the northern bridge after the storm damaged two of its supports.", NewsRules.article(p, 120))
        assertEquals("", NewsRules.article(""))
        assertTrue(NewsRules.general("coherent daily news summary from prominent websites December 29th"))
        assertFalse(NewsRules.Story("t", 0, emptyList(), emptyList(), "", "https://news.google.com/rss/articles/x").readable)
        assertFalse(NewsRules.Story("t", 0, emptyList(), emptyList(), "", "https://www.bbc.co.uk/news/videos/x").readable)
        assertTrue(NewsRules.Story("t", 0, emptyList(), emptyList(), "", "https://www.bbc.co.uk/news/articles/x").readable)
    }

    @Test fun linksAreShownNotRead() {
        assertEquals("The bridge is closed." to "BBC https://b.test", SkillRules.split("The bridge is closed.\n\nSOURCES:\nBBC https://b.test"))
        assertEquals("The bridge is closed." to "- https://b.test", SkillRules.split("The bridge is closed.\n**Sources:**\n- https://b.test"))
        assertEquals("Sources say the bridge is closed." to "", SkillRules.split("Sources say the bridge is closed."))
    }
}
