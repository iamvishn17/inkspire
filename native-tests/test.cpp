// Host tests for the native engine: correctness, damaged files, and huge canvases.
#include <unistd.h>

#include <array>
#include <chrono>
#include <cstdio>
#include <fstream>
#include <sstream>

#include "../app/src/main/cpp/io.h"
using namespace ink;

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("  FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)
static double ms() { return Stroke::nowMs(); }

static std::map<std::string, Brush> loadBrushes(const char* p, std::vector<std::string>* order = nullptr) {
    std::map<std::string, Brush> m; std::ifstream f(p); std::string line;
    while (std::getline(f, line)) { std::stringstream s(line); std::string n; s >> n; Brush b; for (float& v : b.p) s >> v; m[n] = b; if (order) order->push_back(n); }
    return m;
}
static void stroke(Engine& e, const Brush& b, uint32_t c, const std::vector<std::array<float, 3>>& pts, uint32_t c2 = 0xFFFFFFFF) {
    e.setBrush(b, c, c2);
    std::vector<InputEvent> v;
    double t = 0;
    for (size_t i = 0; i < pts.size(); i++) { v.push_back({i ? IN_MOVE : IN_DOWN, pts[i][0], pts[i][1], pts[i][2], 0, 0, t}); t += 4; }
    v.push_back({IN_UP, pts.back()[0], pts.back()[1], 0, 0, 0, t});
    e.pushInput(v.data(), int(v.size()));
    e.processInput(0);
}
static std::vector<std::array<float, 3>> wave(float x0, float y, float len, float amp, int n = 90) {
    std::vector<std::array<float, 3>> p;
    for (int i = 0; i <= n; i++) { float t = float(i) / n; p.push_back({x0 + len * t, y + amp * std::sin(t * 6.283f), std::pow(std::max(0.f, std::sin(t * 3.1415f)), 0.8f)}); }
    return p;
}
static uint64_t digest(Engine& e) {
    e.beginRender();
    uint64_t h = 1469598103934665603ull;
    std::vector<uint8_t> b(TS * TS * 4);
    forTiles(e.doc().bounds(), [&](int x, int y) { IRect r = tileRect(x, y).clip(e.doc().bounds()); std::fill(b.begin(), b.end(), 0); e.renderRect(r, b.data(), TS * 4); for (uint8_t v : b) h = (h ^ v) * 1099511628211ull; });
    return h;
}
static uint32_t px(Engine& e, int x, int y) { return e.pickColor(x, y, 0, 0); }

static void basics(std::map<std::string, Brush>& B) {
    printf("basics\n");
    Engine e; e.newDoc(1000, 700, 300, 0xFFFFFFFF, true);
    uint64_t d0 = digest(e);
    stroke(e, B["G-pen"], 0xFF102030, wave(100, 300, 800, 120));
    uint64_t d1 = digest(e);
    CHECK(d1 != d0);
    CHECK(e.undo()); CHECK(digest(e) == d0);
    CHECK(e.redo()); CHECK(digest(e) == d1);
    // the old engine crashed here: draw on a tile that undo just restored
    for (int i = 0; i < 20; i++) { e.undo(); stroke(e, B["G-pen"], 0xFFFF0000, wave(100, 300, 800, 120)); }
    int a = e.addLayer(LT_RASTER, "A");
    e.fillLayer(a, 0xFF00FF00); CHECK(px(e, 500, 600) == 0xFF00FF00);
    e.setProp(a, 1, 0.5f); CHECK(std::abs(int(px(e, 5, 5) >> 16 & 255) - 127) <= 1);
    e.setProp(a, 1, 1);
    e.setProp(a, 2, BM_MULTIPLY); CHECK(px(e, 5, 5) == 0xFF00FF00);
    int g = e.addLayer(LT_GROUP, "G"); e.moveLayer(a, g, 2); CHECK(e.find(a)->parent == g); CHECK(px(e, 5, 5) == 0xFF00FF00);
    e.setProp(g, 0, 0); CHECK(px(e, 5, 5) == 0xFFFFFFFF); e.setProp(g, 0, 1);
    int adj = e.addLayer(LT_ADJUST, "Inv", ADJ_INVERT); CHECK(px(e, 5, 5) == 0xFFFF00FF); (void)adj;
    e.mergeDown(g); CHECK(e.find(g)->type == LT_RASTER);
    int n = int(e.doc().layers.size()); while (e.undo()) {} CHECK(digest(e) == d0); while (e.redo()) {} CHECK(int(e.doc().layers.size()) == n);
    // clipping
    Engine c; c.newDoc(300, 300, 72, 0, false);
    float tri[6] = {50, 50, 250, 50, 150, 250}; c.fillPolygon(tri, 3, 0xFF0000FF, true, 1);
    int k = c.addLayer(LT_RASTER, "clip"); c.fillLayer(k, 0xFFFF0000); c.setProp(k, 5, 1);
    CHECK(px(c, 150, 100) == 0xFFFF0000); CHECK(px(c, 10, 10) == 0);
    c.maskOp(k, 0); CHECK(c.doc().editMask); float sq[8] = {0, 0, 300, 0, 300, 120, 0, 120}; c.fillPolygon(sq, 4, 0xFF000000, false, 1);
    CHECK(px(c, 150, 100) == 0xFF0000FF); CHECK(px(c, 150, 180) == 0xFFFF0000);
    c.maskOp(k, 2); CHECK(!c.find(k)->hasMask); CHECK(px(c, 150, 100) == 0xFF0000FF);
}

static void editing(std::map<std::string, Brush>& B) {
    printf("editing\n");
    Engine e; e.newDoc(1200, 900, 300, 0xFFFFFFFF, true);
    Brush p = B["Fineliner"];
    std::vector<std::array<float, 3>> ring;
    for (int i = 0; i <= 200; i++) { float a = i * 6.0f / 200; ring.push_back({600 + 250 * std::cos(a), 450 + 250 * std::sin(a), 1}); }   // open ring
    stroke(e, p, 0xFF000000, ring);
    FillOptions o; o.gap = 0;
    e.floodFill(600, 450, 0xFFFF0000, o); CHECK(px(e, 10, 10) == 0xFFFF0000); e.undo();
    o.gap = 40; e.floodFill(600, 450, 0xFFFF0000, o); CHECK(px(e, 600, 450) == 0xFFFF0000); CHECK(px(e, 10, 10) == 0xFFFFFFFF);
    e.selectAll(); CHECK(e.doc().sel != nullptr); e.invertSelection(); CHECK(!e.doc().sel);
    float q[8] = {100, 100, 400, 100, 400, 400, 100, 400}; e.selectPolygon(q, 4, SEL_REPLACE, true, 0);
    CHECK(e.doc().sel->at1(100, 100) == 255 && e.doc().sel->at1(99, 100) == 0 && e.doc().sel->at1(399, 399) == 255 && e.doc().sel->at1(400, 399) == 0);
    e.growSelection(20); CHECK(e.doc().sel->at1(82, 250) == 255 && e.doc().sel->at1(78, 250) == 0); e.growSelection(-20); CHECK(e.doc().sel->at1(99, 250) == 0 && e.doc().sel->at1(101, 250) == 255);
    int l = e.addLayer(LT_RASTER, "x"); e.fillLayer(l, 0xFF0000FF); CHECK(px(e, 250, 250) == 0xFF0000FF); CHECK(px(e, 50, 50) == 0xFFFFFFFF);
    IRect b; CHECK(e.transformBegin(b)); CHECK(b.x0 == 100 && b.x1 == 400);
    e.transformUpdate(Mat::translate(500, 300), true); e.transformUpdate(Mat::translate(500, 300), false); e.transformEnd(true);
    CHECK(px(e, 250, 250) == 0xFFFFFFFF); CHECK(px(e, 750, 550) == 0xFF0000FF); CHECK(e.doc().sel->at1(750, 550) == 255);
    e.deselect();
    uint64_t d = digest(e);
    CHECK(e.transformBegin(b)); e.transformUpdate(Mat::rotate(1) * Mat::scale(.3, .3), true); e.transformEnd(false); CHECK(digest(e) == d);
    for (int i = 0; i < 4; i++) e.rotateCanvas(1);
    CHECK(digest(e) == d); e.flipCanvas(true); CHECK(digest(e) != d); e.flipCanvas(true); CHECK(digest(e) == d);
    e.resizeImage(600, 450); CHECK(e.doc().w == 600); CHECK(px(e, 375, 275) == 0xFF0000FF); e.undo(); CHECK(digest(e) == d);
    e.cropTo(-50, -50, 1300, 1000); CHECK(px(e, 800, 600) == 0xFF0000FF); e.undo();
    float prm[16] = {30, 0.5f, 0, 0};
    for (int kd = 0; kd < 10; kd++) { e.filterBegin(); if (kd == 6) { float a[16] = {ADJ_HSL, .3f, .2f, 0}; e.filterPreview(kd, a); } else e.filterPreview(kd, prm); e.filterEnd(true); e.undo(); CHECK(digest(e) == d); }
    uint32_t st[2] = {0xFFFF0000, 0x00FF0000}; float ps[2] = {0, 1}; e.selectLayer(l);
    for (int kd = 0; kd < 4; kd++) { e.gradient(100, 100, 900, 700, kd, st, ps, 2, true, 0, 1); e.gradient(100, 100, 700, 700, kd, st, ps, 2, false, 0, 1); e.undo(); CHECK(digest(e) == d); }
    double cr[8] = {100, 100, 900, 50, 1000, 800, 60, 700}; Mat m; CHECK(Mat::quad({0, 0, 500, 500}, cr, m)); double x, y; m.map(500, 500, x, y); CHECK(std::fabs(x - 1000) < 1e-6 && std::fabs(y - 800) < 1e-6);
    // opaque flat areas must survive blur untouched, right up to the border
    Engine f; f.newDoc(700, 700, 72, 0, false); f.fillLayer(1, 0xFF406080);
    float r60[16] = {60}; f.filterBegin(); f.filterPreview(0, r60); f.filterEnd(true);
    for (int i : {0, 255, 256, 699}) { uint32_t v = px(f, i, i); CHECK((v >> 24) == 255 && std::abs(int(v >> 8 & 255) - 0x60) <= 1); }
    for (int mode = 0; mode < BM_COUNT; mode++) { int q2 = f.addLayer(LT_RASTER, "b"); f.fillLayer(q2, 0x80C08040); f.setProp(q2, 2, float(mode)); uint32_t v = px(f, 3, 3); CHECK((v >> 24) == 255); f.deleteLayer(q2); }
}

static void files(std::map<std::string, Brush>& B) {
    printf("files\n");
    Engine e; e.newDoc(1500, 1100, 300, 0xFFFAF0E0, true);
    stroke(e, B["Oil_paint"], 0xFF3366AA, wave(100, 500, 1200, 200));
    int g = e.addLayer(LT_GROUP, "F\xC3\xB6lder \xF0\x9F\x8E\xA8"); int a = e.addLayer(LT_RASTER, "\xE3\x83\x9A\xE3\x83\xB3"); CHECK(e.find(a)->parent == g);
    stroke(e, B["Soft_airbrush"], 0xFFCC2200, wave(200, 300, 900, 150)); e.setProp(a, 2, BM_SCREEN); e.setProp(a, 1, .8f);
    float q[8] = {300, 100, 1200, 100, 1200, 700, 300, 700}; e.selectPolygon(q, 4, 0, true, 30); e.maskOp(a, 4);
    uint64_t d = digest(e); std::string err; const std::string p = "/tmp/t.ink"; unlink(p.c_str());
    CHECK(Io::saveInk(e, p, err)); CHECK(Io::verifyInk(p, err));
    Engine r; CHECK(Io::loadInk(r, p, err)); CHECK(digest(r) == d); CHECK(r.find(a)->name == e.find(a)->name);
    auto size = [&] { std::ifstream f(p, std::ios::ate | std::ios::binary); return long(f.tellg()); };
    long s0 = size(); e.maskOp(a, 7); stroke(e, B["G-pen"], 0xFF000000, {{{50, 50, 1}}, {{90, 60, 1}}}); uint64_t d2 = digest(e);
    CHECK(Io::saveInk(e, p, err)); long s1 = size(); CHECK(s1 > s0 && s1 - s0 < s0 / 2); printf("  first save %ld bytes, second appended %ld\n", s0, s1 - s0);
    Engine r2; CHECK(Io::loadInk(r2, p, err)); CHECK(digest(r2) == d2);
    for (long cut : {s1 - 1, s1 - 20, s1 - 40, s0 + 5}) { CHECK(truncate(p.c_str(), cut) == 0); Engine z; CHECK(Io::loadInk(z, p, err)); CHECK(digest(z) == d); CHECK(!Io::verifyInk(p, err)); }
    // random corruption must never crash
    std::vector<char> raw; { std::ifstream f(p, std::ios::binary); raw.assign(std::istreambuf_iterator<char>(f), {}); }
    srand(3); for (int i = 0; i < 60; i++) { auto c = raw; for (int k = 0; k < 12; k++) c[size_t(rand()) % c.size()] = char(rand()); std::ofstream("/tmp/bad.ink", std::ios::binary).write(c.data(), long(c.size())); Engine z; z.newDoc(10, 10, 72, 0, true); std::string er; Io::loadInk(z, "/tmp/bad.ink", er); digest(z); }
    CHECK(Io::exportPng(e, "/tmp/t.png", false, 0, err)); CHECK(Io::exportPng(e, "/tmp/ta.png", true, 0, err));
    CHECK(Io::exportPsd(e, "/tmp/t.psd", err)); Engine s; CHECK(Io::importPsd(s, "/tmp/t.psd", err));
    CHECK(s.doc().w == 1500 && s.doc().layers.size() == 4);
    int worst = 0; for (int y = 3; y < 1100; y += 37) for (int x = 3; x < 1500; x += 31) { uint32_t u = px(e, x, y), v = px(s, x, y); for (int c = 0; c < 32; c += 8) worst = std::max(worst, std::abs(int(u >> c & 255) - int(v >> c & 255))); }
    printf("  PSD round trip worst channel difference %d\n", worst); CHECK(worst <= 3);
    std::vector<char> pr; { std::ifstream f("/tmp/t.psd", std::ios::binary); pr.assign(std::istreambuf_iterator<char>(f), {}); }
    for (int i = 0; i < 60; i++) { auto c = pr; for (int k = 0; k < 10; k++) c[size_t(rand()) % (i < 40 ? 1500 : c.size())] = char(rand()); std::ofstream("/tmp/bad.psd", std::ios::binary).write(c.data(), long(c.size())); Engine z; z.newDoc(10, 10, 72, 0, true); std::string er; Io::importPsd(z, "/tmp/bad.psd", er); }
}

static void fuzz(std::map<std::string, Brush>& B, const std::vector<std::string>& order) {
    printf("random session\n");
    Engine e; e.newDoc(1300, 1000, 300, 0xFFFFFFFF, true); srand(11);
    auto R = [](int n) { return rand() % n; };
    for (int i = 0; i < 500; i++) {
        auto& L = e.doc().layers; int id = L[size_t(R(int(L.size())))]->id; int id2 = L[size_t(R(int(L.size())))]->id;
        switch (R(26)) {
            case 0: e.addLayer(R(2), ""); break; case 1: e.addLayer(LT_ADJUST, "", 1 + R(9)); break; case 2: e.duplicateLayer(id); break;
            case 3: e.deleteLayer(id); break; case 4: e.moveLayer(id, id2, R(3)); break; case 5: e.setProp(id, R(10), R(2) ? float(R(29)) : .5f); break;
            case 6: e.mergeDown(id); break; case 7: e.groupLayer(id); break; case 8: e.ungroup(id); break; case 9: e.maskOp(id, R(8)); break;
            case 10: { float q[8] = {float(R(1300)), float(R(1000)), float(R(1300)), float(R(1000)), float(R(1300)), float(R(1000)), float(R(1300)), float(R(1000))}; e.selectPolygon(q, 4, R(4), true, float(R(20))); break; }
            case 11: e.deselect(); break; case 12: { FillOptions o; o.gap = R(3) * 6; o.expand = R(5); o.source = R(3); o.contiguous = R(4); e.floodFill(R(1300), R(1000), 0xFF000000u | uint32_t(rand()), o); break; }
            case 13: { IRect b; if (e.transformBegin(b)) { Mat m = Mat::translate(R(400) - 200, R(400) - 200) * Mat::rotate(R(6)) * Mat::scale(.2 + R(3), .2 + R(2)); e.transformUpdate(m, true); if (R(2)) e.transformUpdate(m, false); e.transformEnd(R(3)); } break; }
            case 14: e.undo(); e.undo(); break; case 15: e.redo(); break; case 16: e.copyToClipboard(R(2), R(2)); e.pasteClipboard(); break; case 17: e.layerFromSelection(R(2)); break;
            case 18: { e.filterBegin(); float p[16] = {float(R(20)), .4f, .2f, 1}; e.filterPreview(R(10), p); e.filterEnd(R(2)); break; }
            case 19: e.flipCanvas(R(2)); break; case 20: e.clearLayer(id); break; case 21: e.selectLayer(id); break;
            case 22: if (e.doc().layers.size() > 30) e.mergeVisible(false); break;
            default: e.setSymmetry(R(6), 2 + R(6), 650, 500, .3f); e.selectLayer(id); stroke(e, B[order[size_t(R(int(order.size())))]], 0xFF000000u | uint32_t(rand()), wave(float(R(1000)), float(R(1000)), float(R(900)), float(R(300)), 40), 0xFFFFCC00);
        }
        if (i % 25 == 0) { std::vector<uint8_t> n(512 * 512 * 4); int w, h; e.navigator(n.data(), 512, w, h); e.stateJson(); TilePool::get().trim(R(2)); }
        if (i % 60 == 0) digest(e);
    }
    printf("  %zu layers, state %zu bytes\n", e.doc().layers.size(), e.stateJson().size());
    while (e.undo()) {}
    CHECK(true);
}

static long rss() { std::ifstream f("/proc/self/statm"); long a, b; f >> a >> b; return b * 4 / 1024; }

static void huge(std::map<std::string, Brush>& B, int W, int H, int layers) {
    printf("huge canvas %dx%d (%.0f MP), %d painted layers\n", W, H, W * double(H) / 1e6, layers);
    Engine e; e.newDoc(W, H, 300, 0xFFFFFFFF, true);
    double t = ms();
    for (int i = 0; i < layers; i++) {
        int id = i ? e.addLayer(LT_RASTER, "") : 1; uint32_t st[2] = {0xFF000000u | uint32_t(i * 7919 * 131), 0x40FFFFFF}; float ps[2] = {0, 1};
        e.gradient(0, 0, float(W), float(H), i & 1, st, ps, 2, false, 0, 1); if (i) e.setProp(id, 1, .4f);
    }
    printf("  painted all layers     %6.0f ms   rss %ld MB  %s\n", ms() - t, rss(), e.statsJson().c_str());
    for (const char* n : {"G-pen", "Oil_paint", "Soft_airbrush", "Blender"}) {
        Brush b = B[n]; b.p[BP_SIZE] *= 3; t = ms(); stroke(e, b, 0xFF112233, wave(W * .1f, H * .5f, W * .8f, H * .2f, 400)); double a = ms() - t; bool all; auto dirty = e.takeDirty(all);
        printf("  %-14s across canvas %6.0f ms (400 samples)\n", n, a);
    }
    int lod = 0; while (std::max(W, H) >> lod > 2944) lod++;
    e.beginRender(); t = ms(); int T = TS << lod; std::vector<IRect> rs; for (int y = 0; y < H; y += T) for (int x = 0; x < W; x += T) rs.push_back({x, y, x + T, y + T});
    for (size_t q = 0; q < rs.size(); q += 8) { parallelFor(int(std::min<size_t>(8, rs.size() - q)), [&](int i) { thread_local std::vector<uint8_t> o(TS * TS * 4); e.renderDown(rs[q + size_t(i)], lod, o.data(), TS * 4); }); TilePool::get().trim(); }
    printf("  whole view, lod %d      %6.0f ms   rss %ld MB\n", lod, ms() - t, rss());
    t = ms(); for (int i = 0; i < 6; i++) e.undo(); for (int i = 0; i < 6; i++) e.redo(); printf("  6 undo + 6 redo        %6.0f ms\n", ms() - t);
    FillOptions o; o.tolerance = 1; o.source = 1; t = ms(); e.floodFill(10, 10, 0xFF00AA00, o); printf("  flood fill everything  %6.0f ms\n", ms() - t);
    std::string err; t = ms(); CHECK(Io::saveInk(e, "/tmp/huge.ink", err)); printf("  first save             %6.0f ms\n", ms() - t);
    stroke(e, B["G-pen"], 0xFF000000, wave(100, 200, 900, 60)); t = ms(); CHECK(Io::saveInk(e, "/tmp/huge.ink", err)); printf("  save after one stroke  %6.0f ms\n", ms() - t);
    uint32_t c = px(e, W / 2, H / 2); { Engine z; t = ms(); CHECK(Io::loadInk(z, "/tmp/huge.ink", err)); printf("  open                   %6.0f ms\n", ms() - t); CHECK(px(z, W / 2, H / 2) == c); }
    printf("  end                    rss %ld MB  %s\n", rss(), e.statsJson().c_str()); unlink("/tmp/huge.ink");
}

static void sheet(std::map<std::string, Brush>& B, const std::vector<std::string>& order, const char* out) {
    int cols = 4, rows = (int(order.size()) + cols - 1) / cols, CW = 520, CH = 190;
    Engine e; e.newDoc(cols * CW, rows * CH, 72, 0xFFFFFFFF, true);
    for (size_t i = 0; i < order.size(); i++) {
        float x = float(int(i) % cols * CW) + 60, y = float(int(i) / cols * CH) + 95; Brush b = B[order[i]]; float s = b.p[BP_SIZE]; b.p[BP_SIZE] = std::min(s, 70.f); int k = int(b[BP_KIND]);
        if (k >= 1) { Brush f = B["Fineliner"]; f.p[BP_SIZE] = 14; for (int j = 0; j < 9; j++) stroke(e, f, 0xFF000000u | uint32_t(0x2255AA + j * 0x1F1207), {{{x + 20 + j * 45, y - 60, 1}}, {{x + 20 + j * 45, y, 1}}, {{x + 20 + j * 45, y + 60, 1}}}); }
        if (b[BP_MIX] > 0) { float q[8] = {x + 200, y - 60, x + 260, y - 60, x + 260, y + 60, x + 200, y + 60}; e.fillPolygon(q, 4, 0xFFE0A020, true, 1); }
        stroke(e, b, k == 0 && int(b[BP_BLEND]) == 12 ? 0xFF5080FF : 0xFF1C3D6E, wave(x, y, 400, 38), 0xFF77CC66);
    }
    std::string err; Io::exportPng(e, out, false, 0, err);
}

// Brushes the way a hand uses them: hatching, slow and fast lines, overlapping swatches.
static void feel(std::map<std::string, Brush>& B, const char* out) {
    std::vector<std::string> n = {"G-pen", "Real_G-pen", "Ballpoint", "HB_pencil", "Mechanical_pencil", "Soft_6B", "Coloured_pencil", "Alcohol_marker", "Alcohol_brush_nib", "Chisel_marker", "Dry_marker", "Transparent_wash"};
    Engine e; e.newDoc(1800, int(n.size() + 1) / 2 * 300, 300, 0xFFFFFFFF, true);
    auto run = [&](const Brush& b, uint32_t c, std::vector<std::array<float, 3>> p, double dt, float tilt = 0) {
        e.setBrush(b, c, 0xFFFFFFFF); std::vector<InputEvent> v; double t = 0;
        for (size_t i = 0; i < p.size(); i++) { v.push_back({i ? IN_MOVE : IN_DOWN, p[i][0], p[i][1], p[i][2], tilt, 0.8f, t}); t += dt; }
        v.push_back({IN_UP, p.back()[0], p.back()[1], 0, tilt, 0.8f, t}); e.pushInput(v.data(), int(v.size())); e.processInput(0); };
    for (size_t i = 0; i < n.size(); i++) {
        float x = float(i % 2 * 900) + 30, y = float(i / 2 * 300) + 20; Brush b = B[n[i]]; bool mk = b[BP_BLEND] == 2; uint32_t c = mk ? 0xFFE0805A : i < 3 ? 0xFF151518 : i == 6 ? 0xFF2D62B8 : 0xFF2C2C30;
        for (int k = 0; k < (mk ? 5 : 14); k++) { std::vector<std::array<float, 3>> p; float yy = y + k * (mk ? b[BP_SIZE] * .8f : 17.f); for (int j = 0; j <= 30; j++) { float t = j / 30.f; p.push_back({x + t * 230 + k * (mk ? 0 : 1.5f), yy + (mk ? 0 : -t * 46 + 46), .25f + .5f * std::sin(t * 3.1f)}); } if (k & 1) std::reverse(p.begin(), p.end()); run(b, c, p, 4); }
        for (int k = 0; k < 3; k++) { std::vector<std::array<float, 3>> p; for (int j = 0; j <= 60; j++) { float t = j / 60.f; p.push_back({x + 280 + t * 260, y + 40 + k * 80 + 26 * std::sin(t * 7 + k), k == 0 ? .12f + .2f * t : k == 1 ? std::max(0.02f, std::sin(t * 3.1415f)) : .9f}); } run(b, c, p, k == 2 ? 14 : 3); }
        for (int d = 0; d < 2; d++) for (int k = 0; k < (mk ? 4 : 12); k++) { float g = mk ? b[BP_SIZE] * .85f : 15; std::vector<std::array<float, 3>> p; for (int j = 0; j <= 24; j++) { float t = j / 24.f; if (d) p.push_back({x + 590 + k * g, y + 20 + t * 200, .55f}); else p.push_back({x + 575 + t * 220, y + 30 + k * g, .55f}); } run(b, c, p, 4, !mk && d ? .0f : 0); }
    }
    std::string err; Io::exportPng(e, out, false, 0, err);
}
static void undoMemory(std::map<std::string, Brush>& B) {
    Engine e; e.setHistoryLimit(7); e.newDoc(1500, 1500, 300, 0xFFFFFFFF, true); TilePool::get().trim(true); auto mb = [] { return (TilePool::get().rawBytes() + TilePool::get().packedBytes()) / 1048576.0; };
    double a = mb(); stroke(e, B["G-pen"], 0xFF000000, wave(100, 700, 1300, 300)); double b = mb(); for (int i = 0; i < 40; i++) stroke(e, B["G-pen"], 0xFF000000, wave(100, 700, 1300, 300)); double c = mb(); e.undo(); double d = mb(); TilePool::get().trim(true);
    printf("undo memory, MB: empty %.2f, one line %.2f, 41 lines %.2f, after undo %.2f, idle %.2f\n", a, b, c, d, mb()); int n = 1; while (e.undo()) n++; CHECK(n == 7);
}

static void bench() {
    std::vector<uint8_t> a(TS * TS * 4), b(TS * TS * 4), m(TS * TS); for (size_t i = 0; i < a.size(); i++) { a[i] = uint8_t(i * 7); b[i] = uint8_t(i * 13); } for (size_t i = 0; i < m.size(); i++) m[i] = uint8_t(i);
    for (size_t i = 0; i < a.size(); i++) { a[i] = std::min(a[i], a[i | 3]); b[i] = std::min(b[i], b[i | 3]); }
    for (int mode = 0; mode < BM_PASS_THROUGH; mode++) { double t = ms(); for (int k = 0; k < 40; k++) for (int y = 0; y < TS; y++) blendRow(a.data() + y * TS * 4, b.data() + y * TS * 4, TS, mode, 200, nullptr, false); printf("mode %2d  %5.2f ns/px\n", mode, (ms() - t) * 1e6 / (40.0 * TS * TS)); }
}

int main(int c, char** v) {
    setvbuf(stdout, nullptr, _IONBF, 0);
    std::vector<std::string> order; auto B = loadBrushes(v[1], &order); std::string what = c > 2 ? v[2] : "all";
    TilePool::get().configure("/tmp", 600LL << 20, 300LL << 20);
    if (what == "sheet") { sheet(B, order, v[3]); return 0; }
    if (what == "bench") { bench(); return 0; }
    if (what == "huge") { huge(B, 8000, 8000, 10); huge(B, 16000, 12000, 4); return fails; }
    if (what == "feel") { feel(B, v[3]); return 0; }
    undoMemory(B); basics(B); editing(B); files(B); fuzz(B, order);
    printf(fails ? "%d FAILED\n" : "all passed\n", fails); return fails != 0;
}
