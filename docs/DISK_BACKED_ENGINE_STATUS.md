# Disk-backed engine work

Branch: `disk-backed-engine`
Base: `engine-integration`
Status: source changes in progress; no APK is being produced from this branch.

## First implementation slice

- Replaced the compressed-tile `ByteArray` cache with per-store app-private swap files under `filesDir/inkspire/swap`.
- The decoded tile LRU is capped at 12 tiles per layer store (512px ARGB tiles are about 1 MiB each). Viewport pinning was removed because a zoomed-out view could otherwise pin dozens of tiles and defeat the memory bound.
- Swap records are PNG encoded, stored as append-only records, indexed by tile key in memory, and checked with CRC32 before decode.
- Replaced swap records are compacted once stale data grows beyond the configured threshold. Each swap file has a 1 GiB hard limit; a failed swap write does not recycle the only decoded copy.
- Old process-scoped swap sessions are removed when the next process initializes tile storage. These swap files are working-set cache, not crash-recovery data.
- Added bounded image decode sampling before allocating a large import bitmap (20 million decoded pixels maximum).
- Guarded full-canvas compatibility bitmap materialization at 96 MiB. Ordinary workspace rendering remains viewport/tile based; large one-bitmap exports now fail explicitly instead of risking a large allocation spike.
- Centralized per-store tile, edit-history, undo-history, and full-bitmap limits in `EngineLimits`.

## Important distinction

There are two separate storage jobs:

1. **Swap**: temporary backing for tiles evicted from the decoded RAM cache. It is safe to discard after process death and is not a saved document.
2. **Recovery/project persistence**: durable, versioned document checkpoint plus a journal, written atomically and validated on next launch. This is not implemented yet.

The existing stroke undo/redo deltas still use bounded in-memory bitmap copies. The current 32 MiB edit limit and 64 MiB history limit prevent unbounded history growth, but the next pass should move tile revisions/deltas to disk-backed copy-on-write storage rather than relying on bitmap copies.

## Remaining before device testing

- Implement durable autosave/checkpoint and crash-recovery metadata for canvas dimensions, background, layer properties, and tile payloads.
- Move undo/redo to tile revision references or disk-backed deltas.
- Add global engine memory accounting across all layers, history, import buffers, export buffers, and temporary transforms; the current per-store LRU and operation caps are not a proof that the entire Android process stays below 2 GiB.
- Implement tiled/streaming export so large documents do not need a single full-resolution bitmap.
- Add automated tests for swap write/read, CRC failure, compaction, eviction/reload, clear/release, and low-storage failures.
- Verify with a compile-only CI job, then test on the actual tablet with memory/GC metrics and the original fast-stroke crash reproduction.

## Safety notes

The swap layer writes a tile to disk before recycling its decoded bitmap. If the disk write fails, the current implementation retains the decoded bitmap and surfaces the storage failure rather than silently discarding the user's pixels. The swap file is bounded, but a device with critically low storage can still make editing fail; graceful UI-level storage warnings and operation rollback remain to be wired.


## Ink format v2 foundation added

The DeepSeek-provided InkFormatV2.kt source has been added under app/src/main/java/com/inkspire/app/format/InkFormatV2.kt on this branch. This is a format/storage foundation only; it is not yet wired into the current InkCanvasView / RasterEngineBundle document lifecycle.

The initial hardening pass made these changes:

- Tile WAL writes now flush the buffered stream and sync the still-open file descriptor before committing.
- Tile replacement uses an atomic move where supported and a rollback-capable backup/rename fallback instead of deleting the last committed tile first.
- Startup recovery validates pending tile records by decoding them and replays complete records; invalid/torn pending records are discarded.
- Closing a tile store flushes dirty tiles before marking the store closed.
- Dirty LRU entries are persisted before eviction, preventing dirty tiles from disappearing from the cache before flushDirty().
- Raw/deflate tile decoders reject dimensions larger than the declared tile size and read headers/pixel buffers fully rather than assuming one InputStream read fills them.
- Manifest validation checks the tile codec and constrains document/layer IDs and parent references.
- Manifest writes sync the temporary file before replacement.
- .ink export streams tile files into the ZIP instead of reading each tile fully into a ByteArray.
- ZIP import now rejects unsafe tile path components before constructing extraction paths.

## Remaining format and engine integration work

- ZIP import now uses a staging directory, rejects duplicate/unsafe/unknown entries, bounds manifest/thumbnail/tile and total uncompressed sizes, validates the manifest, and checks tile-layer membership. It still needs automated malformed-archive and interrupted-import tests.
- A versioned CRC-checked manifest journal now records metadata checkpoints and replays the latest valid checkpoint on open. Tile WAL replay and manifest journaling are separate transactions; end-to-end crash-point tests are still required.
- The format is not yet connected to the active canvas, layer controller, autosave controller, or Save/Open UI.
- The format's own LRU is per layer store; it is not the global RAM manager required for the 2 GB process target. The raster engine's per-layer resident tile cap has now been lowered from 12 to 4; with the current 64-layer ceiling, this bounds decoded tile-cache residency to at most 256 MiB, excluding transient operations and other memory pools.
- Persistent tile-revision undo/redo, global memory accounting, tiled image export, and automated tests remain outstanding.
- No APK/package build is being produced. The branch workflow runs gradle :app:compileDebugKotlin only.


## Journal and archive hardening update

- Added an append-only manifest journal with magic/version/sequence/length/CRC fields. It syncs each checkpoint, truncates a corrupt/torn tail on recovery, restores the newest valid manifest, and compacts after the journal grows beyond its threshold.
- Archive import now stages extraction before replacing the target working directory, rejects duplicate entries and unsafe or unsupported paths, and enforces per-entry and total uncompressed size limits.
- The format module is still not connected to the active raster engine. No user-facing save/open/autosave behavior has changed yet.

- EngineLimits now defines the aggregate decoded tile-cache ceiling implied by 4 resident 512px ARGB tiles per layer across at most 64 layers. This is a cache bound, not a guarantee for total Android process RSS.

## Additional format-store work

- Layer stores are now opened lazily, avoiding thousands of cache objects/directories when opening a high-layer-count format document.
- The .ink format store now enforces a shared 256 MiB decoded-tile cache budget across opened layer stores, in addition to a four-tile per-store LRU.
- Added group creation, reciprocal parent/child metadata validation, hierarchy-cycle checks, and raster-layer duplication by copying committed tile files rather than creating an empty duplicate.
- Group duplication and group rendering remain unsupported by the current raster engine; the schema can preserve group metadata, but the current engine must not pretend to render unsupported group semantics.


## Engine integration milestone — 2026-12-02

The v2 storage module is now connected to the active raster workspace on the `disk-backed-engine` branch.

### Implemented in source

- The canvas tracks changed tile coordinates, including erased-tile tombstones. Save snapshots copy one tile at a time and do not clear dirty markers until every layer snapshot has succeeded.
- The workspace mirrors modified tiles into the v2 working document, writes only changed tile payloads, and checkpoints the manifest.
- Autosave is coalesced: it starts after a short idle delay and continues checkpointing periodically while the document remains dirty. An immediate flush is requested when the app stops or the workspace is closed.
- The File menu now routes New, Open, Save, Save As, Save a Copy and Revert through the project document controller. Open accepts raster images and `.ink` archives.
- Working copies are kept in app-private `.inkwork` directories. Portable `.ink` archives are imported/exported through a temporary file and Android document-provider streams.
- Previous working documents are surfaced in a recovery/open-previous-documents dialog. Recovery loading rejects unsupported layer features instead of silently dropping them.
- The canvas loads and saves stable UUID layer identities, layer order, visibility, opacity, lock state and supported blend modes.
- Full-canvas PNG export now renders 512px tiles, stages raw tile rows on disk, and encodes PNG scanlines off the UI thread. It does not allocate a full-canvas Bitmap.
- The format tile cache recycles replaced/discarded/cleared Bitmap objects, has a shared 256 MiB cache ceiling, and checks for free-storage headroom before durable tile commits.
- Deleted layer directories are retained until the updated manifest is durably committed, then reclaimed. This avoids deleting the old document's layer data before the metadata checkpoint.
- The manifest validator rejects unsupported color metadata and invalid layer types. The active raster workspace explicitly rejects groups, masks, offsets and unsupported blend modes rather than silently flattening them.

### Still not complete / must not be represented as finished

- Persistent undo/redo history is not yet wired into `.inkwork`. Current undo/redo remains bounded in-memory history and is lost when the process is restarted.
- The active renderer does not yet implement group compositing or mask pixels. The format can preserve group metadata, but documents containing groups/masks are rejected by the current raster workspace.
- Full-canvas JPEG/WebP and current-layer export still use bounded single-Bitmap paths; only full-canvas PNG has the tiled exporter.
- The tile WAL commits each tile atomically, but a multi-tile stroke is not yet one all-or-nothing transaction. A crash during a multi-tile checkpoint can leave some tiles from that checkpoint committed and others at the previous revision; integrity is per tile, not yet per stroke transaction.
- The current 256 MiB tile-cache ceiling and existing edit/history/import/export limits are component budgets, not a measured or guaranteed 2 GB Android process-RSS ceiling. Native/GPU/UI allocations and simultaneous operations still need instrumentation.
- Automated tests for malformed archives, journal truncation, interrupted tile transactions, low-storage failures, cache eviction/reload and PNG pixel correctness have not yet been added.
- No physical-device stress test has been performed. The original fast-stroke crash reproduction, long drawing sessions, process-kill recovery and low-storage behavior must be tested on the target tablet.
- Legacy v1 `.ink` migration is not implemented.

No APK/package build is part of this engine-only milestone.
