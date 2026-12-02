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
