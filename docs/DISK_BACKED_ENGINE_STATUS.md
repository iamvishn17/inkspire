# Disk-backed engine status

Branch: disk-backed-engine  
Base: engine-integration  
Scope: engine and document storage only. No APK/package build is part of this work.

## Current implementation

### Canvas working-set memory

- Canvas tiles are 512px ARGB tiles backed by app-private swap files under filesDir/inkspire/swap.
- Each active layer store keeps at most four decoded tiles. The workspace has a 64-layer ceiling, so the theoretical active-canvas decoded tile cache is bounded to 256 MiB.
- Swap records are append-only, PNG encoded, indexed by tile key and CRC32 checked before decode. Stale records are compacted; each swap file has a 1 GiB hard limit.
- A dirty tile is written before its decoded bitmap is recycled. If the swap write fails, the only decoded copy is retained.
- Swap is temporary working-set backing, not project persistence. Old process swap sessions are removed when tile storage initializes again.
- Image import uses bounded decode sampling (20 million decoded pixels maximum).
- Compatibility paths that materialize a full-canvas bitmap are capped at 96 MiB. The normal workspace renderer remains tile/viewport based.
- Stroke/edit and undo history remain bounded in memory (32 MiB edit limit and 64 MiB history limit).

### .ink v2 document storage

- The DeepSeek .ink v2 format module is hardened and connected to the active InkCanvasView / RasterEngineBundle document lifecycle.
- Stable UUID layer identities are stored in the manifest. The engine synchronizes layer order, names, visibility, opacity, lock state, selected layer and supported blend modes.
- The canvas tracks changed tile coordinates and erased-tile tombstones. Autosave copies changed tiles one at a time. Dirty markers are acknowledged only after every layer snapshot has succeeded.
- Tile writes use per-tile WAL records, CRC/integrity checks and synced writes. Manifest metadata uses an append-only journal with version, sequence, length and CRC fields. Recovery truncates a torn journal tail and restores the latest valid manifest checkpoint.
- Deleted layer directories are retained until the new manifest is committed; orphaned directories are reclaimed after a successful checkpoint/open.
- Tile stores open lazily. The format cache has a shared 256 MiB decoded-tile ceiling plus a four-tile per-store LRU. Replaced/discarded/cleared cached bitmaps are recycled.
- Tile commits and archive export check free-storage headroom and fail with a storage error rather than silently discarding the only decoded copy.
- ZIP import stages extraction, rejects duplicate/unsafe/unknown entries, checks tile-to-layer membership, and enforces per-entry and total uncompressed-size limits. Export streams tile files into the portable archive and preflights output size/free space.
- App-private working copies use .inkwork directories. Portable .ink archives are imported/exported using temporary files and Android document-provider streams.
- File actions are wired: New, Open, Save, Save As, Save a Copy and Revert. Open accepts raster images and .ink/ZIP archives. Save writes the internal working copy and, when a destination exists, exports the portable archive.
- Autosave starts after a short idle delay, then checkpoints periodically while dirty. App-stop/workspace-close triggers an immediate flush; an active stylus stroke is finalized before that flush.
- Previous working documents are listed in a reopen/recovery dialog.
- Full-canvas PNG export renders 512px tiles, stages raw tile pixels on disk, and encodes PNG scanlines off the UI thread. It does not allocate a full-canvas bitmap.
- The manifest validator rejects unsupported document color metadata and invalid layer types. The active raster workspace rejects groups, masks, offsets and unsupported blend modes rather than silently dropping or flattening them.

## Important storage distinction

1. Swap is a temporary decoded-tile working-set cache. It can be discarded after process death.
2. .inkwork is the durable working document. It contains the versioned manifest, tile payloads, tile WAL records and manifest journal.
3. .ink is the portable ZIP archive exported for sharing or external storage.

## Remaining work — not yet complete

- Persistent undo/redo is not wired into .inkwork. Undo/redo currently uses bounded in-memory history and is lost when the process restarts.
- Group compositing and mask pixel data are not implemented in the active renderer. The format can preserve group metadata, but documents containing groups/masks are rejected by the raster workspace.
- Multi-tile strokes are not yet one all-or-nothing transaction. Each tile is individually committed/recovered; a crash during a multi-tile checkpoint can leave some tiles at the newer revision and others at the previous revision.
- Full-canvas JPEG/WebP and current-layer export still use bounded single-Bitmap paths. Only full-canvas PNG has tiled streaming export.
- The 256 MiB tile-cache ceilings and existing history/import/export limits are component budgets, not a measured or guaranteed 2 GiB Android process-RSS ceiling. Native/GPU/UI allocations and simultaneous operations still need instrumentation.
- Automated tests are still needed for archive corruption/zip bombs, journal truncation, interrupted tile transactions, low-storage failures, eviction/reload and PNG pixel correctness.
- No physical-device stress test has been performed. The original fast-stroke crash reproduction, long sessions, process-kill recovery and low-storage behavior must be tested on the target tablet.
- Legacy v1 .ink migration is not implemented.

## Verification

- The repository compile-only GitHub Actions workflow has passed on the source immediately before the latest small storage-error-handling change. The latest branch compile is still running.
- No APK has been built, and no physical-device validation has been claimed.
