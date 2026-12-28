package com.droiddesktop.launcher.shizuku

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Privileged Shizuku UserService running in UID 2000 (shell) process.
 *
 * Uses safe lazy reflection on `IActivityTaskManager` and `InputManager`/`InputManagerGlobal`
 * to support Android 13 through Android 17 without crashing on removed hidden APIs
 * (such as `TaskInfo.bounds` or `setTaskWindowingMode(int, int, boolean)`).
 */
class DroidDesktopShellService : IDroidDesktopShellService.Stub() {

    private val reflectionLock = Any()

    @Volatile
    private var atmInstance: Any? = null
    @Volatile
    private var getTasksMethod: Method? = null
    @Volatile
    private var getTasksArity: Int = 0
    @Volatile
    private var resizeTaskMethod: Method? = null
    @Volatile
    private var startActivityFromRecentsMethod: Method? = null
    @Volatile
    private var removeTaskMethod: Method? = null
    @Volatile
    private var moveTaskToBackMethod: Method? = null
    @Volatile
    private var moveTaskToBackArity: Int = 0
    @Volatile
    private var setFocusedTaskMethod: Method? = null
    @Volatile
    private var legacySetTaskWindowingModeMethod: Method? = null
    @Volatile
    private var setLaunchWindowingModeMethod: Method? = null

    @Volatile
    private var inputManagerInstance: Any? = null
    @Volatile
    private var injectInputEventMethod: Method? = null
    @Volatile
    private var setDisplayIdMethod: Method? = null
    @Volatile
    private var setPointerIconTypeMethod: Method? = null
    @Volatile
    private var setActionButtonMethod: Method? = null

    override fun enableFreeformSettings() {
        val keys = listOf(
            "enable_freeform_support",
            "force_resizable_activities",
            "enable_non_resizable_multi_window"
        )
        for (key in keys) {
            runCommand(arrayOf("settings", "put", "global", key, "1"))
        }
    }

    override fun getVisibleTasksRaw(): IntArray {
        val tasks = queryRawTasks(MAX_TASKS)
        if (tasks.isEmpty()) return IntArray(0)

        val result = ArrayList<Int>(tasks.size * TASK_RECORD_STRIDE)
        for (task in tasks) {
            if (!task.isVisible || task.isHomeOrRecents) continue
            result.add(task.taskId)
            result.add(task.bounds.left)
            result.add(task.bounds.top)
            result.add(task.bounds.right)
            result.add(task.bounds.bottom)
            result.add(task.windowingMode)
        }
        return result.toIntArray()
    }

    override fun getVisibleTaskPackages(): Array<String> {
        val tasks = queryRawTasks(MAX_TASKS)
        if (tasks.isEmpty()) return emptyArray()

        val packages = LinkedHashSet<String>()
        for (task in tasks) {
            if (!task.isVisible || task.isHomeOrRecents) continue
            val pkg = task.packageName
            if (!pkg.isNullOrBlank()) {
                packages.add(pkg)
            }
        }
        return packages.toTypedArray()
    }

    override fun launchComponentInFreeform(
        packageName: String?,
        className: String?,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        val pkg = packageName?.trim().orEmpty()
        val cls = className?.trim().orEmpty()
        if (pkg.isEmpty() || cls.isEmpty()) return

        val component = if (cls.contains('/')) cls else "$pkg/$cls"
        val exitCode = runCommand(
            arrayOf(
                "am", "start",
                "--windowingMode", WINDOWING_MODE_FREEFORM.toString(),
                "-n", component
            )
        )
        if (exitCode != 0) {
            Log.w(TAG, "am start freeform exited with code $exitCode for $component")
        }

        val hasValidBounds = right > left && bottom > top
        if (!hasValidBounds) return

        // Poll briefly so WindowManager registers the newly launched task before resizing.
        for (attempt in 0 until LAUNCH_RESIZE_ATTEMPTS) {
            val matching = queryRawTasks(MAX_TASKS)
                .firstOrNull { !it.isHomeOrRecents && it.packageName == pkg }
            if (matching != null) {
                if (matching.windowingMode != WINDOWING_MODE_FREEFORM) {
                    setTaskWindowingMode(matching.taskId, WINDOWING_MODE_FREEFORM)
                }
                resizeTask(matching.taskId, left, top, right, bottom)
                return
            }
            if (attempt < LAUNCH_RESIZE_ATTEMPTS - 1) {
                SystemClock.sleep(LAUNCH_RESIZE_POLL_MS)
            }
        }
    }

    override fun resizeTask(taskId: Int, left: Int, top: Int, right: Int, bottom: Int) {
        if (taskId < 0 || right <= left || bottom <= top) return
        val atm = ensureActivityTaskManager() ?: return
        val method = resizeTaskMethod
        if (method != null) {
            val rect = Rect(left, top, right, bottom)
            val resized = runCatching {
                method.invoke(atm, taskId, rect, RESIZE_MODE_FORCED)
                true
            }.onFailure { err ->
                Log.w(TAG, "IActivityTaskManager.resizeTask failed for task $taskId", err)
            }.getOrDefault(false)
            if (resized) return
        }

        runCommand(
            arrayOf(
                "am", "task", "resize",
                taskId.toString(),
                left.toString(),
                top.toString(),
                right.toString(),
                bottom.toString()
            )
        )
    }

    override fun setTaskWindowingMode(taskId: Int, windowingMode: Int) {
        if (taskId < 0) return
        val atm = ensureActivityTaskManager() ?: return

        // Primary Android 13-17 path: startActivityFromRecents with ActivityOptions.setLaunchWindowingMode.
        val recentsMethod = startActivityFromRecentsMethod
        if (recentsMethod != null) {
            val optionsBundle = buildWindowingModeBundle(windowingMode)
            val succeeded = runCatching {
                val res = recentsMethod.invoke(atm, taskId, optionsBundle)
                if (res is Int) res >= 0 else true
            }.onFailure { err ->
                Log.w(TAG, "startActivityFromRecents failed for task=$taskId mode=$windowingMode", err)
            }.getOrDefault(false)
            if (succeeded) return
        }

        // Secondary legacy fallback only if the primary path failed or is unavailable.
        val legacyMethod = legacySetTaskWindowingModeMethod
        if (legacyMethod != null) {
            runCatching {
                legacyMethod.invoke(atm, taskId, windowingMode, true)
            }.onFailure { err ->
                Log.w(TAG, "Legacy setTaskWindowingMode failed for task=$taskId", err)
            }
        }
    }

    override fun focusTask(taskId: Int) {
        if (taskId < 0) return
        val atm = ensureActivityTaskManager() ?: return

        val recentsMethod = startActivityFromRecentsMethod
        if (recentsMethod != null) {
            val options = runCatching { ActivityOptions.makeBasic().toBundle() }.getOrNull()
            runCatching {
                recentsMethod.invoke(atm, taskId, options)
            }.onFailure { err ->
                Log.w(TAG, "startActivityFromRecents focus failed for task=$taskId", err)
            }
        }

        val focusedMethod = setFocusedTaskMethod
        if (focusedMethod != null) {
            runCatching {
                focusedMethod.invoke(atm, taskId)
            }.onFailure { err ->
                Log.w(TAG, "setFocusedTask failed for task=$taskId", err)
            }
        }
    }

    override fun minimizeTask(taskId: Int) {
        if (taskId < 0) return
        val atm = ensureActivityTaskManager()

        // Try direct moveTaskToBack when exposed by the platform's IActivityTaskManager.
        val backMethod = moveTaskToBackMethod
        if (atm != null && backMethod != null) {
            val moved = runCatching {
                when (moveTaskToBackArity) {
                    1 -> backMethod.invoke(atm, taskId)
                    2 -> backMethod.invoke(atm, taskId, true)
                    else -> null
                }
                true
            }.onFailure { err ->
                Log.w(TAG, "moveTaskToBack failed for task=$taskId", err)
            }.getOrDefault(false)
            if (moved) return
        }

        // Try bringing the existing HOME task forward without destroying the minimized task's state.
        val homeTask = queryRawTasks(MAX_TASKS).firstOrNull { it.activityType == ACTIVITY_TYPE_HOME }
        val recentsMethod = startActivityFromRecentsMethod
        if (atm != null && homeTask != null && recentsMethod != null) {
            val broughtHome = runCatching {
                val options = ActivityOptions.makeBasic().toBundle()
                val res = recentsMethod.invoke(atm, homeTask.taskId, options)
                if (res is Int) res >= 0 else true
            }.getOrDefault(false)
            if (broughtHome) return
        }

        // Final safe fallback: launch HOME intent without killing app state.
        runCommand(
            arrayOf(
                "am", "start",
                "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.HOME",
                "-f", "0x10000000"
            )
        )
    }

    override fun closeTask(taskId: Int) {
        if (taskId < 0) return
        val atm = ensureActivityTaskManager() ?: return
        val method = removeTaskMethod ?: return
        runCatching {
            method.invoke(atm, taskId)
        }.onFailure { err ->
            Log.w(TAG, "removeTask failed for task=$taskId", err)
        }
    }

    override fun setSystemCursorVisibility(visible: Boolean) {
        val im = ensureInputManager() ?: return
        val method = setPointerIconTypeMethod ?: return
        val iconType = if (visible) PointerIcon.TYPE_ARROW else PointerIcon.TYPE_NULL
        runCatching {
            method.invoke(im, iconType)
        }.onFailure { err ->
            Log.w(TAG, "setPointerIconType($iconType) failed", err)
        }
    }

    override fun injectMouseHover(x: Float, y: Float, displayId: Int) {
        val now = SystemClock.uptimeMillis()
        dispatchMotionEvent(
            downTime = now,
            eventTime = now,
            action = MotionEvent.ACTION_HOVER_MOVE,
            x = x,
            y = y,
            buttonState = 0,
            pressure = 0f,
            source = InputDevice.SOURCE_MOUSE,
            toolType = MotionEvent.TOOL_TYPE_MOUSE,
            displayId = displayId
        )
    }

    override fun injectPrimaryClick(x: Float, y: Float, displayId: Int) {
        val downTime = SystemClock.uptimeMillis()
        dispatchMotionEvent(
            downTime = downTime,
            eventTime = downTime,
            action = MotionEvent.ACTION_DOWN,
            x = x,
            y = y,
            buttonState = MotionEvent.BUTTON_PRIMARY,
            pressure = 1f,
            source = InputDevice.SOURCE_MOUSE,
            toolType = MotionEvent.TOOL_TYPE_MOUSE,
            displayId = displayId
        )
        SystemClock.sleep(CLICK_HOLD_MS)
        val upTime = SystemClock.uptimeMillis().coerceAtLeast(downTime + 1L)
        dispatchMotionEvent(
            downTime = downTime,
            eventTime = upTime,
            action = MotionEvent.ACTION_UP,
            x = x,
            y = y,
            buttonState = 0,
            pressure = 0f,
            source = InputDevice.SOURCE_MOUSE,
            toolType = MotionEvent.TOOL_TYPE_MOUSE,
            displayId = displayId
        )
    }

    override fun injectSecondaryClick(x: Float, y: Float, displayId: Int) {
        val downTime = SystemClock.uptimeMillis()
        dispatchMotionEvent(
            downTime = downTime,
            eventTime = downTime,
            action = MotionEvent.ACTION_DOWN,
            x = x,
            y = y,
            buttonState = MotionEvent.BUTTON_SECONDARY,
            pressure = 1f,
            source = InputDevice.SOURCE_MOUSE,
            toolType = MotionEvent.TOOL_TYPE_MOUSE,
            displayId = displayId
        )
        if (setActionButtonMethod != null) {
            dispatchMotionEvent(
                downTime = downTime,
                eventTime = SystemClock.uptimeMillis().coerceAtLeast(downTime),
                action = MotionEvent.ACTION_BUTTON_PRESS,
                x = x,
                y = y,
                buttonState = MotionEvent.BUTTON_SECONDARY,
                pressure = 1f,
                source = InputDevice.SOURCE_MOUSE,
                toolType = MotionEvent.TOOL_TYPE_MOUSE,
                displayId = displayId,
                actionButton = MotionEvent.BUTTON_SECONDARY
            )
        }
        SystemClock.sleep(CLICK_HOLD_MS)
        if (setActionButtonMethod != null) {
            dispatchMotionEvent(
                downTime = downTime,
                eventTime = SystemClock.uptimeMillis().coerceAtLeast(downTime + 1L),
                action = MotionEvent.ACTION_BUTTON_RELEASE,
                x = x,
                y = y,
                buttonState = 0,
                pressure = 0f,
                source = InputDevice.SOURCE_MOUSE,
                toolType = MotionEvent.TOOL_TYPE_MOUSE,
                displayId = displayId,
                actionButton = MotionEvent.BUTTON_SECONDARY
            )
        }
        dispatchMotionEvent(
            downTime = downTime,
            eventTime = SystemClock.uptimeMillis().coerceAtLeast(downTime + 1L),
            action = MotionEvent.ACTION_UP,
            x = x,
            y = y,
            buttonState = 0,
            pressure = 0f,
            source = InputDevice.SOURCE_MOUSE,
            toolType = MotionEvent.TOOL_TYPE_MOUSE,
            displayId = displayId
        )
    }

    override fun injectDragEvent(
        action: Int,
        x: Float,
        y: Float,
        downTime: Long,
        displayId: Int
    ) {
        val now = SystemClock.uptimeMillis()
        val effectiveDownTime = if (downTime in 1L..now) downTime else now
        val isReleased = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        val buttonState = if (isReleased) 0 else MotionEvent.BUTTON_PRIMARY
        val pressure = if (isReleased) 0f else 1f
        dispatchMotionEvent(
            downTime = effectiveDownTime,
            eventTime = now,
            action = action,
            x = x,
            y = y,
            buttonState = buttonState,
            pressure = pressure,
            source = InputDevice.SOURCE_MOUSE,
            toolType = MotionEvent.TOOL_TYPE_MOUSE,
            displayId = displayId
        )
    }

    override fun injectScroll(
        x: Float,
        y: Float,
        vDelta: Float,
        hDelta: Float,
        displayId: Int
    ) {
        val now = SystemClock.uptimeMillis()
        dispatchMotionEvent(
            downTime = now,
            eventTime = now,
            action = MotionEvent.ACTION_SCROLL,
            x = x,
            y = y,
            buttonState = 0,
            pressure = 0f,
            source = InputDevice.SOURCE_MOUSE,
            toolType = MotionEvent.TOOL_TYPE_MOUSE,
            displayId = displayId,
            vScroll = vDelta,
            hScroll = hDelta
        )
    }

    override fun injectKeyEvent(keyCode: Int, action: Int, metaState: Int, displayId: Int) {
        val now = SystemClock.uptimeMillis()
        val event = KeyEvent(
            now,
            now,
            action,
            keyCode,
            0,
            metaState,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            0,
            InputDevice.SOURCE_KEYBOARD
        )
        val injected = injectInputEvent(event, displayId)
        if (!injected && action == KeyEvent.ACTION_DOWN) {
            runCommand(arrayOf("input", "keyevent", keyCode.toString()))
        }
    }

    override fun getCurrentImeId(): String? {
        val output = runCommandWithOutput(
            arrayOf("settings", "get", "secure", "default_input_method")
        )?.trim()
        return if (output.isNullOrEmpty() || output == "null") null else output
    }

    override fun setActiveIme(imeId: String?) {
        val target = imeId?.trim().orEmpty()
        if (target.isEmpty()) return
        runCommand(arrayOf("ime", "enable", target))
        runCommand(arrayOf("ime", "set", target))
    }

    override fun destroy() {
        System.exit(0)
    }

    private fun queryRawTasks(maxNum: Int): List<TaskSnapshot> {
        val atm = ensureActivityTaskManager() ?: return emptyList()
        val method = getTasksMethod ?: return emptyList()

        val rawList = runCatching {
            when (getTasksArity) {
                4 -> method.invoke(atm, maxNum, false, false, INVALID_DISPLAY)
                3 -> method.invoke(atm, maxNum, false, false)
                1 -> method.invoke(atm, maxNum)
                else -> null
            } as? List<*>
        }.onFailure { err ->
            Log.w(TAG, "IActivityTaskManager.getTasks failed", err)
        }.getOrNull() ?: return emptyList()

        val snapshots = ArrayList<TaskSnapshot>(rawList.size)
        for (task in rawList) {
            if (task == null) continue
            val taskId = readIntField(task, "taskId") ?: readIntField(task, "id") ?: continue
            val isVisible = readBooleanField(task, "isVisible") ?: true
            val config = readFieldValue(task, "configuration") as? Configuration
            val windowConfig = config?.let { extractWindowConfiguration(it) }
            val bounds = windowConfig?.let { invokeRectMethod(it, "getBounds") } ?: Rect()
            val windowingMode = windowConfig?.let { invokeIntMethod(it, "getWindowingMode") } ?: 0
            val activityType = windowConfig?.let { invokeIntMethod(it, "getActivityType") } ?: 0
            val topComponent = (readFieldValue(task, "topActivity") as? ComponentName)
                ?: (readFieldValue(task, "baseActivity") as? ComponentName)
                ?: (readFieldValue(task, "realActivity") as? ComponentName)

            snapshots.add(
                TaskSnapshot(
                    taskId = taskId,
                    bounds = bounds,
                    windowingMode = windowingMode,
                    activityType = activityType,
                    isVisible = isVisible,
                    packageName = topComponent?.packageName
                )
            )
        }
        return snapshots
    }

    private fun dispatchMotionEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        buttonState: Int,
        pressure: Float,
        source: Int,
        toolType: Int,
        displayId: Int,
        actionButton: Int = 0,
        vScroll: Float? = null,
        hScroll: Float? = null
    ) {
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                this.toolType = toolType
            }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                this.pressure = pressure
                size = 1f
                if (vScroll != null) setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
                if (hScroll != null) setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll)
            }
        )
        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
            props,
            coords,
            0,
            buttonState,
            1f,
            1f,
            0,
            0,
            source,
            0
        ) ?: return
        try {
            if (actionButton != 0) {
                setActionButtonMethod?.let { method ->
                    runCatching { method.invoke(event, actionButton) }
                }
            }
            injectInputEvent(event, displayId)
        } finally {
            event.recycle()
        }
    }

    private fun injectInputEvent(event: InputEvent, displayId: Int): Boolean {
        val im = ensureInputManager() ?: return false
        val injectMethod = injectInputEventMethod ?: return false
        if (displayId >= 0) {
            setDisplayIdMethod?.let { method ->
                runCatching { method.invoke(event, displayId) }
            }
        }
        return runCatching {
            val result = injectMethod.invoke(im, event, INJECT_INPUT_EVENT_MODE_ASYNC)
            result as? Boolean ?: true
        }.onFailure { err ->
            Log.w(TAG, "injectInputEvent failed for $event", err)
        }.getOrDefault(false)
    }

    private fun buildWindowingModeBundle(windowingMode: Int): Bundle {
        val options = ActivityOptions.makeBasic()
        val setter = setLaunchWindowingModeMethod
        if (setter != null) {
            runCatching {
                setter.invoke(options, windowingMode)
            }.onFailure { err ->
                Log.w(TAG, "ActivityOptions.setLaunchWindowingMode failed", err)
            }
        }
        return options.toBundle()
    }

    private fun ensureActivityTaskManager(): Any? {
        atmInstance?.let { return it }
        synchronized(reflectionLock) {
            atmInstance?.let { return it }
            val instance = runCatching {
                val smClass = Class.forName("android.os.ServiceManager")
                val getService = smClass.getMethod("getService", String::class.java)
                val binder = getService.invoke(null, "activity_task") as? IBinder
                    ?: return@runCatching null
                val stubClass = Class.forName("android.app.IActivityTaskManager\$Stub")
                val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
                asInterface.invoke(null, binder)
            }.onFailure { err ->
                Log.e(TAG, "Unable to bind IActivityTaskManager", err)
            }.getOrNull() ?: return null

            val atmClass = instance.javaClass
            val resolvedGetTasks = findMethodSafe(
                atmClass,
                "getTasks",
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )?.also { getTasksArity = 4 }
                ?: findMethodSafe(
                    atmClass,
                    "getTasks",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType
                )?.also { getTasksArity = 3 }
                ?: findMethodSafe(
                    atmClass,
                    "getTasks",
                    Int::class.javaPrimitiveType
                )?.also { getTasksArity = 1 }

            getTasksMethod = resolvedGetTasks
            resizeTaskMethod = findMethodSafe(
                atmClass,
                "resizeTask",
                Int::class.javaPrimitiveType,
                Rect::class.java,
                Int::class.javaPrimitiveType
            )
            startActivityFromRecentsMethod = findMethodSafe(
                atmClass,
                "startActivityFromRecents",
                Int::class.javaPrimitiveType,
                Bundle::class.java
            )
            removeTaskMethod = findMethodSafe(
                atmClass,
                "removeTask",
                Int::class.javaPrimitiveType
            )
            moveTaskToBackMethod = findMethodSafe(
                atmClass,
                "moveTaskToBack",
                Int::class.javaPrimitiveType
            )?.also { moveTaskToBackArity = 1 }
                ?: findMethodSafe(
                    atmClass,
                    "moveTaskToBack",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType
                )?.also { moveTaskToBackArity = 2 }
            setFocusedTaskMethod = findMethodSafe(
                atmClass,
                "setFocusedTask",
                Int::class.javaPrimitiveType
            )
            legacySetTaskWindowingModeMethod = findMethodSafe(
                atmClass,
                "setTaskWindowingMode",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType
            )
            setLaunchWindowingModeMethod = findMethodSafe(
                ActivityOptions::class.java,
                "setLaunchWindowingMode",
                Int::class.javaPrimitiveType
            )

            atmInstance = instance
            return instance
        }
    }

    private fun ensureInputManager(): Any? {
        inputManagerInstance?.let { return it }
        synchronized(reflectionLock) {
            inputManagerInstance?.let { return it }

            val candidates = listOf(
                "android.hardware.input.InputManager",
                "android.hardware.input.InputManagerGlobal"
            )
            var resolvedInstance: Any? = null
            var resolvedInject: Method? = null
            var resolvedPointerIcon: Method? = null

            for (className in candidates) {
                val instance = runCatching {
                    val clazz = Class.forName(className)
                    clazz.getMethod("getInstance").invoke(null)
                }.getOrNull() ?: continue

                val inject = findMethodSafe(
                    instance.javaClass,
                    "injectInputEvent",
                    InputEvent::class.java,
                    Int::class.javaPrimitiveType
                )
                val pointerIcon = findMethodSafe(
                    instance.javaClass,
                    "setPointerIconType",
                    Int::class.javaPrimitiveType
                )

                if (resolvedInstance == null || (resolvedInject == null && inject != null)) {
                    resolvedInstance = instance
                    resolvedInject = inject
                }
                if (resolvedPointerIcon == null && pointerIcon != null) {
                    resolvedPointerIcon = pointerIcon
                }
                if (resolvedInject != null && resolvedPointerIcon != null) {
                    break
                }
            }

            if (resolvedInstance == null) {
                Log.e(TAG, "Unable to obtain InputManager or InputManagerGlobal instance")
                return null
            }

            injectInputEventMethod = resolvedInject
            setPointerIconTypeMethod = resolvedPointerIcon
            setDisplayIdMethod = findMethodSafe(
                InputEvent::class.java,
                "setDisplayId",
                Int::class.javaPrimitiveType
            )
            setActionButtonMethod = findMethodSafe(
                MotionEvent::class.java,
                "setActionButton",
                Int::class.javaPrimitiveType
            )

            inputManagerInstance = resolvedInstance
            return resolvedInstance
        }
    }

    private fun extractWindowConfiguration(config: Configuration): Any? {
        return runCatching {
            config.javaClass.getMethod("getWindowConfiguration").invoke(config)
        }.getOrNull() ?: readFieldValue(config, "windowConfiguration")
    }

    private fun readFieldValue(target: Any, name: String): Any? =
        findField(target.javaClass, name)?.let { field ->
            runCatching { field.get(target) }.getOrNull()
        }

    private fun readIntField(target: Any, name: String): Int? =
        findField(target.javaClass, name)?.let { field ->
            runCatching { field.getInt(target) }.getOrNull()
        }

    private fun readBooleanField(target: Any, name: String): Boolean? =
        findField(target.javaClass, name)?.let { field ->
            runCatching { field.getBoolean(target) }.getOrNull()
        }

    private fun invokeIntMethod(target: Any, name: String): Int? =
        runCatching {
            target.javaClass.getMethod(name).invoke(target) as? Int
        }.getOrNull()

    private fun invokeRectMethod(target: Any, name: String): Rect? =
        runCatching {
            target.javaClass.getMethod(name).invoke(target) as? Rect
        }.getOrNull()

    private fun findField(clazz: Class<*>, name: String): Field? {
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            val target = current
            val found = runCatching {
                target.getDeclaredField(name).apply { isAccessible = true }
            }.getOrNull()
            if (found != null) return found
            current = target.superclass
        }
        return null
    }

    private fun findMethodSafe(
        clazz: Class<*>,
        name: String,
        vararg paramTypes: Class<*>?
    ): Method? {
        val types = Array<Class<*>>(paramTypes.size) { idx ->
            paramTypes[idx] ?: return null
        }
        return runCatching {
            clazz.getMethod(name, *types)
        }.getOrNull()
    }

    private fun runCommand(args: Array<String>): Int =
        runCatching {
            val process = ProcessBuilder(*args)
                .redirectErrorStream(true)
                .start()
            process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()
        }.onFailure { err ->
            Log.w(TAG, "Command failed: ${args.joinToString(" ")}", err)
        }.getOrDefault(-1)

    private fun runCommandWithOutput(args: Array<String>): String? =
        runCatching {
            val process = ProcessBuilder(*args)
                .redirectErrorStream(true)
                .start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            process.waitFor()
            output
        }.onFailure { err ->
            Log.w(TAG, "Command output failed: ${args.joinToString(" ")}", err)
        }.getOrNull()

    private data class TaskSnapshot(
        val taskId: Int,
        val bounds: Rect,
        val windowingMode: Int,
        val activityType: Int,
        val isVisible: Boolean,
        val packageName: String?
    ) {
        val isHomeOrRecents: Boolean
            get() = activityType == ACTIVITY_TYPE_HOME || activityType == ACTIVITY_TYPE_RECENTS
    }

    private companion object {
        const val TAG = "DroidDesktopShellSvc"
        const val MAX_TASKS = 32
        const val TASK_RECORD_STRIDE = 6
        const val INVALID_DISPLAY = -1
        const val WINDOWING_MODE_FREEFORM = 5
        const val ACTIVITY_TYPE_HOME = 2
        const val ACTIVITY_TYPE_RECENTS = 3
        const val RESIZE_MODE_FORCED = 2
        const val INJECT_INPUT_EVENT_MODE_ASYNC = 0
        const val CLICK_HOLD_MS = 10L
        const val LAUNCH_RESIZE_ATTEMPTS = 5
        const val LAUNCH_RESIZE_POLL_MS = 40L
    }
}
