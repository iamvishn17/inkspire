// Fills, selections, gradients, transforms, filters and canvas operations.
#include "engine.h"

namespace ink {

static uint32_t unpremulArgb(const uint8_t* p) {
    int a = p[3];
    if (!a) return 0;
    auto c = [&](int i) { return uint32_t(std::min(255, (p[i] * 255 + a / 2) / a)); };
    return uint32_t(a) << 24 | c(0) << 16 | c(1) << 8 | c(2);
}

// Runs f(tileKey, output) for many tiles in parallel and keeps the non-empty results.
static Surface buildTiles(int ch, const std::vector<uint64_t>& ks, const std::function<bool(uint64_t, uint8_t*)>& f) {
    Surface out(ch);
    const size_t B = 64;
    for (size_t off = 0; off < ks.size(); off += B) {
        size_t n = std::min(B, ks.size() - off);
        std::vector<uint8_t*> p(n);
        std::vector<char> ok(n, 0);
        for (size_t i = 0; i < n; i++) p[i] = out.edit(ks[off + i]);
        parallelFor(int(n), [&](int i) { ok[size_t(i)] = f(ks[off + size_t(i)], p[size_t(i)]) && !allZero(p[size_t(i)], out.tileBytes()); });
        for (size_t i = 0; i < n; i++) if (!ok[i]) out.t.erase(ks[off + i]);
        TilePool::get().trim();
    }
    return out;
}

static std::vector<uint64_t> tilesIn(const IRect& r) {
    std::vector<uint64_t> v;
    forTiles(r, [&](int x, int y) { v.push_back(tkey(x, y)); });
    return v;
}

static std::vector<uint64_t> tilesAround(const Surface& s, int pad, const IRect& limit) {
    std::set<uint64_t> k;
    for (auto& e : s.t) forTiles(keyRect(e.first).grow(pad).clip(limit), [&](int x, int y) { k.insert(tkey(x, y)); });
    return {k.begin(), k.end()};
}

// Fetch that repeats the edge pixels of `limit`, so filters do not fade out at the canvas border.
static void fetchClamped(const Surface& s, const IRect& r, const IRect& limit, uint8_t* d, int st) {
    IRect in = r.clip(limit);
    if (in.empty()) { memset(d, 0, size_t(st * r.h())); return; }
    s.fetch(in, d + (in.y0 - r.y0) * st + (in.x0 - r.x0) * s.ch, st);
    int ch = s.ch;
    for (int y = in.y0 - r.y0; y < in.y1 - r.y0; y++) {
        uint8_t* row = d + y * st;
        for (int x = 0; x < in.x0 - r.x0; x++) memcpy(row + x * ch, row + (in.x0 - r.x0) * ch, size_t(ch));
        for (int x = in.x1 - r.x0; x < r.w(); x++) memcpy(row + x * ch, row + (in.x1 - r.x0 - 1) * ch, size_t(ch));
    }
    for (int y = 0; y < in.y0 - r.y0; y++) memcpy(d + y * st, d + (in.y0 - r.y0) * st, size_t(r.w() * ch));
    for (int y = in.y1 - r.y0; y < r.h(); y++) memcpy(d + y * st, d + (in.y1 - r.y0 - 1) * st, size_t(r.w() * ch));
}

// ---------------------------------------------------------------- painting through a mask
void Engine::paintMask(const Surface& m, uint32_t argb, float opacity, int blend) {
    Layer& l = mut(cur_.active);
    bool onMask = cur_.editMask && l.hasMask;
    int op = int(clampf(opacity, 0, 1) * 255 + 0.5f), a = argb >> 24;
    uint8_t c[4] = {uint8_t(div255(int((argb >> 16) & 255) * a)), uint8_t(div255(int((argb >> 8) & 255) * a)), uint8_t(div255(int(argb & 255) * a)), uint8_t(a)};
    uint8_t row[TS * 4];
    for (int i = 0; i < TS * 4; i++) row[i] = c[i & 3];
    int hide = 255 - ((int((argb >> 16) & 255) * 77 + int((argb >> 8) & 255) * 151 + int(argb & 255) * 28) >> 8);
    for (uint64_t k : m.keys()) {
        const uint8_t* s = cur_.sel ? cur_.sel->get(k) : nullptr;
        if (cur_.sel && !s) continue;
        if (!onMask && l.alphaLock && !l.px.get(k)) continue;
        const uint8_t* q = m.get(k);
        uint8_t* d = onMask ? l.mask.edit(k) : l.px.edit(k);
        uint8_t mm[TS];
        for (int y = 0; y < TS; y++) {
            for (int x = 0; x < TS; x++) mm[x] = s ? uint8_t(div255(q[y * TS + x] * s[y * TS + x])) : q[y * TS + x];
            if (onMask) for (int x = 0; x < TS; x++) { int t = div255(mm[x] * op); d[y * TS + x] = uint8_t(div255(hide * t + d[y * TS + x] * (255 - t))); }
            else blendRow(d + y * TS * 4, row, TS, blend, op, mm, l.alphaLock);
        }
        (onMask ? l.mask : l.px).pruneIfEmpty(k);
        markDirty(keyRect(k));
    }
    TilePool::get().trim();
}

// ---------------------------------------------------------------- flood fill
std::shared_ptr<Surface> Engine::floodMask(int sx, int sy, const FillOptions& o) {
    auto out = std::make_shared<Surface>(1);
    if (sx < 0 || sy < 0 || sx >= cur_.w || sy >= cur_.h) return out;
    const IRect B = cur_.bounds();
    std::vector<LayerPtr> refs;
    int source = o.source;
    if (source == 2) {
        for (auto& l : cur_.layers) if (l->reference || l->type == LT_GROUP) refs.push_back(l);
        bool any = false;
        for (auto& l : refs) any = any || (l->reference && l->type != LT_GROUP);
        if (!any) source = 0;
    }
    const Layer* act = find(cur_.active);
    // reference pixels are produced one tile at a time, on demand
    std::vector<LayerPtr> keep = cur_.layers;
    bool paper = cur_.paperOn;
    if (source == 2) { cur_.layers = refs; cur_.paperOn = false; }
    beginRender();
    auto loadRef = [&](uint64_t k, uint8_t* buf) {
        IRect r = keyRect(k).clip(B);
        memset(buf, 0, TS * TS * 4);
        if (source == 1) { if (const uint8_t* p = act->px.get(k)) memcpy(buf, p, TS * TS * 4); }
        else renderRect(r, buf, TS * 4);
    };
    std::vector<uint8_t> tmp(TS * TS * 4);
    loadRef(tkey(sx >> TSH, sy >> TSH), tmp.data());
    uint8_t want[4];
    memcpy(want, tmp.data() + ((sy & 255) * TS + (sx & 255)) * 4, 4);
    const int tol = int(clampf(o.tolerance, 0, 1) * 255 + 0.5f);

    auto classify = [&](uint64_t k, const uint8_t* buf, uint8_t* pass) {
        IRect r = keyRect(k).clip(B);
        for (int y = 0; y < TS; y++) for (int x = 0; x < TS; x++) {
            const uint8_t* p = buf + (y * TS + x) * 4;
            int d = std::max(std::max(std::abs(p[0] - want[0]), std::abs(p[1] - want[1])), std::max(std::abs(p[2] - want[2]), std::abs(p[3] - want[3])));
            pass[y * TS + x] = d <= tol && x < r.w() && y < r.h();
        }
    };

    if (!o.contiguous) {
        *out = buildTiles(1, tilesIn(B), [&](uint64_t k, uint8_t* d) {
            std::vector<uint8_t> b(TS * TS * 4);
            loadRef(k, b.data());
            classify(k, b.data(), d);
            for (int i = 0; i < TS * TS; i++) d[i] = d[i] ? 255 : 0;
            return true;
        });
    } else {
        std::unordered_map<uint64_t, std::vector<uint8_t>> pass, shut;
        auto passOf = [&](uint64_t k) -> std::vector<uint8_t>& {
            auto& v = pass[k];
            if (v.empty()) {
                v.assign(TS * TS, 0);
                loadRef(k, tmp.data());
                classify(k, tmp.data(), v.data());
                if ((pass.size() & 63) == 0) TilePool::get().trim();
            }
            return v;
        };
        const IRect TB{0, 0, (cur_.w + TS - 1) >> TSH, (cur_.h + TS - 1) >> TSH};
        auto inGrid = [&](int tx, int ty) { return tx >= 0 && ty >= 0 && tx < TB.x1 && ty < TB.y1; };
        int gap = clampi(o.gap, 0, 40);
        // With gap closing, a pixel is open only if everything within `gap` of it is open.
        auto openOf = [&](uint64_t k) -> std::vector<uint8_t>& {
            if (!gap) return passOf(k);
            auto& v = shut[k];
            if (!v.empty()) return v;
            int g = gap, N = TS + 2 * g, tx = keyX(k), ty = keyY(k);
            std::vector<uint8_t> a(size_t(N * N), 1), b(size_t(N * N), 1);
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                if (!inGrid(tx + i, ty + j)) continue;
                auto& p = passOf(tkey(tx + i, ty + j));
                for (int y = 0; y < N; y++) {
                    int py = y - g - j * TS;
                    if (py < 0 || py >= TS) continue;
                    for (int x = std::max(0, i * TS + g); x < std::min(N, i * TS + g + TS); x++) {
                        int px = x - g - i * TS, gx = (tx + i) * TS + px, gy = (ty + j) * TS + py;
                        a[size_t(y * N + x)] = gx < cur_.w && gy < cur_.h ? p[size_t(py * TS + px)] : 1;
                    }
                }
            }
            for (int y = 0; y < N; y++) { int run = N; for (int x = 0; x < N; x++) { run = a[size_t(y * N + x)] ? run + 1 : 0; if (x >= 2 * g) b[size_t(y * N + x - g)] = run > 2 * g; } }
            v.assign(TS * TS, 0);
            for (int x = 0; x < TS; x++) { int run = 0; for (int y = 0; y < N; y++) { run = b[size_t(y * N + x + g)] ? run + 1 : 0; if (y >= 2 * g) v[size_t((y - 2 * g) * TS + x)] = run > 2 * g; } }
            auto& p = passOf(k);
            for (size_t i = 0; i < v.size(); i++) v[i] = v[i] && p[i];
            return v;
        };
        uint64_t k0 = tkey(sx >> TSH, sy >> TSH);
        size_t s0 = size_t((sy & 255) * TS + (sx & 255));
        while (gap > 0 && !openOf(k0)[s0]) { gap = gap / 2; shut.clear(); }

        std::unordered_map<uint64_t, std::vector<uint16_t>> seeds;
        std::vector<uint64_t> work{k0};
        seeds[k0].push_back(uint16_t(s0));
        std::vector<uint16_t> stack;
        while (!work.empty()) {
            uint64_t k = work.back();
            work.pop_back();
            std::vector<uint16_t> sd;
            sd.swap(seeds[k]);
            if (sd.empty()) continue;
            const auto& open = openOf(k);
            uint8_t* f = out->edit(k);
            stack.clear();
            for (uint16_t s : sd) if (open[s] && !f[s]) stack.push_back(s);
            if (stack.empty()) continue;
            uint8_t edge[4][TS] = {{0}};
            while (!stack.empty()) {
                int s = stack.back();
                stack.pop_back();
                if (f[s]) continue;
                int y = s >> 8, x0 = s & 255, x1 = x0;
                const uint8_t* q = open.data() + y * TS;
                uint8_t* r = f + y * TS;
                while (x0 > 0 && q[x0 - 1] && !r[x0 - 1]) x0--;
                while (x1 < 255 && q[x1 + 1] && !r[x1 + 1]) x1++;
                memset(r + x0, 255, size_t(x1 - x0 + 1));
                if (x0 == 0) edge[0][y] = 1;
                if (x1 == 255) edge[1][y] = 1;
                for (int dy = -1; dy <= 1; dy += 2) {
                    int yy = y + dy;
                    if (yy < 0 || yy > 255) { for (int x = x0; x <= x1; x++) edge[dy < 0 ? 2 : 3][x] = 1; continue; }
                    const uint8_t* q2 = open.data() + yy * TS;
                    const uint8_t* r2 = f + yy * TS;
                    for (int x = x0; x <= x1; x++) if (q2[x] && !r2[x]) { stack.push_back(uint16_t(yy * TS + x)); while (x <= x1 && q2[x] && !r2[x]) x++; }
                }
            }
            int tx = keyX(k), ty = keyY(k);
            static const int DX[4] = {-1, 1, 0, 0}, DY[4] = {0, 0, -1, 1};
            for (int e = 0; e < 4; e++) {
                if (!inGrid(tx + DX[e], ty + DY[e])) continue;
                uint64_t nk = tkey(tx + DX[e], ty + DY[e]);
                bool any = false;
                const uint8_t* nf = out->get(nk);
                for (int i = 0; i < TS; i++) if (edge[e][i]) {
                    int s = e == 0 ? i * TS + 255 : e == 1 ? i * TS : e == 2 ? 255 * TS + i : i;
                    if (nf && nf[s]) continue;
                    seeds[nk].push_back(uint16_t(s));
                    any = true;
                }
                if (any) work.push_back(nk);
            }
        }
        if (gap > 0) {      // give back what the gap test held off, without crossing lines
            struct Pt { int x, y; };
            std::vector<Pt> cur, nxt;
            auto filled = [&](int x, int y) { return out->at1(x, y) != 0; };
            for (uint64_t k : out->keys()) {
                IRect r = keyRect(k).clip(B);
                const uint8_t* f = out->get(k);
                for (int y = r.y0; y < r.y1; y++) for (int x = r.x0; x < r.x1; x++) {
                    if (!f[(y & 255) * TS + (x & 255)]) continue;
                    if (!filled(x - 1, y) || !filled(x + 1, y) || !filled(x, y - 1) || !filled(x, y + 1)) cur.push_back({x, y});
                }
            }
            for (int step = 0; step < gap + 1 && !cur.empty(); step++) {
                nxt.clear();
                for (Pt p : cur) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                    if (i && j && (step & 1)) continue;
                    int x = p.x + i, y = p.y + j;
                    if (x < 0 || y < 0 || x >= cur_.w || y >= cur_.h || filled(x, y)) continue;
                    uint64_t k = tkey(x >> TSH, y >> TSH);
                    size_t s = size_t((y & 255) * TS + (x & 255));
                    if (!passOf(k)[s]) continue;
                    out->edit(k)[s] = 255;
                    nxt.push_back({x, y});
                }
                cur.swap(nxt);
            }
        }
    }
    cur_.layers = keep;
    cur_.paperOn = paper;
    if (o.expand) *out = morph(*out, o.expand, B);
    if (o.antialias && !out->t.empty()) {
        Surface src = *out;
        *out = buildTiles(1, tilesAround(src, 1, B), [&](uint64_t k, uint8_t* d) {
            IRect r = keyRect(k);
            uint8_t b[(TS + 2) * (TS + 2)];
            fetchClamped(src, r.grow(1), B, b, TS + 2);
            for (int y = 0; y < TS; y++) for (int x = 0; x < TS; x++) {
                const uint8_t* p = b + (y + 1) * (TS + 2) + x + 1;
                int s = p[-1] + p[1] + p[-TS - 2] + p[TS + 2];
                d[y * TS + x] = p[0] ? p[0] : uint8_t(s / 5);     // soften outward only
            }
            IRect c = r.clip(B);
            for (int y = 0; y < TS; y++) for (int x = 0; x < TS; x++) if (x >= c.w() || y >= c.h()) d[y * TS + x] = 0;
            return true;
        });
    }
    return out;
}

bool Engine::floodFill(int x, int y, uint32_t argb, const FillOptions& o) {
    std::string why;
    if (!canPaint(why)) { blockReason_ = why; return false; }
    auto m = floodMask(x, y, o);
    if (m->t.empty()) return false;
    push("Fill");
    paintMask(*m, argb, 1, BM_NORMAL);
    return true;
}

// ---------------------------------------------------------------- polygons
std::shared_ptr<Surface> Engine::polygonMask(const float* xy, int n, bool aa) {
    auto out = std::make_shared<Surface>(1);
    if (n < 3) return out;
    float x0 = 1e9f, y0 = 1e9f, x1 = -1e9f, y1 = -1e9f;
    struct E { float x0, y0, x1, y1; int w; };
    std::vector<E> es;
    for (int i = 0; i < n; i++) {
        const float *a = xy + i * 2, *b = xy + ((i + 1) % n) * 2;
        x0 = std::min(x0, a[0]); x1 = std::max(x1, a[0]); y0 = std::min(y0, a[1]); y1 = std::max(y1, a[1]);
        if (a[1] == b[1]) continue;
        if (a[1] < b[1]) es.push_back({a[0], a[1], b[0], b[1], 1}); else es.push_back({b[0], b[1], a[0], a[1], -1});
    }
    IRect box = IRect{int(std::floor(x0)), int(std::floor(y0)), int(std::ceil(x1)) + 1, int(std::ceil(y1)) + 1}.clip(cur_.bounds());
    if (box.empty()) return out;
    int ty0 = box.y0 >> TSH, rows = ((box.y1 - 1) >> TSH) - ty0 + 1, tx0 = box.x0 >> TSH, cols = ((box.x1 - 1) >> TSH) - tx0 + 1;
    const int SUB = aa ? 4 : 1;
    for (int tr = 0; tr < rows; tr++) {
        std::vector<uint8_t*> tiles;
        for (int c = 0; c < cols; c++) tiles.push_back(out->edit(tx0 + c, ty0 + tr));
        IRect band = IRect{box.x0, (ty0 + tr) * TS, box.x1, (ty0 + tr + 1) * TS}.clip(box);
        std::vector<E> local;
        for (auto& e : es) if (e.y1 > band.y0 && e.y0 < band.y1) local.push_back(e);
        const int CH = 16;
        parallelFor((band.h() + CH - 1) / CH, [&](int part) {
            std::vector<float> acc(size_t(box.w() + 3)), dif(size_t(box.w() + 3));
            std::vector<std::pair<float, int>> xs;
            for (int y = band.y0 + part * CH; y < std::min(band.y1, band.y0 + (part + 1) * CH); y++) {
                std::fill(acc.begin(), acc.end(), 0.f);
                std::fill(dif.begin(), dif.end(), 0.f);
                for (int s = 0; s < SUB; s++) {
                    float sy = y + (s + 0.5f) / SUB;
                    xs.clear();
                    for (auto& e : local) if (sy >= e.y0 && sy < e.y1) xs.push_back({e.x0 + (e.x1 - e.x0) * (sy - e.y0) / (e.y1 - e.y0), e.w});
                    std::sort(xs.begin(), xs.end());
                    int wind = 0;
                    for (size_t i = 0; i + 1 < xs.size(); i++) {
                        wind += xs[i].second;
                        if (!wind) continue;
                        float a = clampf(xs[i].first - box.x0, 0, float(box.w())), b = clampf(xs[i + 1].first - box.x0, 0, float(box.w()));
                        if (!aa) { a = std::round(a); b = std::round(b); }
                        if (b <= a) continue;
                        int ia = int(a), ib = int(b);
                        if (ia == ib) acc[size_t(ia)] += b - a;
                        else { acc[size_t(ia)] += ia + 1 - a; dif[size_t(ia + 1)] += 1; dif[size_t(ib)] -= 1; acc[size_t(ib)] += b - ib; }
                    }
                }
                float run = 0;
                for (int i = 0; i < box.w(); i++) {
                    run += dif[size_t(i)];
                    int x = box.x0 + i;
                    tiles[size_t((x >> TSH) - tx0)][(y & 255) * TS + (x & 255)] = uint8_t(clampf((acc[size_t(i)] + run) / SUB, 0, 1) * 255 + 0.5f);
                }
            }
        });
        for (int c = 0; c < cols; c++) out->pruneIfEmpty(tkey(tx0 + c, ty0 + tr));
    }
    return out;
}

void Engine::fillPolygon(const float* xy, int n, uint32_t argb, bool aa, float opacity) {
    std::string why;
    if (!canPaint(why)) return;
    auto m = polygonMask(xy, n, aa);
    if (m->t.empty()) return;
    push("Fill shape");
    paintMask(*m, argb, opacity, BM_NORMAL);
}

// ---------------------------------------------------------------- selections
void Engine::setSel(std::shared_ptr<Surface> s) {
    if (s && s->t.empty()) s.reset();
    cur_.sel = std::move(s);
    selVersion++;
}

void Engine::combineSelection(std::shared_ptr<Surface> m, int op, const char* name) {
    push(name);
    if (op == SEL_REPLACE || !cur_.sel) { setSel(op == SEL_SUBTRACT || op == SEL_INTERSECT ? nullptr : m); return; }
    auto r = std::make_shared<Surface>(*cur_.sel);
    std::set<uint64_t> ks;
    for (auto& e : r->t) ks.insert(e.first);
    for (auto& e : m->t) ks.insert(e.first);
    for (uint64_t k : ks) {
        const uint8_t* b = m->get(k);
        if (!b && op != SEL_INTERSECT) continue;
        if (op != SEL_ADD && !r->t.count(k)) continue;
        uint8_t* a = r->edit(k);
        for (int i = 0; i < TS * TS; i++) {
            int v = b ? b[i] : 0;
            a[i] = op == SEL_ADD ? std::max<uint8_t>(a[i], uint8_t(v)) : op == SEL_SUBTRACT ? uint8_t(div255(a[i] * (255 - v))) : uint8_t(div255(a[i] * v));
        }
        r->pruneIfEmpty(k);
    }
    setSel(r);
}

void Engine::selectPolygon(const float* xy, int n, int op, bool aa, float feather) {
    auto m = polygonMask(xy, n, aa);
    if (feather > 0.5f) *m = boxBlur(*m, feather, cur_.bounds());
    combineSelection(m, op, "Select");
}
void Engine::selectWand(int x, int y, int op, const FillOptions& o) { combineSelection(floodMask(x, y, o), op, "Auto select"); }

void Engine::selectAll() {
    float q[8] = {0, 0, float(cur_.w), 0, float(cur_.w), float(cur_.h), 0, float(cur_.h)};
    combineSelection(polygonMask(q, 4, false), SEL_REPLACE, "Select all");
}
void Engine::deselect() { if (cur_.sel) { push("Deselect"); setSel(nullptr); } }

void Engine::invertSelection() {
    if (!cur_.sel) { selectAll(); return; }
    push("Invert selection");
    auto s = cur_.sel;
    auto r = std::make_shared<Surface>(1);
    *r = buildTiles(1, tilesIn(cur_.bounds()), [&](uint64_t k, uint8_t* d) {
        const uint8_t* p = s->get(k);
        IRect c = keyRect(k).clip(cur_.bounds());
        for (int y = 0; y < c.h(); y++) for (int x = 0; x < c.w(); x++) d[y * TS + x] = uint8_t(255 - (p ? p[y * TS + x] : 0));
        return true;
    });
    setSel(r);
}
void Engine::growSelection(int px) {
    if (!cur_.sel || !px) return;
    push(px > 0 ? "Expand selection" : "Shrink selection");
    setSel(std::make_shared<Surface>(morph(*cur_.sel, px, cur_.bounds())));
}
void Engine::featherSelection(float r) {
    if (!cur_.sel) return;
    push("Feather selection");
    setSel(std::make_shared<Surface>(boxBlur(*cur_.sel, r, cur_.bounds())));
}
void Engine::selectFromLayer(int id, int op) {
    if (!find(id)) return;
    auto m = std::make_shared<Surface>(1);
    for (int t : targets(id)) {
        const Surface& p = find(t)->px;
        for (uint64_t k : p.keys()) {
            const uint8_t* s = p.get(k);
            uint8_t* d = m->edit(k);
            for (int i = 0; i < TS * TS; i++) d[i] = std::max(d[i], s[i * 4 + 3]);
        }
    }
    combineSelection(m, op, "Select layer pixels");
}
void Engine::selectColor(uint32_t argb, float tol, int op) {
    beginRender();
    int c[3] = {int(argb >> 16) & 255, int(argb >> 8) & 255, int(argb) & 255}, t = int(clampf(tol, 0, 1) * 255);
    auto m = std::make_shared<Surface>(1);
    *m = buildTiles(1, tilesIn(cur_.bounds()), [&](uint64_t k, uint8_t* d) {
        IRect r = keyRect(k).clip(cur_.bounds());
        std::vector<uint8_t> b(TS * TS * 4, 0);
        renderRect(r, b.data(), TS * 4);
        for (int y = 0; y < r.h(); y++) for (int x = 0; x < r.w(); x++) {
            const uint8_t* p = b.data() + (y * TS + x) * 4;
            if (!p[3]) continue;
            uint32_t q = unpremulArgb(p);
            int e = std::max({std::abs(int(q >> 16 & 255) - c[0]), std::abs(int(q >> 8 & 255) - c[1]), std::abs(int(q & 255) - c[2])});
            d[y * TS + x] = e <= t ? 255 : e <= t + 12 ? uint8_t(255 - (e - t) * 21) : 0;
        }
        return true;
    });
    combineSelection(m, op, "Select colour");
}

// ---------------------------------------------------------------- mask morphology and blur
static void hmax(const uint8_t* in, uint8_t* out, int n, int r, uint8_t* pre, uint8_t* suf) {   // van Herk, out[i] = max in[i-r..i+r]
    int w = 2 * r + 1;
    for (int i = 0; i < n; i++) pre[i] = i % w ? std::max(pre[i - 1], in[i]) : in[i];
    for (int i = n - 1; i >= 0; i--) suf[i] = (i % w == w - 1 || i == n - 1) ? in[i] : std::max(suf[i + 1], in[i]);
    for (int i = r; i < n - r; i++) out[i] = std::max(suf[i - r], pre[i + r]);
}

Surface morph(const Surface& s, int px, const IRect& limit) {
    int r = clampi(std::abs(px), 0, 200);
    if (!r) return s;
    bool shrink = px < 0;
    std::vector<uint64_t> ks = shrink ? s.keys() : tilesAround(s, r, limit);
    return buildTiles(1, ks, [&](uint64_t k, uint8_t* d) {
        int N = TS + 2 * r;
        const size_t U = size_t(N);
        std::vector<uint8_t> a(U * U), h(U), p(U), q(U);
        s.fetch(keyRect(k).grow(r), a.data(), N);
        if (shrink) for (auto& v : a) v = uint8_t(255 - v);
        uint8_t lo = 255, hi = 0;
        for (uint8_t v : a) { lo = std::min(lo, v); hi = std::max(hi, v); }
        memset(d, 0, TS * TS);
        if (lo == hi) memset(d, hi, TS * TS);
        else for (int dy = -r; dy <= r; dy++) {
            int hw = int(std::sqrt(float(r * r - dy * dy)) + 0.5f);
            for (int y = 0; y < TS; y++) {
                hmax(a.data() + (y + r + dy) * N, h.data(), N, hw, p.data(), q.data());
                uint8_t* o = d + y * TS;
                for (int x = 0; x < TS; x++) o[x] = std::max(o[x], h[size_t(x + r)]);
            }
        }
        if (shrink) for (int i = 0; i < TS * TS; i++) d[i] = uint8_t(255 - d[i]);
        IRect c = keyRect(k).clip(limit);
        for (int y = 0; y < TS; y++) for (int x = 0; x < TS; x++) if (x >= c.w() || y >= c.h()) d[y * TS + x] = 0;
        return true;
    });
}

Surface halve(const Surface& s) {
    std::set<uint64_t> k;
    for (auto& e : s.t) k.insert(tkey(keyX(e.first) >> 1, keyY(e.first) >> 1));
    int ch = s.ch;
    return buildTiles(ch, {k.begin(), k.end()}, [&, ch](uint64_t key, uint8_t* d) {
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++) {
            const uint8_t* p = s.get(keyX(key) * 2 + i, keyY(key) * 2 + j);
            for (int y = 0; y < TS / 2; y++) {
                uint8_t* o = d + ((y + j * TS / 2) * TS + i * TS / 2) * ch;
                if (!p) { memset(o, 0, size_t(TS / 2 * ch)); continue; }
                const uint8_t *a = p + y * 2 * TS * ch, *b = a + TS * ch;
                for (int x = 0; x < TS / 2; x++) for (int c = 0; c < ch; c++)
                    o[x * ch + c] = uint8_t((a[x * 2 * ch + c] + a[(x * 2 + 1) * ch + c] + b[x * 2 * ch + c] + b[(x * 2 + 1) * ch + c] + 2) >> 2);
            }
        }
        return true;
    });
}

Surface boxBlur(const Surface& s, float radius, const IRect& limit) {
    if (radius < 0.3f) return s;
    if (radius > 24) {      // big blurs run at half size, which looks identical and is far faster
        IRect half{limit.x0 >> 1, limit.y0 >> 1, (limit.x1 + 1) >> 1, (limit.y1 + 1) >> 1};
        const int c = s.ch;
        std::set<uint64_t> k;
        for (auto& e : s.t) k.insert(tkey(keyX(e.first) >> 1, keyY(e.first) >> 1));
        // both steps repeat the border pixels, so the canvas edge does not darken
        Surface small = buildTiles(c, {k.begin(), k.end()}, [&, c](uint64_t key, uint8_t* d) {
            IRect r = keyRect(key), two{r.x0 * 2, r.y0 * 2, r.x1 * 2, r.y1 * 2};
            std::vector<uint8_t> in(size_t(4 * TS * TS * c));
            fetchClamped(s, two, limit, in.data(), 2 * TS * c);
            for (int y = 0; y < TS; y++) for (int x = 0; x < TS; x++) {
                if (r.x0 + x >= half.x1 || r.y0 + y >= half.y1) continue;
                const uint8_t *a = in.data() + (y * 2 * 2 * TS + x * 2) * c, *b = a + 2 * TS * c;
                for (int i = 0; i < c; i++) d[(y * TS + x) * c + i] = uint8_t((a[i] + a[i + c] + b[i] + b[i + c] + 2) >> 2);
            }
            return true;
        });
        Surface b = boxBlur(small, radius / 2, half);
        std::set<uint64_t> o;
        for (auto& e : b.t) { IRect r = keyRect(e.first).grow(1); forTiles(IRect{r.x0 * 2, r.y0 * 2, r.x1 * 2, r.y1 * 2}.clip(limit), [&](int x, int y) { o.insert(tkey(x, y)); }); }
        return buildTiles(c, {o.begin(), o.end()}, [&, c](uint64_t key, uint8_t* d) {
            IRect r = keyRect(key), src = IRect{r.x0 >> 1, r.y0 >> 1, r.x1 >> 1, r.y1 >> 1}.grow(1), in = r.clip(limit);
            const int st = src.w() * c;
            std::vector<uint8_t> q(size_t(st * src.h()));
            fetchClamped(b, src, half, q.data(), st);
            for (int y = in.y0; y < in.y1; y++) for (int x = in.x0; x < in.x1; x++) {
                int sx = (x >> 1) - src.x0, sy = (y >> 1) - src.y0, nx = x & 1 ? c : -c, ny = y & 1 ? st : -st;
                const uint8_t* p = q.data() + sy * st + sx * c;
                for (int i = 0; i < c; i++) d[((y & 255) * TS + (x & 255)) * c + i] = uint8_t((9 * p[i] + 3 * p[i + nx] + 3 * p[i + ny] + p[i + nx + ny] + 8) >> 4);
            }
            return true;
        });
    }
    // three box passes approximate a gaussian; sigma is half the radius
    float sig = radius * 0.5f, w = std::sqrt(12 * sig * sig / 3 + 1);
    int r0 = std::max(0, int((w - 1) / 2)), ch = s.ch;
    float frac = (w - (2 * r0 + 1)) / 2;
    int pad = 3 * (r0 + 1);
    return buildTiles(ch, tilesAround(s, pad, limit), [&, ch](uint64_t k, uint8_t* d) {
        int N = TS + 2 * pad;
        std::vector<uint8_t> in(size_t(N * N * ch));
        fetchClamped(s, keyRect(k).grow(pad), limit, in.data(), N * ch);
        std::vector<float> a(in.begin(), in.end()), b(a.size());
        float inv = 1 / w;
        for (int pass = 0; pass < 3; pass++) {
            for (int y = 0; y < N; y++) for (int c = 0; c < ch; c++) {
                const float* p = a.data() + (y * N) * ch + c;
                float* q = b.data() + (y * N) * ch + c;
                auto P = [&](int x) { return p[clampi(x, 0, N - 1) * ch]; };
                float run = 0;
                for (int x = -r0; x <= r0; x++) run += P(x);
                for (int x = 0; x < N; x++) { q[x * ch] = (run + frac * (P(x - r0 - 1) + P(x + r0 + 1))) * inv; run += P(x + r0 + 1) - P(x - r0); }
            }
            std::vector<float> run(size_t(N * ch), 0.f);
            auto R = [&](int y) { return b.data() + clampi(y, 0, N - 1) * N * ch; };
            for (int y = -r0; y <= r0; y++) { const float* p = R(y); for (int x = 0; x < N * ch; x++) run[size_t(x)] += p[x]; }
            for (int y = 0; y < N; y++) {
                const float *e0 = R(y - r0 - 1), *e1 = R(y + r0 + 1), *out0 = R(y - r0);
                float* q = a.data() + y * N * ch;
                for (int x = 0; x < N * ch; x++) { q[x] = (run[size_t(x)] + frac * (e0[x] + e1[x])) * inv; run[size_t(x)] += e1[x] - out0[x]; }
            }
        }
        IRect c = keyRect(k).clip(limit);
        for (int y = 0; y < TS; y++) for (int x = 0; x < TS; x++) for (int i = 0; i < ch; i++)
            d[(y * TS + x) * ch + i] = x < c.w() && y < c.h() ? uint8_t(clampf(a[size_t(((y + pad) * N + x + pad) * ch + i)] + 0.5f, 0, 255)) : 0;
        return true;
    });
}

// ---------------------------------------------------------------- matrices and resampling
Mat Mat::translate(double x, double y) { Mat r; r.m[2] = x; r.m[5] = y; return r; }
Mat Mat::scale(double x, double y) { Mat r; r.m[0] = x; r.m[4] = y; return r; }
Mat Mat::rotate(double a) { Mat r; r.m[0] = r.m[4] = std::cos(a); r.m[1] = -std::sin(a); r.m[3] = std::sin(a); return r; }
Mat Mat::operator*(const Mat& o) const {
    Mat r;
    for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) { r.m[i * 3 + j] = 0; for (int k = 0; k < 3; k++) r.m[i * 3 + j] += m[i * 3 + k] * o.m[k * 3 + j]; }
    return r;
}
bool Mat::invert(Mat& o) const {
    double c00 = m[4] * m[8] - m[5] * m[7], c01 = m[5] * m[6] - m[3] * m[8], c02 = m[3] * m[7] - m[4] * m[6];
    double d = m[0] * c00 + m[1] * c01 + m[2] * c02;
    if (std::fabs(d) < 1e-14) return false;
    double k = 1 / d;
    o.m[0] = c00 * k; o.m[1] = (m[2] * m[7] - m[1] * m[8]) * k; o.m[2] = (m[1] * m[5] - m[2] * m[4]) * k;
    o.m[3] = c01 * k; o.m[4] = (m[0] * m[8] - m[2] * m[6]) * k; o.m[5] = (m[2] * m[3] - m[0] * m[5]) * k;
    o.m[6] = c02 * k; o.m[7] = (m[1] * m[6] - m[0] * m[7]) * k; o.m[8] = (m[0] * m[4] - m[1] * m[3]) * k;
    return true;
}
void Mat::map(double x, double y, double& ox, double& oy) const {
    double w = m[6] * x + m[7] * y + m[8];
    if (std::fabs(w) < 1e-12) w = 1e-12;
    ox = (m[0] * x + m[1] * y + m[2]) / w;
    oy = (m[3] * x + m[4] * y + m[5]) / w;
}
double Mat::scaleHint() const { return std::sqrt(std::fabs(m[0] * m[4] - m[1] * m[3])) / std::max(1e-9, std::fabs(m[8])); }

bool Mat::quad(const IRect& f, const double* c, Mat& out) {
    // unit square to quad, then rect to unit square
    double x0 = c[0], y0 = c[1], x1 = c[2], y1 = c[3], x2 = c[4], y2 = c[5], x3 = c[6], y3 = c[7];
    double sx = x0 - x1 + x2 - x3, sy = y0 - y1 + y2 - y3;
    double dx1 = x1 - x2, dx2 = x3 - x2, dy1 = y1 - y2, dy2 = y3 - y2, den = dx1 * dy2 - dx2 * dy1;
    if (std::fabs(den) < 1e-9 || f.empty()) return false;
    double g = (sx * dy2 - dx2 * sy) / den, h = (dx1 * sy - sx * dy1) / den;
    Mat q;
    q.m[0] = x1 - x0 + g * x1; q.m[1] = x3 - x0 + h * x3; q.m[2] = x0;
    q.m[3] = y1 - y0 + g * y1; q.m[4] = y3 - y0 + h * y3; q.m[5] = y0;
    q.m[6] = g; q.m[7] = h; q.m[8] = 1;
    // a folded quad has no sensible image
    for (int i = 0; i < 4; i++) { double u = i == 1 || i == 2, v = i >= 2; if (g * u + h * v + 1 <= 1e-4) return false; }
    out = q * Mat::scale(1.0 / f.w(), 1.0 / f.h()) * Mat::translate(-f.x0, -f.y0);
    return true;
}

Surface transformSurface(const Surface& src0, const Mat& m0, const IRect& limit, bool fine) {
    Surface out(src0.ch);
    if (src0.t.empty()) return out;
    Mat m = m0;
    Surface shrunk(src0.ch);
    const Surface* sp = &src0;
    IRect sb = src0.tileBounds();
    double sc = m.scaleHint();
    // average down first, so shrinking does not skip pixels
    for (int i = 0; i < 6 && sc < (fine ? 0.6 : 0.5); i++) { shrunk = halve(*sp); sp = &shrunk; m = m * Mat::scale(2, 2); sc *= 2; sb = shrunk.tileBounds(); }
    const Surface& src = *sp;
    Mat inv;
    if (!m.invert(inv)) return out;
    double x0 = 1e18, y0 = 1e18, x1 = -1e18, y1 = -1e18;
    bool wild = false;
    for (int i = 0; i < 4; i++) {
        double px = i & 1 ? sb.x1 : sb.x0, py = i & 2 ? sb.y1 : sb.y0, ox, oy;
        if (m.m[6] * px + m.m[7] * py + m.m[8] <= 1e-6) wild = true;
        m.map(px, py, ox, oy);
        x0 = std::min(x0, ox); x1 = std::max(x1, ox); y0 = std::min(y0, oy); y1 = std::max(y1, oy);
    }
    IRect box = limit;
    if (!wild) {
        auto ci = [](double v) { return int(std::max(-1e8, std::min(1e8, v))); };
        box = IRect{ci(std::floor(x0)) - 1, ci(std::floor(y0)) - 1, ci(std::ceil(x1)) + 1, ci(std::ceil(y1)) + 1}.clip(limit);
    }
    const int ch = src.ch;
    bool affine = m.m[6] == 0 && m.m[7] == 0;
    double iw = 1 / inv.m[8];
    bool unit = affine && std::fabs(std::fabs(inv.m[0] * iw) + std::fabs(inv.m[1] * iw) - 1) < 1e-9 && std::fabs(inv.m[0] * inv.m[1]) < 1e-9 &&
                std::fabs(sc - 1) < 1e-9 && std::fabs(inv.m[2] * iw - std::round(inv.m[2] * iw)) < 1e-6 && std::fabs(inv.m[5] * iw - std::round(inv.m[5] * iw)) < 1e-6;
    bool cubic = fine && !unit;
    return buildTiles(ch, tilesIn(box), [&](uint64_t k, uint8_t* d) {
        IRect r = keyRect(k).clip(limit);
        // skip tiles that cannot see the source
        if (affine) {
            double a0 = 1e18, b0 = 1e18, a1 = -1e18, b1 = -1e18;
            for (int i = 0; i < 4; i++) { double ox, oy; inv.map(i & 1 ? r.x1 : r.x0, i & 2 ? r.y1 : r.y0, ox, oy); a0 = std::min(a0, ox); a1 = std::max(a1, ox); b0 = std::min(b0, oy); b1 = std::max(b1, oy); }
            if (a1 < sb.x0 - 2 || b1 < sb.y0 - 2 || a0 > sb.x1 + 2 || b0 > sb.y1 + 2) return false;
        }
        struct { uint64_t k; const uint8_t* p; bool ok; } cache[4] = {{0, nullptr, false}, {0, nullptr, false}, {0, nullptr, false}, {0, nullptr, false}};
        static const uint8_t zero[4] = {0, 0, 0, 0};
        auto at = [&](int x, int y) -> const uint8_t* {
            int tx = x >> TSH, ty = y >> TSH, s = (tx & 1) | (ty & 1) << 1;
            uint64_t q = tkey(tx, ty);
            if (!cache[s].ok || cache[s].k != q) { cache[s].k = q; cache[s].p = src.get(q); cache[s].ok = true; }
            return cache[s].p ? cache[s].p + ((y & 255) * TS + (x & 255)) * ch : zero;
        };
        for (int y = r.y0; y < r.y1; y++) {
            uint8_t* o = d + ((y & 255) * TS + (r.x0 & 255)) * ch;
            for (int x = r.x0; x < r.x1; x++, o += ch) {
                double u, v;
                if (affine) { double X = x + 0.5, Y = y + 0.5; u = (inv.m[0] * X + inv.m[1] * Y + inv.m[2]) * iw; v = (inv.m[3] * X + inv.m[4] * Y + inv.m[5]) * iw; }
                else inv.map(x + 0.5, y + 0.5, u, v);
                u -= 0.5; v -= 0.5;
                if (u < sb.x0 - 2 || v < sb.y0 - 2 || u > sb.x1 + 1 || v > sb.y1 + 1) continue;
                if (unit) { const uint8_t* p = at(int(std::lround(u)), int(std::lround(v))); for (int c = 0; c < ch; c++) o[c] = p[c]; continue; }
                int xi = int(std::floor(u)), yi = int(std::floor(v));
                float fx = float(u - xi), fy = float(v - yi);
                float s[4] = {0, 0, 0, 0};
                if (!cubic) {
                    const uint8_t *a = at(xi, yi), *b = at(xi + 1, yi), *e = at(xi, yi + 1), *f = at(xi + 1, yi + 1);
                    // pointers above stay valid: tiles are not evicted while workers run
                    for (int c = 0; c < ch; c++) s[c] = (a[c] * (1 - fx) + b[c] * fx) * (1 - fy) + (e[c] * (1 - fx) + f[c] * fx) * fy;
                } else {
                    auto w4 = [](float t, float* w) {
                        w[0] = ((-0.5f * t + 1) * t - 0.5f) * t; w[1] = (1.5f * t - 2.5f) * t * t + 1;
                        w[2] = ((-1.5f * t + 2) * t + 0.5f) * t; w[3] = (0.5f * t - 0.5f) * t * t; };
                    float wx[4], wy[4];
                    w4(fx, wx); w4(fy, wy);
                    for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++) { const uint8_t* p = at(xi + i - 1, yi + j - 1); float w = wx[i] * wy[j]; for (int c = 0; c < ch; c++) s[c] += p[c] * w; }
                }
                for (int c = 0; c < ch; c++) o[c] = uint8_t(clampf(s[c] + 0.5f, 0, 255));
                if (ch == 4) for (int c = 0; c < 3; c++) o[c] = std::min(o[c], o[3]);
            }
        }
        return true;
    });
}

// ---------------------------------------------------------------- free transform
static IRect roomFor(const DocState& d) { return d.bounds().grow(std::max(512, std::min(4096, std::max(d.w, d.h) / 2))); }

bool Engine::transformBegin(IRect& b) {
    Layer* l = find(cur_.active);
    if (tf_ || fx_ || !l) return false;
    if (l->locked) { blockReason_ = "This layer is locked"; return false; }
    auto t = std::make_unique<Transform>();
    t->ids = targets(cur_.active);
    t->sel = cur_.sel;
    for (int id : t->ids) {
        Layer* q = find(id);
        if (q->type != LT_RASTER) continue;
        Surface s = q->px, rest(4);
        if (cur_.sel) {
            rest = q->px;
            s = Surface(4);
            for (uint64_t k : q->px.keys()) {
                const uint8_t* m = cur_.sel->get(k);
                if (!m) continue;
                const uint8_t* p = q->px.get(k);
                uint8_t *a = s.edit(k), *r = rest.edit(k);
                for (int i = 0; i < TS * TS; i++) for (int c = 0; c < 4; c++) { a[i * 4 + c] = uint8_t(div255(p[i * 4 + c] * m[i])); r[i * 4 + c] = uint8_t(p[i * 4 + c] - a[i * 4 + c]); }
                s.pruneIfEmpty(k);
                rest.pruneIfEmpty(k);
            }
        } else if (q->hasMask) t->mask.emplace(id, q->mask);
        t->bounds.add(s.tightBounds());
        t->src.emplace(id, std::move(s));
        t->rest.emplace(id, std::move(rest));
    }
    if (t->bounds.empty()) { blockReason_ = cur_.sel ? "Nothing on this layer inside the selection" : "This layer is empty"; return false; }
    push("Transform");
    b = t->bounds;
    tf_ = std::move(t);
    return true;
}

void Engine::transformUpdate(const Mat& m, bool preview) {
    if (!tf_) return;
    IRect lim = roomFor(cur_);
    for (auto& e : tf_->src) {
        Surface o = transformSurface(e.second, m, preview ? cur_.bounds() : lim, !preview);
        const Surface& rest = tf_->rest.at(e.first);
        for (uint64_t k : rest.keys()) {
            if (!o.t.count(k)) { o.t[k] = rest.t.at(k); continue; }
            const uint8_t* over = o.get(k);
            std::vector<uint8_t> tmp(rest.get(k), rest.get(k) + TS * TS * 4);
            blendRow(tmp.data(), over, TS * TS, BM_NORMAL, 255, nullptr, false);
            memcpy(o.edit(k), tmp.data(), tmp.size());
        }
        Layer& l = mut(e.first);
        for (auto& q : l.px.t) markDirty(keyRect(q.first));
        for (auto& q : o.t) markDirty(keyRect(q.first));
        l.px = std::move(o);
        auto mk = tf_->mask.find(e.first);
        if (mk != tf_->mask.end()) { l.mask = transformSurface(mk->second, m, lim, !preview); markAll(); }
    }
    if (tf_->sel) setSel(std::make_shared<Surface>(transformSurface(*tf_->sel, m, cur_.bounds(), !preview)));
    TilePool::get().trim();
}

void Engine::transformEnd(bool commit) {
    if (!tf_) return;
    tf_.reset();
    if (!commit && !undo_.empty()) { DocState s = undo_.back().s; undo_.pop_back(); restore(std::move(s)); }
    changed();
}

// ---------------------------------------------------------------- whole-canvas operations
void Engine::remapAll(const char* name, const Mat& m, int w, int h, bool fine) {
    push(name);
    DocState next = cur_;
    next.w = w; next.h = h;
    IRect lim = roomFor(next);
    for (auto& l : cur_.layers) {
        int id = l->id;
        Layer& q = mut(id);
        q.px = transformSurface(q.px, m, lim, fine);
        if (q.hasMask) q.mask = transformSurface(q.mask, m, lim, fine);
    }
    cur_.w = w; cur_.h = h;
    setSel(nullptr);
    symX_ = w / 2.f; symY_ = h / 2.f;
    markAll();
}
void Engine::cropTo(int x, int y, int w, int h) {
    w = clampi(w, 1, MAX_DIM); h = clampi(h, 1, MAX_DIM);
    remapAll("Canvas size", Mat::translate(-x, -y), w, h, false);
}
void Engine::resizeImage(int w, int h) {
    w = clampi(w, 1, MAX_DIM); h = clampi(h, 1, MAX_DIM);
    remapAll("Image size", Mat::scale(double(w) / cur_.w, double(h) / cur_.h), w, h, true);
}
void Engine::rotateCanvas(int q) {
    q = ((q % 4) + 4) % 4;
    if (!q) return;
    Mat r;
    if (q == 1) { r.m[0] = 0; r.m[1] = -1; r.m[2] = cur_.h; r.m[3] = 1; r.m[4] = 0; }
    else if (q == 2) { r.m[0] = -1; r.m[2] = cur_.w; r.m[4] = -1; r.m[5] = cur_.h; }
    else { r.m[0] = 0; r.m[1] = 1; r.m[3] = -1; r.m[4] = 0; r.m[5] = cur_.w; }
    remapAll("Rotate canvas", r, q == 2 ? cur_.w : cur_.h, q == 2 ? cur_.h : cur_.w, false);
}
void Engine::flipCanvas(bool hz) {
    Mat r;
    if (hz) { r.m[0] = -1; r.m[2] = cur_.w; } else { r.m[4] = -1; r.m[5] = cur_.h; }
    remapAll("Flip canvas", r, cur_.w, cur_.h, false);
}

// ---------------------------------------------------------------- clipboard and imports
int Engine::pasteBitmap(const uint8_t* rgba, int w, int h, int stride, int x, int y, const std::string& name) {
    int id = addLayer(LT_RASTER, name);
    if (!id) return 0;
    undo_.back().name = "Import image";
    Layer& l = mut(id);
    l.px.store({x, y, x + w, y + h}, rgba, stride);
    for (auto& e : l.px.t) markDirty(keyRect(e.first));
    TilePool::get().trim();
    return id;
}

bool Engine::copyToClipboard(bool cut, bool merged) {
    Surface s(4);
    if (merged) {
        beginRender();
        s = buildTiles(4, tilesIn(cur_.bounds()), [&](uint64_t k, uint8_t* d) { renderRect(keyRect(k).clip(cur_.bounds()), d, TS * 4); return true; });
    } else {
        Layer* l = find(cur_.active);
        if (!l || l->type != LT_RASTER) return false;
        s = l->px;
    }
    if (cur_.sel) for (uint64_t k : s.keys()) {
        const uint8_t* m = cur_.sel->get(k);
        if (!m) { s.t.erase(k); continue; }
        uint8_t* p = s.edit(k);
        for (int i = 0; i < TS * TS; i++) for (int c = 0; c < 4; c++) p[i * 4 + c] = uint8_t(div255(p[i * 4 + c] * m[i]));
        s.pruneIfEmpty(k);
    }
    if (s.t.empty()) return false;
    clip_ = std::move(s);
    if (cut && !merged) { clearLayer(cur_.active); undo_.back().name = "Cut"; }
    return true;
}

int Engine::pasteClipboard() {
    if (clip_.t.empty()) return 0;
    int id = addLayer(LT_RASTER, "Pasted");
    if (!id) return 0;
    undo_.back().name = "Paste";
    Layer& l = mut(id);
    l.px = clip_;
    if (cur_.sel) setSel(nullptr);
    for (auto& e : l.px.t) markDirty(keyRect(e.first));
    return id;
}

int Engine::layerFromSelection(bool cut) {
    Surface keep = clip_;
    int src = cur_.active, id = 0;
    if (copyToClipboard(false, false)) {
        auto sel = cur_.sel;
        id = pasteClipboard();
        if (cut && id) {
            cur_.sel = sel;
            Layer& l = mut(src);
            for (uint64_t k : l.px.keys()) {
                const uint8_t* m = sel ? sel->get(k) : nullptr;
                if (sel && !m) continue;
                uint8_t* p = l.px.edit(k);
                for (int i = 0; i < TS * TS; i++) for (int c = 0; c < 4; c++) p[i * 4 + c] = uint8_t(div255(p[i * 4 + c] * (255 - (m ? m[i] : 255))));
                l.px.pruneIfEmpty(k);
                markDirty(keyRect(k));
            }
            setSel(nullptr);
        }
        undo_.back().name = cut ? "Cut to new layer" : "Copy to new layer";
    }
    clip_ = std::move(keep);
    return id;
}

// ---------------------------------------------------------------- gradient
void Engine::gradient(float x0, float y0, float x1, float y1, int kind, const uint32_t* st, const float* pos, int n, bool live, int blend, float opacity) {
    std::string why;
    if (!canPaint(why) || n < 1) { blockReason_ = why; return; }
    if (!gradLive_) push("Gradient");
    const Layer* before = nullptr;
    for (auto& l : undo_.back().s.layers) if (l->id == cur_.active) before = l.get();
    gradLive_ = live;
    if (!before) return;
    Layer& l = mut(cur_.active);
    const bool onMask = cur_.editMask && l.hasMask;
    float lutf[1024][4];
    for (int i = 0; i < 1024; i++) {
        float t = i / 1023.f;
        int a = 0;
        while (a + 1 < n && pos[a + 1] < t) a++;
        int b = std::min(a + 1, n - 1);
        float k = b == a || pos[b] <= pos[a] ? 0 : clampf((t - pos[a]) / (pos[b] - pos[a]), 0, 1);
        float c[4];
        float aa = float(st[a] >> 24), ab = float(st[b] >> 24), al = aa + (ab - aa) * k;
        for (int q = 0; q < 3; q++) {
            float va = float((st[a] >> (16 - q * 8)) & 255), vb = float((st[b] >> (16 - q * 8)) & 255);
            c[q] = al > 0 ? (va * aa * (1 - k) + vb * ab * k) / al : 0;
            lutf[i][q] = c[q] * al / 255.f;
        }
        lutf[i][3] = al;
    }
    float dx = x1 - x0, dy = y1 - y0, L2 = std::max(1e-3f, dx * dx + dy * dy), L = std::sqrt(L2), A = std::atan2(dy, dx);
    std::vector<uint64_t> ks;
    forTiles(cur_.bounds(), [&](int tx, int ty) {
        uint64_t k = tkey(tx, ty);
        if (cur_.sel && !cur_.sel->t.count(k)) return;
        if (!onMask && l.alphaLock && !before->px.t.count(k)) return;
        ks.push_back(k);
    });
    int op = int(clampf(opacity, 0, 1) * 255 + 0.5f);
    Surface& dst = onMask ? l.mask : l.px;
    const Surface& base = onMask ? before->mask : before->px;
    auto dither = [](int x, int y) { float f = 0.06711056f * (x & 1023) + 0.00583715f * (y & 1023); f = 52.9829189f * (f - std::floor(f)); return f - std::floor(f); };
    for (size_t off = 0; off < ks.size(); off += 64) {
        size_t cnt = std::min<size_t>(64, ks.size() - off);
        std::vector<uint8_t*> out(cnt);
        for (size_t i = 0; i < cnt; i++) out[i] = dst.edit(ks[off + i]);
        parallelFor(int(cnt), [&](int i) {
            uint64_t k = ks[off + size_t(i)];
            IRect r = keyRect(k).clip(cur_.bounds());
            const uint8_t *b = base.get(k), *s = cur_.sel ? cur_.sel->get(k) : nullptr;
            uint8_t* d = out[size_t(i)];
            uint8_t row[TS * 4];
            for (int y = r.y0; y < r.y1; y++) {
                for (int x = r.x0; x < r.x1; x++) {
                    float px = x + 0.5f - x0, py = y + 0.5f - y0, t;
                    if (kind == 1) t = std::sqrt(px * px + py * py) / L;
                    else if (kind == 2) { t = (std::atan2(py, px) - A) / 6.2831853f; t -= std::floor(t); }
                    else { t = (px * dx + py * dy) / L2; if (kind == 3) t = std::fabs(t); }
                    const float* c = lutf[int(clampf(t, 0, 1) * 1023 + 0.5f)];
                    uint8_t* q = row + (x - r.x0) * 4;
                    float z = dither(x, y) * 0.998f;
                    q[3] = uint8_t(c[3] + z);
                    for (int w = 0; w < 3; w++) q[w] = std::min(q[3], uint8_t(c[w] + z));
                }
                int w = r.w(), o = (y & 255) * TS;
                if (onMask) {
                    for (int x = 0; x < w; x++) {
                        const uint8_t* q = row + x * 4;
                        int hide = q[3] ? 255 - std::min(255, (q[0] * 77 + q[1] * 151 + q[2] * 28) / 256 * 255 / q[3]) : 0;
                        int a = div255(div255(q[3] * op) * (s ? s[o + x] : 255)), v = b ? b[o + x] : 0;
                        d[o + x] = uint8_t(div255(hide * a + v * (255 - a)));
                    }
                } else {
                    if (b) memcpy(d + o * 4, b + o * 4, size_t(w * 4)); else memset(d + o * 4, 0, size_t(w * 4));
                    blendRow(d + o * 4, row, w, blend, op, s ? s + o : nullptr, l.alphaLock);
                }
            }
        });
        for (size_t i = 0; i < cnt; i++) { dst.pruneIfEmpty(ks[off + i]); markDirty(keyRect(ks[off + i])); }
        TilePool::get().trim();
    }
    changed();
}

// ---------------------------------------------------------------- filters
void applyFilter(const Surface& s, Surface& out, int kind, const float* p, const IRect& B) {
    auto clipTile = [&](uint64_t k, uint8_t* d) {
        IRect c = keyRect(k).clip(B);
        if (c.w() == TS && c.h() == TS) return;
        for (int y = 0; y < TS; y++) for (int x = 0; x < TS; x++) if (x >= c.w() || y >= c.h()) memset(d + (y * TS + x) * 4, 0, 4);
    };
    auto fix = [](uint8_t* d) { for (int i = 0; i < TS * TS; i++) for (int c = 0; c < 3; c++) d[i * 4 + c] = std::min(d[i * 4 + c], d[i * 4 + 3]); };
    switch (kind) {
        case 0: out = boxBlur(s, p[0], B); break;
        case 1: {
            float len = clampf(p[0], 1, 400), a = p[1] * 0.0174533f, cx = std::cos(a), sy = std::sin(a);
            int pad = int(len / 2) + 2, n = clampi(int(len), 2, 40);
            out = buildTiles(4, tilesAround(s, pad, B), [&](uint64_t k, uint8_t* d) {
                int N = TS + 2 * pad;
                std::vector<uint8_t> in(size_t(N * N * 4));
                fetchClamped(s, keyRect(k).grow(pad), B, in.data(), N * 4);
                std::vector<int> off;
                for (int i = 0; i < n; i++) { float t = (float(i) / (n - 1) - 0.5f) * len; off.push_back((int(std::lround(t * sy)) * N + int(std::lround(t * cx))) * 4); }
                for (int y = 0; y < TS; y++) for (int x = 0; x < TS; x++) {
                    const uint8_t* q = in.data() + ((y + pad) * N + x + pad) * 4;
                    int v[4] = {0, 0, 0, 0};
                    for (int o : off) for (int c = 0; c < 4; c++) v[c] += q[o + c];
                    for (int c = 0; c < 4; c++) d[(y * TS + x) * 4 + c] = uint8_t((v[c] + n / 2) / n);
                }
                clipTile(k, d);
                return true;
            });
            break;
        }
        case 2: case 8: {
            Surface b = boxBlur(s, kind == 2 ? std::max(0.8f, p[1]) : p[0], B);
            float amt = kind == 2 ? p[0] : p[1];
            std::set<uint64_t> ks;
            for (auto& e : s.t) ks.insert(e.first);
            if (kind == 8) for (auto& e : b.t) ks.insert(e.first);
            out = buildTiles(4, {ks.begin(), ks.end()}, [&](uint64_t k, uint8_t* d) {
                const uint8_t *a = s.get(k), *q = b.get(k);
                for (int i = 0; i < TS * TS; i++) {
                    if (kind == 2) {
                        int al = a[i * 4 + 3];
                        for (int c = 0; c < 3; c++) d[i * 4 + c] = uint8_t(clampf(a[i * 4 + c] + (a[i * 4 + c] - (q ? q[i * 4 + c] : 0)) * amt + 0.5f, 0, float(al)));
                        d[i * 4 + 3] = uint8_t(al);
                    } else for (int c = 0; c < 4; c++) {
                        float u = a ? a[i * 4 + c] / 255.f : 0, v = q ? q[i * 4 + c] / 255.f * amt : 0;
                        d[i * 4 + c] = uint8_t(clampf(u + v - u * v, 0, 1) * 255 + 0.5f);
                    }
                }
                fix(d);
                return true;
            });
            break;
        }
        case 3: {
            float amt = p[0] * 255;
            bool mono = p[1] > 0.5f;
            out = buildTiles(4, s.keys(), [&](uint64_t k, uint8_t* d) {
                const uint8_t* a = s.get(k);
                uint64_t r = (k * 0x9E3779B97F4A7C15ull) | 1;
                auto rnd = [&] { r ^= r << 13; r ^= r >> 7; r ^= r << 17; return float((r >> 40) & 0xFFFF) / 65535.f - 0.5f; };
                for (int i = 0; i < TS * TS; i++) {
                    int al = a[i * 4 + 3];
                    float g = rnd();
                    for (int c = 0; c < 3; c++) { float v = mono ? g : rnd(); d[i * 4 + c] = uint8_t(clampf(a[i * 4 + c] + v * amt * al / 255.f + 0.5f, 0, float(al))); }
                    d[i * 4 + 3] = uint8_t(al);
                }
                return true;
            });
            break;
        }
        case 4: {
            int n = clampi(int(p[0]), 2, 256);
            out = buildTiles(4, tilesAround(s, n, B), [&](uint64_t k, uint8_t* d) {
                IRect t = keyRect(k), in{t.x0 / n * n, t.y0 / n * n, (t.x1 + n - 1) / n * n, (t.y1 + n - 1) / n * n};
                in = in.clip(B);
                std::vector<uint8_t> b(size_t(in.w() * in.h() * 4));
                s.fetch(in, b.data(), in.w() * 4);
                for (int y = in.y0; y < in.y1; y += n) for (int x = in.x0; x < in.x1; x += n) {
                    IRect c = IRect{x, y, x + n, y + n}.clip(in);
                    int64_t v[4] = {0, 0, 0, 0};
                    for (int j = c.y0; j < c.y1; j++) for (int i = c.x0; i < c.x1; i++) for (int q = 0; q < 4; q++) v[q] += b[size_t(((j - in.y0) * in.w() + i - in.x0) * 4 + q)];
                    int64_t m = c.w() * c.h();
                    IRect o = c.clip(t);
                    for (int j = o.y0; j < o.y1; j++) for (int i = o.x0; i < o.x1; i++) for (int q = 0; q < 4; q++) d[((j & 255) * TS + (i & 255)) * 4 + q] = uint8_t((v[q] + m / 2) / m);
                }
                return true;
            });
            break;
        }
        case 5:
            out = buildTiles(4, s.keys(), [&](uint64_t k, uint8_t* d) {
                const uint8_t* a = s.get(k);
                for (int i = 0; i < TS * TS; i++) {
                    int y = (a[i * 4] * 77 + a[i * 4 + 1] * 151 + a[i * 4 + 2] * 28) >> 8;
                    d[i * 4] = d[i * 4 + 1] = d[i * 4 + 2] = 0;
                    float v = float(a[i * 4 + 3] - y) / 255.f;
                    d[i * 4 + 3] = uint8_t(clampf((v - p[0]) / std::max(0.02f, 1 - p[0] - p[1]), 0, 1) * 255 + 0.5f);
                }
                return true;
            });
            break;
        case 6: {
            AdjustFx fx(int(p[0]), p + 1);
            out = buildTiles(4, s.keys(), [&](uint64_t k, uint8_t* d) { memcpy(d, s.get(k), TS * TS * 4); fx.apply(d, TS * TS); return true; });
            break;
        }
        case 7: {
            int n = clampi(int(p[0]), 0, 200);
            float a = p[1] * 0.0174533f;
            int ox = int(std::lround(std::cos(a) * n)), oy = int(std::lround(std::sin(a) * n));
            out = buildTiles(4, tilesAround(s, n + 1, B), [&](uint64_t k, uint8_t* d) {
                int N = TS + 2 * n;
                std::vector<uint8_t> in(size_t(N * N * 4));
                fetchClamped(s, keyRect(k).grow(n), B, in.data(), N * 4);
                for (int y = 0; y < TS; y++) for (int x = 0; x < TS; x++) {
                    const uint8_t* c = in.data() + ((y + n) * N + x + n) * 4;
                    const uint8_t *r = c + (oy * N + ox) * 4, *b = c - (oy * N + ox) * 4;
                    uint8_t* o = d + (y * TS + x) * 4;
                    o[0] = r[0]; o[1] = c[1]; o[2] = b[2]; o[3] = std::max({r[3], c[3], b[3]});
                }
                clipTile(k, d);
                return true;
            });
            break;
        }
        case 9: {
            int w = clampi(int(p[0]), 1, 100);
            Surface al(1);
            for (uint64_t k : s.keys()) { const uint8_t* a = s.get(k); uint8_t* d = al.edit(k); for (int i = 0; i < TS * TS; i++) d[i] = a[i * 4 + 3]; }
            Surface g = morph(al, w, B);
            uint8_t col[3] = {uint8_t(p[1] * 255), uint8_t(p[2] * 255), uint8_t(p[3] * 255)};
            out = buildTiles(4, g.keys(), [&](uint64_t k, uint8_t* d) {
                const uint8_t *m = g.get(k), *a = s.get(k);
                for (int i = 0; i < TS * TS; i++) { for (int c = 0; c < 3; c++) d[i * 4 + c] = uint8_t(div255(col[c] * m[i])); d[i * 4 + 3] = m[i]; }
                if (a) blendRow(d, a, TS * TS, BM_NORMAL, 255, nullptr, false);
                return true;
            });
            break;
        }
        default: out = s;
    }
}

void Engine::filterBegin() {
    std::string why;
    Layer* l = find(cur_.active);
    if (fx_ || tf_ || !l || l->type != LT_RASTER || l->locked) return;
    push("Filter");
    fx_.reset(new Filter());
    fx_->id = cur_.active;
    fx_->src = l->px;
}

void Engine::filterPreview(int kind, const float* p) {
    if (!fx_) return;
    static const char* names[] = {"Gaussian blur", "Motion blur", "Sharpen", "Add noise", "Mosaic", "Extract lines", "Colour correction", "Chromatic aberration", "Glow", "Outline"};
    undo_.back().name = names[clampi(kind, 0, 9)];
    Surface out(4);
    applyFilter(fx_->src, out, kind, p, cur_.bounds());
    if (cur_.sel) {
        std::set<uint64_t> ks;
        for (auto& e : out.t) ks.insert(e.first);
        for (auto& e : fx_->src.t) ks.insert(e.first);
        for (uint64_t k : ks) {
            const uint8_t* m = cur_.sel->get(k);
            if (!m) { auto it = fx_->src.t.find(k); if (it == fx_->src.t.end()) out.t.erase(k); else out.t[k] = it->second; continue; }
            const uint8_t* a = fx_->src.get(k);
            uint8_t* d = out.edit(k);
            for (int i = 0; i < TS * TS; i++) for (int c = 0; c < 4; c++) d[i * 4 + c] = uint8_t(div255(d[i * 4 + c] * m[i] + (a ? a[i * 4 + c] : 0) * (255 - m[i])));
            out.pruneIfEmpty(k);
        }
    }
    Layer& l = mut(fx_->id);
    for (auto& e : l.px.t) markDirty(keyRect(e.first));
    for (auto& e : out.t) markDirty(keyRect(e.first));
    l.px = std::move(out);
    fx_->any = true;
    TilePool::get().trim();
}

void Engine::filterEnd(bool commit) {
    if (!fx_) return;
    bool any = fx_->any;
    fx_.reset();
    if ((!commit || !any) && !undo_.empty()) { DocState s = undo_.back().s; undo_.pop_back(); restore(std::move(s)); }
    changed();
}

}  // namespace ink
