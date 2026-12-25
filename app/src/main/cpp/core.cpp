#include "core.h"

#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>

namespace ink {

// --- workers ----------------------------------------------------------------------
namespace {
class Workers {
public:
    Workers() {
        int hw = int(std::thread::hardware_concurrency());
        n_ = clampi(hw - 2, 1, 5);
        for (int i = 0; i < n_; i++) std::thread([this] { loop(); }).detach();
    }
    int count() const { return n_ + 1; }
    void run(int n, const std::function<void(int)>& f) {
        if (n <= 0) return;
        std::unique_lock<std::mutex> own(owner_, std::try_to_lock);
        if (n == 1 || !own.owns_lock()) {
            for (int i = 0; i < n; i++) f(i);
            return;
        }
        {
            std::lock_guard<std::mutex> g(m_);
            f_ = &f; total_ = n; next_ = 0; active_ = 0; gen_++;
        }
        cv_.notify_all();
        for (int i; (i = next_++) < n;) f(i);
        std::unique_lock<std::mutex> g(m_);
        done_.wait(g, [this] { return active_ == 0; });
        f_ = nullptr;
    }
private:
    void loop() {
        uint64_t seen = 0;
        std::unique_lock<std::mutex> g(m_);
        for (;;) {
            cv_.wait(g, [&] { return gen_ != seen; });
            seen = gen_;
            if (!f_) continue;
            const auto* f = f_;
            int n = total_;
            active_++;
            g.unlock();
            for (int i; (i = next_++) < n;) (*f)(i);
            g.lock();
            if (--active_ == 0) done_.notify_all();
        }
    }
    int n_;
    std::mutex owner_, m_;
    std::condition_variable cv_, done_;
    const std::function<void(int)>* f_ = nullptr;
    std::atomic<int> next_{0};
    int total_ = 0, active_ = 0;
    uint64_t gen_ = 0;
};
Workers& workers() { static Workers* w = new Workers(); return *w; }
}  // namespace

int workerCount() { return workers().count(); }
void parallelFor(int n, const std::function<void(int)>& f) { workers().run(n, f); }

// --- LZ4 block codec -----------------------------------------------------------------
static inline uint32_t rd32(const uint8_t* p) { uint32_t v; memcpy(&v, p, 4); return v; }

int lzCompress(const uint8_t* src, int n, uint8_t* dst, int cap) {
    thread_local std::vector<int> table;
    table.assign(1 << 13, -1);
    const uint8_t* ip = src;
    const uint8_t* anchor = src;
    const uint8_t* end = src + n;
    const uint8_t* mflimit = end - 12;
    uint8_t* op = dst;
    uint8_t* oend = dst + cap;
    auto putLen = [&](int len) { while (len >= 255) { *op++ = 255; len -= 255; } *op++ = uint8_t(len); };
    int misses = 0;
    while (ip < mflimit) {
        uint32_t h = (rd32(ip) * 2654435761u) >> 19;
        int cand = table[h];
        table[h] = int(ip - src);
        if (cand < 0 || ip - (src + cand) > 65535 || rd32(src + cand) != rd32(ip)) {
            ip += 1 + (misses++ >> 5);
            continue;
        }
        misses = 0;
        const uint8_t* m = src + cand;
        while (ip > anchor && m > src && ip[-1] == m[-1]) { ip--; m--; }
        const uint8_t* s = ip + 4;
        const uint8_t* q = m + 4;
        while (s < end - 5 && *s == *q) { s++; q++; }
        int lit = int(ip - anchor), ml = int(s - ip) - 4;
        if (op + lit + lit / 255 + ml / 255 + 16 > oend) return 0;
        uint8_t* tok = op++;
        *tok = uint8_t((lit >= 15 ? 15 : lit) << 4);
        if (lit >= 15) putLen(lit - 15);
        memcpy(op, anchor, size_t(lit)); op += lit;
        int off = int(ip - m);
        *op++ = uint8_t(off); *op++ = uint8_t(off >> 8);
        *tok |= uint8_t(ml >= 15 ? 15 : ml);
        if (ml >= 15) putLen(ml - 15);
        ip = anchor = s;
    }
    int lit = int(end - anchor);
    if (op + lit + lit / 255 + 16 > oend) return 0;
    *op++ = uint8_t((lit >= 15 ? 15 : lit) << 4);
    if (lit >= 15) putLen(lit - 15);
    memcpy(op, anchor, size_t(lit)); op += lit;
    return int(op - dst);
}

bool lzDecompress(const uint8_t* src, int n, uint8_t* dst, int outLen) {
    const uint8_t* ip = src;
    const uint8_t* iend = src + n;
    uint8_t* op = dst;
    uint8_t* oend = dst + outLen;
    while (ip < iend) {
        int tok = *ip++;
        int lit = tok >> 4;
        if (lit == 15) { int b; do { if (ip >= iend) return false; b = *ip++; lit += b; } while (b == 255); }
        if (lit > iend - ip || lit > oend - op) return false;
        memcpy(op, ip, size_t(lit)); op += lit; ip += lit;
        if (ip >= iend) break;
        if (iend - ip < 2) return false;
        int off = ip[0] | (ip[1] << 8); ip += 2;
        if (!off || off > op - dst) return false;
        int ml = tok & 15;
        if (ml == 15) { int b; do { if (ip >= iend) return false; b = *ip++; ml += b; } while (b == 255); }
        ml += 4;
        if (ml > oend - op) return false;
        const uint8_t* m = op - off;
        if (off >= ml) { memcpy(op, m, size_t(ml)); op += ml; }
        else if (off >= 8) { while (ml > 0) { int c = std::min(ml, off); memcpy(op, m, size_t(c)); op += c; m += c; ml -= c; } }
        else while (ml--) *op++ = *m++;
    }
    return op == oend;
}

// --- pool ----------------------------------------------------------------------------------
TilePool& TilePool::get() { static TilePool* p = new TilePool(); return *p; }

void TilePool::configure(const std::string& dir, int64_t rawBudget, int64_t packedBudget) {
    std::lock_guard<std::mutex> g(m_);
    rawBudget_ = rawBudget;
    packedBudget_ = packedBudget;
    if (fd_ < 0 && !dir.empty()) {
        std::string path = dir + "/tiles.swap";
        unlink(path.c_str());
        fd_ = open(path.c_str(), O_RDWR | O_CREAT | O_TRUNC, 0600);
        // Unlinked while open: the system reclaims it even if the app is killed.
        if (fd_ >= 0) unlink(path.c_str());
    }
}

// Tiles come from fixed-size slabs. A general allocator fragments badly here: thousands of
// large blocks come and go, and the process would keep far more memory than it uses.
uint8_t* TilePool::allocRaw(uint32_t bytes) {
    raw_ += bytes;
    const int c = bytes == uint32_t(TS * TS * 4) ? 0 : 1;
    auto& list = freeList_[c];
    if (list.empty()) {
        const size_t block = c ? size_t(TS * TS) : size_t(TS * TS * 4), slab = 8u << 20;
        void* p = mmap(nullptr, slab, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (p == MAP_FAILED) abort();
        for (size_t o = 0; o + block <= slab; o += block) list.insert(list.begin(), static_cast<uint8_t*>(p) + o);
    }
    uint8_t* p = list.back();
    list.pop_back();
    if (warm_[c]) warm_[c]--;
    return p;
}

void TilePool::freeRaw(uint8_t* p, uint32_t bytes) {
    raw_ -= bytes;
    const int c = bytes == uint32_t(TS * TS * 4) ? 0 : 1;
    if (warm_[c] < 24) { freeList_[c].push_back(p); warm_[c]++; return; }
    madvise(p, bytes, MADV_DONTNEED);           // give the pages back, keep the address
    freeList_[c].insert(freeList_[c].end() - long(warm_[c]), p);
}

Tile* TilePool::create(uint32_t bytes, bool zero) {
    Tile* t = new Tile();
    t->bytes = bytes;
    uint8_t* p;
    {
        std::lock_guard<std::mutex> g(m_);
        p = allocRaw(bytes);
        t->idx = int(all_.size());
        all_.push_back(t);
    }
    if (zero) memset(p, 0, bytes);
    t->px = p;
    t->stamp = clock_.load();
    return t;
}

void TilePool::dropPacked(Tile* t) {
    if (t->lz) { free(t->lz); t->lz = nullptr; packed_ -= t->lzLen; t->lzLen = 0; }
    if (t->spillOff >= 0) { freeSpill(t->spillOff, t->spillLen); t->spillOff = -1; t->spillLen = 0; }
}

void TilePool::destroy(Tile* t) {
    {
        std::lock_guard<std::mutex> g(m_);
        if (uint8_t* p = t->px.load()) freeRaw(p, t->bytes);
        dropPacked(t);
        all_[size_t(t->idx)] = all_.back();
        all_[size_t(t->idx)]->idx = t->idx;
        all_.pop_back();
    }
    delete t;
}

static uint32_t spillCap(uint32_t len) { return (len + 4095u) & ~4095u; }

void TilePool::freeSpill(int64_t off, uint32_t len) {
    uint32_t cap = spillCap(len);
    holes_.emplace(cap, off);
    spilled_ -= cap;
}

bool TilePool::spill(Tile* t) {
    if (fd_ < 0 || !t->lz) return false;
    uint32_t cap = spillCap(t->lzLen);
    int64_t off;
    auto it = holes_.lower_bound(cap);
    bool hole = it != holes_.end() && it->first <= cap * 2;
    if (hole) {
        off = it->second;
        uint32_t left = it->first - cap;
        holes_.erase(it);
        if (left) holes_.emplace(left, off + cap);
    } else off = fileEnd_;
    ssize_t w = pwrite(fd_, t->lz, t->lzLen, off);
    if (w != ssize_t(t->lzLen)) {          // storage full: keep it in memory instead
        if (hole) holes_.emplace(cap, off);
        return false;
    }
    if (!hole) fileEnd_ += cap;
    spilled_ += cap;
    t->spillOff = off;
    t->spillLen = t->lzLen;
    free(t->lz);
    t->lz = nullptr;
    packed_ -= t->lzLen;
    t->lzLen = 0;
    return true;
}

uint8_t* TilePool::residentLocked(Tile* t) {
    if (uint8_t* p = t->px.load()) return p;
    uint8_t* p = allocRaw(t->bytes);
    bool ok = false;
    if (t->lz) ok = lzDecompress(t->lz, int(t->lzLen), p, int(t->bytes));
    else if (t->spillOff >= 0) {
        std::vector<uint8_t> buf(t->spillLen);
        ok = pread(fd_, buf.data(), t->spillLen, t->spillOff) == ssize_t(t->spillLen) &&
             lzDecompress(buf.data(), int(t->spillLen), p, int(t->bytes));
    }
    if (!ok) memset(p, 0, t->bytes);
    t->px = p;
    return p;
}

uint8_t* TilePool::resident(Tile* t) {
    t->stamp.store(clock_.load(std::memory_order_relaxed), std::memory_order_relaxed);
    if (uint8_t* p = t->px.load(std::memory_order_acquire)) return p;
    std::lock_guard<std::mutex> g(m_);
    return residentLocked(t);
}

void TilePool::read(Tile* t, uint8_t* dst) {
    const uint8_t *px, *lz;
    int64_t off;
    uint32_t len;
    {
        std::lock_guard<std::mutex> g(m_);
        t->pins++;                       // blocks eviction and spilling while we look
        px = t->px.load(); lz = t->lz; off = t->spillOff;
        len = lz ? t->lzLen : t->spillLen;
    }
    bool ok = true;
    if (px) memcpy(dst, px, t->bytes);
    else if (lz) ok = lzDecompress(lz, int(len), dst, int(t->bytes));
    else {
        std::vector<uint8_t> b(len);
        ok = off >= 0 && pread(fd_, b.data(), len, off) == ssize_t(len) && lzDecompress(b.data(), int(len), dst, int(t->bytes));
    }
    if (!ok) memset(dst, 0, t->bytes);
    t->pins--;
}

void TilePool::touchWrite(Tile* t) {
    t->fileId = 0;
    if (!t->lz && t->spillOff < 0) return;
    std::lock_guard<std::mutex> g(m_);
    dropPacked(t);
}

void TilePool::pack(const std::vector<Tile*>& tiles) {
    for (Tile* t : tiles) {
        std::vector<uint8_t> buf(t->bytes + t->bytes / 200 + 64);
        const uint8_t* px = t->px.load();
        if (!px || t->pins > 0) continue;
        if (!t->lz && t->spillOff < 0) {
            int n = lzCompress(px, int(t->bytes), buf.data(), int(buf.size()));
            if (n <= 0) continue;
            t->lz = static_cast<uint8_t*>(malloc(size_t(n)));
            memcpy(t->lz, buf.data(), size_t(n));
            t->lzLen = uint32_t(n);
            packed_ += n;
        }
        std::lock_guard<std::mutex> g(m_);
        if (t->pins == 0) freeRaw(t->px.exchange(nullptr), t->bytes);
    }
}

void TilePool::trim(bool force) {
    if (!force && raw_ <= rawBudget_) return;
    std::vector<Tile*> cold;
    int64_t target = force ? 0 : rawBudget_ * 8 / 10;
    std::vector<Tile*> pack;
    {
        std::lock_guard<std::mutex> g(m_);
        for (Tile* t : all_) if (t->px.load() && t->pins == 0) cold.push_back(t);
        std::sort(cold.begin(), cold.end(), [](Tile* a, Tile* b) { return a->stamp.load() < b->stamp.load(); });
        int64_t left = raw_;
        size_t n = 0;
        while (n < cold.size() && left > target) left -= cold[n++]->bytes;
        cold.resize(n);
        size_t kept = 0;
        for (Tile* t : cold) {
            // Another thread may have just dropped the last reference: leave those alone.
            int r = t->ref.load();
            while (r > 0 && !t->ref.compare_exchange_weak(r, r + 1)) {}
            if (r <= 0) continue;
            t->pins++;                      // keep it alive for the compressor below
            cold[kept++] = t;
            if (!t->lz && t->spillOff < 0) pack.push_back(t);
        }
        cold.resize(kept);
    }
    parallelFor(int(pack.size()), [&](int i) {
        Tile* t = pack[size_t(i)];
        thread_local std::vector<uint8_t> buf;
        buf.resize(t->bytes + t->bytes / 200 + 64);
        int n = lzCompress(t->px.load(), int(t->bytes), buf.data(), int(buf.size()));
        uint8_t* z = static_cast<uint8_t*>(malloc(size_t(n)));
        memcpy(z, buf.data(), size_t(n));
        t->lz = z;
        t->lzLen = uint32_t(n);
        packed_ += n;
    });
    {
        std::lock_guard<std::mutex> g(m_);
        for (Tile* t : cold) {
            if (--t->pins == 0) freeRaw(t->px.exchange(nullptr), t->bytes);
        }
        if (packed_ > packedBudget_) {
            std::vector<Tile*> z;
            for (Tile* t : all_) if (t->lz && t->pins == 0) z.push_back(t);
            std::sort(z.begin(), z.end(), [](Tile* a, Tile* b) { return a->stamp.load() < b->stamp.load(); });
            for (Tile* t : z) {
                if (packed_ <= packedBudget_ * 8 / 10) break;
                if (!spill(t)) break;
            }
        }
    }
    for (Tile* t : cold) if (--t->ref == 0) destroy(t);
    if (force) {      // also hand back the blocks kept ready for reuse
        std::lock_guard<std::mutex> g(m_);
        for (int c = 0; c < 2; c++) {
            size_t n = freeList_[c].size();
            for (size_t i = n - warm_[c]; i < n; i++) madvise(freeList_[c][i], c ? size_t(TS * TS) : size_t(TS * TS * 4), MADV_DONTNEED);
            warm_[c] = 0;
        }
    }
}

// --- surface -----------------------------------------------------------------------------------
uint8_t* Surface::edit(uint64_t k) {
    TileRef& r = t[k];
    TilePool& pool = TilePool::get();
    if (!r) { r = TileRef(pool.create(tileBytes(), true)); return r.get()->px; }
    if (r.get()->ref == 1) {
        uint8_t* p = pool.resident(r.get());
        pool.touchWrite(r.get());
        return p;
    }
    const uint8_t* old = pool.resident(r.get());
    Tile* n = pool.create(tileBytes(), false);
    memcpy(n->px, old, tileBytes());
    r = TileRef(n);
    return n->px;
}

uint8_t* Surface::fresh(uint64_t k) {
    Tile* n = TilePool::get().create(tileBytes(), false);
    t[k] = TileRef(n);
    return n->px;
}

bool allZero(const uint8_t* p, size_t n) {
    size_t i = 0;
    for (; i + 64 <= n; i += 64) {
        uint64_t v[8];
        memcpy(v, p + i, 64);
        if (v[0] | v[1] | v[2] | v[3] | v[4] | v[5] | v[6] | v[7]) return false;
    }
    for (; i < n; i++) if (p[i]) return false;
    return true;
}

bool Surface::pruneIfEmpty(uint64_t k) {
    const uint8_t* p = get(k);
    if (p && allZero(p, tileBytes())) { t.erase(k); return true; }
    return false;
}

void Surface::prune() { for (uint64_t k : keys()) pruneIfEmpty(k); }

std::vector<uint64_t> Surface::keys() const {
    std::vector<uint64_t> v;
    v.reserve(t.size());
    for (auto& e : t) v.push_back(e.first);
    return v;
}

IRect Surface::tileBounds() const {
    IRect b;
    for (auto& e : t) b.add(keyRect(e.first));
    return b;
}

IRect Surface::tightBounds() const {
    IRect tb = tileBounds(), b;
    for (auto& e : t) {
        IRect tr = keyRect(e.first);
        // Only edge tiles can change the bounds.
        if (tr.x0 != tb.x0 && tr.y0 != tb.y0 && tr.x1 != tb.x1 && tr.y1 != tb.y1 && !b.empty() &&
            tr.x0 >= b.x0 && tr.x1 <= b.x1 && tr.y0 >= b.y0 && tr.y1 <= b.y1) continue;
        const uint8_t* p = get(e.first);
        int x0 = TS, y0 = TS, x1 = -1, y1 = -1;
        for (int y = 0; y < TS; y++) {
            const uint8_t* row = p + y * stride();
            if (allZero(row, size_t(stride()))) continue;
            y0 = std::min(y0, y); y1 = y;
            for (int x = 0; x < x0; x++) if (row[x * ch + ch - 1]) { x0 = x; break; }
            for (int x = TS - 1; x > x1; x--) if (row[x * ch + ch - 1]) { x1 = x; break; }
        }
        if (x1 >= x0 && y1 >= y0) b.add({tr.x0 + x0, tr.y0 + y0, tr.x0 + x1 + 1, tr.y0 + y1 + 1});
    }
    return b;
}

void Surface::fetch(const IRect& r, uint8_t* dst, int st) const {
    forTiles(r, [&](int tx, int ty) {
        IRect c = tileRect(tx, ty).clip(r);
        const uint8_t* p = get(tx, ty);
        for (int y = c.y0; y < c.y1; y++) {
            uint8_t* d = dst + (y - r.y0) * st + (c.x0 - r.x0) * ch;
            if (p) memcpy(d, p + (y & 255) * stride() + (c.x0 & 255) * ch, size_t(c.w() * ch));
            else memset(d, 0, size_t(c.w() * ch));
        }
    });
}

void Surface::store(const IRect& r, const uint8_t* src, int st) {
    forTiles(r, [&](int tx, int ty) {
        IRect c = tileRect(tx, ty).clip(r);
        uint8_t* p = edit(tx, ty);
        for (int y = c.y0; y < c.y1; y++)
            memcpy(p + (y & 255) * stride() + (c.x0 & 255) * ch, src + (y - r.y0) * st + (c.x0 - r.x0) * ch, size_t(c.w() * ch));
        pruneIfEmpty(tkey(tx, ty));
    });
}

}  // namespace ink
