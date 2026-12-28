# DroidDesktop

> Native Android 13+ Windows-style desktop-mode launcher powered by a real-world physical **Liquid Glass** AGSL optics engine, **built-in Wireless Debugging ADB daemon (UID 2000)**, and **CanvaLite-class pointer physics** — **zero Shizuku, zero Accessibility Service, zero Restricted Settings, zero Linux/JNI**.
>
> *Launcher desktop Liquid Glass untuk Android 13+ — 100% legal tanpa root, tanpa Shizuku, tanpa Aksesibilitas, dan bebas blokir Setelan Terbatas.*

[![Android](https://img.shields.io/badge/Android-13%2B%20(API%2033--35)-5CF2B8?style=flat-square&logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7AA7FF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/Jetpack%20Compose-BOM%202024.12.01-72E8FF?style=flat-square&logo=jetpackcompose&logoColor=white)](https://developer.android.com/compose)
[![AGSL](https://img.shields.io/badge/Shaders-AGSL%20RuntimeShader-A78BFA?style=flat-square)](https://developer.android.com/develop/ui/views/graphics/agsl)
[![No Root](https://img.shields.io/badge/Zero%20Shizuku-Built--in%20Wireless%20ADB-FFCA6B?style=flat-square)](https://developer.android.com/tools/adb)

---

## What's New in `v0.2.0-alpha`

- **Zero Shizuku & Zero Accessibility Service:** Eliminates external `Shizuku` installation and `AccessibilityService` entirely — sideloaded APKs are **never blocked by Android Restricted Settings**.
- **Built-in Wireless Debugging ADB + Local UID 2000 Daemon:** Discovers pairing/connect endpoints via mDNS (`WirelessAdbDiscovery`), displays a floating 6-digit pairing card (`FloatingPairingOverlay`) and notification (`AdbPairingNotificationHelper`), pairs using `libadb-android` + Conscrypt TLS, and bootstraps a local UID 2000 shell daemon authenticated over `127.0.0.1` with a random 256-bit hex token (`LocalShellDaemonBridge`).
- **CanvaLite-Grade Trackpad & OTG Mouse Handling:** Adds 2-finger tap (right click), 2-finger slide (scroll), 3-finger tap (Control Panel), quick double-tap (`DoubleClick`), tap-and-a-half drag, right-edge scroll strip, and automatic OTG hardware mouse detection (`OtgDeviceMonitor`) that cleanly yields touch capture and displays an OTG badge.
- **4 Real-Device Bug Fixes:**
  1. **Cursor Always on Top:** `AppContainer.bringCursorToFront()` re-elevates `LiquidCursorOverlay` whenever the taskbar, popups, freeform titlebars, virtual keyboard, Genie animation, or pairing card appear.
  2. **Zero Setup Wizard ↔ Taskbar Overlap:** Opening the 3-step Setup Wizard automatically hides the floating taskbar and suppresses window chrome, while a sticky bottom CTA button stays pinned outside the scroll container.
  3. **Live Orientation Rotation Inside 3rd-Party Apps:** `DesktopOverlayForegroundService` registers a `DisplayManager.DisplayListener` and overrides `onConfigurationChanged()` so Portrait ↔ Landscape resizing updates the taskbar, popup host, trackpad, and tiling bounds even while inside Chrome or other apps.
  4. **Strict Freeform-Only Titlebars:** `WindowChromeOverlayManager` observes `AutoTilingCoordinator.chromeEligibleSlots` (instead of raw `activeSlots`), guaranteeing **zero fake titlebars** over fullscreen Android apps.

---

## Overview & Vision

DroidDesktop turns any Android 13+ phone or tablet (`minSdk = 33`, `compileSdk = 35`, `targetSdk = 35`, Java 21) into a responsive, no-root desktop environment using native Android freeform windows rather than emulating a separate OS.

- **Zero Linux / Zero VNC / Zero JNI:** Window management, pointer physics, keyboard handling, TLS ADB pairing, and optical glass shaders run natively on Android Runtime (ART) and Skia/AGSL GPU pipelines.
- **Physical Liquid Glass Optics:** UI chrome, titlebars, menus, the floating taskbar, and the on-demand 100% keyboard refract underlying content via Snell's law SDF lenses, chromatic dispersion, Schlick Fresnel rims reacting to both cursor position and gyroscope/gravity tilt, and a curved Bezier Genie warp.
- **100% Self-Contained No-Root Stack:** Relies solely on `SYSTEM_ALERT_WINDOW`, built-in Wireless Debugging ADB loopback (`127.0.0.1`), `InputMethodService`, and a `specialUse` Foreground Service.

> [!NOTE]
> DroidDesktop is currently at `0.2.0-alpha`. Core UI prompts and system service descriptions include concise Indonesian phrasing (*Bahasa Indonesia*) alongside familiar English desktop labels.

---

## Key Features

### Auto-Tiling Window Manager (1→6 Windows)
- [x] **Up to 6 simultaneous visible windows** with automatic **7th-app LRU auto-minimize** (the oldest `lastFocusedMs` window minimizes gracefully while keeping state intact, never exceeding 6 visible slots).
- [x] **3 selectable layout modes:** `ADAPTIVE_MASTER_STACK` (*Adaptive Grid*), `EQUAL_COLUMNS` (*Columns*), and `FREEFORM` (cascaded & clamped within the usable area).
- [x] **Auto-Rotate adaptation:** Recomputes all visible tile slots, titlebar rectangles, popup dimensions, and taskbar geometry immediately on Landscape ↔ Portrait changes — both on the launcher and inside third-party apps via `DisplayListener` in `DesktopOverlayForegroundService`.
- [x] **Strict freeform chrome rule:** Titlebars are rendered exclusively for `chromeEligibleSlots` (actual freeform tasks managed with active UID 2000 daemon privilege), never overlaid onto fullscreen apps. Every eligible `TileSlot` reserves `titlebarHeightPx` strictly above `appContentRect` (`titlebarRect.bottom == appContentRect.top`).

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
- [x] **Reusable max-6 overlay pool** (`WindowChromeOverlayManager`) hosting Liquid Glass titlebars (~`36dp` height) with `FLAG_BLUR_BEHIND` (`blurBehindRadius = 24px`).
- [x] **Window controls:** App icon (or monogram fallback), title label, active luminous focus border, drag grip dots, **Minimize (`─`)**, **Maximize/Restore (`□`/`❐`)**, and **Close (`✕`)**.
- [x] **Drag-to-swap tiles:** Drag a titlebar onto another slot to swap positions with a live swap-preview highlight, or reposition windows freely in `FREEFORM` mode.

### CanvaLite Invisible Fullscreen Trackpad & OTG Mouse Support
Zero visual trackpad clutter — the overlay trackpad sits at the lowest `TYPE_APPLICATION_OVERLAY` layer while `LiquidCursorOverlay` stays strictly on top (`bringCursorToFront()`). Switch instantly between **Trackpad CanvaLite ↔ Sentuh Langsung (Direct Touch)** from the Control Panel. When a USB/Bluetooth hardware mouse connects, `OtgDeviceMonitor` auto-enables native OTG pass-through and displays an emerald **OTG** indicator on the taskbar and Control Panel.

| Gesture | Timing / Zone | Resulting Action | Cursor Feedback |
| :--- | :--- | :--- | :--- |
| **1-finger move** | Distance > `tapSlopPx` | Smooth relative cursor motion (sigmoid accel + sub-pixel remainder) | `ARROW` / `HAND_POINTER` / `TEXT_IBEAM` |
| **Single tap** | Quick down + up | Primary click (**LMB**) at cursor position | Click ripple burst |
| **Quick double tap** | 2nd tap within double-tap window | **Double click** (`TrackpadAction.DoubleClick`) | Click ripple burst |
| **Stationary hold** | Progress ring → fires at **`500ms`** | Secondary click (**RMB**) / context menu | Animated Liquid Glass radial ring |
| **2-finger tap** | Quick 2-finger down + up | Secondary click (**RMB**) / context menu | Click ripple burst |
| **2-finger slide** | Vertical / horizontal drag | Smooth scroll (`ACTION_SCROLL`) at cursor position | `SCROLL_BADGE` |
| **3-finger tap** | Quick 3-finger down + up | Toggle **Control Panel** (`ThreeFingerTap`) | Panel toggle |
| **Right-edge drag** | Invisible right-edge strip (default `32dp`) | Vertical scroll **without moving cursor** | `SCROLL_BADGE` |
| **Tap + tap-hold-drag** | 2nd touch held / moved | Drag & Drop (`DragStart` → `DragMove` → `DragEnd`) | `HAND_GRAB` / `FREE_TRANSFORM` |
| **Touch inside OSK** | Inside floating keyboard `PixelRect` | Instant direct-touch passthrough | Keyboard keycap ripple |
| **USB / BT Mouse (OTG)** | Hardware pointer connected | Native Android cursor & clicks (trackpad capture pauses) | Emerald **OTG** badge |

### Null IME + On-Demand Full 100% Liquid Glass Keyboard
- [x] **No auto-popup system keyboard:** `DroidDesktopNullImeService` suppresses automatic soft-keyboard popups and zeroes IME insets while routing text cleanly via `ActiveInputConnectionBridge`.
- [x] **Opened strictly on demand:** Only the Control Panel toggle (*Virtual Keyboard*) launches the movable, floating Liquid Glass keyboard (`FloatingFullKeyboardOverlay`).
- [x] **Full 100% ANSI + Multimedia layout:** `Esc`, `F1`–`F12`, `PrtSc`/`ScrLk`/`Pause`, 8 dedicated multimedia keys (`Mute`, `Vol-`, `Vol+`, `Prev`, `Play/Pause`, `Next`, `Bright-`, `Bright+`), full 5-row ANSI block, navigation cluster + inverted-T arrows, and full numpad with `NumLock`.
- [x] **Direct-touch ergonomics:** Draggable title bar, `Compact` / `Standard` / `Wide` scale presets, multi-touch chorded/one-shot modifiers, and `420ms` / `55ms` hold-to-repeat.

### Real-World Physical Liquid Glass Engine
Pure **AGSL (SkSL)** `RuntimeShader` pipeline (`LiquidGlassShaders.kt`):

| Preset | Dispersion Bands | Target FPS | Blur Radius | IOR | Notes |
| :--- | :---: | :---: | :---: | :---: | :--- |
| **`Ultra`** | **7-band spectral** | `120 FPS` | `26px` | `1.52` | Full Snell lens refraction + Beer-Lambert tint + prism rim |
| **`Balanced`** *(default)* | **3-band RGB** | `60 FPS` | `18px` | `1.50` | Fast SDF Snell curvature + 3-channel dispersion |
| **`Eco`** | `0` (fast frost) | `30 FPS` | `10px` | `1.45` | Automatically forced by `MemoryGuard` under RAM pressure |

- [x] **Schlick Fresnel + Dual Specular:** Rim reflections respond live to gravity/accelerometer tilt and cursor spotlight.
- [x] **AGSL Genie Effect (`360ms`):** Non-linear S-Bezier funnel warp (`GENIE_WARP_AGSL`) animating apps to/from their live taskbar icon center coordinates.
- [x] **Interactive Liquid Mesh Live Wallpaper:** Auto-pauses completely (0% GPU/CPU) whenever desktop visibility is occluded by windows. Also supports `Gallery` and `System` wallpaper modes.

### Floating 95%-Width Rounded Taskbar
- [x] **Proportions:** Centered horizontally at **95% display width** (2.5% margin left & right), floating `8dp` above the bottom edge with `24dp` rounded capsule ends and API 31+ cross-window blur.
- [x] **Left-aligned layout:** Start Menu button → Layout Switcher chip (`Adaptive Grid` / `Columns` / `Freeform`) → horizontally scrollable Pinned & Running app icons.
- [x] **System tray (Right):** Status dot (**Emerald** = Daemon UID 2000 active, **Cyan** = Developer Freeform ready, **Amber** = Pairing needed), subtle **OTG** USB icon when hardware mouse is connected, Trackpad/Touch icon, Wi-Fi, Battery %, live RAM MB badge → Control Panel → Clock & Date → Show Desktop sliver.
- [x] **Smart Setup Wizard hiding:** Automatically hides (`View.GONE`, `FLAG_NOT_TOUCHABLE`) while `SetupWizardDialog` is open and restores smoothly on dismissal.

---

## Architecture

```mermaid
flowchart TD
    subgraph UI["Desktop & Overlay Layer (UI Process)"]
        Activity["DesktopActivity (CATEGORY_HOME)"]
        FGS["DesktopOverlayForegroundService (specialUse + DisplayListener)"]
        Container["AppContainer (DI & Z-Order Orchestration)"]
        Canvas["DesktopCanvas & Popups (Start / Control / Context)"]
        Taskbar["FloatingTaskbarOverlay (95% Width, Auto-Hide for Wizard)"]
        Chrome["WindowChromeOverlayManager (Max 6, Freeform-Only)"]
        Genie["GenieEffectOverlay (360ms S-Bezier Funnel)"]
        Cursor["LiquidCursorOverlay (Always On Top)"]
        OSK["FloatingFullKeyboardOverlay (Full 100% + Media)"]
        PairUI["FloatingPairingOverlay + Pairing Notification"]
    end

    subgraph Core["State, Optics & Memory Guardrails"]
        Settings["SettingsStore (DataStore Preferences)"]
        Apps["InstalledAppsRepository (16MB LruCache)"]
        Mem["MemoryGuard (onTrimMemory -> Eco)"]
        Tilt["SensorTiltTracker (Gravity / Accel)"]
        Shaders["LiquidGlassShaderEngine (AGSL RuntimeShader Cache)"]
        Wallpaper["LiquidMeshWallpaper (Auto-Pause When Occluded)"]
    end

    subgraph InputIME["CanvaLite Input & Silent IME Pipeline"]
        Trackpad["OverlayTrackpadController (TYPE_APPLICATION_OVERLAY)"]
        Engine["XfceTrackpadEngine + XfcePointerPhysics"]
        OTG["OtgDeviceMonitor (USB / BT Hardware Mouse)"]
        HitTest["OverlayHitTestRegistry (Z-Layered Hit Targets)"]
        InputBridge["InputInjectionBridge"]
        NullIME["DroidDesktopNullImeService (Zero Soft-Popup)"]
        ICBridge["ActiveInputConnectionBridge"]
    end

    subgraph Tiling["Pure-Kotlin Tiling Solver"]
        Coord["AutoTilingCoordinator (chromeEligibleSlots)"]
        Solver["TilingLayoutEngine (1-6 Windows, LRU Evict)"]
    end

    subgraph Daemon["Built-in Wireless ADB & Local UID 2000 Daemon"]
        NSD["WirelessAdbDiscovery (mDNS Pairing/Connect)"]
        Bridge["LocalShellDaemonBridge (libadb-android + Token TCP)"]
        Main["DroidDesktopDaemonMain (127.0.0.1 Authenticated Shell)"]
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
    Container --> Bridge
    Container --> OTG
    Container --> PairUI

    Bridge --> NSD
    Bridge -->|"Token Auth TCP"| Main
    Main --> System

    Coord --> Solver
    Coord --> Chrome
    Coord --> Genie
    Coord --> Bridge

    Trackpad --> Engine
    Engine -->|"Inside OSK Bounds"| OSK
    Engine --> InputBridge
    InputBridge --> HitTest
    InputBridge --> Cursor
    InputBridge --> Bridge
    OTG -.->|"Auto Pass-Through"| Trackpad

    OSK -->|"Printable Text"| ICBridge
    ICBridge --> NullIME
    OSK -->|"Shortcuts / F1-F12 / Media"| Bridge
```

---

## 3-Step Legal Setup Wizard (Android 13+)

Open DroidDesktop and follow the built-in **3-step Setup Wizard** (no Shizuku app and no Accessibility Service required — zero Restricted Settings prompts):

1. **Langkah 1 — Izin Overlay (Wajib)** (`SYSTEM_ALERT_WINDOW`)
   Enables the floating 95% taskbar, CanvaLite cursor & invisible trackpad, 100% Virtual Keyboard, Genie warp, and Floating Pairing Card.
2. **Langkah 2 — Developer Mode & Wireless Debugging Bawaan**
   Displays live status chips for **Opsi Pengembang**, **Freeform & Resize**, and **Daemon UID 2000**.
   - Tap **Pairing Otomatis (Tanpa Shizuku)** to start mDNS discovery, show the Floating Pairing Card + notification, and open *Developer Options*.
   - Enable *Wireless Debugging → Pair device with pairing code*, then enter the 6-digit code in the floating card.
   - DroidDesktop pairs internally, bootstraps the local UID 2000 daemon, and applies `enable_freeform_support=1`, `force_resizable_activities=1`, and `enable_non_resizable_multi_window=1`.
   - Use **Hubungkan Daemon** anytime after a reboot to reconnect without re-pairing.
3. **Langkah 3 — Silent Keyboard (Null IME) & Home Launcher**
   - Enable **Silent Keyboard (`DroidDesktopNullImeService`)** (one-tap automatic activation when Daemon UID 2000 is connected, or manual selection in Keyboard Settings) so Android stops popping the mobile keyboard unexpectedly.
   - Optionally set **DroidDesktop** as your default Home app.

---

## Build & Test

### Prerequisites
- **JDK 21** (Temurin / OpenJDK 21)
- **Android SDK 35** (`compileSdk = 35`, `buildToolsVersion = "35.0.0"`, `minSdk = 33`)
- Gradle Wrapper included (`gradle-8.9`, AGP `8.7.3`)

### Local Commands

```bash
# Run pure JVM unit tests (layout solver, CanvaLite trackpad, keyboard layout, glass math, daemon codec)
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

---

## Repository Structure

```text
DroidDesktop/
├── .github/workflows/
│   └── android-ci.yml                  # JDK 21 CI: unit tests, assembleDebug, artifact upload
├── gradle/libs.versions.toml           # AGP 8.7.3, Kotlin 2.0.21, Compose BOM, libadb-android
└── app/
    ├── build.gradle.kts                # v0.2.0-alpha, minSdk 33, compileSdk 35, Java 21, Compose
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml     # HOME activity, Null IME, specialUse FGS (no A11y / Shizuku)
        │   ├── res/
        │   └── java/com/droiddesktop/launcher/
        │       ├── DroidDesktopApp.kt
        │       ├── core/
        │       │   ├── AppContainer.kt                 # DI, bringCursorToFront(), wizard hide, daemon wiring
        │       │   ├── AppInfo.kt
        │       │   ├── InstalledAppsRepository.kt      # 16MB icon LruCache
        │       │   ├── MemoryGuard.kt                  # onTrimMemory -> Eco
        │       │   ├── SensorTiltTracker.kt            # Gravity / accel tilt feed
        │       │   └── SettingsStore.kt                # DataStore Preferences
        │       ├── daemon/
        │       │   ├── DaemonContract.kt               # State, DeveloperModeStatus, DaemonTaskInfo, codec
        │       │   ├── WirelessAdbDiscovery.kt         # mDNS pairing & connect endpoint discovery
        │       │   ├── LocalShellDaemonBridge.kt       # libadb-android pairing + token-auth TCP bridge
        │       │   ├── AdbPairingNotificationHelper.kt # Wireless Debugging pairing notification
        │       │   ├── FloatingPairingOverlay.kt       # 6-digit pairing overlay card
        │       │   └── DroidDesktopDaemonMain.kt       # Local UID 2000 shell daemon
        │       ├── shader/
        │       │   ├── LiquidGlassConfig.kt
        │       │   ├── LiquidGlassShaders.kt
        │       │   ├── LiquidGlassShaderEngine.kt
        │       │   ├── LiquidGlassModifier.kt
        │       │   ├── GenieEffectOverlay.kt           # 360ms S-Bezier warp + onShown cursor hook
        │       │   └── LiquidMeshWallpaper.kt
        │       ├── tiling/
        │       │   ├── WindowModels.kt
        │       │   ├── TilingLayoutEngine.kt
        │       │   ├── AutoTilingCoordinator.kt        # chromeEligibleSlots + privileged tiling state
        │       │   └── WindowChromeOverlayManager.kt   # Max-6 pool, freeform-only, suppression support
        │       ├── input/
        │       │   ├── CursorModels.kt                 # InputMode, DoubleClick, ThreeFingerTap
        │       │   ├── OtgDeviceMonitor.kt             # USB / Bluetooth hardware mouse detector
        │       │   ├── XfcePointerPhysics.kt
        │       │   ├── XfceTrackpadEngine.kt           # CanvaLite gesture FSM
        │       │   ├── OverlayHitTestRegistry.kt
        │       │   ├── OverlayTrackpadPolicy.kt        # Pure capture & cursor policy
        │       │   ├── OverlayTrackpadController.kt    # Lowest z-order TYPE_APPLICATION_OVERLAY pad
        │       │   ├── InputInjectionBridge.kt         # Daemon-only injection + 3-finger hook
        │       │   └── LiquidCursorOverlay.kt          # Always-on-top cursor + hold ring
        │       ├── ime/
        │       │   ├── ActiveInputConnectionBridge.kt
        │       │   ├── DroidDesktopNullImeService.kt
        │       │   ├── FullKeyboardLayoutModel.kt
        │       │   └── FloatingFullKeyboardOverlay.kt  # On-demand 100% OSK + onVisibilityChanged
        │       └── ui/
        │           ├── theme/DroidDesktopTheme.kt
        │           ├── OverlayLifecycleOwner.kt
        │           ├── DesktopOverlayForegroundService.kt # specialUse FGS + DisplayListener rotation
        │           ├── FloatingTaskbarOverlay.kt       # 95% pill, setHidden(), Daemon/OTG indicators
        │           ├── StartMenuOverlay.kt             # Daemon/Freeform Dev/Pairing badge
        │           ├── ControlPanelOverlay.kt          # CanvaLite hint, OTG badge, Daemon card
        │           ├── DesktopContextMenu.kt
        │           ├── SetupWizardDialog.kt            # 3-step zero-Shizuku wizard, sticky CTA
        │           ├── DesktopCanvas.kt
        │           └── DesktopActivity.kt
        └── test/java/com/droiddesktop/launcher/
```

---

## Honest Non-Root Limitations

- **Wireless Debugging resets on reboot:** Android disables Wireless Debugging after a device restart, so tap **Hubungkan Daemon** in the Control Panel or Setup Wizard to reconnect the UID 2000 daemon (no re-pairing required unless keys are revoked).
- **OEM freeform differences:** Stock AOSP/Pixel, Samsung One UI, Xiaomi HyperOS, ColorOS, and Vivo FunTouch handle freeform task bounds, minimum window sizes, caption bars, and non-resizable apps differently.
- **RAM limits for simultaneous apps:** Keeping 4–6 heavy Android apps alive at once depends on device RAM and the OEM's Low Memory Killer (LMK); `MemoryGuard` automatically downgrades DroidDesktop shaders to `Eco` and trims its own icon cache under pressure.
- **Cross-window blur & GPU variance:** `FLAG_BLUR_BEHIND` and `RuntimeShader` performance depend on device GPU drivers; weaker GPUs should select `Balanced` or `Eco`.
