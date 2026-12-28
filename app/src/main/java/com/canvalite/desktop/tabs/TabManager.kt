package com.canvalite.desktop.tabs

enum class ActivePane {
    PRIMARY,
    SECONDARY
}

data class TabItem<T>(
    val id: Long,
    var title: String,
    var url: String,
    val payload: T
)

class TabManager<T> {
    private var nextId = 1L
    private val _tabs = mutableListOf<TabItem<T>>()
    val tabs: List<TabItem<T>> get() = _tabs

    var primaryTabId: Long = -1L
        private set
    var secondaryTabId: Long? = null
        private set
    var activePane: ActivePane = ActivePane.PRIMARY

    val isSplitActive: Boolean
        get() = secondaryTabId != null && _tabs.any { it.id == secondaryTabId }

    fun allocateId(): Long = nextId++

    fun addTab(title: String, url: String, payload: T, selectPrimary: Boolean = true): TabItem<T> {
        val item = TabItem(allocateId(), title, url, payload)
        _tabs.add(item)
        if (_tabs.size == 1 || selectPrimary) {
            if (isSplitActive && activePane == ActivePane.SECONDARY && !selectPrimary) {
                secondaryTabId = item.id
            } else {
                primaryTabId = item.id
                if (secondaryTabId == item.id) {
                    secondaryTabId = _tabs.firstOrNull { it.id != item.id }?.id
                }
                activePane = ActivePane.PRIMARY
            }
        }
        return item
    }

    fun selectTab(tabId: Long) {
        if (_tabs.none { it.id == tabId }) return
        if (isSplitActive) {
            if (tabId == primaryTabId) {
                activePane = ActivePane.PRIMARY
                return
            }
            if (tabId == secondaryTabId) {
                activePane = ActivePane.SECONDARY
                return
            }
            if (activePane == ActivePane.SECONDARY) {
                secondaryTabId = tabId
            } else {
                primaryTabId = tabId
            }
        } else {
            primaryTabId = tabId
            activePane = ActivePane.PRIMARY
        }
    }

    fun openInSplit(tabId: Long, fallbackFactory: (() -> Pair<String, Pair<String, T>>)? = null) {
        if (_tabs.none { it.id == tabId }) return
        if (tabId == primaryTabId) {
            val other = _tabs.firstOrNull { it.id != tabId }
            if (other != null) {
                secondaryTabId = other.id
                activePane = ActivePane.PRIMARY
            } else if (fallbackFactory != null) {
                val (t, pair) = fallbackFactory()
                val created = TabItem(allocateId(), t, pair.first, pair.second)
                _tabs.add(created)
                secondaryTabId = created.id
                activePane = ActivePane.SECONDARY
            }
            return
        }
        secondaryTabId = tabId
        activePane = ActivePane.SECONDARY
    }

    fun toggleSplit(fallbackFactory: () -> TabItem<T>): Boolean {
        if (isSplitActive) {
            val keepId = if (activePane == ActivePane.SECONDARY) {
                secondaryTabId ?: primaryTabId
            } else {
                primaryTabId
            }
            primaryTabId = keepId
            secondaryTabId = null
            activePane = ActivePane.PRIMARY
            return false
        }

        val other = _tabs.lastOrNull { it.id != primaryTabId }
        val second = other ?: run {
            val created = fallbackFactory()
            _tabs.add(created)
            created
        }
        secondaryTabId = second.id
        activePane = ActivePane.SECONDARY
        return true
    }

    fun swapPanes() {
        val sec = secondaryTabId ?: return
        val oldPrimary = primaryTabId
        primaryTabId = sec
        secondaryTabId = oldPrimary
        activePane = if (activePane == ActivePane.PRIMARY) ActivePane.SECONDARY else ActivePane.PRIMARY
    }

    fun closeTab(
        tabId: Long,
        onDestroy: (TabItem<T>) -> Unit,
        fallbackFactory: () -> TabItem<T>
    ) {
        val idx = _tabs.indexOfFirst { it.id == tabId }
        if (idx < 0) return
        val removed = _tabs.removeAt(idx)
        onDestroy(removed)

        if (_tabs.isEmpty()) {
            val fresh = fallbackFactory()
            _tabs.add(fresh)
            primaryTabId = fresh.id
            secondaryTabId = null
            activePane = ActivePane.PRIMARY
            return
        }

        if (secondaryTabId == tabId) {
            secondaryTabId = null
            activePane = ActivePane.PRIMARY
        }
        if (primaryTabId == tabId) {
            val nextIdx = (idx - 1).coerceAtLeast(0).coerceAtMost(_tabs.lastIndex)
            val candidate = _tabs.firstOrNull { it.id != secondaryTabId } ?: _tabs[nextIdx]
            primaryTabId = candidate.id
            if (secondaryTabId == primaryTabId) {
                secondaryTabId = null
            }
        }
    }

    fun getPrimaryTab(): TabItem<T>? = _tabs.firstOrNull { it.id == primaryTabId } ?: _tabs.firstOrNull()

    fun getSecondaryTab(): TabItem<T>? =
        secondaryTabId?.let { secId -> _tabs.firstOrNull { it.id == secId } }

    fun getActiveTab(): TabItem<T>? {
        return if (isSplitActive && activePane == ActivePane.SECONDARY) {
            getSecondaryTab() ?: getPrimaryTab()
        } else {
            getPrimaryTab()
        }
    }

    fun updateMetadata(payload: T, title: String?, url: String?) {
        val item = _tabs.firstOrNull { it.payload == payload } ?: return
        if (!title.isNullOrBlank()) {
            item.title = title
        }
        if (!url.isNullOrBlank()) {
            item.url = url
        }
    }
}
