#include "io.h"

#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <zlib.h>

#include <cerrno>
#include <random>

namespace ink {

namespace {
const char HEAD[9] = "INKSTD01";
const char TAIL[9] = "INKSTEND";
constexpr uint32_t VERSION = 1;
constexpr int TAIL_LEN = 32;

struct Out {
    std::vector<uint8_t> b;
    void raw(const void* p, size_t n) { auto* q = static_cast<const uint8_t*>(p); b.insert(b.end(), q, q + n); }
    void u8(int v) { b.push_back(uint8_t(v)); }
    void u32(uint32_t v) { for (int i = 0; i < 4; i++) b.push_back(uint8_t(v >> (i * 8))); }
    void u64(uint64_t v) { u32(uint32_t(v)); u32(uint32_t(v >> 32)); }
    void f32(float v) { uint32_t u; memcpy(&u, &v, 4); u32(u); }
    void str(const std::string& s) { u32(uint32_t(s.size())); raw(s.data(), s.size()); }
};
struct In {
    const uint8_t* p; const uint8_t* e; bool ok = true;
    bool need(size_t n) { if (size_t(e - p) < n) ok = false; return ok; }
    int u8() { return need(1) ? *p++ : 0; }
    uint32_t u32() { if (!need(4)) return 0; uint32_t v = 0; for (int i = 0; i < 4; i++) v |= uint32_t(p[i]) << (i * 8); p += 4; return v; }
    uint64_t u64() { uint64_t a = u32(); return a | uint64_t(u32()) << 32; }
    float f32() { uint32_t u = u32(); float v; memcpy(&v, &u, 4); return (u & 0x7F800000u) == 0x7F800000u ? 0.f : v; }
    std::string str() { uint32_t n = u32(); if (n > 100000 || !need(n)) { ok = false; return ""; } std::string s(reinterpret_cast<const char*>(p), n); p += n; return s; }
};

bool writeAll(int fd, const void* p, size_t n) {
    auto* q = static_cast<const uint8_t*>(p);
    while (n) { ssize_t w = write(fd, q, n); if (w <= 0) { if (w < 0 && errno == EINTR) continue; return false; } q += w; n -= size_t(w); }
    return true;
}
bool readAt(int fd, void* p, size_t n, int64_t off) {
    auto* q = static_cast<uint8_t*>(p);
    while (n) { ssize_t r = pread(fd, q, n, off); if (r <= 0) { if (r < 0 && errno == EINTR) continue; return false; } q += r; n -= size_t(r); off += r; }
    return true;
}

// Planar split and left-delta make painted pixels compress about as well as PNG, at a fraction of the time.
void packTile(const uint8_t* px, int ch, std::vector<uint8_t>& out) {
    const int N = TS * TS;
    std::vector<uint8_t> f(size_t(N * ch));
    for (int c = 0; c < ch; c++) for (int y = 0; y < TS; y++) {
        uint8_t prev = 0;
        uint8_t* d = f.data() + c * N + y * TS;
        const uint8_t* s = px + y * TS * ch + c;
        for (int x = 0; x < TS; x++) { uint8_t v = s[x * ch]; d[x] = uint8_t(v - prev); prev = v; }
    }
    uLongf cap = compressBound(uLong(f.size()));
    out.resize(cap);
    compress2(out.data(), &cap, f.data(), uLong(f.size()), 1);
    out.resize(cap);
}
bool unpackTile(const uint8_t* z, size_t n, int ch, uint8_t* px) {
    const int N = TS * TS;
    std::vector<uint8_t> f(size_t(N * ch));
    uLongf len = uLongf(f.size());
    if (uncompress(f.data(), &len, z, uLong(n)) != Z_OK || len != f.size()) return false;
    for (int c = 0; c < ch; c++) for (int y = 0; y < TS; y++) {
        uint8_t v = 0;
        const uint8_t* s = f.data() + c * N + y * TS;
        uint8_t* d = px + y * TS * ch + c;
        for (int x = 0; x < TS; x++) { v = uint8_t(v + s[x]); d[x * ch] = v; }
    }
    return true;
}

template <class F> void smallCrew(size_t n, F f) {      // separate from the drawing workers
    std::atomic<size_t> next{0};
    auto run = [&] { for (size_t i; (i = next++) < n;) f(i); };
    std::thread a(run), b(run);
    a.join(); b.join();
}

struct Index { std::vector<uint8_t> raw; int64_t end = 0; uint64_t fileId = 0; };

bool readIndexAt(int fd, int64_t tailOff, Index& ix) {
    uint8_t t[TAIL_LEN];
    if (tailOff < 16 || !readAt(fd, t, TAIL_LEN, tailOff) || memcmp(t + 24, TAIL, 8)) return false;
    In in{t, t + TAIL_LEN};
    int64_t off = int64_t(in.u64());
    uint32_t len = in.u32(), raw = in.u32(), crc = in.u32(), ver = in.u32();
    if (ver > VERSION || off < 16 || off + len != tailOff || raw > (512u << 20)) return false;
    std::vector<uint8_t> z(len);
    if (!readAt(fd, z.data(), len, off) || crc32(0, z.data(), len) != crc) return false;
    ix.raw.resize(raw);
    uLongf n = raw;
    if (uncompress(ix.raw.data(), &n, z.data(), len) != Z_OK || n != raw) return false;
    ix.end = tailOff + TAIL_LEN;
    return true;
}

bool findIndex(int fd, Index& ix, std::string& err) {
    struct stat st;
    uint8_t h[16];
    if (fstat(fd, &st) || !readAt(fd, h, 16, 0) || memcmp(h, HEAD, 8)) { err = "This is not an Inkspire file"; return false; }
    memcpy(&ix.fileId, h + 8, 8);
    if (readIndexAt(fd, st.st_size - TAIL_LEN, ix)) return true;
    // The last save was cut short: walk back to the previous complete one.
    std::vector<uint8_t> buf(1 << 20);
    int64_t end = st.st_size;
    while (end > 16) {
        int64_t from = std::max<int64_t>(0, end - int64_t(buf.size()));
        size_t n = size_t(end - from);
        if (!readAt(fd, buf.data(), n, from)) break;
        for (size_t i = n; i-- > 0;)
            if (i + 8 <= n && buf[i] == 'I' && !memcmp(buf.data() + i, TAIL, 8) && readIndexAt(fd, from + int64_t(i) - 24, ix)) return true;
        if (from == 0) break;
        end = from + 7;
    }
    err = "The file is damaged and no complete save was found in it";
    return false;
}

struct TileLoc { int layer; int plane; uint64_t key; int64_t off; uint32_t len, crc; };   // plane 0 pixels, 1 mask

bool parse(const Index& ix, DocState& d, std::vector<TileLoc>& locs) {
    In in{ix.raw.data(), ix.raw.data() + ix.raw.size()};
    in.u32();
    d.w = int(in.u32()); d.h = int(in.u32()); d.dpi = int(in.u32()); d.paper = in.u32(); d.paperOn = in.u8(); d.active = int(in.u32());
    if (!in.ok || d.w < 1 || d.h < 1 || d.w > MAX_DIM || d.h > MAX_DIM) return false;
    uint32_t n = in.u32();
    if (n > 5000) return false;
    for (uint32_t i = 0; i < n && in.ok; i++) {
        auto l = std::make_shared<Layer>();
        uint32_t size = in.u32();
        const uint8_t* start = in.p;
        if (!in.need(size)) return false;
        l->id = int(in.u32()); l->parent = int(in.u32()); l->type = in.u8(); l->name = in.str();
        uint32_t f = in.u32();
        l->visible = f & 1; l->locked = f & 2; l->alphaLock = f & 4; l->clip = f & 8; l->reference = f & 16; l->draft = f & 32;
        l->expanded = f & 64; l->tintOn = f & 128; l->hasMask = f & 256; l->maskOn = f & 512;
        l->opacity = clampf(in.f32(), 0, 1); l->blend = clampi(int(in.u32()), 0, BM_COUNT - 1); l->tint = in.u32(); l->label = int(in.u32());
        l->adj = int(in.u32());
        for (float& v : l->adjP) v = in.f32();
        for (int plane = 0; plane < 2; plane++) {
            uint32_t c = in.u32();
            for (uint32_t k = 0; k < c && in.ok; k++) { TileLoc t{int(i), plane, in.u64(), 0, 0, 0}; t.off = int64_t(in.u64()); t.len = in.u32(); t.crc = in.u32(); locs.push_back(t); }
        }
        if (!in.ok) return false;
        in.p = start + size;      // newer versions may append fields
        d.layers.push_back(l);
    }
    return in.ok && !d.layers.empty();
}

struct Fd { int v; explicit Fd(int f) : v(f) {} ~Fd() { if (v >= 0) close(v); } };
}  // namespace

bool Io::saveInk(Engine& e, const std::string& path, std::string& err) {
    DocState snap;
    { std::lock_guard<std::recursive_timed_mutex> g(e.mu); snap = e.cur_; }

    struct Item { Tile* t; int ch; };
    std::vector<Item> all;
    for (auto& l : snap.layers) {
        for (auto& k : l->px.t) all.push_back({k.second.get(), 4});
        for (auto& k : l->mask.t) all.push_back({k.second.get(), 1});
    }
    uint64_t fileId = 0;
    int64_t size = 0;
    bool append = false;
    {
        Fd f(open(path.c_str(), O_RDONLY));
        if (f.v >= 0) {
            uint8_t h[16];
            struct stat st;
            if (readAt(f.v, h, 16, 0) && !memcmp(h, HEAD, 8) && !fstat(f.v, &st)) {
                memcpy(&fileId, h + 8, 8);
                size = st.st_size;
                int64_t live = 0;
                size_t have = 0;
                std::set<Tile*> seen;
                for (auto& it : all) if (it.t->fileId == fileId && seen.insert(it.t).second) { live += it.t->fileLen; have++; }
                append = fileId && (have > 0 || all.empty()) && size < live * 2 + (16 << 20);
            }
        }
    }
    std::string target = path;
    if (!append) {
        std::random_device rd;
        fileId = (uint64_t(rd()) << 32 | rd()) | 1;
        target = path + ".tmp";
        size = 0;
    }
    Fd f(open(target.c_str(), append ? O_WRONLY : O_WRONLY | O_CREAT | O_TRUNC, 0600));
    if (f.v < 0) { err = "Can't write to storage"; return false; }
    if (append) { if (lseek(f.v, size, SEEK_SET) != size) { err = "Can't write to storage"; return false; } }
    else { uint8_t h[16]; memcpy(h, HEAD, 8); memcpy(h + 8, &fileId, 8); if (!writeAll(f.v, h, 16)) { err = "Storage is full"; unlink(target.c_str()); return false; } size = 16; }

    auto fail = [&] {
        err = "Storage is full. Your previous save is untouched.";
        if (append) { if (ftruncate(f.v, size) != 0) {} } else unlink(target.c_str());
        return false;
    };
    std::vector<Item> todo;
    std::set<Tile*> seen;
    for (auto& it : all) if (it.t->fileId != fileId && seen.insert(it.t).second) todo.push_back(it);
    struct Loc { int64_t off; uint32_t len, crc; };
    std::unordered_map<Tile*, Loc> where;
    int64_t at = size;
    TilePool& pool = TilePool::get();
    for (size_t off = 0; off < todo.size(); off += 32) {
        size_t n = std::min<size_t>(32, todo.size() - off);
        std::vector<std::vector<uint8_t>> z(n);
        smallCrew(n, [&](size_t i) { Item& it = todo[off + i]; std::vector<uint8_t> raw(it.t->bytes); pool.read(it.t, raw.data()); packTile(raw.data(), it.ch, z[i]); });
        for (size_t i = 0; i < n; i++) {
            if (!writeAll(f.v, z[i].data(), z[i].size())) return fail();
            where[todo[off + i].t] = {at, uint32_t(z[i].size()), uint32_t(crc32(0, z[i].data(), uInt(z[i].size())))};
            at += int64_t(z[i].size());
        }
    }
    Out o;
    o.u32(VERSION);
    o.u32(uint32_t(snap.w)); o.u32(uint32_t(snap.h)); o.u32(uint32_t(snap.dpi)); o.u32(snap.paper); o.u8(snap.paperOn); o.u32(uint32_t(snap.active));
    o.u32(uint32_t(snap.layers.size()));
    for (auto& lp : snap.layers) {
        const Layer& l = *lp;
        Out q;
        q.u32(uint32_t(l.id)); q.u32(uint32_t(l.parent)); q.u8(l.type); q.str(l.name);
        q.u32(uint32_t(l.visible) | l.locked << 1 | l.alphaLock << 2 | l.clip << 3 | l.reference << 4 | l.draft << 5 | l.expanded << 6 |
              l.tintOn << 7 | l.hasMask << 8 | l.maskOn << 9);
        q.f32(l.opacity); q.u32(uint32_t(l.blend)); q.u32(l.tint); q.u32(uint32_t(l.label)); q.u32(uint32_t(l.adj));
        for (float v : l.adjP) q.f32(v);
        for (const Surface* s : {&l.px, &l.mask}) {
            q.u32(uint32_t(s->t.size()));
            for (auto& k : s->t) {
                Tile* t = k.second.get();
                auto w = where.find(t);
                Loc loc = w != where.end() ? w->second : Loc{t->fileOff, t->fileLen, t->fileCrc};
                q.u64(k.first); q.u64(uint64_t(loc.off)); q.u32(loc.len); q.u32(loc.crc);
            }
        }
        o.u32(uint32_t(q.b.size()));
        o.raw(q.b.data(), q.b.size());
    }
    uLongf zn = compressBound(uLong(o.b.size()));
    std::vector<uint8_t> z(zn);
    compress2(z.data(), &zn, o.b.data(), uLong(o.b.size()), 6);
    if (!writeAll(f.v, z.data(), zn) || fsync(f.v)) return fail();
    Out t;
    t.u64(uint64_t(at)); t.u32(uint32_t(zn)); t.u32(uint32_t(o.b.size())); t.u32(uint32_t(crc32(0, z.data(), uInt(zn)))); t.u32(VERSION); t.raw(TAIL, 8);
    if (!writeAll(f.v, t.b.data(), t.b.size()) || fsync(f.v)) return fail();
    if (!append && rename(target.c_str(), path.c_str())) { err = "Can't replace the old file"; unlink(target.c_str()); return false; }
    for (auto& w : where) { w.first->fileOff = w.second.off; w.first->fileLen = w.second.len; w.first->fileCrc = w.second.crc; w.first->fileId = fileId; }
    return true;
}

bool Io::loadInk(Engine& e, const std::string& path, std::string& err) {
    Fd f(open(path.c_str(), O_RDONLY));
    if (f.v < 0) { err = "Can't open the file"; return false; }
    Index ix;
    if (!findIndex(f.v, ix, err)) return false;
    DocState d;
    std::vector<TileLoc> locs;
    if (!parse(ix, d, locs)) { err = "The file is damaged"; return false; }
    std::atomic<int> bad{0};
    for (size_t off = 0; off < locs.size(); off += 64) {
        size_t n = std::min<size_t>(64, locs.size() - off);
        std::vector<Tile*> made(n, nullptr);
        smallCrew(n, [&](size_t i) {
            const TileLoc& L = locs[off + i];
            int ch = L.plane ? 1 : 4;
            if (L.len > (1u << 20)) { bad++; return; }
            std::vector<uint8_t> z(L.len);
            if (!readAt(f.v, z.data(), L.len, L.off) || crc32(0, z.data(), L.len) != L.crc) { bad++; return; }
            Tile* t = TilePool::get().create(uint32_t(TS * TS * ch), false);
            if (!unpackTile(z.data(), z.size(), ch, t->px)) { bad++; memset(t->px, 0, t->bytes); }
            else { t->fileId = ix.fileId; t->fileOff = L.off; t->fileLen = L.len; t->fileCrc = L.crc; }
            made[i] = t;
        });
        for (size_t i = 0; i < n; i++) if (made[i]) {
            Layer& l = *d.layers[size_t(locs[off + i].layer)];
            (locs[off + i].plane ? l.mask : l.px).t[locs[off + i].key] = TileRef(made[i]);
        }
        std::lock_guard<std::recursive_timed_mutex> g(e.mu);
        TilePool::get().trim();
    }
    if (bad) err = std::to_string(bad.load()) + " damaged area(s) could not be read and were left blank";
    std::lock_guard<std::recursive_timed_mutex> g(e.mu);
    e.setState(std::move(d));
    return true;
}

bool Io::verifyInk(const std::string& path, std::string& err) {
    Fd f(open(path.c_str(), O_RDONLY));
    if (f.v < 0) { err = "Can't reopen the saved file"; return false; }
    struct stat st;
    Index ix;
    if (fstat(f.v, &st) || !findIndex(f.v, ix, err)) return false;
    if (ix.end != st.st_size) { err = "The saved file is incomplete"; return false; }
    DocState d;
    std::vector<TileLoc> locs;
    if (!parse(ix, d, locs)) { err = "The saved file is damaged"; return false; }
    std::vector<uint8_t> z;
    for (auto& L : locs) {
        z.resize(L.len);
        if (!readAt(f.v, z.data(), L.len, L.off) || crc32(0, z.data(), L.len) != L.crc) { err = "The saved file is damaged"; return false; }
    }
    return true;
}

// ---------------------------------------------------------------- PNG
static void be32(uint8_t* p, uint32_t v) { p[0] = uint8_t(v >> 24); p[1] = uint8_t(v >> 16); p[2] = uint8_t(v >> 8); p[3] = uint8_t(v); }

bool Io::exportPng(Engine& e, const std::string& path, bool transparent, int layerId, std::string& err) {
    Engine x;
    { std::lock_guard<std::recursive_timed_mutex> g(e.mu); x.cur_ = e.cur_; }
    if (transparent) x.cur_.paperOn = false;
    if (layerId) {
        x.cur_.paperOn = false;
        std::vector<LayerPtr> keep;
        for (auto& l : x.cur_.layers) if (l->id == layerId) { auto c = std::make_shared<Layer>(*l); c->visible = true; c->parent = 0; c->clip = false; keep.push_back(c); }
        x.cur_.layers = keep;
    } else {
        for (auto& l : x.cur_.layers) if (l->draft) { auto c = std::make_shared<Layer>(*l); c->visible = false; l = c; }
    }
    x.beginRender();
    FILE* f = fopen(path.c_str(), "wb");
    if (!f) { err = "Can't write the PNG"; return false; }
    bool ok = true, alpha = !x.cur_.paperOn;
    auto chunk = [&](const char* id, const uint8_t* p, size_t n) {
        uint8_t h[8];
        be32(h, uint32_t(n)); memcpy(h + 4, id, 4);
        uint32_t c = uint32_t(crc32(crc32(0, h + 4, 4), p, uInt(n)));
        uint8_t t[4];
        be32(t, c);
        ok = ok && fwrite(h, 1, 8, f) == 8 && (n == 0 || fwrite(p, 1, n, f) == n) && fwrite(t, 1, 4, f) == 4;
    };
    static const uint8_t sig[8] = {0x89, 'P', 'N', 'G', 13, 10, 26, 10};
    ok = fwrite(sig, 1, 8, f) == 8;
    const int w = x.cur_.w, h = x.cur_.h, bpp = alpha ? 4 : 3;
    uint8_t ih[13];
    be32(ih, uint32_t(w)); be32(ih + 4, uint32_t(h));
    ih[8] = 8; ih[9] = alpha ? 6 : 2; ih[10] = ih[11] = ih[12] = 0;
    chunk("IHDR", ih, 13);
    uint8_t ph[9];
    be32(ph, uint32_t(x.cur_.dpi / 0.0254 + 0.5)); be32(ph + 4, uint32_t(x.cur_.dpi / 0.0254 + 0.5)); ph[8] = 1;
    chunk("pHYs", ph, 9);
    z_stream zs{};
    deflateInit(&zs, 4);
    std::vector<uint8_t> rgba(size_t(w) * TS * 4), row(size_t(w * bpp + 1)), out(1 << 18);
    zs.next_out = out.data(); zs.avail_out = uInt(out.size());
    for (int y0 = 0; y0 < h && ok; y0 += TS) {
        int n = std::min(TS, h - y0);
        {
            std::lock_guard<std::recursive_timed_mutex> g(e.mu);
            parallelFor((w + TS - 1) / TS, [&](int i) { x.renderRect({i * TS, y0, std::min(w, i * TS + TS), y0 + n}, rgba.data() + i * TS * 4, w * 4); });
            TilePool::get().trim();
        }
        for (int y = 0; y < n && ok; y++) {
            const uint8_t* s = rgba.data() + size_t(y) * size_t(w) * 4;
            uint8_t prev[4] = {0, 0, 0, 0};
            row[0] = 1;
            for (int i = 0; i < w; i++) {
                int a = s[i * 4 + 3];
                for (int c = 0; c < bpp; c++) {
                    uint8_t v = c == 3 ? uint8_t(a) : a == 255 ? s[i * 4 + c] : a ? uint8_t(std::min(255, (s[i * 4 + c] * 255 + a / 2) / a)) : 0;
                    row[size_t(1 + i * bpp + c)] = uint8_t(v - prev[c]);
                    prev[c] = v;
                }
            }
            zs.next_in = row.data(); zs.avail_in = uInt(row.size());
            bool last = y0 + y == h - 1;
            int r;
            do {
                r = deflate(&zs, last ? Z_FINISH : Z_NO_FLUSH);
                if (zs.avail_out == 0 || (last && r == Z_STREAM_END)) {
                    chunk("IDAT", out.data(), out.size() - zs.avail_out);
                    zs.next_out = out.data(); zs.avail_out = uInt(out.size());
                }
            } while (ok && (zs.avail_in || (last && r != Z_STREAM_END)));
        }
    }
    deflateEnd(&zs);
    chunk("IEND", nullptr, 0);
    ok = fclose(f) == 0 && ok;
    if (!ok) { err = "Storage is full"; unlink(path.c_str()); }
    return ok;
}

// ---------------------------------------------------------------- PSD
static const struct { int mode; char key[5]; } PSD_BLEND[] = {
    {BM_NORMAL, "norm"}, {BM_DARKEN, "dark"}, {BM_MULTIPLY, "mul "}, {BM_COLOR_BURN, "idiv"}, {BM_LINEAR_BURN, "lbrn"}, {BM_SUBTRACT, "fsub"},
    {BM_DARKER, "dkCl"}, {BM_LIGHTEN, "lite"}, {BM_SCREEN, "scrn"}, {BM_COLOR_DODGE, "div "}, {BM_GLOW_DODGE, "div "}, {BM_ADD, "lddg"},
    {BM_ADD_GLOW, "lddg"}, {BM_LIGHTER, "lgCl"}, {BM_OVERLAY, "over"}, {BM_SOFT_LIGHT, "sLit"}, {BM_HARD_LIGHT, "hLit"}, {BM_VIVID_LIGHT, "vLit"},
    {BM_LINEAR_LIGHT, "lLit"}, {BM_PIN_LIGHT, "pLit"}, {BM_HARD_MIX, "hMix"}, {BM_DIFFERENCE, "diff"}, {BM_EXCLUSION, "smud"}, {BM_DIVIDE, "fdiv"},
    {BM_HUE, "hue "}, {BM_SATURATION, "sat "}, {BM_COLOR, "colr"}, {BM_LUMINOSITY, "lum "}, {BM_PASS_THROUGH, "pass"}};
static const char* psdKey(int m) { for (auto& b : PSD_BLEND) if (b.mode == m) return b.key; return "norm"; }
static int psdMode(const char* k) { for (auto& b : PSD_BLEND) if (!memcmp(b.key, k, 4)) return b.mode; return BM_NORMAL; }

static void packBits(const uint8_t* s, int n, std::vector<uint8_t>& o) {
    int i = 0;
    while (i < n) {
        int r = 1;
        while (i + r < n && r < 128 && s[i + r] == s[i]) r++;
        if (r >= 3) { o.push_back(uint8_t(257 - r)); o.push_back(s[i]); i += r; continue; }
        int st = i;
        while (i < n && i - st < 128 && !(i + 2 < n && s[i] == s[i + 1] && s[i] == s[i + 2])) i++;
        o.push_back(uint8_t(i - st - 1));
        o.insert(o.end(), s + st, s + i);
    }
}

static std::u16string utf16(const std::string& s) {
    std::u16string o;
    for (size_t i = 0; i < s.size();) {
        unsigned char c = uint8_t(s[i]);
        int n = c < 0x80 ? 1 : c < 0xE0 ? 2 : c < 0xF0 ? 3 : 4;
        uint32_t v = n == 1 ? c : c & (0xFF >> (n + 1));
        for (int k = 1; k < n && i + size_t(k) < s.size(); k++) v = v << 6 | (uint8_t(s[i + size_t(k)]) & 63);
        i += size_t(n);
        if (v >= 0x10000) { v -= 0x10000; o += char16_t(0xD800 + (v >> 10)); o += char16_t(0xDC00 + (v & 1023)); } else o += char16_t(v);
    }
    return o;
}

struct Be {      // big-endian file writer
    FILE* f; bool ok = true;
    void raw(const void* p, size_t n) { if (n && fwrite(p, 1, n, f) != n) ok = false; }
    void u8(int v) { uint8_t b = uint8_t(v); raw(&b, 1); }
    void u16(int v) { uint8_t b[2] = {uint8_t(v >> 8), uint8_t(v)}; raw(b, 2); }
    void u32(uint32_t v) { uint8_t b[4]; be32(b, v); raw(b, 4); }
    long pos() { return ftell(f); }
    void patch(long at, uint32_t v) { long p = pos(); fseek(f, at, SEEK_SET); u32(v); fseek(f, p, SEEK_SET); }
};

bool Io::exportPsd(Engine& e, const std::string& path, std::string& err) {
    Engine x;
    { std::lock_guard<std::recursive_timed_mutex> g(e.mu); x.cur_ = e.cur_; }
    const int W = x.cur_.w, H = x.cur_.h;
    if (W > 30000 || H > 30000) { err = "PSD files can't be larger than 30,000 pixels per side"; return false; }
    x.beginRender();
    FILE* f = fopen(path.c_str(), "wb");
    if (!f) { err = "Can't write the PSD"; return false; }
    Be o{f};
    o.raw("8BPS", 4); o.u16(1); for (int i = 0; i < 6; i++) o.u8(0);
    o.u16(4); o.u32(uint32_t(H)); o.u32(uint32_t(W)); o.u16(8); o.u16(3);
    o.u32(0);
    o.u32(28); o.raw("8BIM", 4); o.u16(1005); o.u16(0); o.u32(16);
    o.u32(uint32_t(x.cur_.dpi) << 16); o.u16(1); o.u16(1); o.u32(uint32_t(x.cur_.dpi) << 16); o.u16(1); o.u16(1);

    struct Rec { const Layer* l; int kind; IRect r, m; long len[5]; int ch; };   // kind 0 pixels, 1 folder header, 2 folder end, 3 paper
    std::vector<Rec> recs;
    Layer paper;
    if (x.cur_.paperOn) { paper.name = "Paper"; recs.push_back({&paper, 3, x.cur_.bounds(), {}, {0}, 4}); }
    std::function<void(int)> walk = [&](int parent) {
        for (auto& l : x.cur_.layers) {
            if (l->parent != parent || l->type == LT_ADJUST) continue;
            if (l->type == LT_GROUP) { recs.push_back({l.get(), 2, {}, {}, {0}, 4}); walk(l->id); recs.push_back({l.get(), 1, {}, {}, {0}, 4}); }
            else {
                std::lock_guard<std::recursive_timed_mutex> g(e.mu);
                Rec r{l.get(), 0, l->px.tightBounds(), {}, {0}, 4};
                if (l->hasMask) { r.m = l->mask.t.empty() ? IRect{} : l->mask.tileBounds(); r.ch = 5; }
                recs.push_back(r);
            }
        }
    };
    walk(0);
    long lmStart = o.pos(); o.u32(0);
    long liStart = o.pos(); o.u32(0);
    o.u16(-int(recs.size()));
    for (Rec& r : recs) {
        o.u32(uint32_t(r.r.y0)); o.u32(uint32_t(r.r.x0)); o.u32(uint32_t(r.r.y1)); o.u32(uint32_t(r.r.x1));
        o.u16(r.ch);
        static const int ids[5] = {-1, 0, 1, 2, -2};
        for (int c = 0; c < r.ch; c++) { o.u16(ids[c]); r.len[c] = o.pos(); o.u32(2); }
        o.raw("8BIM", 4);
        o.raw(r.kind == 2 ? "norm" : psdKey(r.l->blend == BM_PASS_THROUGH ? int(BM_NORMAL) : r.l->blend), 4);
        o.u8(int(r.l->opacity * 255 + 0.5f)); o.u8(r.l->clip && r.kind == 0 ? 1 : 0);
        o.u8((r.l->alphaLock ? 1 : 0) | (r.l->visible ? 0 : 2) | (r.kind == 1 || r.kind == 2 ? 24 : 8)); o.u8(0);
        long ex = o.pos(); o.u32(0);
        if (r.ch == 5) { o.u32(20); o.u32(uint32_t(r.m.y0)); o.u32(uint32_t(r.m.x0)); o.u32(uint32_t(r.m.y1)); o.u32(uint32_t(r.m.x1)); o.u8(255); o.u8(r.l->maskOn ? 0 : 2); o.u16(0); }
        else o.u32(0);
        o.u32(0);
        std::string nm = r.kind == 2 ? "</Layer group>" : r.l->name;
        std::string ascii;
        for (char c : nm) if (ascii.size() < 60) ascii += uint8_t(c) < 128 ? c : '_';
        o.u8(int(ascii.size())); o.raw(ascii.data(), ascii.size());
        for (size_t p = ascii.size() + 1; p & 3; p++) o.u8(0);
        std::u16string u = utf16(nm);
        size_t bytes = 4 + u.size() * 2, padded = (bytes + 3) & ~size_t(3);
        o.raw("8BIMluni", 8); o.u32(uint32_t(padded)); o.u32(uint32_t(u.size()));
        for (char16_t c : u) o.u16(c);
        for (size_t p = bytes; p < padded; p++) o.u8(0);
        if (r.kind == 1 || r.kind == 2) { o.raw("8BIMlsct", 8); o.u32(12); o.u32(r.kind == 2 ? 3 : r.l->expanded ? 1 : 2); o.raw("8BIM", 4); o.raw(r.kind == 2 ? "norm" : psdKey(r.l->blend), 4); }
        o.patch(ex, uint32_t(o.pos() - ex - 4));
    }
    bool big = false;
    for (Rec& r : recs) {
        int w = r.r.w(), h = r.r.h();
        if (r.r.empty()) for (int c = 0; c < 4; c++) o.u16(0);
        else for (int c = 0; c < 4 && o.ok; c++) {
            long start = o.pos();
            o.u16(1);
            long table = o.pos();
            std::vector<uint8_t> cnt(size_t(h * 2)), z, line(static_cast<size_t>(w)), px(size_t(w) * TS * 4);
            o.raw(cnt.data(), cnt.size());
            for (int y0 = r.r.y0; y0 < r.r.y1; y0 = ((y0 >> TSH) + 1) << TSH) {
                int y1 = std::min(r.r.y1, ((y0 >> TSH) + 1) << TSH);
                if (r.kind == 0) { std::lock_guard<std::recursive_timed_mutex> g(e.mu); r.l->px.fetch({r.r.x0, y0, r.r.x1, y1}, px.data(), w * 4); TilePool::get().trim(); }
                z.clear();
                for (int y = y0; y < y1; y++) {
                    const uint8_t* s = px.data() + size_t(y - y0) * size_t(w) * 4;
                    int k = c == 0 ? 3 : c - 1;
                    for (int i = 0; i < w; i++) {
                        if (r.kind == 3) { line[size_t(i)] = k == 3 ? 255 : uint8_t(x.cur_.paper >> (16 - k * 8)); continue; }
                        int a = s[i * 4 + 3];
                        line[size_t(i)] = k == 3 ? uint8_t(a) : a ? uint8_t(std::min(255, (s[i * 4 + k] * 255 + a / 2) / a)) : 0;
                    }
                    size_t before = z.size();
                    packBits(line.data(), w, z);
                    size_t n = z.size() - before;
                    cnt[size_t((y - r.r.y0) * 2)] = uint8_t(n >> 8); cnt[size_t((y - r.r.y0) * 2 + 1)] = uint8_t(n);
                }
                o.raw(z.data(), z.size());
            }
            long end = o.pos();
            fseek(f, table, SEEK_SET); o.raw(cnt.data(), cnt.size()); fseek(f, end, SEEK_SET);
            o.patch(r.len[c], uint32_t(end - start));
            if (end > 2000000000L) { big = true; o.ok = false; }
        }
        if (r.ch == 5) {
            long start = o.pos();
            o.u16(0);
            int mw = r.m.w();
            std::vector<uint8_t> line(size_t(std::max(0, mw)));
            for (int y = r.m.y0; y < r.m.y1; y++) {
                { std::lock_guard<std::recursive_timed_mutex> g(e.mu); r.l->mask.fetch({r.m.x0, y, r.m.x1, y + 1}, line.data(), mw); }
                for (auto& v : line) v = uint8_t(255 - v);
                o.raw(line.data(), line.size());
            }
            o.patch(r.len[4], uint32_t(o.pos() - start));
        }
    }
    if ((o.pos() - liStart - 4) & 1) o.u8(0);
    o.patch(liStart, uint32_t(o.pos() - liStart - 4));
    o.u32(0);
    o.patch(lmStart, uint32_t(o.pos() - lmStart - 4));
    // flattened preview for programs that do not read layers
    o.u16(1);
    long table = o.pos();
    std::vector<uint8_t> cnt(size_t(H) * 8);
    o.raw(cnt.data(), cnt.size());
    std::vector<uint8_t> px(size_t(W) * TS * 4), line(static_cast<size_t>(W)), z;
    for (int c = 0; c < 4 && o.ok; c++) for (int y0 = 0; y0 < H && o.ok; y0 += TS) {
        int n = std::min(TS, H - y0);
        { std::lock_guard<std::recursive_timed_mutex> g(e.mu);
          parallelFor((W + TS - 1) / TS, [&](int i) { x.renderRect({i * TS, y0, std::min(W, i * TS + TS), y0 + n}, px.data() + i * TS * 4, W * 4); });
          TilePool::get().trim(); }
        z.clear();
        for (int y = 0; y < n; y++) {
            const uint8_t* s = px.data() + size_t(y) * size_t(W) * 4;
            for (int i = 0; i < W; i++) { int a = s[i * 4 + 3]; line[size_t(i)] = c == 3 ? uint8_t(a) : a ? uint8_t(std::min(255, (s[i * 4 + c] * 255 + a / 2) / a)) : 255; }
            size_t b = z.size();
            packBits(line.data(), W, z);
            size_t k = z.size() - b, q = (size_t(c) * size_t(H) + size_t(y0 + y)) * 2;
            cnt[q] = uint8_t(k >> 8); cnt[q + 1] = uint8_t(k);
        }
        o.raw(z.data(), z.size());
        if (o.pos() > 2000000000L) { big = true; o.ok = false; }
    }
    fseek(f, table, SEEK_SET);
    o.raw(cnt.data(), cnt.size());
    bool ok = fclose(f) == 0 && o.ok;
    if (!ok) { err = big ? "This artwork is over the 2 GB limit of PSD files" : "Storage is full"; unlink(path.c_str()); }
    return ok;
}

bool Io::importPsd(Engine& e, const std::string& path, std::string& err) {
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) { err = "Can't open the file"; return false; }
    struct Closer { FILE* f; ~Closer() { fclose(f); } } closer{f};
    fseek(f, 0, SEEK_END);
    const long size = ftell(f);
    fseek(f, 0, SEEK_SET);
    bool ok = true;
    auto rd = [&](void* p, size_t n) { if (fread(p, 1, n, f) != n) { ok = false; memset(p, 0, n); } };
    auto u8 = [&] { uint8_t b; rd(&b, 1); return int(b); };
    auto u16 = [&] { uint8_t b[2]; rd(b, 2); return b[0] << 8 | b[1]; };
    auto u32 = [&] { uint8_t b[4]; rd(b, 4); return uint32_t(b[0]) << 24 | uint32_t(b[1]) << 16 | uint32_t(b[2]) << 8 | b[3]; };
    char sig[4];
    rd(sig, 4);
    int ver = u16();
    if (memcmp(sig, "8BPS", 4) || ver != 1) { err = "This is not a PSD file"; return false; }
    fseek(f, 6, SEEK_CUR);
    int chans = u16(), H = int(u32()), W = int(u32()), depth = u16(), mode = u16();
    if (depth != 8 || mode != 3) { err = "Only 8-bit RGB PSD files can be opened"; return false; }
    if (W < 1 || H < 1 || W > MAX_DIM || H > MAX_DIM) { err = "This PSD is too large"; return false; }
    fseek(f, long(u32()), SEEK_CUR);
    long resEnd = long(u32()); resEnd += ftell(f);
    DocState d;
    d.w = W; d.h = H; d.paperOn = false;
    while (ftell(f) + 12 <= resEnd && ok) {
        rd(sig, 4); int id = u16(), n = u8(); fseek(f, n + ((n & 1) ? 0 : 1), SEEK_CUR);
        uint32_t len = u32(); long at = ftell(f);
        if (id == 1005 && len >= 4) d.dpi = clampi(int(u32() >> 16), 1, 2400);
        fseek(f, at + long(len) + (len & 1), SEEK_SET);
    }
    fseek(f, resEnd, SEEK_SET);
    long lmLen = long(u32()), lmEnd = ftell(f) + lmLen;

    auto channel = [&](int w, int h, long len, std::vector<uint8_t>& out) {
        out.assign(size_t(w) * size_t(h), 0);
        long start = ftell(f);
        if (len < 2 || start + len > size) { ok = ok && len <= 2; return; }
        int comp = u16();
        if (w && h) {
            if (comp == 0) rd(out.data(), std::min(out.size(), size_t(len - 2)));
            else {
                std::vector<uint8_t> z(size_t(len - 2));
                rd(z.data(), z.size());
                if (comp == 1) {
                    size_t p = size_t(h) * 2;
                    for (int y = 0; y < h; y++) {
                        if (size_t(y * 2 + 1) >= z.size()) break;
                        size_t n = size_t(z[size_t(y * 2)] << 8 | z[size_t(y * 2 + 1)]), end = std::min(z.size(), p + n);
                        uint8_t* q = out.data() + size_t(y) * size_t(w);
                        int x = 0;
                        while (p < end && x < w) {
                            int c = int8_t(z[p++]);
                            if (c >= 0) { int k = std::min({c + 1, w - x, int(end - p)}); memcpy(q + x, z.data() + p, size_t(k)); x += k; p += size_t(c + 1); }
                            else if (c != -128 && p < end) { int k = std::min(1 - c, w - x); memset(q + x, z[p++], size_t(k)); x += k; }
                        }
                        p = end;
                    }
                } else {
                    uLongf n = uLongf(out.size());
                    uncompress(out.data(), &n, z.data(), uLong(z.size()));
                    if (comp == 3) for (int y = 0; y < h; y++) for (int x = 1; x < w; x++) { size_t i = size_t(y) * size_t(w) + size_t(x); out[i] = uint8_t(out[i] + out[i - 1]); }
                }
            }
        }
        fseek(f, start + len, SEEK_SET);
    };
    auto put = [&](Surface& s, const IRect& r, const std::vector<uint8_t>* c) {      // r, g, b, a planes
        std::vector<uint8_t> t(TS * TS * 4);
        forTiles(r, [&](int tx, int ty) {
            IRect q = tileRect(tx, ty).clip(r);
            for (int y = q.y0; y < q.y1; y++) for (int x = q.x0; x < q.x1; x++) {
                size_t i = size_t(y - r.y0) * size_t(r.w()) + size_t(x - r.x0);
                int a = c[3].empty() ? 255 : c[3][i];
                uint8_t* p = t.data() + ((y - q.y0) * TS + x - q.x0) * 4;
                for (int k = 0; k < 3; k++) p[k] = c[k].empty() ? 0 : uint8_t(div255(c[k][i] * a));
                p[3] = uint8_t(a);
            }
            s.store(q, t.data(), TS * 4);
        });
        std::lock_guard<std::recursive_timed_mutex> g(e.mu);
        TilePool::get().trim();
    };

    auto sane = [](const IRect& r) {
        const int M = 1 << 20;
        return r.x0 > -M && r.y0 > -M && r.x1 < M && r.y1 < M && r.x1 >= r.x0 && r.y1 >= r.y0 &&
               int64_t(r.x1 - r.x0) * (r.y1 - r.y0) <= MAX_PIXELS;
    };
    struct Rec { IRect r, m; std::vector<std::pair<int, long>> ch; LayerPtr l; int sect = 0; int mdef = 0; };
    std::vector<Rec> recs;
    if (lmLen > 4) {
        uint32_t li = u32();
        if (li) {
            int n = std::abs(int(int16_t(u16())));
            for (int i = 0; i < n && ok; i++) {
                Rec r;
                r.l = std::make_shared<Layer>();
                r.r.y0 = int(u32()); r.r.x0 = int(u32()); r.r.y1 = int(u32()); r.r.x1 = int(u32());
                if (!sane(r.r)) { ok = false; break; }
                int c = u16();
                for (int k = 0; k < c && k < 64; k++) { int id = int16_t(u16()); long len = long(u32()); r.ch.push_back({id, len}); }
                rd(sig, 4);
                char key[4];
                rd(key, 4);
                r.l->blend = psdMode(key);
                r.l->opacity = float(u8()) / 255.f;
                r.l->clip = u8() != 0;
                int fl = u8();
                r.l->alphaLock = fl & 1; r.l->visible = !(fl & 2);
                u8();
                long ex = long(u32()), exEnd = ftell(f) + ex;
                uint32_t ml = u32(); long mAt = ftell(f);
                if (ml >= 18) { r.m.y0 = int(u32()); r.m.x0 = int(u32()); r.m.y1 = int(u32()); r.m.x1 = int(u32()); r.mdef = u8(); r.l->maskOn = !(u8() & 2); r.l->hasMask = true; if (!sane(r.m)) { ok = false; break; } }
                fseek(f, mAt + long(ml), SEEK_SET);
                fseek(f, long(u32()), SEEK_CUR);
                int nl = u8();
                std::string nm(size_t(nl), ' ');
                rd(&nm[0], size_t(nl));
                fseek(f, (4 - ((nl + 1) & 3)) & 3, SEEK_CUR);
                r.l->name = nm;
                while (ftell(f) + 12 <= exEnd && ok) {
                    rd(sig, 4); rd(key, 4);
                    long len = long(u32()), at = ftell(f);
                    if (!memcmp(key, "luni", 4)) {
                        uint32_t k = std::min<uint32_t>(u32(), 256);
                        std::string s;
                        for (uint32_t q = 0; q < k; q++) {
                            uint32_t v = uint32_t(u16());
                            if (v >= 0xD800 && v < 0xDC00 && q + 1 < k) { v = 0x10000 + ((v - 0xD800) << 10) + (uint32_t(u16()) - 0xDC00); q++; }
                            if (!v) continue;
                            if (v < 0x80) s += char(v);
                            else if (v < 0x800) { s += char(0xC0 | v >> 6); s += char(0x80 | (v & 63)); }
                            else if (v < 0x10000) { s += char(0xE0 | v >> 12); s += char(0x80 | (v >> 6 & 63)); s += char(0x80 | (v & 63)); }
                            else { s += char(0xF0 | v >> 18); s += char(0x80 | (v >> 12 & 63)); s += char(0x80 | (v >> 6 & 63)); s += char(0x80 | (v & 63)); }
                        }
                        r.l->name = s;
                    } else if (!memcmp(key, "lsct", 4) || !memcmp(key, "lsdk", 4)) {
                        r.sect = int(u32());
                        if (len >= 12) { rd(sig, 4); rd(key, 4); r.l->blend = psdMode(key); }
                    }
                    fseek(f, at + len + (len & 1), SEEK_SET);
                }
                fseek(f, exEnd, SEEK_SET);
                recs.push_back(std::move(r));
            }
        }
    }
    if (!ok) { err = "The PSD is damaged"; return false; }
    int nextId = 1;
    std::vector<int> groups;      // open folder ids, innermost last
    std::vector<std::vector<size_t>> kids(1);
    for (Rec& r : recs) {
        std::vector<uint8_t> c[4], m;
        for (auto& k : r.ch) {
            if (k.first >= 0 && k.first <= 2) channel(r.r.w(), r.r.h(), k.second, c[k.first]);
            else if (k.first == -1) channel(r.r.w(), r.r.h(), k.second, c[3]);
            else if (k.first == -2) channel(r.m.w(), r.m.h(), k.second, m);
            else fseek(f, k.second, SEEK_CUR);
        }
        if (!ok) { err = "The PSD is damaged"; return false; }
        if (r.sect == 3) { groups.push_back(nextId++); continue; }
        if (r.sect == 1 || r.sect == 2) {
            if (groups.empty()) continue;
            r.l->id = groups.back();
            groups.pop_back();
            r.l->type = LT_GROUP;
            r.l->expanded = r.sect == 1;
        } else {
            r.l->id = nextId++;
            if (!r.r.empty()) put(r.l->px, r.r, c);
        }
        r.l->parent = groups.empty() ? 0 : groups.back();
        if (r.l->hasMask) {
            IRect full = d.bounds();
            forTiles(full, [&](int tx, int ty) {
                uint8_t* p = r.l->mask.edit(tx, ty);
                IRect q = tileRect(tx, ty).clip(full);
                for (int y = q.y0; y < q.y1; y++) for (int x = q.x0; x < q.x1; x++) {
                    bool in = x >= r.m.x0 && x < r.m.x1 && y >= r.m.y0 && y < r.m.y1 && !m.empty();
                    p[(y & 255) * TS + (x & 255)] = uint8_t(255 - (in ? m[size_t(y - r.m.y0) * size_t(r.m.w()) + size_t(x - r.m.x0)] : r.mdef));
                }
                r.l->mask.pruneIfEmpty(tkey(tx, ty));
            });
        }
        if (r.l->name.empty()) r.l->name = "Layer " + std::to_string(r.l->id);
        d.layers.push_back(r.l);
    }
    if (d.layers.empty()) {          // flat file: use the merged image
        fseek(f, lmEnd, SEEK_SET);
        int comp = u16();
        if (comp > 1) { err = "This PSD has no readable image"; return false; }
        int n = std::min(chans, 4);
        std::vector<int> cnt;
        if (comp == 1) for (int i = 0; i < chans * H; i++) cnt.push_back(u16());
        std::vector<uint8_t> c[4];
        for (int k = 0; k < n; k++) {
            c[k].assign(size_t(W) * size_t(H), 0);
            if (comp == 0) { rd(c[k].data(), c[k].size()); continue; }
            for (int y = 0; y < H; y++) {
                const size_t rowLen = size_t(cnt[size_t(k * H + y)]);
                std::vector<uint8_t> z(rowLen);
                rd(z.data(), z.size());
                uint8_t* q = c[k].data() + size_t(y) * size_t(W);
                size_t p = 0;
                int x = 0;
                while (p < z.size() && x < W) {
                    int v = int8_t(z[p++]);
                    if (v >= 0) { int m = std::min({v + 1, W - x, int(z.size() - p)}); memcpy(q + x, z.data() + p, size_t(m)); x += m; p += size_t(v + 1); }
                    else if (v != -128 && p < z.size()) { int m = std::min(1 - v, W - x); memset(q + x, z[p++], size_t(m)); x += m; }
                }
            }
        }
        auto l = std::make_shared<Layer>();
        l->id = 1; l->name = "Background";
        put(l->px, d.bounds(), c);
        d.layers.push_back(l);
    }
    // folders whose header was missing must not leave orphans behind
    std::set<int> ids;
    for (auto& l : d.layers) ids.insert(l->id);
    for (auto& l : d.layers) if (l->parent && !ids.count(l->parent)) l->parent = 0;
    d.active = d.layers.back()->id;
    std::lock_guard<std::recursive_timed_mutex> g(e.mu);
    e.setState(std::move(d));
    return true;
}

}  // namespace ink
