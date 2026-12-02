package com.inkspire.app

/** Hard limits for transient allocations in the raster engine. */
internal object EngineLimits {
    const val TILE_SIZE = 512
    const val MAX_DIMENSION = 100_000
    const val MAX_PIXELS = 40_000_000L
    const val MAX_LAYERS = 64
    const val MAX_IMPORT_PIXELS = 20_000_000L

    // A 512px ARGB_8888 tile is approximately 1 MiB. The per-layer LRU is
    // deliberately small; all additional tile payloads are disk-backed.
    // 4 decoded tiles per layer × 64 layers = at most 256 MiB in the tile caches.
    const val MAX_RESIDENT_TILES_PER_STORE = 4
    const val MAX_GLOBAL_RESIDENT_TILE_BYTES = MAX_LAYERS.toLong() * MAX_RESIDENT_TILES_PER_STORE * TILE_SIZE * TILE_SIZE * 4L
    const val MAX_MATERIALIZED_BITMAP_BYTES = 96L * 1024L * 1024L
    const val MAX_EDIT_UNDO_BYTES = 32L * 1024L * 1024L
    const val MAX_HISTORY_BYTES = 64L * 1024L * 1024L
}
