package com.canvalite.desktop.tabs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceManagerTest {

    @Test
    fun `multiple workspaces keep independent tab stacks and split states`() {
        val wm = WorkspaceManager<String>()
        val canvaWs = wm.createWorkspace("Canva Studio", WorkspaceKind.CANVA_STUDIO)
        canvaWs.tabManager.addTab("Home", "https://www.canva.com", "wv-c1")
        canvaWs.tabManager.toggleSplit {
            TabItem(canvaWs.tabManager.allocateId(), "Projects", "https://www.canva.com/projects", "wv-c2")
        }

        val browserWs1 = wm.createWorkspace("Browser 1", WorkspaceKind.DESKTOP_BROWSER)
        browserWs1.tabManager.addTab("Google", "https://www.google.com", "wv-b1")

        val browserWs2 = wm.createWorkspace("Browser 2", WorkspaceKind.DESKTOP_BROWSER)
        browserWs2.tabManager.addTab("GitHub", "https://github.com", "wv-b2")

        assertEquals(3, wm.workspaces.size)
        assertEquals(browserWs2.id, wm.activeWorkspaceId)
        assertEquals("wv-b2", wm.getActiveTabManager()?.getActiveTab()?.payload)

        wm.selectWorkspace(canvaWs.id)
        assertEquals(canvaWs.id, wm.activeWorkspaceId)
        assertTrue(wm.getActiveTabManager()?.isSplitActive == true)
        assertEquals("wv-c2", wm.getActiveTabManager()?.getSecondaryTab()?.payload)

        wm.selectWorkspace(browserWs1.id)
        assertEquals("wv-b1", wm.getActiveTabManager()?.getPrimaryTab()?.payload)
        assertNull(wm.getActiveTabManager()?.getSecondaryTab())

        assertEquals(canvaWs.id, wm.findWorkspaceByPayload("wv-c1")?.id)
        assertEquals(browserWs1.id, wm.findWorkspaceByPayload("wv-b1")?.id)
    }

    @Test
    fun `closing active and final workspace creates fallback cleanly`() {
        val wm = WorkspaceManager<String>()
        val ws1 = wm.createWorkspace("Canva", WorkspaceKind.CANVA_STUDIO)
        ws1.tabManager.addTab("C1", "https://www.canva.com", "wv-c1")

        val ws2 = wm.createWorkspace("Browser", WorkspaceKind.DESKTOP_BROWSER)
        ws2.tabManager.addTab("B1", "https://www.google.com", "wv-b1")

        val destroyed = mutableListOf<String>()
        wm.closeWorkspace(
            id = ws2.id,
            onDestroyTab = { destroyed.add(it.payload) },
            fallbackFactory = { WorkspaceItem<String>(wm.allocateWorkspaceId(), "Fallback", WorkspaceKind.CANVA_STUDIO) }
        )
        assertEquals(listOf("wv-b1"), destroyed)
        assertEquals(1, wm.workspaces.size)
        assertEquals(ws1.id, wm.activeWorkspaceId)

        wm.closeWorkspace(
            id = ws1.id,
            onDestroyTab = { destroyed.add(it.payload) },
            fallbackFactory = {
                WorkspaceItem<String>(wm.allocateWorkspaceId(), "Fresh Canva", WorkspaceKind.CANVA_STUDIO).apply {
                    tabManager.addTab("Home", "https://www.canva.com", "wv-fresh")
                }
            }
        )
        assertEquals(listOf("wv-b1", "wv-c1"), destroyed)
        assertEquals(1, wm.workspaces.size)
        val fresh = wm.getActiveWorkspace()
        assertNotNull(fresh)
        assertEquals("Fresh Canva", fresh?.name)
        assertEquals("wv-fresh", fresh?.tabManager?.getPrimaryTab()?.payload)
    }

    @Test
    fun `closing sole canva workspace falls back to desktop browser and keeps numbered groups distinct`() {
        val wm = WorkspaceManager<String>()
        val canva = wm.createWorkspace("Canva Studio", WorkspaceKind.CANVA_STUDIO)
        canva.tabManager.addTab("Beranda - Canva", "https://www.canva.com", "wv-home")

        val destroyed = mutableListOf<String>()
        wm.closeWorkspace(
            id = canva.id,
            onDestroyTab = { destroyed.add(it.payload) },
            fallbackFactory = {
                WorkspaceItem<String>(wm.allocateWorkspaceId(), "Browser", WorkspaceKind.DESKTOP_BROWSER).apply {
                    tabManager.addTab("Google", "https://www.google.com", "wv-google")
                }
            }
        )
        assertEquals(listOf("wv-home"), destroyed)
        assertEquals(1, wm.workspaces.size)
        assertEquals(WorkspaceKind.DESKTOP_BROWSER, wm.getActiveWorkspace()?.kind)

        val ws1 = wm.getActiveWorkspace()!!
        ws1.tabManager.addTab("Docs", "https://docs.google.com", "wv-docs")
        ws1.tabManager.addTab("Drive", "https://drive.google.com", "wv-drive")
        val ws2 = wm.createWorkspace("Browser 2", WorkspaceKind.DESKTOP_BROWSER)
        ws2.tabManager.addTab("Tab 1", "https://example.com/1", "wv-1")
        ws2.tabManager.addTab("Tab 2", "https://example.com/2", "wv-2")
        ws2.tabManager.addTab("Tab 3", "https://example.com/3", "wv-3")
        ws2.tabManager.addTab("Tab 4", "https://example.com/4", "wv-4")

        assertEquals(2, wm.workspaces.size)
        assertEquals(3, ws1.tabManager.tabs.size)
        assertEquals(4, ws2.tabManager.tabs.size)
    }
}
