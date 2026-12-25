// Blend modes and colour adjustments on rows of premultiplied RGBA8.
#pragma once
#include "core.h"

namespace ink {

enum Blend {
    BM_NORMAL, BM_DARKEN, BM_MULTIPLY, BM_COLOR_BURN, BM_LINEAR_BURN, BM_SUBTRACT, BM_DARKER,
    BM_LIGHTEN, BM_SCREEN, BM_COLOR_DODGE, BM_GLOW_DODGE, BM_ADD, BM_ADD_GLOW, BM_LIGHTER,
    BM_OVERLAY, BM_SOFT_LIGHT, BM_HARD_LIGHT, BM_VIVID_LIGHT, BM_LINEAR_LIGHT, BM_PIN_LIGHT, BM_HARD_MIX,
    BM_DIFFERENCE, BM_EXCLUSION, BM_DIVIDE,
    BM_HUE, BM_SATURATION, BM_COLOR, BM_LUMINOSITY,
    BM_PASS_THROUGH, BM_COUNT,
    BM_ERASE = 100, BM_BEHIND = 101   // used by brushes only
};

// opacity 0..255, mask optional (one byte per pixel).
// atop keeps the destination alpha, for clipping and transparency lock.
void blendRow(uint8_t* dst, const uint8_t* src, int n, int mode, int opacity, const uint8_t* mask, bool atop);

enum Adjust {
    ADJ_NONE, ADJ_BRIGHT_CONTRAST, ADJ_HSL, ADJ_LEVELS, ADJ_CURVE, ADJ_COLOR_BALANCE,
    ADJ_POSTERIZE, ADJ_INVERT, ADJ_THRESHOLD, ADJ_GRADIENT_MAP
};

// Prepared adjustment, so lookup tables are built once and not per row.
struct AdjustFx {
    int type = 0;
    float p[8] = {0};
    uint8_t lut[3][256];
    uint8_t map[256][3];
    AdjustFx(int type, const float* params);
    void apply(uint8_t* row, int n) const;   // premultiplied in and out, alpha unchanged
};

void rgbToHsl(float r, float g, float b, float& h, float& s, float& l);
void hslToRgb(float h, float s, float l, float& r, float& g, float& b);

}  // namespace ink
