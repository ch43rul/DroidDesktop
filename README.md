# DroidDesktop

> Native Android 13+ Windows-style desktop-mode launcher powered by a real-world physical **Liquid Glass** AGSL optics engine — **no Linux environment, no Rust/JNI, 100% pure Kotlin + Jetpack Compose + AGSL**.
>
> *Launcher CyberDesktop Liquid Glass untuk Android 13+ — tanpa root, tanpa Linux, murni Kotlin + Jetpack Compose + AGSL.*

[![Android](https://img.shields.io/badge/Android-13%2B%20(API%2033--35)-5CF2B8?style=flat-square&logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7AA7FF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/Jetpack%20Compose-BOM%202024.12.01-72E8FF?style=flat-square&logo=jetpackcompose&logoColor=white)](https://developer.android.com/compose)
[![AGSL](https://img.shields.io/badge/Shaders-AGSL%20RuntimeShader-A78BFA?style=flat-square)](https://developer.android.com/develop/ui/views/graphics/agsl)
[![Root](https://img.shields.io/badge/Root-Not%20Required%20(Shizuku)-FFCA6B?style=flat-square)](https://shizuku.rikka.app)

---

## Overview & Vision

DroidDesktop turns any Android 13+ phone or tablet (`minSdk = 33`, `compileSdk = 35`, `targetSdk = 35`, Java 21) into a responsive, no-root desktop environment using native Android freeform windows rather than emulating a separate OS.

- **Zero Linux / Zero VNC / Zero JNI:** All window management, input physics, keyboard handling, and optical glass shaders run natively on Android Runtime (ART) and Skia/AGSL GPU pipelines.
- **Physical Liquid Glass Optics:** UI chrome, titlebars, menus, the floating taskbar, and the on-demand 100% keyboard refract underlying content via Snell's law SDF lenses, chromatic dispersion, Schlick Fresnel rims reacting to both cursor position and gyroscope/gravity tilt, and a curved Bezier Genie warp.
- **Built for Real Devices:** Designed around non-root APIs (Shizuku UID 2000 IPC, Accessibility Touch Interaction Controller, `InputMethodService`, `SYSTEM_ALERT_WINDOW`, and `specialUse` Foreground Service) with graceful fallbacks when optional privileges are offline.

> [!NOTE]
> DroidDesktop is currently at `0.1.0-alpha`. Core UI prompts and system service descriptions in the app include concise Indonesian phrasing (*Bahasa Indonesia*) alongside familiar English desktop labels.

---

## Key Features

### Auto-Tiling Window Manager (1→6 Windows)
- [x] **Up to 6 simultaneous visible windows** with automatic **7th-app LRU auto-minimize** (the oldest `lastFocusedMs` window minimizes gracefully while keeping state intact, never exceeding 6 visible slots).
- [x] **3 selectable layout modes:** `ADAPTIVE_MASTER_STACK` (*Adaptive Grid*), `EQUAL_COLUMNS` (*Columns*), and `FREEFORM` (cascaded & clamped within the usable area).
- [x] **Auto-Rotate adaptation:** Recomputes all visible tile slots, titlebar rectangles, and taskbar geometry immediately on Landscape ↔ Portrait configuration changes.
- [x] **Zero chrome occlusion:** Every `TileSlot` strictly reserves `titlebarHeightPx` above `appContentRect` (`titlebarRect.bottom == appContentRect.top`) and stays strictly above the floating taskbar.

| Visible Windows | `ADAPTIVE_MASTER_STACK` (Landscape) | `ADAPTIVE_MASTER_STACK` (Portrait) | `EQUAL_COLUMNS` |
| :---: | :--- | :--- | :--- |
| **1** | Full usable area | Full usable area | Full usable area |
| **2** | Horizontal 50 \| 50 split | Vertical 50 / 50 split | 2 equal columns (L) / rows (P) |
| **3** | Master left 50% + 2 stacked right | Master top 50% + 2 columns bottom | 3 equal columns (L) / rows (P) |
| **4** | 2×2 equal grid | 2×2 equal grid | 4 equal columns (L) / rows (P) |
| **5** | Top row 3 + bottom row 2 | Rows 2 + 2 + 1 | 5 equal columns (L) / rows (P) |
| **6** | 3×2 equal grid | 2×3 equal grid | 6 equal columns (L) / rows (P) |

*Maximizing any window temporarily overrides the layout to occupy the full usable desktop area.*

### Fixed-Pool Custom Liquid Glass Titlebars
- [x] **Reusable max-6 overlay pool** (`WindowChromeOverlayManager`) hosting Liquid Glass titlebars (~`32dp` height) with `FLAG_BLUR_BEHIND` (`blurBehindRadius = 24px`).
- [x] **Window controls:** App icon (or monogram fallback), title label, active luminous focus border, drag grip dots, **Minimize (`─`)**, **Maximize/Restore (`□`/`❐`)**, and **Close (`✕`)**.
- [x] **Drag-to-swap tiles:** Drag a titlebar onto another slot to swap positions with a live swap-preview highlight, or reposition windows freely in `FREEFORM` mode.

### Invisible Fullscreen XFCE Trackpad
Zero visual trackpad clutter — the entire screen acts as a precision relative pointer surface with libinput/XFCE-style nonlinear sigmoid acceleration and sub-pixel remainder preservation. Switch instantly between **Trackpad XFCE ↔ Sentuh Langsung (Direct Touch)** from the Control Panel.

| Gesture | Timing / Zone | Resulting Action | Cursor Feedback |
| :--- | :--- | :--- | :--- |
| **1-finger move** | Distance > `tapSlopPx` | Smooth relative cursor motion (sigmoid accel + sub-pixel remainder) | `ARROW` / `HAND_POINTER` / `TEXT_IBEAM` |
| **Single tap** | Quick down + up | Primary click (**LMB**) at cursor position | Click ripple burst |
| **Stationary hold** | `180ms`–`499ms` ring, fires at **`500ms`** | Secondary click (**RMB**) / context menu | Animated Liquid Glass radial progress ring |
| **Right-edge drag** | Invisible right-edge strip (default `32dp`) | Vertical scroll (`ACTION_SCROLL` / fallback swipe) **without moving cursor** | `SCROLL_BADGE` |
| **Tap + tap-hold-drag** | 2nd touch within `250ms` (promotes at `120ms` or micro-slop) | Drag & Drop (`DragStart` → `DragMove` → `DragEnd`) | `HAND_GRAB` (or `FREE_TRANSFORM` on handles) |
| **Quick double tap** | 2nd quick tap within `250ms` | Primary click (**LMB**) | Click ripple burst |
| **Touch inside OSK** | Inside floating keyboard `PixelRect` | Instant `DelegateDirectTouch` native multi-touch passthrough | Keyboard keycap ripple |

### Null IME + On-Demand Full 100% Liquid Glass Keyboard
- [x] **No auto-popup system keyboard:** `DroidDesktopNullImeService` overrides `onEvaluateInputViewShown()`, `onShowInputRequested()`, and `onEvaluateFullscreenMode()` to return `false` and zeroes IME insets, while routing text cleanly via `ActiveInputConnectionBridge` (`WeakReference<InputConnection>`).
- [x] **Opened strictly on demand:** Only the Control Panel toggle (*Virtual Keyboard*) launches the movable, floating Liquid Glass keyboard (`FloatingFullKeyboardOverlay`).
- [x] **Full 100% ANSI + Multimedia layout:**
  - **Function & Multimedia Row:** `Esc`, `F1`–`F12`, `PrtSc`, `ScrLk`, `Pause`, plus **8 dedicated Multimedia keys** (`Mute`, `Vol-`, `Vol+`, `Prev`, `Play/Pause`, `Next`, `Bright-`, `Bright+`).
  - **Main Block:** Full 5-row ANSI 100% (`~`, `1`–`0`, `-`, `=`, `Bksp`, `Tab`, `Q`–`P`, `Caps`, `A`–`L`, `Enter`, `LShift`/`RShift`, `LCtrl`, `Win`, `LAlt`, `Space`, `RAlt`, `Menu`, `RCtrl`).
  - **Navigation Cluster:** `Ins`, `Home`, `PgUp`, `Del`, `End`, `PgDn`, and inverted-T arrows (`↑`, `←`, `↓`, `→`).
  - **Full Numpad:** `Num`, `/`, `*`, `-`, `+`, `Enter`, `0`–`9`, `.` with working `NumLock` alternate navigation keycodes.
- [x] **Direct-touch ergonomics:** Draggable title bar, `Compact` / `Standard` / `Wide` scale presets, active modifier pills, multi-touch chorded/one-shot modifiers, and `420ms` / `55ms` hold-to-repeat.

### Real-World Physical Liquid Glass Engine
Pure **AGSL (SkSL)** `RuntimeShader` pipeline (`LiquidGlassShaders.kt`) with zero GLSL incompatibilities:

| Preset | Dispersion Bands | Target FPS | Blur Radius | IOR | Notes |
| :--- | :---: | :---: | :---: | :---: | :--- |
| **`Ultra`** | **7-band spectral** (R/O/Y/G/C/B/P) | `120 FPS` | `26px` | `1.52` | Full Snell lens refraction + Beer-Lambert tint + prism rim |
| **`Balanced`** *(default)* | **3-band RGB** | `60 FPS` | `18px` | `1.50` | Fast SDF Snell curvature + 3-channel dispersion |
| **`Eco`** | `0` (fast frost) | `30 FPS` | `10px` | `1.45` | Automatically forced by `MemoryGuard` under RAM pressure |

- [x] **Schlick Fresnel + Dual Specular:** Rim reflections respond live to both device tilt (`TYPE_GRAVITY` with `TYPE_ACCELEROMETER` fallback) and cursor proximity spotlight.
- [x] **Liquid Press Ripple:** Damped elastic radial capillary wave radiating from press points.
- [x] **AGSL Genie Effect (`360ms`):** Non-linear S-Bezier funnel warp (`GENIE_WARP_AGSL`) + caustic edge glow animating apps directly to/from their live taskbar icon center coordinates.
- [x] **Interactive Liquid Mesh Live Wallpaper:** Domain-warped 3-octave fluid ribbons and caustics reacting to cursor, tilt, and time — **completely paused (0% GPU/CPU)** whenever desktop visibility is occluded by windows. Also supports `Gallery` (downsampled `inSampleSize` decode off main thread) and `System` wallpaper modes.

### Floating 95%-Width Rounded Taskbar
- [x] **Proportions:** Centered horizontally at **95% display width** (leaving **2.5% empty margin** on both left and right sides), floating `8dp` above the bottom edge with **`24dp` rounded capsule ends** and API 31+ cross-window blur.
- [x] **Classic Left-Aligned Layout:** Start Menu button → Layout Switcher chip (`Adaptive Grid` / `Columns` / `Freeform`) → horizontally scrollable Pinned & Running app icons (glowing active capsule, cyan indicator pill, minimized dot, right-click context menu).
- [x] **System Tray (Right):** Shizuku/Fallback status dot, Trackpad/Direct-Touch indicator, Wi-Fi, Battery %, live RAM MB/pressure badge → Control Panel → Clock & Date (`HH:mm` / `dd MMM`) → Show Desktop sliver.
- [x] **Popup Host:** Start Menu, Control Panel, and right-click Context Menu float cleanly above both the desktop canvas and tiled third-party apps.

### 6 Anti-Force-Close & Memory Guardrails
1. **Zero-Allocation Shader Cache + Wallpaper Auto-Pause:** `LiquidGlassShaderEngine` compiles each `RuntimeShader` once into a `ConcurrentHashMap` and updates only float uniforms per frame; `LiquidMeshWallpaper` exits its frame loop completely when occluded.
2. **Bounded 16 MB Icon `LruCache` + `onTrimMemory()` Eco Downgrade:** `InstalledAppsRepository` stores downsampled `96×96` icons capped at 16 MB (`sizeOf = bitmap.byteCount`). On `TRIM_MEMORY_RUNNING_LOW` or worse, `MemoryGuard` downgrades rendering to `Eco`, trims the icon cache to 4 MB, and clears cached shaders.
3. **`specialUse` Foreground Service Protection:** `DesktopOverlayForegroundService` (`foregroundServiceType="specialUse"`) keeps taskbar, cursor, titlebars, and listeners alive against background process kills.
4. **Fixed Max-6 Titlebar Overlay Pool:** `WindowChromeOverlayManager` pre-bounds and reuses at most 6 `OverlayLifecycleOwner` + `ComposeView` slots — zero unbounded view creation or window token leaks.
5. **Shizuku UID 2000 Isolation + Single-Thread Sequential Executor:** Privileged shell/window/input operations run inside `DroidDesktopShellService` (calling `System.exit(0)` on `destroy()` to prevent orphan processes), while `ShizukuBridge` serializes all Binder IPC onto one dedicated `ExecutorService` thread to prevent main-thread ANRs and preserve `DOWN → MOVE → UP` event order.
6. **Android 13–17 Safe Reflection:** Reads `task.configuration.windowConfiguration.getBounds()` / `getWindowingMode()` (avoiding removed `TaskInfo.bounds`), prioritizes `startActivityFromRecents` + `ActivityOptions.setLaunchWindowingMode`, initializes `HiddenApiBypass` on startup, and wraps `WindowManager` layout calls in `runCatching`.

---

## Architecture

```mermaid
flowchart TD
    subgraph UI["Desktop & Overlay Layer (UI Process)"]
        Activity["DesktopActivity (CATEGORY_HOME)"]
        FGS["DesktopOverlayForegroundService (specialUse)"]
        Container["AppContainer (DI & Wiring)"]
        Canvas["DesktopCanvas & Popups (Start / Control / Context)"]
        Taskbar["FloatingTaskbarOverlay (95% Width, 24dp Pill)"]
        Chrome["WindowChromeOverlayManager (Fixed Pool: Max 6)"]
        Genie["GenieEffectOverlay (360ms S-Bezier Funnel)"]
        Cursor["LiquidCursorOverlay (Vector + Hold Ring)"]
        OSK["FloatingFullKeyboardOverlay (Full 100% + Media)"]
    end

    subgraph Core["State, Optics & Memory Guardrails"]
        Settings["SettingsStore (DataStore Preferences)"]
        Apps["InstalledAppsRepository (16MB LruCache)"]
        Mem["MemoryGuard (onTrimMemory -> Eco)"]
        Tilt["SensorTiltTracker (Gravity / Accel)"]
        Shaders["LiquidGlassShaderEngine (AGSL RuntimeShader Cache)"]
        Wallpaper["LiquidMeshWallpaper (Auto-Pause When Occluded)"]
    end

    subgraph InputIME["Input & Silent IME Pipeline"]
        A11y["DroidDesktopAccessibilityService (TouchInteractionController)"]
        Trackpad["XfceTrackpadEngine + XfcePointerPhysics"]
        HitTest["OverlayHitTestRegistry (Z-Layered Hit Targets)"]
        InputBridge["InputInjectionBridge"]
        NullIME["DroidDesktopNullImeService (Zero Soft-Popup)"]
        ICBridge["ActiveInputConnectionBridge"]
    end

    subgraph Tiling["Pure-Kotlin Tiling Solver"]
        Coord["AutoTilingCoordinator"]
        Solver["TilingLayoutEngine (1-6 Windows, LRU Evict)"]
    end

    subgraph IPC["Shizuku UID 2000 Process (No Root)"]
        SBridge["ShizukuBridge (Single-Thread Executor)"]
        ShellSvc["DroidDesktopShellService (AIDL)"]
        System["IActivityTaskManager / InputManager / Settings"]
    end

    Activity --> Container
    FGS --> Container
    Container --> Settings
    Container --> Apps
    Container --> Mem
    Container --> Tilt
    Container --> Shaders
    Container --> Coord
    Container --> InputBridge
    Container --> SBridge

    Canvas --> Wallpaper
    Shaders --> Wallpaper
    Shaders --> Taskbar
    Shaders --> Chrome
    Shaders --> Genie
    Tilt --> Shaders
    Mem --> Shaders

    Coord --> Solver
    Coord --> Chrome
    Coord --> Genie
    Coord --> SBridge

    A11y --> Trackpad
    Trackpad -->|"Inside OSK Bounds"| OSK
    Trackpad --> InputBridge
    InputBridge --> HitTest
    InputBridge --> Cursor
    InputBridge -->|"Primary"| SBridge
    InputBridge -.->|"Fallback: dispatchGesture"| A11y

    OSK -->|"Printable Text"| ICBridge
    ICBridge --> NullIME
    OSK -->|"Shortcuts / F1-F12 / Media"| SBridge

    SBridge -->|"One-Way Ordered IPC"| ShellSvc
    ShellSvc --> System
```

---

## No-Root Setup Guide (Android 13+)

Install the APK and follow the built-in 5-step **Setup Wizard** (accessible anytime from the Start Menu or Control Panel):

1. **Overlay Permission (`SYSTEM_ALERT_WINDOW`)** — *Izin Overlay*
   Allow *Display over other apps* so the floating 95% taskbar, titlebars, Genie funnel, cursor, and on-demand 100% keyboard can float above third-party apps.
2. **Accessibility Service** — *DroidDesktop Input & Tiling Engine*
   Enable DroidDesktop in *Settings → Accessibility*. On Android 13–15+ sideloaded APKs, open *App Info → ⋮ → Allow restricted settings* first if the toggle is grayed out. This powers the invisible fullscreen XFCE trackpad, foreground app detection, and gesture fallbacks.
3. **Shizuku (via Wireless Debugging)** — *Recommended for Full Windowing*
   - Install **Shizuku** (`moe.shizuku.privileged.api`) and start it via *Developer Options → Wireless Debugging* (no PC or root required after Android 11+).
   - Tap **Connect Shizuku** in the Setup Wizard or Control Panel and grant permission.
   - Tap **Enable Freeform** to apply `enable_freeform_support=1`, `force_resizable_activities=1`, and `enable_non_resizable_multi_window=1` via Shizuku UID 2000.
4. **Built-in Silent Keyboard (Null IME)** — *DroidDesktop Silent Keyboard*
   Enable and select `DroidDesktop Silent Keyboard` in *Settings → System → Keyboard* (or activate it in one tap via Shizuku) so Android never pops a mobile keyboard unexpectedly. Restore your previous IME anytime from the Control Panel.
5. **Default Home Launcher** — *Jadikan Home Launcher Default*
   Set **DroidDesktop** as your default Home app in *Settings → Apps → Default apps → Home app*.

> [!TIP]
> Granting *Modify system settings* (`WRITE_SETTINGS`) is optional and only needed if you want the Control Panel's **Screen Brightness** slider to control hardware brightness directly.

---

## Build & Test

### Prerequisites
- **JDK 21** (Temurin / OpenJDK 21)
- **Android SDK 35** (`compileSdk = 35`, `buildToolsVersion = "35.0.0"`, `minSdk = 33`)
- Gradle Wrapper included (`gradle-8.9`, AGP `8.7.3`)

### Local Commands

```bash
# Run pure JVM unit tests (layout solver, XFCE trackpad, keyboard layout, glass math)
./gradlew testDebugUnitTest --stacktrace

# Assemble the installable Debug APK
./gradlew assembleDebug --stacktrace
```

Debug APK output path:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Install onto a connected Android 13+ device over ADB:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### GitHub Actions CI & Releases
- Every push and pull request to `main` runs [`.github/workflows/android-ci.yml`](.github/workflows/android-ci.yml) on `ubuntu-latest` with JDK 21:
  1. `./gradlew testDebugUnitTest --stacktrace`
  2. `./gradlew assembleDebug --stacktrace`
  3. Uploads **`DroidDesktop-debug-apk`** (`app/build/outputs/apk/debug/app-debug.apk`, retained for **30 days**).
- To publish a downloadable build on **GitHub Releases**, attach a compiled APK (or signed release APK built with `./gradlew assembleRelease`) to a version tag such as `v0.1.0-alpha`.

---

## Repository Structure

```text
DroidDesktop/
├── .github/workflows/
│   └── android-ci.yml                  # JDK 21 CI: unit tests, assembleDebug, artifact upload
├── gradle/
│   ├── libs.versions.toml              # Centralized version catalog (AGP 8.7.3, Kotlin 2.0.21, Compose BOM)
│   └── wrapper/
├── build.gradle.kts / settings.gradle.kts
└── app/
    ├── build.gradle.kts                # minSdk 33, compileSdk 35, targetSdk 35, Java 21, AIDL + Compose
    ├── proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml     # HOME activity, A11y, Null IME, specialUse FGS, Shizuku provider
        │   ├── aidl/com/droiddesktop/launcher/shizuku/
        │   │   └── IDroidDesktopShellService.aidl
        │   ├── res/
        │   │   ├── drawable/           # Adaptive launcher icon foreground/background
        │   │   ├── mipmap-anydpi-v33/  # Adaptive launcher icons
        │   │   ├── values/             # strings.xml (ID/EN), themes.xml
        │   │   └── xml/                # accessibility_service_config.xml, null_ime_method.xml
        │   └── java/com/droiddesktop/launcher/
        │       ├── DroidDesktopApp.kt                  # HiddenApiBypass + onTrimMemory() coordinator
        │       ├── core/
        │       │   ├── AppContainer.kt                 # Manual DI wiring all modules & overlays
        │       │   ├── AppInfo.kt                      # Launchable app metadata model
        │       │   ├── InstalledAppsRepository.kt      # LauncherApps loader + 16MB icon LruCache
        │       │   ├── MemoryGuard.kt                  # RAM monitor + automatic Eco tier downgrade
        │       │   ├── SensorTiltTracker.kt            # Gravity/accelerometer smoothed tilt feed
        │       │   └── SettingsStore.kt                # DataStore Preferences state persistence
        │       ├── shizuku/
        │       │   ├── DroidDesktopShellService.kt     # UID 2000 AIDL service (Android 13–17 safe)
        │       │   └── ShizukuBridge.kt                # Backoff binding + single-thread sequential executor
        │       ├── shader/
        │       │   ├── LiquidGlassConfig.kt            # Presets, optical params & pure Kotlin glass/Genie math
        │       │   ├── LiquidGlassShaders.kt           # AGSL/SkSL sources (7/3-band, Fresnel, ripple, Genie, mesh)
        │       │   ├── LiquidGlassShaderEngine.kt      # Zero-allocation RuntimeShader singleton cache
        │       │   ├── LiquidGlassModifier.kt          # Modifier.liquidGlass() + cross-window blur helper
        │       │   ├── GenieEffectOverlay.kt           # 360ms curved Bezier Genie funnel overlay
        │       │   └── LiquidMeshWallpaper.kt          # Interactive fluid wallpaper (auto-paused when occluded)
        │       ├── tiling/
        │       │   ├── WindowModels.kt                 # TilingLayoutMode, PixelRect, TileSlot, ManagedWindow
        │       │   ├── TilingLayoutEngine.kt           # Pure Kotlin 1–6 slot solver + LRU eviction
        │       │   ├── AutoTilingCoordinator.kt        # Thread-safe window lifecycle & swap orchestrator
        │       │   └── WindowChromeOverlayManager.kt   # Fixed 6-slot reusable Liquid Glass titlebar pool
        │       ├── input/
        │       │   ├── CursorModels.kt                 # CursorShape, HoverContext, CursorUiState, TrackpadAction
        │       │   ├── XfcePointerPhysics.kt           # Sigmoid acceleration + sub-pixel remainder
        │       │   ├── XfceTrackpadEngine.kt           # Pure Kotlin invisible fullscreen trackpad FSM
        │       │   ├── OverlayHitTestRegistry.kt       # Z-layered chrome hit-test routing
        │       │   ├── InputInjectionBridge.kt         # Chrome-first routing -> Shizuku / A11y fallback
        │       │   ├── LiquidCursorOverlay.kt          # Vector glass cursor + 0.5s hold ring + ripple
        │       │   └── DroidDesktopAccessibilityService.kt # TouchInteractionController + gesture fallback
        │       ├── ime/
        │       │   ├── ActiveInputConnectionBridge.kt  # Thread-safe WeakReference<InputConnection> bridge
        │       │   ├── DroidDesktopNullImeService.kt   # Zero-popup InputMethodService
        │       │   ├── FullKeyboardLayoutModel.kt      # Pure Kotlin 100% ANSI + F1–F12 + 8 media + Numpad
        │       │   └── FloatingFullKeyboardOverlay.kt  # Movable direct-touch Liquid Glass OSK overlay
        │       └── ui/
        │           ├── theme/DroidDesktopTheme.kt      # GlassPalette colors & typography
        │           ├── OverlayLifecycleOwner.kt        # Shared Lifecycle/SavedState host for Compose overlays
        │           ├── DesktopOverlayForegroundService.kt # specialUse FGS protecting live overlays
        │           ├── FloatingTaskbarOverlay.kt       # 95%-width 24dp pill taskbar + popup host
        │           ├── StartMenuOverlay.kt             # Pinned apps, A–Z drawer & live search
        │           ├── ControlPanelOverlay.kt          # OSK, Trackpad toggle, Glass preset, Shizuku, sliders
        │           ├── DesktopContextMenu.kt           # Clamped Liquid Glass right-click menu
        │           ├── SetupWizardDialog.kt            # 5-step guided no-root setup
        │           ├── DesktopCanvas.kt                # Wallpaper, draggable desktop icons & ambient clock
        │           └── DesktopActivity.kt              # Edge-to-edge HOME entry & Auto-Rotate handler
        └── test/java/com/droiddesktop/launcher/
            ├── ime/FullKeyboardLayoutTest.kt           # Layout completeness, modifiers, NumLock tests
            ├── input/XfceTrackpadEngineTest.kt         # Physics, tap/hold/scroll/drag/delegate/hit-test
            ├── shader/LiquidGlassMathTest.kt           # Presets, Fresnel, tilt clamp, Genie curve tests
            └── tiling/TilingLayoutEngineTest.kt        # 1–6 slot solver (L/P), FREEFORM & LRU eviction
```

---

## Honest Non-Root Limitations

Because DroidDesktop intentionally works **without root**, Android's security model introduces real platform trade-offs:

- **Shizuku restarts after reboot:** On non-root devices, Wireless Debugging stops after a reboot, so you must restart Shizuku to restore privileged task resizing, freeform launches, and `InputManager` mouse/scroll/key injection. Until reconnected, DroidDesktop stays usable via Accessibility gesture fallbacks and `ActivityOptions.setLaunchBounds`.
- **OEM freeform differences:** Stock AOSP/Pixel, Samsung One UI, Xiaomi HyperOS, ColorOS, and Vivo FunTouch handle freeform task bounds, minimum window sizes, caption bars, and non-resizable apps differently. Some OEMs may ignore or clamp requested tile coordinates or enforce their own top window chrome.
- **RAM limits for 3rd-party apps:** Keeping 4–6 heavy Android apps visibly alive at once is constrained by device RAM and the OEM's Low Memory Killer (LMK). DroidDesktop minimizes its own footprint (`MemoryGuard` auto-downgrades glass shaders to `Eco` and trims icon caches), but it cannot stop Android from killing third-party background processes on low-RAM hardware.
- **Android 13–15+ Restricted Settings:** Sideloaded APKs require manually enabling *Allow restricted settings* in App Info before Android lets you enable Accessibility Services.
- **Cross-window blur & GPU variance:** `FLAG_BLUR_BEHIND` and `RuntimeShader` performance depend on device GPU drivers and OEM window-blur toggles; weaker GPUs should use `Balanced` or `Eco`.
