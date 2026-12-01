# Engine integration branch status

Branch: `engine-integration`
Base: `deepseek-rebuild`

## Architecture

The DeepSeek Compose workspace remains the UI shell. Its engine contracts are now backed by an adapter layer (`RasterEngineBundle.kt`) connected to the extracted legacy raster canvas (`InkCanvasView.kt`).

The legacy sparse tile store (`TileBitmapStore.kt`) is retained as the pixel-storage core. Its runtime limits now live in `EngineLimits.kt`; it no longer imports or depends on the native document archive model.

## Connected from the legacy engine

- Android raster canvas rendering, document background and viewport fit.
- Stylus/finger drawing through the legacy `MotionEvent` path, including pressure-sensitive width and eraser tool selection.
- Brush colour, size, opacity and pressure enable/disable.
- Sparse 512px tile-backed layers.
- Layer add, duplicate, delete, select, visibility, lock, opacity, blend mode and ordering.
- Tile-delta/snapshot undo and redo.
- Canvas clear, fill, rotate 90 degrees and horizontal/vertical flip.
- Image bitmap import into a new canvas or as a new layer.
- Android file-picker image open and import-as-layer actions.
- PNG export through the Android create-document picker. The controller also exposes JPEG and WebP encoders.

## Deliberately excluded

- `.ink` archive serialization and deserialization.
- `InkDocumentFormat`, `InkDocumentBridge`, and the old `.ink` file menu.
- Native project save/load, project recovery and disk autosave. The workspace status reports unsaved edits rather than pretending that an in-memory document has been saved.
- PSD/TIFF import/export wiring. The existing PSD codec remains separate and is not yet connected to the new workspace.

## Not yet verified

No APK build or device test has been run on this branch. This is source integration work only; compile/runtime validation is intentionally waiting for the user's build approval. The remaining workspace menu actions and the layer rename editor also still need wiring.
