#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

FAIL=0
pass() { echo "[PASS] $1"; }
fail() { echo "[FAIL] $1" >&2; FAIL=1; }

# 1. Zero AccessibilityService or Shizuku permissions/dependencies/code (ignore prose comments).
if grep -rnE "BIND_ACCESSIBILITY_SERVICE|AccessibilityService|moe\.shizuku|rikka\.shizuku|shizuku|Shizuku" \
  app/src/main/AndroidManifest.xml app/build.gradle.kts >/dev/null 2>&1 || \
   grep -rnE "BIND_ACCESSIBILITY_SERVICE|AccessibilityServiceInfo|:\s*AccessibilityService|moe\.shizuku|rikka\.shizuku|import .*[Ss]hizuku" \
  app/src/main/java/ >/dev/null 2>&1; then
  fail "Forbidden AccessibilityService or Shizuku reference found"
else
  pass "Zero AccessibilityService/Shizuku permissions or code"
fi

# 2. Zero hardcoded literal numeric wm/window density mutations, opt-in default false, safe DPI bounds.
if grep -rnE "(wm|window)[[:space:]]+density[[:space:]]+[0-9]" app/src/main/ >/dev/null 2>&1; then
  fail "Hardcoded numeric global density mutation found in app/src/main/"
  grep -rnE "(wm|window)[[:space:]]+density[[:space:]]+[0-9]" app/src/main/ >&2
elif ! grep -q "val appDpiScalingEnabled: Boolean = false" app/src/main/java/com/droiddesktop/launcher/core/SettingsStore.kt; then
  fail "appDpiScalingEnabled must default to false in SettingsStore.kt"
elif ! grep -q "const val MIN_OVERRIDE_DPI = 160" app/src/main/java/com/droiddesktop/launcher/daemon/DensitySelfHealPolicy.kt || \
     ! grep -q "const val MAX_OVERRIDE_DPI = 640" app/src/main/java/com/droiddesktop/launcher/daemon/DensitySelfHealPolicy.kt; then
  fail "Safe DPI bounds (160..640) missing in DensitySelfHealPolicy.kt"
else
  pass "Safe opt-in DPI scaling (default false, bounded 160..640, no hardcoded numeric commands)"
fi

# 3. Zero RESIZE_DRAIN_PACING_MS and daemon auto-resets density/animations/nav bar on disconnect/shutdown.
if grep -rnE "\bRESIZE_DRAIN_PACING_MS\b" app/src/main/ >/dev/null 2>&1; then
  fail "Deprecated blocking resize pacing found"
  grep -rnE "\bRESIZE_DRAIN_PACING_MS\b" app/src/main/ >&2
elif ! grep -q "restoreAllSystemOverridesImmediate()" app/src/main/java/com/droiddesktop/launcher/daemon/DroidDesktopDaemonMain.kt || \
     ! grep -q "resetDisplayDensityImmediate()" app/src/main/java/com/droiddesktop/launcher/daemon/DroidDesktopDaemonMain.kt; then
  fail "Daemon disconnect/shutdown auto-reset restoreAllSystemOverridesImmediate() missing"
else
  pass "Zero RESIZE_DRAIN_PACING_MS and daemon disconnect override auto-reset present"
fi

# 4. Zero executable FLAG_BLUR_BEHIND/blurBehindRadius in chrome, keyboard, ghost, or pairing overlays.
if grep -rnE "FLAG_BLUR_BEHIND|blurBehindRadius" \
  app/src/main/java/com/droiddesktop/launcher/tiling/WindowChromeOverlayManager.kt \
  app/src/main/java/com/droiddesktop/launcher/ime/FloatingFullKeyboardOverlay.kt \
  app/src/main/java/com/droiddesktop/launcher/tiling/GhostFrameOverlay.kt \
  app/src/main/java/com/droiddesktop/launcher/daemon/FloatingPairingOverlay.kt | \
  grep -vE ":[[:space:]]*(//|\*|/\*)" >/dev/null 2>&1; then
  fail "FLAG_BLUR_BEHIND found in executable code on chrome/keyboard/ghost/pairing overlay"
else
  pass "Zero FLAG_BLUR_BEHIND on chrome/keyboard/ghost/pairing overlays"
fi

# 5. Zero composition-scope cursorPosition/tiltVector collectAsState in hot shaders, static default wallpaper, and zero fullscreen chrome canvas.
if grep -nE "(cursorPosition|tiltVector)\.collectAsState" \
  app/src/main/java/com/droiddesktop/launcher/shader/LiquidGlassModifier.kt \
  app/src/main/java/com/droiddesktop/launcher/shader/LiquidMeshWallpaper.kt >/dev/null 2>&1; then
  fail "Composition-scope cursorPosition/tiltVector collectAsState found in shader layer"
elif grep -q "withFrameNanos" app/src/main/java/com/droiddesktop/launcher/shader/LiquidMeshWallpaper.kt; then
  fail "Animated withFrameNanos loop still present in LiquidMeshWallpaper.kt"
elif grep -nE "MATCH_PARENT|ChromeCanvasView" app/src/main/java/com/droiddesktop/launcher/tiling/WindowChromeOverlayManager.kt | \
     grep -vE ":[[:space:]]*(//|\*|/\*)" >/dev/null 2>&1; then
  fail "Fullscreen ChromeCanvasView/MATCH_PARENT still present in WindowChromeOverlayManager.kt"
else
  pass "Static default wallpaper, non-occluding titlebar chrome, and zero hot collectAsState"
fi

# 6. FLAG_ACTIVITY_NO_ANIMATION enforced in DaemonLaunchFlags and AppContainer.
if grep -q "FLAG_ACTIVITY_NO_ANIMATION" app/src/main/java/com/droiddesktop/launcher/daemon/DaemonLaunchFlags.kt && \
   grep -q "FLAG_ACTIVITY_NO_ANIMATION" app/src/main/java/com/droiddesktop/launcher/core/AppContainer.kt; then
  pass "FLAG_ACTIVITY_NO_ANIMATION enforced"
else
  fail "FLAG_ACTIVITY_NO_ANIMATION missing in DaemonLaunchFlags or AppContainer"
fi

# 7. Caustic bloom duration stays strictly under 90ms.
if grep -qE "CAUSTIC_BLOOM_DURATION_MS[[:space:]]*=[[:space:]]*([0-8]?[0-9])L" \
  app/src/main/java/com/droiddesktop/launcher/shader/CausticBloomMath.kt; then
  pass "Caustic Bloom duration < 90ms"
else
  fail "Caustic Bloom duration must be < 90ms"
fi

# 8. Release APK size <= 20 MB and clean manifest when present.
REL_APK="app/build/outputs/apk/release/app-release.apk"
if [[ -f "$REL_APK" ]]; then
  SIZE_BYTES="$(wc -c < "$REL_APK" | tr -d ' ')"
  MAX_BYTES=$((20 * 1024 * 1024))
  if (( SIZE_BYTES <= MAX_BYTES )); then
    pass "Release APK size ${SIZE_BYTES} bytes <= 20 MB"
  else
    fail "Release APK size ${SIZE_BYTES} bytes exceeds 20 MB limit"
  fi
  BT="$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/"* 2>/dev/null | sort -V | tail -n1 || true)"
  AAPT2_BIN="$(command -v aapt2 || echo "${BT:+$BT/aapt2}")"
  if [[ -n "$AAPT2_BIN" && -x "$AAPT2_BIN" ]]; then
    if "$AAPT2_BIN" dump badging "$REL_APK" | grep -qiE "BIND_ACCESSIBILITY_SERVICE|shizuku"; then
      fail "Release APK manifest contains forbidden permission/reference"
    else
      pass "Release APK aapt2 badging clean"
    fi
  fi
fi

# 9. Branch safety: origin/canva-lite must stay untouched at fbc656f.
if git rev-parse --verify origin/canva-lite >/dev/null 2>&1; then
  CANVA_SHA="$(git rev-parse --verify origin/canva-lite)"
  if [[ "$CANVA_SHA" == "fbc656f9fda576cea8be33793bdd0d221d429c92" ]]; then
    pass "origin/canva-lite intact ($CANVA_SHA)"
  else
    fail "origin/canva-lite moved to $CANVA_SHA"
  fi
fi

# 10. Clean Exit XOS isolation & strictly 2 desktop themes (Windows 11 & Liquid Glass).
if ! grep -q "prepareCleanExitImmediate" app/src/main/java/com/droiddesktop/launcher/daemon/DroidDesktopDaemonMain.kt || \
   ! grep -q "restoreFreeformSettingsLocked" app/src/main/java/com/droiddesktop/launcher/daemon/DroidDesktopDaemonMain.kt; then
  fail "Clean exit / freeform settings restoration missing in DroidDesktopDaemonMain.kt"
elif ! grep -q 'WINDOWS_11("Windows 11"' app/src/main/java/com/droiddesktop/launcher/ui/theme/DesktopThemeMode.kt || \
     ! grep -q 'LIQUID_GLASS("Liquid Glass"' app/src/main/java/com/droiddesktop/launcher/ui/theme/DesktopThemeMode.kt; then
  fail "DesktopThemeMode must define WINDOWS_11 and LIQUID_GLASS themes"
else
  pass "Clean exit XOS override reset and 2-theme architecture verified"
fi

exit "$FAIL"
