package com.canvalite.desktop.tabs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabManagerTest {

    @Test
    fun `adding tabs selects primary tab cleanly`() {
        val tm = TabManager<String>()
        val t1 = tm.addTab("Home", "https://canva.com", "wv1")
        val t2 = tm.addTab("Poster", "https://canva.com/design/1", "wv2")

        assertEquals(2, tm.tabs.size)
        assertEquals(t2.id, tm.primaryTabId)
        assertFalse(tm.isSplitActive)
        assertEquals("wv2", tm.getActiveTab()?.payload)
        tm.selectTab(t1.id)
        assertEquals("wv1", tm.getActiveTab()?.payload)
    }

    @Test
    fun `toggleSplit pairs another tab or creates fallback and swaps panes`() {
        val tm = TabManager<String>()
        val t1 = tm.addTab("Home", "https://canva.com", "wv1")
        assertTrue(tm.toggleSplit {
            TabItem(tm.allocateId(), "Projects", "https://canva.com/projects", "wv2")
        })
        assertTrue(tm.isSplitActive)
        assertEquals(t1.id, tm.primaryTabId)
        assertEquals("wv2", tm.getSecondaryTab()?.payload)
        assertEquals(ActivePane.SECONDARY, tm.activePane)

        tm.swapPanes()
        assertEquals("wv2", tm.getPrimaryTab()?.payload)
        assertEquals("wv1", tm.getSecondaryTab()?.payload)
        assertEquals(ActivePane.PRIMARY, tm.activePane)

        assertFalse(tm.toggleSplit {
            TabItem(tm.allocateId(), "Unused", "https://canva.com", "wv3")
        })
        assertFalse(tm.isSplitActive)
        assertNull(tm.secondaryTabId)
    }

    @Test
    fun `closing last tab creates fresh fallback tab`() {
        val tm = TabManager<String>()
        val t1 = tm.addTab("Home", "https://canva.com", "wv1")
        var destroyed = ""
        tm.closeTab(t1.id, onDestroy = { destroyed = it.payload }) {
            TabItem(tm.allocateId(), "Fresh", "https://canva.com", "wvFresh")
        }
        assertEquals("wv1", destroyed)
        assertEquals(1, tm.tabs.size)
        assertEquals("wvFresh", tm.getPrimaryTab()?.payload)
    }
}
