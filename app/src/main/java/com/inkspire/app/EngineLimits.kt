package com.inkspire.app

/** Runtime safety limits for the in-memory raster engine; independent of any project-file format. */
internal object EngineLimits {
    const val TILE_SIZE = 512
    const val MAX_DIMENSION = 100_000
    const val MAX_PIXELS = 40_000_000L
}
