// Inkspire native core: tiles, memory budget and sparse surfaces.
#pragma once
#include <algorithm>
#include <atomic>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

namespace ink {

constexpr int TS = 256;       // tile edge, pixels
constexpr int TSH = 8;        // log2(TS)
constexpr int MAX_DIM = 32768;
constexpr int64_t MAX_PIXELS = 400LL * 1000 * 1000;

struct IRect {
    int x0 = 0, y0 = 0, x1 = 0, y1 = 0;
    bool empty() const { return x1 <= x0 || y1 <= y0; }
    int w() const { return x1 - x0; }
    int h() const { return y1 - y0; }
    IRect clip(const IRect& o) const {
        return {std::max(x0, o.x0), std::max(y0, o.y0), std::min(x1, o.x1), std::min(y1, o.y1)};
    }
    void add(const IRect& o) {
        if (o.empty()) return;
        if (empty()) { *this = o; return; }
        x0 = std::min(x0, o.x0); y0 = std::min(y0, o.y0);
        x1 = std::max(x1, o.x1); y1 = std::max(y1, o.y1);
    }
    IRect grow(int n) const { return {x0 - n, y0 - n, x1 + n, y1 + n}; }
};

inline uint64_t tkey(int tx, int ty) { return (uint64_t(uint32_t(ty)) << 32) | uint32_t(tx); }
inline int keyX(uint64_t k) { return int32_t(uint32_t(k)); }
inline int keyY(uint64_t k) { return int32_t(uint32_t(k >> 32)); }
inline IRect tileRect(int tx, int ty) { return {tx * TS, ty * TS, tx * TS + TS, ty * TS + TS}; }
inline IRect keyRect(uint64_t k) { return tileRect(keyX(k), keyY(k)); }
inline int clampi(int v, int a, int b) { return v < a ? a : v > b ? b : v; }
inline float clampf(float v, float a, float b) { return v < a ? a : v > b ? b : v; }
inline int div255(int v) { v += 128; return (v + (v >> 8)) >> 8; }

template <class F> void forTiles(const IRect& r, F&& f) {
    if (r.empty()) return;
    for (int ty = r.y0 >> TSH; ty <= (r.y1 - 1) >> TSH; ty++)
        for (int tx = r.x0 >> TSH; tx <= (r.x1 - 1) >> TSH; tx++) f(tx, ty);
}

// --- worker threads ---------------------------------------------------------
int workerCount();
// Runs f(0..n-1) over the shared workers. Falls back to inline work if they are busy.
void parallelFor(int n, const std::function<void(int)>& f);

// --- tiles --------------------------------------------------------------------
// Pixel storage for one 256x256 block. Tiles are shared between layers, undo
// history and the saver. A tile may only be written while a single owner holds it.
// Cold tiles are compressed, and past a second limit written to a swap file.
struct Tile {
    std::atomic<int> ref{1};
    std::atomic<int> pins{0};
    std::atomic<uint8_t*> px{nullptr};
    uint8_t* lz = nullptr;
    uint32_t lzLen = 0;
    int64_t spillOff = -1;
    uint32_t spillLen = 0;
    uint32_t bytes = 0;
    std::atomic<uint32_t> stamp{0};
    int idx = -1;
    // Where this exact content already lives in a project file.
    uint64_t fileId = 0;
    int64_t fileOff = 0;
    uint32_t fileLen = 0, fileCrc = 0;
};

class TilePool {
public:
    static TilePool& get();
    void configure(const std::string& swapDir, int64_t rawBudget, int64_t packedBudget);
    Tile* create(uint32_t bytes, bool zero);
    void destroy(Tile* t);
    uint8_t* resident(Tile* t);     // loads it back if needed
    void touchWrite(Tile* t);       // content is about to change
    void trim(bool force = false);  // only call when no worker is reading unpinned tiles
    void pack(const std::vector<Tile*>& tiles);   // compress these now; same rule as trim()
    void tick() { clock_++; }
    void read(Tile* t, uint8_t* dst);   // copy out from any thread, without making the tile resident
    int64_t rawBytes() const { return raw_; }
    int64_t packedBytes() const { return packed_; }
    int64_t spillBytes() const { return spilled_; }
    int64_t rawBudget() const { return rawBudget_; }
    size_t tileCount() { std::lock_guard<std::mutex> g(m_); return all_.size(); }
    uint8_t* allocRaw(uint32_t bytes);
    void freeRaw(uint8_t* p, uint32_t bytes);
private:
    uint8_t* residentLocked(Tile* t);
    bool spill(Tile* t);
    void dropPacked(Tile* t);
    void freeSpill(int64_t off, uint32_t len);
    std::mutex m_;
    std::vector<Tile*> all_;
    std::vector<uint8_t*> freeList_[2];  // whole-tile blocks: RGBA, mask
    size_t warm_[2] = {0, 0};
    std::atomic<int64_t> raw_{0}, packed_{0}, spilled_{0};
    std::atomic<uint32_t> clock_{1};
    int64_t rawBudget_ = 700LL << 20, packedBudget_ = 350LL << 20;
    int fd_ = -1;
    int64_t fileEnd_ = 0;
    std::multimap<uint32_t, int64_t> holes_;
};

class TileRef {
public:
    TileRef() = default;
    explicit TileRef(Tile* t) : t_(t) {}
    TileRef(const TileRef& o) : t_(o.t_) { if (t_) t_->ref++; }
    TileRef(TileRef&& o) noexcept : t_(o.t_) { o.t_ = nullptr; }
    TileRef& operator=(TileRef o) noexcept { std::swap(t_, o.t_); return *this; }
    ~TileRef() { if (t_ && --t_->ref == 0) TilePool::get().destroy(t_); }
    Tile* get() const { return t_; }
    explicit operator bool() const { return t_ != nullptr; }
    bool operator==(const TileRef& o) const { return t_ == o.t_; }
    bool operator!=(const TileRef& o) const { return t_ != o.t_; }
private:
    Tile* t_ = nullptr;
};

int lzCompress(const uint8_t* src, int n, uint8_t* dst, int cap);  // LZ4 block format, 0 if it does not fit
bool lzDecompress(const uint8_t* src, int n, uint8_t* dst, int outLen);

// --- sparse image ---------------------------------------------------------------
// ch = 4: premultiplied RGBA. ch = 1: 8-bit mask. Missing tiles are zero.
// Copying a Surface copies references only, which is what makes undo cheap.
struct Surface {
    int ch = 4;
    std::unordered_map<uint64_t, TileRef> t;
    explicit Surface(int channels = 4) : ch(channels) {}
    uint32_t tileBytes() const { return uint32_t(TS * TS * ch); }
    int stride() const { return TS * ch; }
    const uint8_t* get(int tx, int ty) const { return get(tkey(tx, ty)); }
    const uint8_t* get(uint64_t k) const {
        auto it = t.find(k);
        return it == t.end() ? nullptr : TilePool::get().resident(it->second.get());
    }
    uint8_t* edit(int tx, int ty) { return edit(tkey(tx, ty)); }
    uint8_t* edit(uint64_t k);
    uint8_t* fresh(uint64_t k);     // new tile, contents undefined
    bool pruneIfEmpty(uint64_t k);
    void prune();
    IRect tileBounds() const;
    IRect tightBounds() const;
    void fetch(const IRect& r, uint8_t* dst, int stride) const;
    void store(const IRect& r, const uint8_t* src, int stride);
    std::vector<uint64_t> keys() const;
    uint8_t at1(int x, int y) const {
        const uint8_t* p = get(x >> TSH, y >> TSH);
        return p ? p[(y & 255) * TS + (x & 255)] : 0;
    }
};

bool allZero(const uint8_t* p, size_t n);

}  // namespace ink
