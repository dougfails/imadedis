package dev.imadedis.launcher

import dev.imadedis.json.JSONArray
import dev.imadedis.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class MenuLayoutTest {
    private fun layout(vararg pages: Pair<String, List<String>>, titles: Map<String, String> = emptyMap()) = MenuLayout.resolve(
        JSONObject().put("v", 1).put("pages", JSONArray().also { a ->
            for ((id, rows) in pages) a.put(JSONObject().put("id", id).put("rows", JSONArray(rows)).also { o -> titles[id]?.let { o.put("title", it) } })
        }))

    @Test fun defaultIsTheTree() {
        val d = MenuLayout.default()
        for (p in MenuTree.pages) assertEquals(p.id, p.rows, d.rows(p.id))
        // every row and page is reachable exactly once
        val all = d.pages.values.flatMap { it.rows }
        assertEquals(all.size, all.toSet().size)
        for (r in MenuTree.rows) assertTrue(r.id, r.id in all)
    }

    @Test fun movingARowToTheMainPage() {
        val start = MenuTree.pageById.getValue("start").rows.filter { it !in MenuTree.PINNED }
        val l = layout("start" to listOf("scrapeGo") + start)
        assertEquals("scrapeGo", l.rows("start").first())
        assertFalse("scrapeGo" in l.rows("scrape"))
        assertEquals(MenuTree.PINNED, l.rows("start").takeLast(2)) // still last
        // the scraper page keeps the rest in order
        assertEquals(MenuTree.pageById.getValue("scrape").rows - "scrapeGo", l.rows("scrape"))
    }

    @Test fun customPagesAndRenames() {
        val l = layout("start" to listOf("page:custom-1", "page:display"), "custom-1" to listOf("scrapeGo", "wall"), "display" to listOf("theme"),
            titles = mapOf("custom-1" to "Mine", "display" to "Looks"))
        assertEquals("Mine", l.page("custom-1")!!.title)
        assertEquals("Looks", l.page("display")!!.title)
        assertEquals(listOf("scrapeGo", "wall"), l.rows("custom-1"))
        // the defaults not placed elsewhere come back beside their default neighbours (wall is on custom-1)
        assertEquals(MenuTree.pageById.getValue("display").rows - "wall", l.rows("display"))
        // pages the file left out are linked again from where they belong
        assertTrue("page:sound" in l.rows("start"))
        assertEquals("start", l.pageHolding("page:sound"))
    }

    @Test fun deletedCustomPageGivesItsRowsBack() {
        val l = layout("start" to listOf("page:display"))  // custom-1 gone, nothing names scrapeGo
        assertTrue("scrapeGo" in l.rows("scrape"))
        assertEquals(0, l.rows("scrape").indexOf("scrapeGo"))
    }

    @Test fun nonsenseIsCleanedUp() {
        val l = layout("start" to listOf("bogus", "page:start", "page:nowhere", "close", "wall", "wall"), "custom-2" to listOf("x"), "games" to listOf("wall"),
            "here" to listOf("page:here"))
        assertEquals(listOf("wall"), l.rows("start").filter { it == "wall" })
        assertFalse("bogus" in l.rows("start")); assertFalse("page:start" in l.rows("start")); assertFalse("page:nowhere" in l.rows("start"))
        assertTrue(l.page("custom-2") == null) // no title
        assertTrue(l.rows("games").isEmpty())    // fixed page
        assertFalse("page:here" in l.rows("here"))
        assertEquals(MenuTree.PINNED, l.rows("start").takeLast(2))
    }

    @Test fun cutOffPagesAreLinkedAgain() {
        // display links to sync and sync links to display: neither reachable from the main page
        val l = layout("start" to listOf("wall"), "display" to listOf("page:sync"), "sync" to listOf("page:display"))
        val reach = HashSet<String>(); val todo = ArrayDeque(listOf("start"))
        while (todo.isNotEmpty()) { val p = todo.removeFirst(); if (reach.add(p)) l.rows(p).filter { it.startsWith("page:") }.forEach { todo += it.removePrefix("page:") } }
        for (p in l.pages.keys) assertTrue(p, p in reach)
    }
}
