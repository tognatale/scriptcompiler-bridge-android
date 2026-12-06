package com.scriptcompiler.bridge

import org.junit.Assert.assertEquals
import org.junit.Test

class NewsTest {
    private val feed = """
        [
          {"id":"a","title":"Promo","subtitle":null,"body":"<p>Text</p>","dismissible":true,
           "media":[{"mediaType":"VIDEO","url":"https://cdn.example/v.mp4","displayOrder":0},
                    {"mediaType":"IMAGE","url":"https://cdn.example/i.jpg","altText":"Alt","displayOrder":1}],
           "actions":[{"label":"Later","actionType":"DISMISS","actionValue":null,"style":"SECONDARY","displayOrder":2},
                      {"label":"Open","actionType":"URL","actionValue":"https://site.example/a","style":"PRIMARY","displayOrder":0},
                      {"label":"Same","actionType":"URL","actionValue":"https://site.example/a","style":"PRIMARY","displayOrder":1},
                      {"label":"Route","actionType":"ROUTE","actionValue":"#open/settings","style":"PRIMARY","displayOrder":3},
                      {"label":"Plain","actionType":"URL","actionValue":"http://site.example/a","style":"LINK","displayOrder":4}]},
          {"id":"b","title":"Update","body":"New version","dismissible":false,"media":[],
           "actions":[{"label":"x","actionType":"CUSTOM","actionValue":"maxVersion:3","style":"LINK","displayOrder":0},
                      {"label":"Get it","actionType":"URL","actionValue":"https://site.example/apk","style":"PRIMARY","displayOrder":1}]},
          {"id":"","title":"No id","body":""}
        ]
    """

    @Test
    fun readsItemsImageAndActions() {
        val item = parseNews(feed, 4).single()
        assertEquals("a", item.id)
        assertEquals("", item.subtitle)
        assertEquals("https://cdn.example/i.jpg", item.image)
        assertEquals("Alt", item.imageAlt)
        assertEquals(
            listOf(NewsAction("Open", "https://site.example/a", "PRIMARY"), NewsAction("Later", null, "SECONDARY")),
            item.actions
        )
    }

    @Test
    fun maxVersionShowsOnlyToOldVersions() {
        assertEquals(listOf("a", "b"), parseNews(feed, 3).map { it.id })
        val update = parseNews(feed, 1).last()
        assertEquals(false, update.dismissible)
        assertEquals(listOf(NewsAction("Get it", "https://site.example/apk", "PRIMARY")), update.actions)
    }
}
