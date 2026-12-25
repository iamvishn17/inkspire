// Procedural brush tips and paper textures. Everything here is generated, no image assets.
#include "brush.h"

namespace ink {

static uint32_t h2(int x, int y, uint32_t seed) {
    uint32_t h = uint32_t(x) * 374761393u + uint32_t(y) * 668265263u + seed * 2246822519u;
    h = (h ^ (h >> 13)) * 1274126177u;
    return h ^ (h >> 16);
}
static float hf(int x, int y, uint32_t s) { return float(h2(x, y, s) & 0xFFFFFF) / 16777215.f; }

// Value noise that repeats every `period` cells.
static float noise(float x, float y, int period, uint32_t seed, int periodY = 0) {
    if (!periodY) periodY = period;
    int xi = int(std::floor(x)), yi = int(std::floor(y));
    float fx = x - xi, fy = y - yi;
    fx = fx * fx * (3 - 2 * fx); fy = fy * fy * (3 - 2 * fy);
    auto w = [](int v, int p) { v %= p; return v < 0 ? v + p : v; };
    int xa = w(xi, period), xb = w(xi + 1, period), ya = w(yi, periodY), yb = w(yi + 1, periodY);
    float a = hf(xa, ya, seed), b = hf(xb, ya, seed), c = hf(xa, yb, seed), d = hf(xb, yb, seed);
    return a + (b - a) * fx + (c - a) * fy + (a - b - c + d) * fx * fy;
}
static float fbm(float u, float v, int cells, int oct, uint32_t seed) {   // u, v in 0..1, tileable
    float s = 0, amp = 0.5f, tot = 0;
    for (int i = 0; i < oct; i++) { s += amp * noise(u * cells, v * cells, cells, seed + uint32_t(i)); tot += amp; amp *= 0.55f; cells *= 2; }
    return s / tot;
}
static float sstep(float a, float b, float x) { float t = clampf((x - a) / (b - a), 0, 1); return t * t * (3 - 2 * t); }
static uint8_t b8(float v) { return uint8_t(clampf(v, 0, 1) * 255 + 0.5f); }

static std::map<int, std::vector<uint8_t>> gCustom;
static std::mutex gTipMu;

void setCustomTip(int id, const uint8_t* a) {
    std::lock_guard<std::mutex> g(gTipMu);
    gCustom[id].assign(a, a + TIP_SIZE * TIP_SIZE);
}

static void makeTip(int id, uint8_t* o) {
    const int N = TIP_SIZE;
    struct Blob { float x, y, r, a; };
    std::vector<Blob> blobs;
    auto rnd = [&](int i, int k) { return hf(i, k, uint32_t(id) * 97u + 5u); };
    auto ring = [&](int n, float rmin, float rmax, float spread) {
        for (int i = 0; i < n; i++) {
            float a = rnd(i, 0) * 6.2832f, d = std::sqrt(rnd(i, 1)) * spread;
            blobs.push_back({std::cos(a) * d, std::sin(a) * d, rmin + (rmax - rmin) * rnd(i, 2) * rnd(i, 3), 0.55f + 0.45f * rnd(i, 4)});
        }
    };
    if (id == 2) ring(230, 0.03f, 0.085f, 0.9f);       // bristles
    if (id == 4) { ring(46, 0.012f, 0.16f, 0.88f); }   // splatter
    if (id == 11) ring(260, 0.008f, 0.022f, 0.95f);    // spray
    for (int y = 0; y < N; y++) for (int x = 0; x < N; x++) {
        float u = (x + 0.5f) / N * 2 - 1, v = (y + 0.5f) / N * 2 - 1, r = std::sqrt(u * u + v * v), m = 0;
        float tu = (x + 0.5f) / N, tv = (y + 0.5f) / N;
        switch (id) {
            case 1: m = sstep(0.0f, 0.02f, 0.93f - std::max(std::fabs(u), std::fabs(v))); break;              // flat square
            case 2: case 4: case 11:
                for (auto& b : blobs) { float d = std::hypot(u - b.x, v - b.y); m = std::max(m, b.a * sstep(b.r, b.r * 0.55f, d)); }
                break;
            case 3: {  // charcoal
                float n = fbm(tu, tv, 14, 4, 31), e = 0.94f - 0.22f * fbm(tu, tv, 5, 2, 77);
                m = sstep(0.40f, 0.62f, n) * sstep(e, e - 0.18f, r);
                break;
            }
            case 5: {  // chalk, blocky and broken
                float n = fbm(tu, tv, 26, 3, 9), d = std::max(std::fabs(u) * 1.02f, std::fabs(v) * 1.5f);
                m = sstep(0.34f, 0.58f, n) * sstep(0.95f, 0.8f, d + 0.12f * fbm(tu, tv, 8, 2, 4));
                break;
            }
            case 6: {  // dry flat brush: streaks along x, broken ends
                float s = noise(tv * 34, 3.5f, 64, 21) * 0.7f + noise(tv * 90, 9.5f, 128, 22) * 0.3f;
                float end = 0.95f - 0.35f * noise(tv * 40, 1.5f, 64, 23);
                m = sstep(0.36f, 0.62f, s) * sstep(end, end - 0.15f, std::fabs(u)) * sstep(0.95f, 0.88f, std::fabs(v)) * (0.75f + 0.25f * fbm(tu, tv, 20, 2, 6));
                break;
            }
            case 7: {  // leaf
                float w = 0.46f * std::sin(clampf((u + 0.95f) / 1.9f, 0, 1) * 3.1416f) * (1.12f - 0.25f * u);
                m = sstep(0.0f, 0.03f, w - std::fabs(v)) * (std::fabs(v) < 0.018f + 0.01f * (1 - u) ? 0.35f : 1.f);
                break;
            }
            case 8: {  // four-point sparkle
                float k = std::pow(std::fabs(u), 0.55f) + std::pow(std::fabs(v), 0.55f);
                m = std::max(sstep(1.0f, 0.86f, k), 0.85f * std::exp(-r * r * 22));
                break;
            }
            case 9: m = sstep(0.32f, 0.8f, fbm(tu, tv, 5, 5, 51) + 0.32f * (1 - r)) * sstep(1.0f, 0.25f, r); break;   // cloud
            case 10: {  // grass tuft
                for (int i = 0; i < 13; i++) {
                    float bx = (rnd(i, 5) - 0.5f) * 0.7f, lean = (rnd(i, 6) - 0.5f) * 1.5f, H = 0.8f + rnd(i, 7) * 1.05f, t = (0.95f - v) / H;
                    if (t < 0 || t > 1) continue;
                    float cx = bx + lean * t * t * 0.75f, w = 0.045f * (1 - t) + 0.004f;
                    m = std::max(m, sstep(w + 0.012f, w, std::fabs(u - cx)) * (0.7f + 0.3f * rnd(i, 8)));
                }
                break;
            }
            case 12: {  // watercolour blot
                float a = std::atan2(v, u), e = 0.82f + 0.10f * std::sin(a * 3 + 1) + 0.05f * std::sin(a * 7) + 0.05f * (fbm(tu, tv, 9, 3, 13) - 0.5f);
                m = sstep(e, e - 0.10f, r) * (0.72f + 0.28f * fbm(tu, tv, 6, 3, 17));
                break;
            }
            case 13: {  // sponge
                float n = fbm(tu, tv, 9, 4, 61);
                m = sstep(0.46f, 0.56f, n) * sstep(0.98f, 0.6f, r + 0.15f * fbm(tu, tv, 5, 2, 8));
                break;
            }
            default: m = sstep(1.0f, 0.97f, r); break;
        }
        o[y * N + x] = b8(m);
    }
}

const uint8_t* builtinTip(int id) {
    std::lock_guard<std::mutex> g(gTipMu);
    if (id >= 100) { auto it = gCustom.find(id); if (it != gCustom.end()) return it->second.data(); id = 1; }
    static std::map<int, std::vector<uint8_t>> cache;
    auto& v = cache[id];
    if (v.empty()) { v.resize(TIP_SIZE * TIP_SIZE); makeTip(id, v.data()); }
    return v.data();
}

static void makeGrain(int id, std::vector<uint8_t>& o) {
    const int N = GRAIN_SIZE;
    std::vector<float> f(size_t(N * N));
    for (int y = 0; y < N; y++) for (int x = 0; x < N; x++) {
        float u = (x + 0.5f) / N, v = (y + 0.5f) / N, m = 1;
        switch (id) {
            case 1: m = 0.55f * fbm(u, v, 128, 2, 3) + 0.45f * fbm(u, v, 48, 2, 8); break;                  // drawing paper
            case 2: {                                                                                       // canvas weave
                float a = std::sin(u * 6.28318f * 64), b = std::sin(v * 6.28318f * 64);
                bool over = (int(u * 64) + int(v * 64)) & 1;
                m = 0.5f + 0.32f * (over ? std::fabs(a) : std::fabs(b)) - 0.12f + 0.3f * (fbm(u, v, 90, 2, 5) - 0.5f);
                break;
            }
            case 3: m = fbm(u, v, 40, 4, 12); break;                                                         // cold-press watercolour
            case 4: m = 0.6f * fbm(u, v, 80, 3, 41) + 0.4f * hf(x, y, 9); break;                             // rough charcoal paper
            case 5: m = 0.35f + 0.65f * hf(x / 2, y / 2, 4); break;                                          // fine noise
            case 6: { float a = noise(u * 24, v * 256, 24, 6, 256); m = 0.55f * a + 0.45f * noise(u * 8, v * 128, 8, 2, 128); break; }  // laid fibres
            case 7: { float a = std::fmod(u * 64, 1.f) - 0.5f, b = std::fmod(v * 64, 1.f) - 0.5f; m = 1 - 1.6f * std::sqrt(a * a + b * b); break; }  // dots
            case 8: m = 0.52f * noise(u * 256, v * 256, 256, 71) + 0.28f * hf(x, y, 72) + 0.20f * fbm(u, v, 48, 2, 73); break;           // pencil tooth
            default: break;
        }
        f[size_t(y * N + x)] = m;
    }
    // stretch to the full range so strength behaves the same for every paper
    std::vector<float> s(f);
    std::sort(s.begin(), s.end());
    float lo = s[s.size() / 100], hi = s[s.size() * 99 / 100];
    if (hi - lo < 1e-4f) { lo = 0; hi = 1; }
    o.resize(size_t(N * N));
    for (size_t i = 0; i < f.size(); i++) o[i] = b8((f[i] - lo) / (hi - lo));
}

const uint8_t* grainTexture(int id) {
    std::lock_guard<std::mutex> g(gTipMu);
    static std::map<int, std::vector<uint8_t>> cache;
    auto& v = cache[clampi(id, 0, GRAIN_COUNT - 1)];
    if (v.empty()) makeGrain(clampi(id, 0, GRAIN_COUNT - 1), v);
    return v.data();
}

}  // namespace ink
