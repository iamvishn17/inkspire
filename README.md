# Inkspire

**Inkspire** is an Android-first professional digital illustration application.

## Current development target

- Version: **0.0.1**
- Channel: **Developer build**
- Platform: **Android tablets**
- UI direction: Clip Studio Paint-inspired desktop-style workspace, adapted for touch and stylus.

## Initial implementation

The first development baseline includes:
- First-run local profile creation
- Recent-project home screen
- New document dialog with dimensions and DPI
- Drawing workspace with tool rail, canvas and layer panel
- Pen, pencil, brush and eraser selection
- Android MotionEvent pressure input
- Basic undo snapshots
- PNG save/export
- GitHub Actions debug APK build

## Important limitations of this baseline

This is an early engineering baseline, not a feature-complete commercial art application. Multi-layer compositing, real project serialization, import pipelines, advanced brush dynamics, selection/transform, color management, recovery, and PSD/KRA/CLIP compatibility still require implementation and testing. The local account is a device-local prototype, not a cloud identity system.

## Build

Requires JDK 17, Android SDK 35 and Gradle 8.9 or compatible.

```bash
gradle :app:assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`
