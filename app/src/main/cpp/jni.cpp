// JNI surface for com.inkspire.studio.NativeEngine. Text crosses as UTF-8 byte arrays,
// because JNI strings cannot carry emoji in layer names safely.
#include <android/bitmap.h>
#include <jni.h>

#include "io.h"
#include "renderer.h"

using namespace ink;

static Engine& E() { static Engine* e = new Engine(); return *e; }
static Renderer& R() { static Renderer* r = new Renderer(); return *r; }

struct Lock {
    std::lock_guard<std::recursive_timed_mutex> g;
    explicit Lock(bool settle = true) : g(E().mu) { if (settle) E().flushInput(); }
    ~Lock() { TilePool::get().trim(); }
};
static std::string str(JNIEnv* env, jbyteArray a) {
    if (!a) return "";
    std::string s(size_t(env->GetArrayLength(a)), 0);
    env->GetByteArrayRegion(a, 0, jsize(s.size()), reinterpret_cast<jbyte*>(&s[0]));
    return s;
}
static jbyteArray bytes(JNIEnv* env, const std::string& s) {
    jbyteArray a = env->NewByteArray(jsize(s.size()));
    env->SetByteArrayRegion(a, 0, jsize(s.size()), reinterpret_cast<const jbyte*>(s.data()));
    return a;
}
static std::vector<float> floats(JNIEnv* env, jfloatArray a, size_t atLeast = 0) {
    std::vector<float> v(std::max(atLeast, size_t(a ? env->GetArrayLength(a) : 0)), 0.f);
    if (a) env->GetFloatArrayRegion(a, 0, env->GetArrayLength(a), v.data());
    return v;
}
static FillOptions fillOpts(const std::vector<float>& f) {
    FillOptions o;
    o.tolerance = f[0]; o.expand = int(f[1]); o.gap = int(f[2]); o.source = int(f[3]); o.contiguous = f[4] > 0.5f; o.antialias = f[5] > 0.5f;
    return o;
}

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_inkspire_studio_NativeEngine_##name
#define A JNIEnv *env, jobject
#define U (void)env

FN(void, configure)(A, jbyteArray swap, jlong raw, jlong packed) { TilePool::get().configure(str(env, swap), raw, packed); }
FN(void, newDoc)(A, jint w, jint h, jint dpi, jint paper, jboolean on) { U; Lock l; E().newDoc(w, h, dpi, uint32_t(paper), on); }
FN(jbyteArray, state)(A) { std::lock_guard<std::recursive_timed_mutex> g(E().mu); return bytes(env, E().stateJson()); }
FN(jbyteArray, stats)(A) {
    std::string s;
    { std::lock_guard<std::recursive_timed_mutex> g(E().mu); s = E().statsJson(); }
    char b[200];
    snprintf(b, sizeof b, ",\"frameMs\":%.2f,\"composeMs\":%.2f,\"uploads\":%d,\"textures\":%d}", double(R().lastFrameMs), double(R().lastComposeMs), R().tilesUploaded, R().textures);
    s.pop_back();
    return bytes(env, s + b);
}
FN(jbyteArray, blockReason)(A) { std::lock_guard<std::recursive_timed_mutex> g(E().mu); std::string s = E().blockReason_; E().blockReason_.clear(); return bytes(env, s); }
FN(void, setHistoryLimit)(A, jint n) { U; Lock l; E().setHistoryLimit(n); }
FN(void, trimMemory)(A, jboolean hard) { U; std::lock_guard<std::recursive_timed_mutex> g(E().mu); TilePool::get().trim(hard); }

FN(jboolean, undo)(A) { U; Lock l; return E().undo(); }
FN(jboolean, redo)(A) { U; Lock l; return E().redo(); }
FN(void, endGesture)(A) { U; Lock l(false); E().endGesture(); }

FN(jint, addLayer)(A, jint type, jbyteArray name, jint adj) { Lock l; return E().addLayer(type, str(env, name), adj); }
FN(jint, layerOp)(A, jint op, jint id, jint a, jint b) {
    U; Lock l;
    Engine& e = E();
    switch (op) {
        case 0: return e.duplicateLayer(id);
        case 1: e.deleteLayer(id); break;
        case 2: e.selectLayer(id); break;
        case 3: e.moveLayer(id, a, b); break;
        case 4: e.groupLayer(id); break;
        case 5: e.ungroup(id); break;
        case 6: e.mergeDown(id); break;
        case 7: return e.mergeVisible(a != 0);
        case 8: e.flatten(); break;
        case 9: e.clearLayer(id); break;
        case 10: e.fillLayer(id, uint32_t(a)); break;
        case 11: e.maskOp(id, a); break;
        case 12: return e.layerFromSelection(a != 0);
        case 13: return e.copyToClipboard(a != 0, b != 0);
        case 14: return e.pasteClipboard();
        case 15: e.setPaper(uint32_t(a), b != 0); break;
        case 16: e.setTint(id, b != 0, uint32_t(a)); break;
        default: break;
    }
    return 0;
}
FN(void, setLayerProp)(A, jint id, jint prop, jfloat v) { U; Lock l; E().setProp(id, prop, v); }
FN(void, setLayerName)(A, jint id, jbyteArray n) { Lock l; E().setName(id, str(env, n)); }
FN(void, setAdjust)(A, jint id, jint adj, jfloatArray p) { auto v = floats(env, p, 8); Lock l; E().setAdjust(id, adj, v.data()); }

FN(void, setBrush)(A, jfloatArray p, jint c1, jint c2) { auto v = floats(env, p, BP_N); Brush b; memcpy(b.p, v.data(), sizeof b.p); E().setBrush(b, uint32_t(c1), uint32_t(c2)); }
FN(void, setCustomTip)(A, jint id, jbyteArray a) {
    if (env->GetArrayLength(a) != TIP_SIZE * TIP_SIZE) return;
    std::string s = str(env, a);
    setCustomTip(id, reinterpret_cast<const uint8_t*>(s.data()));
}
FN(void, setSymmetry)(A, jint mode, jint n, jfloat x, jfloat y, jfloat a) { U; Lock l; E().setSymmetry(mode, n, x, y, a); }
// 7 floats an event: type, x, y, pressure, tilt, azimuth, time in ms
FN(void, input)(A, jfloatArray a, jint n) {
    thread_local std::vector<float> f;
    f.resize(size_t(n) * 7);
    env->GetFloatArrayRegion(a, 0, n * 7, f.data());
    std::vector<InputEvent> v(static_cast<size_t>(n));
    for (size_t i = 0; i < v.size(); i++) { const float* p = f.data() + i * 7; v[i] = {int(p[0]), p[1], p[2], p[3], p[4], p[5], double(p[6])}; }
    E().pushInput(v.data(), n);
}
FN(void, strokePath)(A, jfloatArray a) { auto v = floats(env, a); Lock l; E().strokePath(v.data(), int(v.size() / 3)); }

FN(jboolean, floodFill)(A, jint x, jint y, jint c, jfloatArray o) { auto f = floats(env, o, 6); Lock l; return E().floodFill(x, y, uint32_t(c), fillOpts(f)); }
FN(void, gradient)(A, jfloatArray line, jint kind, jintArray cs, jfloatArray ps, jboolean live, jint blend, jfloat op) {
    auto q = floats(env, line, 4), p = floats(env, ps);
    std::vector<jint> c(size_t(env->GetArrayLength(cs)));
    env->GetIntArrayRegion(cs, 0, jsize(c.size()), c.data());
    Lock l;
    E().gradient(q[0], q[1], q[2], q[3], kind, reinterpret_cast<const uint32_t*>(c.data()), p.data(), int(std::min(c.size(), p.size())), live, blend, op);
}
FN(void, fillPolygon)(A, jfloatArray a, jint c, jboolean aa, jfloat op) { auto v = floats(env, a); Lock l; E().fillPolygon(v.data(), int(v.size() / 2), uint32_t(c), aa, op); }
FN(void, selectPolygon)(A, jfloatArray a, jint op, jboolean aa, jfloat feather) { auto v = floats(env, a); Lock l; E().selectPolygon(v.data(), int(v.size() / 2), op, aa, feather); }
FN(void, selectWand)(A, jint x, jint y, jint op, jfloatArray o) { auto f = floats(env, o, 6); Lock l; E().selectWand(x, y, op, fillOpts(f)); }
FN(void, selectOp)(A, jint op, jfloat v, jint a) {
    U; Lock l;
    Engine& e = E();
    switch (op) {
        case 0: e.selectAll(); break;
        case 1: e.deselect(); break;
        case 2: e.invertSelection(); break;
        case 3: e.growSelection(int(v)); break;
        case 4: e.featherSelection(v); break;
        case 5: e.selectFromLayer(a, int(v)); break;
        case 6: e.selectColor(uint32_t(a), v, SEL_REPLACE); break;
        default: break;
    }
}

FN(jintArray, transformBegin)(A) {
    Lock l;
    IRect b;
    if (!E().transformBegin(b)) return nullptr;
    jint v[4] = {b.x0, b.y0, b.x1, b.y1};
    jintArray r = env->NewIntArray(4);
    env->SetIntArrayRegion(r, 0, 4, v);
    return r;
}
// Corners tl, tr, br, bl of where the original bounds should land.
FN(jboolean, transformUpdate)(A, jintArray bounds, jdoubleArray corners, jboolean preview) {
    jint b[4]; jdouble c[8];
    env->GetIntArrayRegion(bounds, 0, 4, b);
    env->GetDoubleArrayRegion(corners, 0, 8, c);
    Mat m;
    if (!Mat::quad({b[0], b[1], b[2], b[3]}, c, m)) return false;
    if (std::fabs(m.m[6]) < 1e-10 && std::fabs(m.m[7]) < 1e-10) m.m[6] = m.m[7] = 0;
    // whole-pixel moves stay perfectly sharp
    if (m.m[6] == 0 && std::fabs(m.m[0] - 1) < 1e-9 && std::fabs(m.m[4] - 1) < 1e-9 && std::fabs(m.m[1]) < 1e-9 && std::fabs(m.m[3]) < 1e-9)
        m = Mat::translate(std::round(m.m[2]), std::round(m.m[5]));
    std::lock_guard<std::recursive_timed_mutex> g(E().mu);
    E().transformUpdate(m, preview);
    return true;
}
FN(void, transformEnd)(A, jboolean commit) { U; Lock l; E().transformEnd(commit); }
FN(void, canvasOp)(A, jint op, jint a, jint b, jint c, jint d) {
    U; Lock l;
    if (op == 0) E().cropTo(a, b, c, d);
    else if (op == 1) E().resizeImage(a, b);
    else if (op == 2) E().rotateCanvas(a);
    else E().flipCanvas(a != 0);
}
FN(void, filterBegin)(A) { U; Lock l; E().filterBegin(); }
FN(void, filterPreview)(A, jint kind, jfloatArray p) { auto v = floats(env, p, 16); std::lock_guard<std::recursive_timed_mutex> g(E().mu); E().filterPreview(kind, v.data()); }
FN(void, filterEnd)(A, jboolean commit) { U; Lock l; E().filterEnd(commit); }

FN(jint, pickColor)(A, jint x, jint y, jint source, jint radius) { U; Lock l(false); return jint(E().pickColor(x, y, source, radius)); }

struct Pixels {
    JNIEnv* env; jobject bmp; AndroidBitmapInfo info{}; uint8_t* p = nullptr;
    Pixels(JNIEnv* e, jobject b) : env(e), bmp(b) {
        void* q = nullptr;
        if (AndroidBitmap_getInfo(e, b, &info) == 0 && info.format == ANDROID_BITMAP_FORMAT_RGBA_8888 && AndroidBitmap_lockPixels(e, b, &q) == 0) p = static_cast<uint8_t*>(q);
    }
    ~Pixels() { if (p) AndroidBitmap_unlockPixels(env, bmp); }
};
FN(jint, pasteBitmap)(A, jobject bmp, jint x, jint y, jbyteArray name) {
    Pixels px(env, bmp);
    if (!px.p) return 0;
    Lock l;
    return E().pasteBitmap(px.p, int(px.info.width), int(px.info.height), int(px.info.stride), x, y, str(env, name));
}
static jint packSize(int w, int h) { return w << 16 | h; }
FN(jint, layerThumb)(A, jint id, jboolean mask, jobject bmp) {
    Pixels px(env, bmp);
    if (!px.p) return 0;
    int n = int(px.info.width), w = 0, h = 0;
    std::vector<uint8_t> t(size_t(n * n * 4));
    { std::lock_guard<std::recursive_timed_mutex> g(E().mu); if (!E().layerThumb(id, mask, t.data(), n, w, h)) return 0; }
    for (int y = 0; y < h; y++) memcpy(px.p + y * px.info.stride, t.data() + y * w * 4, size_t(w * 4));
    return packSize(w, h);
}
FN(jint, navigator)(A, jobject bmp) {
    Pixels px(env, bmp);
    if (!px.p) return 0;
    int n = int(px.info.width), w = 0, h = 0;
    std::vector<uint8_t> t(size_t(n * n * 4));
    { std::lock_guard<std::recursive_timed_mutex> g(E().mu); E().navigator(t.data(), n, w, h); }
    for (int y = 0; y < h; y++) memcpy(px.p + y * px.info.stride, t.data() + y * w * 4, size_t(w * 4));
    return packSize(w, h);
}
// Renders the canvas into a bitmap of the full document size.
FN(jboolean, renderTo)(A, jobject bmp, jboolean transparent) {
    Pixels px(env, bmp);
    Engine& e = E();
    if (!px.p) return false;
    Lock l;
    if (int(px.info.width) != e.doc().w || int(px.info.height) != e.doc().h) return false;
    (void)transparent;
    e.beginRender();
    int W = e.doc().w, H = e.doc().h, cols = (W + TS - 1) / TS;
    for (int y = 0; y < H; y += TS) {
        parallelFor(cols, [&](int i) { IRect r = IRect{i * TS, y, i * TS + TS, y + TS}.clip(e.doc().bounds()); e.renderRect(r, px.p + size_t(y) * px.info.stride + size_t(r.x0) * 4, int(px.info.stride)); });
        TilePool::get().trim();
    }
    return true;
}

// Draws a sample stroke for the brush list. Runs on its own engine, away from the document.
FN(void, brushPreview)(A, jfloatArray p, jint color, jobject bmp) {
    static std::mutex m;
    std::lock_guard<std::mutex> g(m);
    auto v = floats(env, p, BP_N);
    Pixels px(env, bmp);
    if (!px.p) return;
    std::lock_guard<std::recursive_timed_mutex> own(E().mu);      // shares the tile pool with the document
    static Engine* e = new Engine();
    int W = int(px.info.width), H = int(px.info.height);
    e->newDoc(W, H, 72, 0, false);
    Brush b;
    memcpy(b.p, v.data(), sizeof b.p);
    b.p[BP_TARGET] = 0;
    float s = b.p[BP_SIZE], lim = H * 0.42f;
    b.p[BP_SIZE] = std::max(std::min(s, 2.f), std::min(lim, 2 + s * 0.42f * H / 100.f));
    b.p[BP_STABILIZER] = 0;
    b.p[BP_AIRBRUSH] = 0;
    int kind = int(b.p[BP_KIND]);
    auto run = [&](const Brush& q, uint32_t c, float x0, float x1, float amp, bool vertical) {
        e->setBrush(q, c, 0xFF9AA3AD);
        std::vector<InputEvent> ev;
        for (int i = 0; i <= 48; i++) {
            float t = i / 48.f, pr = std::pow(std::max(0.f, std::sin(t * 3.1415f)), 0.75f);
            float x = x0 + (x1 - x0) * t, y = vertical ? H * (0.1f + 0.8f * t) : H * 0.5f - std::sin(t * 6.283f) * amp;
            ev.push_back({i ? IN_MOVE : IN_DOWN, x, y, vertical ? 1.f : pr, 0, 0, i * 4.0});
        }
        ev.push_back({IN_UP, ev.back().x, ev.back().y, 0, 0, 0, 200});
        e->pushInput(ev.data(), int(ev.size()));
        e->processInput(0);
    };
    if (kind != BK_PAINT || b.p[BP_MIX] >= 0.99f) {
        Brush f{};
        f.p[BP_SIZE] = H * 0.1f; f.p[BP_OPACITY] = f.p[BP_FLOW] = f.p[BP_HARDNESS] = f.p[BP_ROUNDNESS] = f.p[BP_SIZE_MIN] = f.p[BP_OPACITY_MIN] = f.p[BP_FLOW_MIN] = f.p[BP_AA] = f.p[BP_COUNT] = f.p[BP_SIZE_CURVE] = 1;
        f.p[BP_SPACING] = 0.1f; f.p[BP_GRAIN_SCALE] = 1;
        for (float x = W * 0.12f; x < W * 0.93f; x += H * 0.22f) run(f, uint32_t(color), x, x, 0, true);
    }
    run(b, uint32_t(color), W * 0.09f, W * 0.91f, H * 0.17f, false);
    e->beginRender();
    for (int y = 0; y < H; y++) memset(px.p + size_t(y) * px.info.stride, 0, size_t(W) * 4);
    e->renderRect({0, 0, W, H}, px.p, int(px.info.stride));
}

// Files. An empty result means success.
FN(jbyteArray, saveInk)(A, jbyteArray p) { std::string err; bool ok = Io::saveInk(E(), str(env, p), err); return bytes(env, ok ? "" : err.empty() ? "Save failed" : err); }
FN(jbyteArray, verifyInk)(A, jbyteArray p) { std::string err; bool ok = Io::verifyInk(str(env, p), err); return bytes(env, ok ? "" : err.empty() ? "Verification failed" : err); }
FN(jbyteArray, loadInk)(A, jbyteArray p) { std::string err; bool ok = Io::loadInk(E(), str(env, p), err); return bytes(env, ok ? (err.empty() ? "" : "warn:" + err) : err.empty() ? "Open failed" : err); }
FN(jbyteArray, exportPng)(A, jbyteArray p, jboolean transparent, jint layer) { std::string err; bool ok = Io::exportPng(E(), str(env, p), transparent, layer, err); return bytes(env, ok ? "" : err.empty() ? "Export failed" : err); }
FN(jbyteArray, exportPsd)(A, jbyteArray p) { std::string err; bool ok = Io::exportPsd(E(), str(env, p), err); return bytes(env, ok ? "" : err.empty() ? "Export failed" : err); }
FN(jbyteArray, importPsd)(A, jbyteArray p) { std::string err; bool ok = Io::importPsd(E(), str(env, p), err); return bytes(env, ok ? "" : err.empty() ? "Open failed" : err); }

FN(void, glCreated)(A) { U; R().contextLost(); std::lock_guard<std::recursive_timed_mutex> g(E().mu); E().markAll(); }
FN(void, glResize)(A, jint w, jint h) { U; R().resize(w, h); }
// matrix (6), scale, bg rgb, grid, pixel grid, time
FN(jint, glFrame)(A, jint w, jint h, jfloatArray a) {
    float f[13];
    env->GetFloatArrayRegion(a, 0, 13, f);
    ViewParams v{};
    memcpy(v.m, f, 24);
    v.scale = f[6]; v.w = w; v.h = h; v.bg[0] = f[7]; v.bg[1] = f[8]; v.bg[2] = f[9]; v.grid = int(f[10]); v.pixelGrid = f[11] > 0.5f; v.time = f[12];
    return R().frame(E(), v);
}
