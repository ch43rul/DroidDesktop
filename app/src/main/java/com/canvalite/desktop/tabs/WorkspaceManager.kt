package com.canvalite.desktop.tabs

class WorkspaceManager<T> {
    private var nextWorkspaceId = 1L
    private val _workspaces = mutableListOf<WorkspaceItem<T>>()
    val workspaces: List<WorkspaceItem<T>> get() = _workspaces

    var activeWorkspaceId: Long = -1L
        private set

    fun allocateWorkspaceId(): Long = nextWorkspaceId++

    fun createWorkspace(name: String, kind: WorkspaceKind): WorkspaceItem<T> {
        val resolvedName = name.trim().ifEmpty {
            when (kind) {
                WorkspaceKind.CANVA_STUDIO -> "Canva Studio"
                WorkspaceKind.DESKTOP_BROWSER -> "Desktop Browser"
            }
        }
        val item = WorkspaceItem(
            id = allocateWorkspaceId(),
            name = resolvedName,
            kind = kind,
            tabManager = TabManager<T>()
        )
        _workspaces.add(item)
        activeWorkspaceId = item.id
        return item
    }

    fun selectWorkspace(id: Long) {
        if (_workspaces.any { it.id == id }) {
            activeWorkspaceId = id
        }
    }

    fun renameWorkspace(id: Long, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        _workspaces.firstOrNull { it.id == id }?.name = trimmed
    }

    fun closeWorkspace(
        id: Long,
        onDestroyTab: (TabItem<T>) -> Unit,
        fallbackFactory: () -> WorkspaceItem<T>
    ) {
        val idx = _workspaces.indexOfFirst { it.id == id }
        if (idx < 0) return
        val removed = _workspaces.removeAt(idx)
        removed.tabManager.tabs.toList().forEach(onDestroyTab)

        if (_workspaces.isEmpty()) {
            val fresh = fallbackFactory()
            if (fresh.id >= nextWorkspaceId) {
                nextWorkspaceId = fresh.id + 1
            }
            if (_workspaces.none { it.id == fresh.id }) {
                _workspaces.add(fresh)
            }
            activeWorkspaceId = fresh.id
            return
        }

        if (activeWorkspaceId == id || _workspaces.none { it.id == activeWorkspaceId }) {
            val nextIdx = (idx - 1).coerceAtLeast(0).coerceAtMost(_workspaces.lastIndex)
            activeWorkspaceId = _workspaces[nextIdx].id
        }
    }

    fun getActiveWorkspace(): WorkspaceItem<T>? =
        _workspaces.firstOrNull { it.id == activeWorkspaceId } ?: _workspaces.firstOrNull()

    fun getActiveTabManager(): TabManager<T>? = getActiveWorkspace()?.tabManager

    fun getWorkspace(id: Long): WorkspaceItem<T>? = _workspaces.firstOrNull { it.id == id }

    fun findWorkspaceByPayload(payload: T): WorkspaceItem<T>? =
        _workspaces.firstOrNull { ws -> ws.tabManager.tabs.any { it.payload == payload } }
}
