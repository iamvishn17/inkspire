# Inkspire Native Document Format (.ink)

## Container

An `.ink` file is a ZIP archive using Deflate compression. It is Inkspire's editable source format; PSD is an interchange format, not the native source of truth.

Current archive layout:

```
manifest.json
thumbnail.png
layers/
  0/tiles/0_0.png
  0/tiles/1_0.png
  1/tiles/0_0.png
resources/              # reserved for future embedded resources
```

Only allocated, non-transparent tiles are written. Tile PNGs use lossless RGBA encoding.

## Manifest

The UTF-8 JSON manifest contains:

- `format`: `Inkspire`
- `formatVersion`: format migration version
- `document`: name, pixel dimensions, physical unit, DPI, color space and background
- `rendering.tileSize`: currently 512
- `layers`: ordered bottom-to-top layer records
- `selectedLayerId`: optional selected layer

Each layer record stores a stable ID, name, visibility, opacity, blend mode and lock state. Layer tile paths use the layer's zero-based index in the manifest, not its ID.

Supported blend modes are `normal`, `multiply`, `screen`, `overlay`, `darken`, `lighten` and `add`. The current color space is sRGB. Background values are `white`, `transparent`, `#RRGGBB` or `#AARRGGBB`.

## Tile and memory model

- Canvas pixels are divided into 512 × 512 RGBA tiles.
- Transparent tiles are omitted from the archive and sparse in memory.
- The active layer renderer draws only tiles intersecting the visible canvas viewport.
- Each layer keeps up to eight decoded tiles resident; least-recently-used tiles are PNG-compressed in memory and decoded lazily when needed.
- Native open and save operate on tile stores. They do not assemble full-canvas bitmaps.
- Rotate and flip remap tile pixels without allocating a full-canvas staging bitmap.
- Image-as-layer import scales directly into destination tiles.

The current safety limits are 100,000 pixels per dimension, 40 million total layer-pixels per document, 2,000 layers, 8,192 tile entries, 128 MiB per archive entry and 1 GiB total uncompressed archive data. These are defensive implementation limits, not recommended canvas sizes.

## Saving and recovery

Local native saves are written to a temporary file, checked by reading the completed ZIP entries and CRCs, then atomically renamed over the destination. SAF destinations are written from a verified temporary archive. Autosave/recovery uses the same tiled document representation.

## Undo

Stroke, fill and clear operations use before/after tile deltas. Layer structure and property changes use layer-state snapshots. Undo/redo history is session memory only and is not currently serialized into the `.ink` archive. History is bounded to 64 MiB; a single tile edit snapshot is bounded to 32 MiB. If an operation exceeds those limits, the history boundary is cleared rather than retaining an incomplete undo record.

## Compatibility policy

Readers reject unsupported future format versions and malformed or oversized tile entries. New optional manifest fields should have safe defaults. Changes that alter the meaning or layout of stored data must increment `formatVersion` and include a migration path before release.
