package com.canvalite.desktop.tabs

enum class WorkspaceKind {
    CANVA_STUDIO,
    DESKTOP_BROWSER
}

data class WorkspaceItem<T>(
    val id: Long,
    var name: String,
    val kind: WorkspaceKind,
    val tabManager: TabManager<T> = TabManager()
)
