# Inkspire

A drawing and illustration studio for Android tablets.

This branch, `studio-1.0`, is a new version line. It replaces the 0.0.x Kotlin engine with a native C++ one and has a new interface. Older branches are unchanged.

## Layout

| Path | What it holds |
|---|---|
| `app/src/main/cpp/core.*` | Tiles, memory budget, compression, swap file |
| `app/src/main/cpp/engine.*` | Layers, history, compositing |
| `app/src/main/cpp/brush.*`, `tips.cpp` | Strokes, tips, paper textures |
| `app/src/main/cpp/ops.cpp` | Fill, selection, transform, gradient, filters |
| `app/src/main/cpp/io.*` | `.ink`, PNG and PSD files |
| `app/src/main/cpp/renderer.*` | OpenGL ES canvas view |
| `app/src/main/java/com/inkspire/studio` | App state, input, library, interface |
| `tools/make_brushes.py` | Source of the built-in brushes |
| `native-tests/` | Engine tests that run on a computer |

## Rules the engine relies on

- Pixels live in 256 px tiles shared copy-on-write. An undo step holds references, not copies.
- Every document call takes `Engine::mu`. `TilePool::trim()` may only run while it is held.
- The saver works on a snapshot and never holds the lock while writing.
- A save appends changed tiles and then a new index. A save that is cut short leaves the previous one readable.

## Test and build

    native-tests/run.sh asan           # correctness, damaged files, random sessions
    native-tests/run.sh fast huge      # timing and memory on 64 and 192 megapixel canvases
    gradle :app:assembleRelease        # needs NDK 27.2.12479018 and CMake 3.22.1

`app/debug.keystore` is a shared test key so builds update in place. Use a private key for any store release.
