package com.droiddesktop.launcher.shizuku;

interface IDroidDesktopShellService {
    void enableFreeformSettings();
    int[] getVisibleTasksRaw();
    String[] getVisibleTaskPackages();
    void launchComponentInFreeform(String packageName, String className, int left, int top, int right, int bottom);
    void resizeTask(int taskId, int left, int top, int right, int bottom);
    void setTaskWindowingMode(int taskId, int windowingMode);
    void focusTask(int taskId);
    void minimizeTask(int taskId);
    void closeTask(int taskId);
    void setSystemCursorVisibility(boolean visible);
    void injectMouseHover(float x, float y, int displayId);
    void injectPrimaryClick(float x, float y, int displayId);
    void injectSecondaryClick(float x, float y, int displayId);
    void injectDragEvent(int action, float x, float y, long downTime, int displayId);
    void injectScroll(float x, float y, float vDelta, float hDelta, int displayId);
    void injectKeyEvent(int keyCode, int action, int metaState, int displayId);
    String getCurrentImeId();
    void setActiveIme(String imeId);
    void destroy();
}
