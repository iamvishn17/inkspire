#include "blend.h"

namespace ink {

static constexpr int CH = 256;
struct Px { float r[CH], g[CH], b[CH], a[CH]; };

// Every mode computes B(backdrop, source) per channel on unpremultiplied colour.
template <class F> static inline void sep(const Px& c, const Px& s, Px& o, int n, F f) {
    for (int i = 0; i < n; i++) o.r[i] = f(c.r[i], s.r[i]);
    for (int i = 0; i < n; i++) o.g[i] = f(c.g[i], s.g[i]);
    for (int i = 0; i < n; i++) o.b[i] = f(c.b[i], s.b[i]);
}

static inline float lum(float r, float g, float b) { return 0.3f * r + 0.59f * g + 0.11f * b; }

static inline void setLum(float& r, float& g, float& b, float l) {
    float d = l - lum(r, g, b);
    r += d; g += d; b += d;
    float L = lum(r, g, b), n = std::min({r, g, b}), x = std::max({r, g, b});
    if (n < 0) { float k = L / std::max(L - n, 1e-6f); r = L + (r - L) * k; g = L + (g - L) * k; b = L + (b - L) * k; }
    if (x > 1) { float k = (1 - L) / std::max(x - L, 1e-6f); r = L + (r - L) * k; g = L + (g - L) * k; b = L + (b - L) * k; }
}

static inline void setSat(float& r, float& g, float& b, float s) {
    float n = std::min({r, g, b}), x = std::max({r, g, b}), d = x - n;
    if (d < 1e-6f) { r = g = b = 0; return; }
    r = (r - n) * s / d; g = (g - n) * s / d; b = (b - n) * s / d;
}

static inline float satOf(float r, float g, float b) { return std::max({r, g, b}) - std::min({r, g, b}); }

static void compute(int mode, const Px& c, const Px& s, Px& o, int n) {
    auto mn = [](float a, float b) { return a < b ? a : b; };
    auto mx = [](float a, float b) { return a > b ? a : b; };
    switch (mode) {
        case BM_DARKEN: sep(c, s, o, n, [=](float b, float x) { return mn(b, x); }); break;
        case BM_MULTIPLY: sep(c, s, o, n, [](float b, float x) { return b * x; }); break;
        case BM_COLOR_BURN: sep(c, s, o, n, [=](float b, float x) { return b >= 0.9999f ? 1.f : 1.f - mn(1.f, (1.f - b) / mx(x, 1e-5f)); }); break;
        case BM_LINEAR_BURN: sep(c, s, o, n, [=](float b, float x) { return mx(0.f, b + x - 1.f); }); break;
        case BM_SUBTRACT: sep(c, s, o, n, [=](float b, float x) { return mx(0.f, b - x); }); break;
        case BM_LIGHTEN: sep(c, s, o, n, [=](float b, float x) { return mx(b, x); }); break;
        case BM_SCREEN: sep(c, s, o, n, [](float b, float x) { return b + x - b * x; }); break;
        case BM_COLOR_DODGE:
        case BM_GLOW_DODGE: sep(c, s, o, n, [=](float b, float x) { return b <= 0.0001f ? 0.f : mn(1.f, b / mx(1.f - x, 1e-5f)); }); break;
        case BM_ADD:
        case BM_ADD_GLOW: sep(c, s, o, n, [=](float b, float x) { return mn(1.f, b + x); }); break;
        case BM_OVERLAY: sep(c, s, o, n, [](float b, float x) { return b <= 0.5f ? 2 * b * x : 1 - 2 * (1 - b) * (1 - x); }); break;
        case BM_HARD_LIGHT: sep(c, s, o, n, [](float b, float x) { return x <= 0.5f ? 2 * b * x : 1 - 2 * (1 - b) * (1 - x); }); break;
        case BM_SOFT_LIGHT: sep(c, s, o, n, [](float b, float x) {
            float d = b <= 0.25f ? ((16 * b - 12) * b + 4) * b : std::sqrt(b);
            return x <= 0.5f ? b - (1 - 2 * x) * b * (1 - b) : b + (2 * x - 1) * (d - b); }); break;
        case BM_VIVID_LIGHT: sep(c, s, o, n, [=](float b, float x) {
            float burn = b >= 0.9999f ? 1.f : 1.f - mn(1.f, (1.f - b) / mx(2 * x, 1e-5f));
            float dodge = b <= 0.0001f ? 0.f : mn(1.f, b / mx(2 - 2 * x, 1e-5f));
            return x <= 0.5f ? burn : dodge; }); break;
        case BM_LINEAR_LIGHT: sep(c, s, o, n, [=](float b, float x) { return mn(1.f, mx(0.f, b + 2 * x - 1)); }); break;
        case BM_PIN_LIGHT: sep(c, s, o, n, [=](float b, float x) { return x <= 0.5f ? mn(b, 2 * x) : mx(b, 2 * x - 1); }); break;
        case BM_HARD_MIX: sep(c, s, o, n, [](float b, float x) { return b + x >= 1.f ? 1.f : 0.f; }); break;
        case BM_DIFFERENCE: sep(c, s, o, n, [](float b, float x) { return std::fabs(b - x); }); break;
        case BM_EXCLUSION: sep(c, s, o, n, [](float b, float x) { return b + x - 2 * b * x; }); break;
        case BM_DIVIDE: sep(c, s, o, n, [=](float b, float x) { return mn(1.f, b / mx(x, 1e-5f)); }); break;
        case BM_DARKER: case BM_LIGHTER: case BM_HUE: case BM_SATURATION: case BM_COLOR: case BM_LUMINOSITY:
            for (int i = 0; i < n; i++) {
                float cr = c.r[i], cg = c.g[i], cb = c.b[i], sr = s.r[i], sg = s.g[i], sb = s.b[i];
                float lc = lum(cr, cg, cb), ls = lum(sr, sg, sb);
                float r = sr, g = sg, b = sb;
                if (mode == BM_DARKER) { if (lc < ls) { r = cr; g = cg; b = cb; } }
                else if (mode == BM_LIGHTER) { if (lc > ls) { r = cr; g = cg; b = cb; } }
                else if (mode == BM_HUE) { setSat(r, g, b, satOf(cr, cg, cb)); setLum(r, g, b, lc); }
                else if (mode == BM_SATURATION) { r = cr; g = cg; b = cb; setSat(r, g, b, satOf(sr, sg, sb)); setLum(r, g, b, lc); }
                else if (mode == BM_COLOR) setLum(r, g, b, lc);
                else { r = cr; g = cg; b = cb; setLum(r, g, b, ls); }
                o.r[i] = r; o.g[i] = g; o.b[i] = b;
            }
            break;
        default: memcpy(&o, &s, sizeof(Px)); break;
    }
}

static inline void load(const uint8_t* p, Px& o, int n) {
    for (int i = 0; i < n; i++) {
        float a = p[i * 4 + 3], k = a > 0 ? 1.f / a : 0.f;
        o.r[i] = std::min(1.f, p[i * 4] * k);
        o.g[i] = std::min(1.f, p[i * 4 + 1] * k);
        o.b[i] = std::min(1.f, p[i * 4 + 2] * k);
        o.a[i] = a * (1.f / 255.f);
    }
}

// The common modes in 8/16-bit steps that compilers turn into NEON or SSE.
static inline uint8_t mul8(uint8_t a, uint8_t b) {
    uint16_t t = uint16_t(uint16_t(a) * b + 128);
    return uint8_t(uint16_t(t + (t >> 8)) >> 8);
}
static inline uint8_t adds(uint8_t a, uint8_t b) { uint16_t t = uint16_t(uint16_t(a) + b); return uint8_t(t > 255 ? 255 : t); }

static void fastRow(uint8_t* __restrict d, const uint8_t* __restrict src, int n, int mode, int opacity, const uint8_t* mask, bool atop) {
    alignas(16) uint8_t s[CH * 4], ia[CH * 4], da[CH * 4], k[CH * 4];
    const int N = n * 4;
    auto spread = [n](uint8_t* out, const uint8_t* in, int shift, uint32_t flip) {      // copy one channel to all four
        for (int i = 0; i < n; i++) { uint32_t v; memcpy(&v, in + i * 4, 4); v = ((v >> shift) & 255) * 0x01010101u ^ flip; memcpy(out + i * 4, &v, 4); }
    };
    if (mask) {
        for (int i = 0; i < n; i++) { uint32_t v = uint32_t(mask[i]) * 0x01010101u; memcpy(k + i * 4, &v, 4); }
        const uint8_t o = uint8_t(opacity);
        if (opacity < 255) for (int i = 0; i < N; i++) k[i] = mul8(k[i], o);
        for (int i = 0; i < N; i++) s[i] = mul8(src[i], k[i]);
    } else if (opacity < 255) { const uint8_t o = uint8_t(opacity); for (int i = 0; i < N; i++) s[i] = mul8(src[i], o); }
    else memcpy(s, src, size_t(N));
    if (mode == BM_BEHIND) {
        spread(ia, d, 24, 0xFFFFFFFFu);
        for (int i = 0; i < N; i++) d[i] = adds(d[i], mul8(s[i], ia[i]));
        return;
    }
    spread(ia, s, 24, 0xFFFFFFFFu);
    if (mode == BM_ERASE) { for (int i = 0; i < N; i++) d[i] = mul8(d[i], ia[i]); return; }
    if (mode == BM_MULTIPLY) {
        spread(da, d, 24, 0xFFFFFFFFu);
        for (int i = 0; i < n; i++) { da[i * 4 + 3] = 255; }      // alpha channel: s + d * (1 - s)
        for (int i = 0; i < N; i++) k[i] = d[i];
        for (int i = 0; i < n; i++) k[i * 4 + 3] = 0;
        for (int i = 0; i < N; i++) d[i] = adds(adds(mul8(s[i], k[i]), mul8(s[i], da[i])), mul8(d[i], ia[i]));
        return;
    }
    if (!atop) { for (int i = 0; i < N; i++) d[i] = adds(s[i], mul8(d[i], ia[i])); return; }
    spread(da, d, 24, 0);
    for (int i = 0; i < N; i++) d[i] = adds(mul8(s[i], da[i]), mul8(d[i], ia[i]));
    for (int i = 0; i < n; i++) d[i * 4 + 3] = da[i * 4];
}

void blendRow(uint8_t* dst, const uint8_t* src, int n, int mode, int opacity, const uint8_t* mask, bool atop) {
    if (opacity <= 0) return;
    if (mode == BM_NORMAL || mode == BM_PASS_THROUGH || mode == BM_ERASE || mode == BM_BEHIND || (mode == BM_MULTIPLY && !atop)) {
        if (atop && (mode == BM_ERASE || mode == BM_BEHIND)) return;
        for (int off = 0; off < n; off += CH) fastRow(dst + off * 4, src + off * 4, std::min(CH, n - off), mode, opacity, mask ? mask + off : nullptr, atop);
        return;
    }
    Px c, s, o;
    float op = opacity / 255.f;
    for (int off = 0; off < n; off += CH) {
        int m = std::min(CH, n - off);
        uint8_t* d = dst + off * 4;
        load(d, c, m);
        load(src + off * 4, s, m);
        if (mask) for (int i = 0; i < m; i++) s.a[i] *= op * mask[off + i] * (1.f / 255.f);
        else for (int i = 0; i < m; i++) s.a[i] *= op;
        compute(mode, c, s, o, m);
        const float* cc[3] = {c.r, c.g, c.b};
        const float* sc[3] = {s.r, s.g, s.b};
        const float* oc[3] = {o.r, o.g, o.b};
        for (int k = 0; k < 3; k++) {
            const float *C = cc[k], *S = sc[k], *O = oc[k];
            if (atop) for (int i = 0; i < m; i++) {
                float as = s.a[i];
                d[i * 4 + k] = uint8_t(c.a[i] * (as * O[i] + (1 - as) * C[i]) * 255.f + 0.5f);
            } else for (int i = 0; i < m; i++) {
                float as = s.a[i], ab = c.a[i];
                float v = (1 - ab) * as * S[i] + as * ab * O[i] + (1 - as) * ab * C[i];
                d[i * 4 + k] = uint8_t(std::min(1.f, v) * 255.f + 0.5f);
            }
        }
        if (!atop) for (int i = 0; i < m; i++)
            d[i * 4 + 3] = uint8_t((s.a[i] + c.a[i] - s.a[i] * c.a[i]) * 255.f + 0.5f);
    }
}

// --- adjustments --------------------------------------------------------------------
void rgbToHsl(float r, float g, float b, float& h, float& s, float& l) {
    float mx = std::max({r, g, b}), mn = std::min({r, g, b}), d = mx - mn;
    l = (mx + mn) / 2;
    if (d < 1e-6f) { h = s = 0; return; }
    s = l > 0.5f ? d / (2 - mx - mn) : d / (mx + mn);
    if (mx == r) h = (g - b) / d + (g < b ? 6 : 0);
    else if (mx == g) h = (b - r) / d + 2;
    else h = (r - g) / d + 4;
    h /= 6;
}

static float hue2(float p, float q, float t) {
    if (t < 0) t += 1;
    if (t > 1) t -= 1;
    if (t < 1 / 6.f) return p + (q - p) * 6 * t;
    if (t < 0.5f) return q;
    if (t < 2 / 3.f) return p + (q - p) * (2 / 3.f - t) * 6;
    return p;
}

void hslToRgb(float h, float s, float l, float& r, float& g, float& b) {
    if (s <= 0) { r = g = b = l; return; }
    float q = l < 0.5f ? l * (1 + s) : l + s - l * s, p = 2 * l - q;
    r = hue2(p, q, h + 1 / 3.f); g = hue2(p, q, h); b = hue2(p, q, h - 1 / 3.f);
}

static uint8_t u8(float v) { return uint8_t(clampf(v, 0, 1) * 255.f + 0.5f); }

AdjustFx::AdjustFx(int ty, const float* q) : type(ty) {
    memcpy(p, q, sizeof p);
    for (int i = 0; i < 256; i++) {
        float x = i / 255.f, v[3] = {x, x, x};
        switch (type) {
            case ADJ_BRIGHT_CONTRAST: {      // -1..1 each
                float k = p[1] >= 0 ? 1 + p[1] * 3 : 1 + p[1];
                v[0] = v[1] = v[2] = (x - 0.5f) * k + 0.5f + p[0] * 0.5f;
                break;
            }
            case ADJ_LEVELS: {               // inBlack, gamma, inWhite, outBlack, outWhite
                float t = clampf((x - p[0]) / std::max(0.004f, p[2] - p[0]), 0, 1);
                v[0] = v[1] = v[2] = p[3] + std::pow(t, 1 / clampf(p[1], 0.05f, 10)) * (p[4] - p[3]);
                break;
            }
            case ADJ_CURVE: {                // outputs at 0, .25, .5, .75, 1
                float f = x * 4;
                int k = clampi(int(f), 0, 3);
                float t = f - k, y0 = p[std::max(k - 1, 0)], y1 = p[k], y2 = p[k + 1], y3 = p[std::min(k + 2, 4)];
                if (k == 0) y0 = 2 * y1 - y2;
                if (k == 3) y3 = 2 * y2 - y1;
                v[0] = v[1] = v[2] = 0.5f * (2 * y1 + (y2 - y0) * t + (2 * y0 - 5 * y1 + 4 * y2 - y3) * t * t +
                                             (3 * y1 - y0 - 3 * y2 + y3) * t * t * t);
                break;
            }
            case ADJ_COLOR_BALANCE: {        // red, green, blue shift -1..1, strongest in the midtones
                float m = 1 - std::fabs(2 * x - 1) * 0.6f;
                for (int c = 0; c < 3; c++) v[c] = x + p[c] * 0.4f * m;
                break;
            }
            case ADJ_POSTERIZE: {
                float n = std::max(2.f, std::round(p[0]));
                v[0] = v[1] = v[2] = std::min(n - 1, std::floor(x * n)) / (n - 1);
                break;
            }
            case ADJ_INVERT: v[0] = v[1] = v[2] = 1 - x; break;
            default: break;
        }
        for (int c = 0; c < 3; c++) lut[c][i] = u8(v[c]);
        if (type == ADJ_GRADIENT_MAP) for (int c = 0; c < 3; c++) map[i][c] = u8(p[c] + (p[3 + c] - p[c]) * x);
        if (type == ADJ_THRESHOLD) for (int c = 0; c < 3; c++) map[i][c] = x >= p[0] ? 255 : 0;
    }
}

void AdjustFx::apply(uint8_t* row, int n) const {
    if (type == ADJ_NONE) return;
    for (int i = 0; i < n; i++) {
        uint8_t* d = row + i * 4;
        int a = d[3];
        if (!a) continue;
        int c[3];
        for (int k = 0; k < 3; k++) c[k] = a == 255 ? d[k] : std::min(255, (d[k] * 255 + a / 2) / a);
        if (type == ADJ_HSL) {
            float h, s, l, r, g, b;
            rgbToHsl(c[0] / 255.f, c[1] / 255.f, c[2] / 255.f, h, s, l);
            h += p[0]; h -= std::floor(h);
            s = clampf(p[1] >= 0 ? s + (1 - s) * p[1] * s * 2 : s * (1 + p[1]), 0, 1);
            hslToRgb(h, s, l, r, g, b);
            float t = p[2] >= 0 ? 1.f : 0.f, w = std::fabs(p[2]);
            c[0] = u8(r + (t - r) * w); c[1] = u8(g + (t - g) * w); c[2] = u8(b + (t - b) * w);
        } else if (type == ADJ_GRADIENT_MAP || type == ADJ_THRESHOLD) {
            const uint8_t* m = map[(c[0] * 77 + c[1] * 151 + c[2] * 28) >> 8];
            c[0] = m[0]; c[1] = m[1]; c[2] = m[2];
        } else for (int k = 0; k < 3; k++) c[k] = lut[k][c[k]];
        for (int k = 0; k < 3; k++) d[k] = uint8_t(div255(c[k] * a));
    }
}

}  // namespace ink
