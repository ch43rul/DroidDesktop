# DroidDesktop

Launcher CyberDesktop untuk Android (**Kotlin + Android WebView**) dengan pengalaman **Mode Desktop penuh fitur (`1366px` Auto-Fit)**, kursor & trackpad virtual ala X11:XFCE, serta dukungan mouse & keyboard fisik OTG/Bluetooth.

## Fitur Utama
- **Multi-Workspace Desktop (`Canva Studio` & `Desktop Browser`)**:
  - Jalankan beberapa workspace paralel dalam tampilan desktop lengkap (`1366px` Auto-Fit konsisten di seluruh rute) + **Split View 2 panel** (Portrait & Landscape).
  - **Grup Ikon Workspace Bernomor (`1`, `2`, `3`...)**: Menyatukan multi-tab (`>= 2` tab) dalam satu ikon grup workspace yang bisa diciutkan/dibuka kembali, termasuk dukungan menutup tab `"Beranda - Canva"` secara bersih.
- **3 Mode Input (`Sentuh` · `X11 Pad` · `OTG`) — Vertikal & Horizontal**:
  - **`Sentuh`**: Sentuhan langsung ke antarmuka desktop WebView.
  - **`X11 Pad`**: Seluruh layar menjadi trackpad penuh ala Termux:X11 — geser 1 jari (kursor + hover), klik kiri responsif (`MotionEvent` native `SOURCE_TOUCHSCREEN`), double-tap, **tap-lalu-geser** (*Select-Drag* cepat), **tahan ~1 detik** / tap 2 jari (Klik Kanan), geser 2 jari (scroll V/H), cubit 2 jari (zoom kanvas), tap 3 jari (cincin shortcut).
  - **`OTG` (USB/Bluetooth Mouse & Keyboard Fisik)**: Anti-refresh hot-plug `configChanges`, klik tahan-geser horizontal mulus (`performLongClick()` suppression + fallback JS `PointerEvent`), klik kanan asli, side-button Back/Forward, middle-click tab baru, zoom **`Ctrl + Scroll Wheel` / `Ctrl + (+/- / 0)`**, serta shortcut laptop (`Ctrl+W`, `Ctrl+T/Tab`, `F5`/`Ctrl+R`, `Alt+◀/▶`, `Ctrl+C/V/X/Z/Y/A/D`).
- **Apple Liquid Glass UI**:
  - **Radial Icon Hub (`48dp` + Kelopak Ikon `44dp`)**: Mekar melingkar mengikuti posisi orb terhadap tepi/pojok layar dengan ikon vektor (`GlassIconView`).
  - **Pad Mouse Touchpad Huruf-L (`FloatingMousePadView`)**: Bar horizontal **`Kanan | Kiri (Tahan = Drag Lock) | ✕`**, disertai bilah scroll vertikal besar (`46dp × 152dp`) **di atas** bar sesuai kuadran kanan (`_|`) atau kiri (`|_`) — dan membalik otomatis saat di bagian atas layar.
  - **Slim Top Bar Non-Overlapping & Landscape Swipe**: Bar atas ramping `40dp` tanpa menimpa WebView, tombol Show/Hide `[▲]`/`[▾]` di kanan atas, serta panel kontrol slide kiri yang responsif di orientasi portrait maupun landscape.
- **Upload & Ekspor File**: Pemilih file/galeri Android serta unduhan ekspor (termasuk `blob:` URL) ke `Downloads/CanvaLite`.

## Build Lokal APK
```bash
./gradlew testDebugUnitTest assembleDebug assembleRelease --no-daemon
```
Output APK tersedia di:
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

## Build Otomatis via GitHub Actions
Setiap push ke branch `main` atau pemicu manual lewat tab **Actions → Build DroidDesktop Android (.apk)** akan menjalankan unit test (`testDebugUnitTest`) serta mem-build dan mengunggah artefak **`DroidDesktop-Android-APK`** (`DroidDesktop-debug.apk` & `DroidDesktop-release.apk`).
