package com.inkspire.app

/** Hard limits for transient allocations in the raster engine. */
internal object EngineLimits {
    const val TILE_SIZE = 512
    const val MAX_DIMENSION = 100_000
    const val MAX_PIXELS = 40_000_000L
    const val MAX_LAYERS = 64
    const val MAX_IMPORT_PIXELS = 20_000_000L

    // A 512px ARGB_8888 tile is approximately 1 MiB. The previous four-tile
    // per-layer LRU was smaller than a normal visible viewport: a 4K canvas
    // can expose 64 tiles at fit-to-screen. drawTo() then decoded and evicted
    // tiles on every frame, repeatedly doing PNG I/O on the UI thread.
    //
    // Keep enough tiles resident for the largest legal document tile grid.
    // With MAX_DIMENSION and MAX_PIXELS, that grid is at most 306 tiles.
    // MAX_PIXELS also constrains the aggregate document area across layers,
    // keeping the decoded working set bounded instead of multiplying a full
    // canvas allocation by MAX_LAYERS.
    const val MAX_RESIDENT_TILES_PER_STORE = 320

    // Safety envelope for decoded tile working storage. The document pixel
    // and layer limits keep normal legal documents below this budget; this
    // constant is also the target for any future shared cache coordinator.
    const val MAX_GLOBAL_RESIDENT_TILE_BYTES = 512L * 1024L * 1024L

    const val MAX_MATERIALIZED_BITMAP_BYTES = 96L * 1024L * 1024L
    const val MAX_EDIT_UNDO_BYTES = 32L * 1024L * 1024L
    const val MAX_HISTORY_BYTES = 64L * 1024L * 1024L
}
