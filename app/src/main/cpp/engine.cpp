#include "engine.h"

#include <chrono>

namespace ink {

// ---------------------------------------------------------------- document & history
void Engine::newDoc(int w, int h, int dpi, uint32_t paper, bool paperOn) {
    DocState s;
    s.w = clampi(w, 1, MAX_DIM);
    s.h = clampi(h, 1, MAX_DIM);
    s.dpi = dpi;
    s.paper = paper;
    s.paperOn = paperOn;
    auto l = std::make_shared<Layer>();
    l->id = 1;
    l->name = "Layer 1";
    s.layers.push_back(l);
    s.active = 1;
    nextId_ = 2;
    setState(std::move(s));
}

void Engine::setState(DocState s) {
    strokeFinish(false);
    tf_.reset();
    fx_.reset();
    gradLive_ = false;
    { std::lock_guard<std::mutex> g(inMu_); in_.clear(); inBrush_.clear(); }
    clearHistory();
    for (auto& l : s.layers) nextId_ = std::max(nextId_, l->id + 1);
    cur_ = std::move(s);
    if (!find(cur_.active) && !cur_.layers.empty()) cur_.active = cur_.layers.back()->id;
    symX_ = cur_.w / 2.f;
    symY_ = cur_.h / 2.f;
    selVersion++;
    markAll();
    changed();
}

void Engine::push(const char* name, const std::string& tag) {
    if (!tag.empty() && tag == lastTag_ && !undo_.empty()) { changed(); return; }
    lastTag_ = tag;
    undo_.push_back({name, cur_});
    redo_.clear();
    trimHistory();
    changed();
}

void Engine::trimHistory() {
    while (int(undo_.size()) > historyLimit_) undo_.pop_front();
    // History lives in the same budget as the artwork; on huge documents old steps go first.
    while (undo_.size() > 8 && TilePool::get().spillBytes() > (3LL << 30)) undo_.pop_front();
}

void Engine::setHistoryLimit(int n) {
    historyLimit_ = clampi(n, 1, 500);
    trimHistory();
    while (int(redo_.size()) > historyLimit_) redo_.pop_front();
}

void Engine::packHistory() {
    std::set<Tile*> live;
    for (auto& l : cur_.layers) { for (auto& e : l->px.t) live.insert(e.second.get()); for (auto& e : l->mask.t) live.insert(e.second.get()); }
    std::set<Tile*> old;
    for (auto* list : {&undo_, &redo_}) if (!list->empty()) for (auto& l : list->back().s.layers) {
        for (auto& e : l->px.t) if (e.second.get()->px.load() && !live.count(e.second.get())) old.insert(e.second.get());
        for (auto& e : l->mask.t) if (e.second.get()->px.load() && !live.count(e.second.get())) old.insert(e.second.get());
    }
    TilePool::get().pack({old.begin(), old.end()});
}

void Engine::clearHistory() { undo_.clear(); redo_.clear(); lastTag_.clear(); }

void Engine::restore(DocState s) {
    // Repaint only what differs: same stack, one layer with other tiles is the usual case.
    bool same = s.w == cur_.w && s.h == cur_.h && s.paper == cur_.paper && s.paperOn == cur_.paperOn &&
                s.layers.size() == cur_.layers.size();
    std::vector<IRect> d;
    for (size_t i = 0; same && i < s.layers.size(); i++) {
        const Layer &a = *s.layers[i], &b = *cur_.layers[i];
        if (&a == &b) continue;
        if (a.id != b.id || a.parent != b.parent || a.visible != b.visible || a.clip != b.clip || a.opacity != b.opacity ||
            a.blend != b.blend || a.draft != b.draft || a.tintOn != b.tintOn || a.tint != b.tint || a.hasMask != b.hasMask ||
            a.maskOn != b.maskOn || a.adj != b.adj || memcmp(a.adjP, b.adjP, sizeof a.adjP)) { same = false; break; }
        auto diff = [&](const Surface& p, const Surface& q) {
            for (auto& e : p.t) { auto it = q.t.find(e.first); if (it == q.t.end() || it->second != e.second) d.push_back(keyRect(e.first)); }
            for (auto& e : q.t) if (!p.t.count(e.first)) d.push_back(keyRect(e.first));
        };
        diff(a.px, b.px);
        diff(a.mask, b.mask);
    }
    if (s.sel != cur_.sel) selVersion++;
    cur_ = std::move(s);
    if (same) for (auto& r : d) markDirty(r);
    else markAll();
    changed();
}

bool Engine::undo() {
    flushInput();
    if (tf_) { transformEnd(false); return true; }
    if (undo_.empty()) return false;
    HistoryItem it = std::move(undo_.back());
    undo_.pop_back();
    redo_.push_back({it.name, cur_});
    lastTag_.clear();
    restore(std::move(it.s));
    packHistory();
    return true;
}

bool Engine::redo() {
    flushInput();
    if (redo_.empty() || tf_) return false;
    HistoryItem it = std::move(redo_.back());
    redo_.pop_back();
    undo_.push_back({it.name, cur_});
    lastTag_.clear();
    restore(std::move(it.s));
    packHistory();
    return true;
}

// ---------------------------------------------------------------- layers
Layer* Engine::find(int id) const {
    for (auto& l : cur_.layers) if (l->id == id) return l.get();
    return nullptr;
}
int Engine::indexOf(int id) const {
    for (size_t i = 0; i < cur_.layers.size(); i++) if (cur_.layers[i]->id == id) return int(i);
    return -1;
}
Layer& Engine::mut(int id) {
    LayerPtr& p = cur_.layers[size_t(std::max(0, indexOf(id)))];
    if (p.use_count() > 1) p = std::make_shared<Layer>(*p);
    return *p;
}

static bool isInside(const Engine& e, const Layer* l, int group) {
    while (l && l->parent) { if (l->parent == group) return true; l = e.find(l->parent); }
    return false;
}

int Engine::blockStart(int idx) const {
    int s = idx, id = cur_.layers[size_t(idx)]->id;
    while (s > 0 && isInside(*this, cur_.layers[size_t(s - 1)].get(), id)) s--;
    return s;
}

std::vector<int> Engine::targets(int id) const {
    std::vector<int> v;
    const Layer* l = find(id);
    if (!l) return v;
    if (l->type != LT_GROUP) { v.push_back(id); return v; }
    for (auto& c : cur_.layers) if (isInside(*this, c.get(), id) && c->type == LT_RASTER && !c->locked) v.push_back(c->id);
    return v;
}

int Engine::addLayer(int type, const std::string& name, int adj) {
    if (cur_.layers.size() >= 500) return 0;
    push(type == LT_GROUP ? "New folder" : type == LT_ADJUST ? "New correction layer" : "New layer");
    auto l = std::make_shared<Layer>();
    l->id = nextId_++;
    l->type = type;
    l->name = name.empty() ? "Layer " + std::to_string(l->id) : name;
    l->adj = adj;
    if (type == LT_GROUP) l->blend = BM_PASS_THROUGH;
    if (adj == ADJ_LEVELS) { l->adjP[1] = 1; l->adjP[2] = 1; l->adjP[4] = 1; }
    if (adj == ADJ_CURVE) for (int i = 0; i < 5; i++) l->adjP[i] = i / 4.f;
    if (adj == ADJ_POSTERIZE) l->adjP[0] = 4;
    if (adj == ADJ_THRESHOLD) l->adjP[0] = 0.5f;
    if (adj == ADJ_GRADIENT_MAP) { l->adjP[2] = 0.3f; l->adjP[3] = l->adjP[4] = 1; l->adjP[5] = 0.85f; }
    int at = indexOf(cur_.active);
    if (at >= 0) {
        const Layer& a = *cur_.layers[size_t(at)];
        if (a.type == LT_GROUP && a.expanded && type != LT_ADJUST) { l->parent = a.id; cur_.layers.insert(cur_.layers.begin() + at, l); }
        else { l->parent = a.parent; cur_.layers.insert(cur_.layers.begin() + at + 1, l); }
    } else cur_.layers.push_back(l);
    cur_.active = l->id;
    cur_.editMask = false;
    if (type == LT_ADJUST) markAll();
    return l->id;
}

int Engine::duplicateLayer(int id) {
    int i = indexOf(id);
    if (i < 0) return 0;
    push("Duplicate layer");
    int s = blockStart(i);
    std::map<int, int> ids;
    std::vector<LayerPtr> copy;
    for (int k = s; k <= i; k++) {
        auto l = std::make_shared<Layer>(*cur_.layers[size_t(k)]);
        ids[l->id] = nextId_;
        l->id = nextId_++;
        copy.push_back(l);
    }
    for (auto& l : copy) if (ids.count(l->parent)) l->parent = ids[l->parent];
    copy.back()->name += " copy";
    cur_.active = copy.back()->id;
    cur_.layers.insert(cur_.layers.begin() + i + 1, copy.begin(), copy.end());
    markAll();
    return cur_.active;
}

void Engine::deleteLayer(int id) {
    int i = indexOf(id);
    if (i < 0) return;
    int s = blockStart(i);
    if (int(cur_.layers.size()) == i - s + 1) return;   // always keep one layer
    push("Delete layer");
    cur_.layers.erase(cur_.layers.begin() + s, cur_.layers.begin() + i + 1);
    if (!find(cur_.active)) cur_.active = cur_.layers[size_t(clampi(s - 1, 0, int(cur_.layers.size()) - 1))]->id;
    cur_.editMask = false;
    markAll();
}

void Engine::selectLayer(int id) {
    if (find(id) && cur_.active != id) { cur_.active = id; cur_.editMask = false; lastTag_.clear(); }
}

void Engine::moveLayer(int id, int ref, int where) {
    int i = indexOf(id), r = indexOf(ref);
    if (i < 0 || r < 0 || id == ref || isInside(*this, find(ref), id)) return;
    if (where == 2 && find(ref)->type != LT_GROUP) where = 0;
    push("Move layer");
    int s = blockStart(i);
    std::vector<LayerPtr> block(cur_.layers.begin() + s, cur_.layers.begin() + i + 1);
    cur_.layers.erase(cur_.layers.begin() + s, cur_.layers.begin() + i + 1);
    r = indexOf(ref);
    int at = where == 0 ? r + 1 : where == 1 ? blockStart(r) : r;
    int parent = where == 2 ? ref : cur_.layers[size_t(r)]->parent;
    cur_.layers.insert(cur_.layers.begin() + at, block.begin(), block.end());
    mut(id).parent = parent;
    markAll();
}

void Engine::groupLayer(int id) {
    int i = indexOf(id);
    if (i < 0) return;
    push("Create folder");
    auto g = std::make_shared<Layer>();
    g->id = nextId_++;
    g->type = LT_GROUP;
    g->blend = BM_PASS_THROUGH;
    g->name = "Folder " + std::to_string(g->id);
    g->parent = find(id)->parent;
    cur_.layers.insert(cur_.layers.begin() + i + 1, g);
    mut(id).parent = g->id;
    cur_.active = g->id;
    markAll();
}

void Engine::ungroup(int id) {
    int i = indexOf(id);
    if (i < 0 || find(id)->type != LT_GROUP) return;
    int s = blockStart(i), parent = find(id)->parent;
    if (s == i && cur_.layers.size() == 1) return;
    push("Ungroup");
    for (int k = s; k < i; k++) if (cur_.layers[size_t(k)]->parent == id) mut(cur_.layers[size_t(k)]->id).parent = parent;
    cur_.layers.erase(cur_.layers.begin() + i);
    cur_.active = cur_.layers[size_t(std::max(0, i - 1))]->id;
    markAll();
}

// Bakes a set of nodes into one surface, off-canvas pixels included.
static Surface bake(Engine& e, const IRect& area, const std::function<void(const IRect&, uint8_t*)>& f) {
    (void)e;
    Surface out(4);
    std::vector<uint64_t> ks;
    forTiles(area, [&](int x, int y) { ks.push_back(tkey(x, y)); });
    for (size_t off = 0; off < ks.size(); off += 64) {
        size_t n = std::min<size_t>(64, ks.size() - off);
        std::vector<uint8_t*> p(n);
        for (size_t i = 0; i < n; i++) p[i] = out.edit(ks[off + i]);
        parallelFor(int(n), [&](int i) { f(keyRect(ks[off + size_t(i)]), p[size_t(i)]); });
        for (size_t i = 0; i < n; i++) out.pruneIfEmpty(ks[off + i]);
        TilePool::get().trim();
    }
    return out;
}

void Engine::mergeDown(int id) {
    int i = indexOf(id);
    if (i < 0) return;
    Layer* top = find(id);
    if (top->type == LT_GROUP) {                      // merge a folder into one layer
        push("Merge folder");
        RNode n;
        beginRender();
        std::function<const RNode*(const std::vector<RNode>&)> look = [&](const std::vector<RNode>& v) -> const RNode* {
            for (auto& x : v) { if (x.l->id == id) return &x; if (auto* r = look(x.kids)) return r; if (auto* r = look(x.clips)) return r; }
            return nullptr;
        };
        const RNode* node = look(tree_);
        if (!node) { undo_.pop_back(); return; }
        IRect area;
        for (int t : targets(id)) area.add(find(t)->px.tileBounds());
        area.add(cur_.bounds());
        n = *node;
        n.clips.clear();
        Surface px = bake(*this, area, [&](const IRect& r, uint8_t* d) { composeNode(n, r, d, 1); });
        int s = blockStart(i);
        Layer& m = mut(id);
        m.type = LT_RASTER;
        m.px = std::move(px);
        m.hasMask = false;
        m.mask = Surface(1);
        if (m.blend == BM_PASS_THROUGH) m.blend = BM_NORMAL;
        cur_.layers.erase(cur_.layers.begin() + s, cur_.layers.begin() + i);
        markAll();
        return;
    }
    // next sibling below
    int j = blockStart(i) - 1;
    if (j < 0 || cur_.layers[size_t(j)]->parent != top->parent || cur_.layers[size_t(j)]->type != LT_RASTER) return;
    push("Merge down");
    Layer* low = cur_.layers[size_t(j)].get();
    beginRender();
    RNode a, b;
    Layer lowFull = *low, topFull = *top;
    lowFull.opacity = 1; lowFull.blend = BM_NORMAL; lowFull.visible = true;
    topFull.visible = true;
    a.l = &lowFull; b.l = &topFull;
    if (low->type == LT_RASTER && top->clip && !low->clip) a.clips.push_back(b);
    std::vector<RNode> list{a};
    if (a.clips.empty()) list.push_back(b);
    IRect area = low->px.tileBounds();
    area.add(top->type == LT_ADJUST ? cur_.bounds() : top->px.tileBounds());
    Surface px = bake(*this, area, [&](const IRect& r, uint8_t* d) { composeNodes(list, r, d, 1); });
    int lowId = low->id;
    Layer& m = mut(lowId);
    m.px = std::move(px);
    m.hasMask = false;
    m.mask = Surface(1);
    m.tintOn = false;
    cur_.layers.erase(cur_.layers.begin() + i);
    cur_.active = lowId;
    cur_.editMask = false;
    markAll();
}

int Engine::mergeVisible(bool keep) {
    push(keep ? "Stamp visible" : "Merge visible");
    beginRender();
    Surface px = bake(*this, cur_.bounds(), [&](const IRect& r, uint8_t* d) { composeNodes(tree_, r, d, 0); });
    auto l = std::make_shared<Layer>();
    l->id = nextId_++;
    l->name = keep ? "Visible copy" : "Merged";
    l->px = std::move(px);
    if (!keep) {
        std::vector<LayerPtr> rest;
        for (auto& x : cur_.layers) {
            bool vis = x->visible;
            for (Layer* p = find(x->parent); p; p = find(p->parent)) vis = vis && p->visible;
            if (!vis) { auto c = std::make_shared<Layer>(*x); c->parent = 0; if (c->type != LT_GROUP) rest.push_back(c); }
        }
        cur_.layers = std::move(rest);
    }
    cur_.layers.push_back(l);
    cur_.active = l->id;
    cur_.editMask = false;
    markAll();
    return l->id;
}

void Engine::flatten() {
    int id = mergeVisible(false);
    LayerPtr l = cur_.layers[size_t(indexOf(id))];
    cur_.layers.assign(1, l);
    undo_.back().name = "Flatten image";
}

void Engine::setProp(int id, int prop, float v) {
    Layer* l = find(id);
    if (!l) return;
    static const char* names[] = {"Visibility", "Opacity", "Blend mode", "Lock layer", "Lock transparency", "Clip to layer below",
                                  "Reference layer", "Draft layer", "Folder", "Label"};
    if (prop == 8) { mut(id).expanded = v > 0; return; }   // view state, not an edit
    push(names[clampi(prop, 0, 9)], prop == 1 ? "op" + std::to_string(id) : "");
    Layer& m = mut(id);
    bool b = v > 0.5f;
    switch (prop) {
        case 0: m.visible = b; break;
        case 1: m.opacity = clampf(v, 0, 1); break;
        case 2: m.blend = clampi(int(v), 0, BM_COUNT - 1); break;
        case 3: m.locked = b; return;
        case 4: m.alphaLock = b; return;
        case 5: m.clip = b; break;
        case 6: m.reference = b; return;
        case 7: m.draft = b; return;
        case 9: m.label = int(v); return;
        default: return;
    }
    if (m.type == LT_RASTER && m.parent == 0 && !m.clip && prop != 5) {
        int i = indexOf(id);
        bool base = i + 1 < int(cur_.layers.size()) && cur_.layers[size_t(i + 1)]->clip;
        if (!base) { for (auto& e : m.px.t) markDirty(keyRect(e.first)); return; }
    }
    markAll();
}

void Engine::setName(int id, const std::string& s) { if (find(id) && !s.empty()) { push("Rename layer"); mut(id).name = s; } }
void Engine::setTint(int id, bool on, uint32_t c) {
    if (!find(id)) return;
    push("Layer colour", "tint" + std::to_string(id));
    Layer& m = mut(id); m.tintOn = on; m.tint = c; markAll();
}
void Engine::setAdjust(int id, int adj, const float* p) {
    Layer* l = find(id);
    if (!l || l->type != LT_ADJUST) return;
    push("Edit correction", "adj" + std::to_string(id));
    Layer& m = mut(id); m.adj = adj; memcpy(m.adjP, p, sizeof m.adjP); markAll();
}
void Engine::setPaper(uint32_t argb, bool on) { push("Paper colour", "paper"); cur_.paper = argb; cur_.paperOn = on; markAll(); }

bool Engine::canPaint(std::string& why) const {
    const Layer* l = find(cur_.active);
    if (!l) { why = "Select a layer first"; return false; }
    if (l->locked) { why = "This layer is locked"; return false; }
    if (!l->visible) { why = "This layer is hidden"; return false; }
    if (cur_.editMask && l->hasMask) return true;
    if (l->type == LT_GROUP) { why = "Folders can't be drawn on. Pick a layer inside it."; return false; }
    if (l->type == LT_ADJUST) { why = "Correction layers can't be drawn on"; return false; }
    return true;
}

static void premul(uint32_t argb, uint8_t* o) {
    int a = argb >> 24;
    o[0] = uint8_t(div255(int((argb >> 16) & 255) * a));
    o[1] = uint8_t(div255(int((argb >> 8) & 255) * a));
    o[2] = uint8_t(div255(int(argb & 255) * a));
    o[3] = uint8_t(a);
}

void Engine::clearLayer(int id) {
    Layer* l = find(id);
    if (!l || l->locked) return;
    auto ids = targets(id);
    if (ids.empty()) return;
    push(cur_.sel ? "Clear selection" : "Clear layer");
    for (int t : ids) {
        Layer& m = mut(t);
        if (!cur_.sel) { for (auto& e : m.px.t) markDirty(keyRect(e.first)); m.px.t.clear(); continue; }
        for (uint64_t k : m.px.keys()) {
            const uint8_t* s = cur_.sel->get(k);
            if (!s) continue;
            uint8_t* p = m.px.edit(k);
            for (int i = 0; i < TS * TS; i++) if (s[i]) for (int c = 0; c < 4; c++) p[i * 4 + c] = uint8_t(div255(p[i * 4 + c] * (255 - s[i])));
            m.px.pruneIfEmpty(k);
            markDirty(keyRect(k));
        }
    }
}

void Engine::fillLayer(int id, uint32_t argb) {
    Layer* l = find(id);
    if (!l || l->locked || l->type != LT_RASTER) return;
    push("Fill");
    Layer& m = mut(id);
    uint8_t c[4];
    premul(argb, c);
    uint8_t row[TS * 4];
    for (int i = 0; i < TS * 4; i++) row[i] = c[i & 3];
    forTiles(cur_.bounds(), [&](int tx, int ty) {
        const uint8_t* s = cur_.sel ? cur_.sel->get(tx, ty) : nullptr;
        if (cur_.sel && !s) return;
        if (m.alphaLock && !m.px.get(tx, ty)) return;
        uint8_t* p = m.px.edit(tx, ty);
        IRect r = tileRect(tx, ty).clip(cur_.bounds());
        for (int y = 0; y < r.h(); y++) blendRow(p + y * TS * 4, row, r.w(), BM_NORMAL, 255, s ? s + y * TS : nullptr, m.alphaLock);
        markDirty(r);
    });
    TilePool::get().trim();
}

void Engine::maskOp(int id, int op) {
    Layer* l = find(id);
    if (!l) return;
    if (op == 6 || op == 7) { cur_.active = id; cur_.editMask = op == 6 && l->hasMask; return; }
    if (op != 0 && op != 4 && !l->hasMask) return;
    static const char* names[] = {"Add mask", "Remove mask", "Apply mask", "Invert mask", "Mask from selection", "Toggle mask"};
    push(names[clampi(op, 0, 5)]);
    Layer& m = mut(id);
    if (op == 0 || op == 4) {
        m.hasMask = true; m.maskOn = true; m.mask = Surface(1);
        if (cur_.sel) {
            forTiles(cur_.bounds(), [&](int tx, int ty) {
                const uint8_t* s = cur_.sel->get(tx, ty);
                uint8_t* d = m.mask.edit(tx, ty);
                for (int i = 0; i < TS * TS; i++) d[i] = uint8_t(255 - (s ? s[i] : 0));
                m.mask.pruneIfEmpty(tkey(tx, ty));
            });
            setSel(nullptr);
        }
        cur_.active = id;
        cur_.editMask = true;
    } else if (op == 1) { m.hasMask = false; m.mask = Surface(1); cur_.editMask = false; }
    else if (op == 2) {
        if (m.type == LT_RASTER) for (uint64_t k : m.px.keys()) {
            const uint8_t* h = m.mask.get(k);
            if (!h) continue;
            uint8_t* p = m.px.edit(k);
            for (int i = 0; i < TS * TS; i++) if (h[i]) for (int c = 0; c < 4; c++) p[i * 4 + c] = uint8_t(div255(p[i * 4 + c] * (255 - h[i])));
            m.px.pruneIfEmpty(k);
        }
        m.hasMask = false; m.mask = Surface(1); cur_.editMask = false;
    } else if (op == 3) {
        forTiles(cur_.bounds(), [&](int tx, int ty) {
            uint8_t* d = m.mask.edit(tx, ty);
            for (int i = 0; i < TS * TS; i++) d[i] = uint8_t(255 - d[i]);
            m.mask.pruneIfEmpty(tkey(tx, ty));
        });
    } else if (op == 5) m.maskOn = !m.maskOn;
    markAll();
}

// ---------------------------------------------------------------- compositing
static std::vector<RNode> buildTree(const std::vector<LayerPtr>& all, int parent) {
    std::vector<RNode> out;
    for (auto& l : all) {
        if (l->parent != parent) continue;
        RNode n;
        n.l = l.get();
        if (l->type == LT_GROUP) n.kids = buildTree(all, l->id);
        if (l->clip && !out.empty()) out.back().clips.push_back(std::move(n));
        else out.push_back(std::move(n));
    }
    return out;
}

void Engine::beginRender() { tree_ = buildTree(cur_.layers, 0); }

static uint8_t* scratch(int depth) {
    thread_local std::vector<std::unique_ptr<uint8_t[]>> bufs;
    while (int(bufs.size()) <= depth) bufs.emplace_back(new uint8_t[TS * TS * 4]);
    return bufs[size_t(depth)].get();
}

static const uint8_t* maskRow(const Layer& l, const uint8_t* hide, int off, int n, uint8_t* buf) {
    (void)l;
    if (!hide) return nullptr;
    for (int i = 0; i < n; i++) buf[i] = uint8_t(255 - hide[off + i]);
    return buf;
}

static void tintRow(uint8_t* p, int n, uint32_t c) {
    int t[3] = {int(c >> 16) & 255, int(c >> 8) & 255, int(c) & 255};
    for (int i = 0; i < n; i++, p += 4) {
        int a = p[3], y = (p[0] * 77 + p[1] * 151 + p[2] * 28) >> 8;   // premultiplied luminance
        for (int k = 0; k < 3; k++) p[k] = uint8_t(std::min(a, y + div255(t[k] * std::max(0, a - y))));
    }
}

// Renders one node by itself (its own opacity and blend mode are applied by the caller).
void Engine::composeNode(const RNode& n, const IRect& r, uint8_t* tmp, int depth) {
    const Layer& l = *n.l;
    int w = r.w(), h = r.h(), st = TS * 4;
    if (l.type == LT_GROUP) {
        for (int y = 0; y < h; y++) memset(tmp + y * st, 0, size_t(w * 4));
        composeNodes(n.kids, r, tmp, depth + 1);
    } else {
        const uint8_t* p = l.px.get(r.x0 >> TSH, r.y0 >> TSH);
        for (int y = 0; y < h; y++) {
            if (p) memcpy(tmp + y * st, p + ((r.y0 + y) & 255) * st + (r.x0 & 255) * 4, size_t(w * 4));
            else memset(tmp + y * st, 0, size_t(w * 4));
            if (l.tintOn && p) tintRow(tmp + y * st, w, l.tint);
        }
    }
    const uint8_t* hide = l.hasMask && l.maskOn ? l.mask.get(r.x0 >> TSH, r.y0 >> TSH) : nullptr;
    if (hide) for (int y = 0; y < h; y++) {
        const uint8_t* m = hide + ((r.y0 + y) & 255) * TS + (r.x0 & 255);
        uint8_t* d = tmp + y * st;
        for (int x = 0; x < w; x++) if (m[x]) for (int c = 0; c < 4; c++) d[x * 4 + c] = uint8_t(div255(d[x * 4 + c] * (255 - m[x])));
    }
    // clipped layers live inside this node's alpha
    for (const RNode& c : n.clips) {
        const Layer& k = *c.l;
        if (!k.visible || k.opacity <= 0) continue;
        int op = int(k.opacity * 255 + 0.5f);
        uint8_t* t2 = scratch(depth * 2 + 1);
        uint8_t mb[TS];
        const uint8_t* kh = k.hasMask && k.maskOn ? k.mask.get(r.x0 >> TSH, r.y0 >> TSH) : nullptr;
        if (k.type == LT_ADJUST) {
            AdjustFx fx(k.adj, k.adjP);
            for (int y = 0; y < h; y++) {
                uint8_t* d = tmp + y * st;
                memcpy(t2, d, size_t(w * 4));
                fx.apply(t2, w);
                const uint8_t* m = maskRow(k, kh, ((r.y0 + y) & 255) * TS + (r.x0 & 255), w, mb);
                for (int x = 0; x < w; x++) {
                    int a = m ? div255(op * m[x]) : op;
                    for (int q = 0; q < 3; q++) d[x * 4 + q] = uint8_t(div255(t2[x * 4 + q] * a + d[x * 4 + q] * (255 - a)));
                }
            }
            continue;
        }
        if (k.type == LT_RASTER && !k.px.get(r.x0 >> TSH, r.y0 >> TSH)) continue;
        composeNode(c, r, t2, depth + 1);
        int mode = k.blend == BM_PASS_THROUGH ? int(BM_NORMAL) : k.blend;
        for (int y = 0; y < h; y++) blendRow(tmp + y * st, t2 + y * st, w, mode, op, nullptr, true);
    }
}

void Engine::composeNodes(const std::vector<RNode>& nodes, const IRect& r, uint8_t* dst, int depth) {
    int w = r.w(), h = r.h(), st = TS * 4, tx = r.x0 >> TSH, ty = r.y0 >> TSH;
    for (const RNode& n : nodes) {
        const Layer& l = *n.l;
        if (!l.visible || l.opacity <= 0) continue;
        int op = int(l.opacity * 255 + 0.5f);
        const uint8_t* hide = l.hasMask && l.maskOn ? l.mask.get(tx, ty) : nullptr;
        uint8_t mb[TS];
        if (l.type == LT_ADJUST) {
            AdjustFx fx(l.adj, l.adjP);
            uint8_t row[TS * 4];
            for (int y = 0; y < h; y++) {
                uint8_t* d = dst + y * st;
                memcpy(row, d, size_t(w * 4));
                fx.apply(row, w);
                if (op == 255 && !hide) { memcpy(d, row, size_t(w * 4)); continue; }
                const uint8_t* m = maskRow(l, hide, ((r.y0 + y) & 255) * TS + (r.x0 & 255), w, mb);
                for (int x = 0; x < w; x++) {
                    int a = m ? div255(op * m[x]) : op;
                    for (int q = 0; q < 3; q++) d[x * 4 + q] = uint8_t(div255(row[x * 4 + q] * a + d[x * 4 + q] * (255 - a)));
                }
            }
            continue;
        }
        if (l.type == LT_GROUP && l.blend == BM_PASS_THROUGH && op == 255 && !hide && n.clips.empty()) {
            composeNodes(n.kids, r, dst, depth);
            continue;
        }
        int mode = l.blend == BM_PASS_THROUGH ? int(BM_NORMAL) : l.blend;
        if (l.type == LT_RASTER) {
            const uint8_t* p = l.px.get(tx, ty);
            if (!p) continue;
            if (n.clips.empty() && !l.tintOn) {        // the fast path
                for (int y = 0; y < h; y++) {
                    const uint8_t* m = maskRow(l, hide, ((r.y0 + y) & 255) * TS + (r.x0 & 255), w, mb);
                    blendRow(dst + y * st, p + ((r.y0 + y) & 255) * st + (r.x0 & 255) * 4, w, mode, op, m, false);
                }
                continue;
            }
        }
        uint8_t* tmp = scratch(depth * 2);
        composeNode(n, r, tmp, depth + 1);
        for (int y = 0; y < h; y++) blendRow(dst + y * st, tmp + y * st, w, mode, op, nullptr, false);
    }
}

// r must lie inside the canvas. Uses the tree from beginRender().
void Engine::renderRect(const IRect& r, uint8_t* out, int stride) {
    uint8_t pc[4] = {0, 0, 0, 0};
    if (cur_.paperOn) premul(cur_.paper | 0xFF000000u, pc);
    thread_local std::vector<uint8_t> own(TS * TS * 4);
    uint8_t* buf = own.data();
    forTiles(r, [&](int tx, int ty) {
        IRect c = tileRect(tx, ty).clip(r);
        for (int y = 0; y < c.h(); y++) {
            uint8_t* d = buf + y * TS * 4;
            if (!cur_.paperOn) memset(d, 0, size_t(c.w() * 4));
            else for (int x = 0; x < c.w(); x++) memcpy(d + x * 4, pc, 4);
        }
        composeNodes(tree_, c, buf, 0);
        for (int y = 0; y < c.h(); y++)
            memcpy(out + (c.y0 - r.y0 + y) * stride + (c.x0 - r.x0) * 4, buf + y * TS * 4, size_t(c.w() * 4));
    });
}

void Engine::renderDown(const IRect& r, int lod, uint8_t* out, int stride) {
    if (lod == 0) { renderRect(r, out, stride); return; }
    int f = 1 << lod, ow = r.w() >> lod, oh = r.h() >> lod;
    thread_local std::vector<uint32_t> acc;
    thread_local std::vector<uint8_t> buf;
    acc.assign(size_t(ow * oh * 4), 0);
    buf.resize(TS * TS * 4);
    IRect in = r.clip(cur_.bounds());
    forTiles(in, [&](int tx, int ty) {
        IRect c = tileRect(tx, ty).clip(in);
        renderRect(c, buf.data(), TS * 4);
        for (int y = c.y0; y < c.y1; y++) {
            const uint8_t* s = buf.data() + (y - c.y0) * TS * 4;
            uint32_t* a = acc.data() + ((y - r.y0) >> lod) * ow * 4;
            int x = c.x0;
            while (x < c.x1) {
                int cell = (x - r.x0) >> lod, e = std::min(c.x1, r.x0 + ((cell + 1) << lod));
                uint32_t v0 = 0, v1 = 0, v2 = 0, v3 = 0;
                for (; x < e; x++, s += 4) { v0 += s[0]; v1 += s[1]; v2 += s[2]; v3 += s[3]; }
                uint32_t* q = a + cell * 4;
                q[0] += v0; q[1] += v1; q[2] += v2; q[3] += v3;
            }
        }
    });
    for (int y = 0; y < oh; y++) for (int x = 0; x < ow; x++) {
        // partial cells at the right and bottom canvas edge average only real pixels
        int cw = std::min(in.x1, r.x0 + (x + 1) * f) - (r.x0 + x * f), chh = std::min(in.y1, r.y0 + (y + 1) * f) - (r.y0 + y * f);
        uint32_t cnt = uint32_t(std::max(1, cw) * std::max(1, chh));
        const uint32_t* a = acc.data() + (y * ow + x) * 4;
        uint8_t* d = out + y * stride + x * 4;
        for (int c = 0; c < 4; c++) d[c] = uint8_t((a[c] + cnt / 2) / cnt);
    }
}

std::vector<IRect> Engine::takeDirty(bool& all) {
    all = dirtyAll_;
    dirtyAll_ = false;
    std::vector<IRect> v;
    v.swap(dirty_);
    return v;
}

uint32_t Engine::pickColor(int x, int y, int source, int radius) {
    IRect r = IRect{x - radius, y - radius, x + radius + 1, y + radius + 1}.clip(cur_.bounds());
    if (r.empty()) return 0;
    std::vector<uint8_t> b(size_t(r.w() * r.h() * 4));
    if (source == 1) { if (Layer* l = find(cur_.active)) l->px.fetch(r, b.data(), r.w() * 4); }
    else { beginRender(); renderRect(r, b.data(), r.w() * 4); }
    uint64_t s[4] = {0};
    for (size_t i = 0; i < b.size(); i++) s[i & 3] += b[i];
    if (!s[3]) return 0;
    auto c = [&](int i) { return uint32_t(std::min<uint64_t>(255, (s[i] * 255 + s[3] / 2) / s[3])); };
    return (uint32_t(s[3] / (b.size() / 4)) << 24) | (c(0) << 16) | (c(1) << 8) | c(2);
}

bool Engine::layerThumb(int id, bool mask, uint8_t* out, int size, int& w, int& h) {
    Layer* l = find(id);
    if (!l) return false;
    float k = float(size) / std::max(cur_.w, cur_.h);
    w = clampi(int(std::lround(cur_.w * k)), 1, size);
    h = clampi(int(std::lround(cur_.h * k)), 1, size);
    int step = std::max(1, int(1 / k / 3));
    const Surface& s = mask ? l->mask : l->px;
    memset(out, 0, size_t(size * size * 4));
    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
        int cx = int((x + 0.5f) / k), cy = int((y + 0.5f) / k), sum[4] = {0};
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
            int px = clampi(cx + i * step, 0, cur_.w - 1), py = clampi(cy + j * step, 0, cur_.h - 1);
            const uint8_t* t = s.get(px >> TSH, py >> TSH);
            if (mask) { int v = 255 - (t ? t[(py & 255) * TS + (px & 255)] : 0); sum[0] += v; sum[1] += v; sum[2] += v; sum[3] += 255; }
            else if (t) { t += ((py & 255) * TS + (px & 255)) * 4; for (int c = 0; c < 4; c++) sum[c] += t[c]; }
        }
        for (int c = 0; c < 4; c++) out[(y * w + x) * 4 + c] = uint8_t(sum[c] / 9);
    }
    return true;
}

void Engine::navigator(uint8_t* out, int maxDim, int& w, int& h) {
    int lod = 0;
    while (std::max(cur_.w, cur_.h) >> lod > maxDim) lod++;
    int f = 1 << lod;
    w = (cur_.w + f - 1) >> lod;
    h = (cur_.h + f - 1) >> lod;
    if (navLod_ != lod || navW_ != w || navH_ != h || nav_.empty()) { nav_.assign(size_t(w * h * 4), 0); navAll_ = true; navLod_ = lod; navW_ = w; navH_ = h; }
    std::set<uint64_t> ks;
    if (navAll_) forTiles(cur_.bounds(), [&](int x, int y) { ks.insert(tkey(x, y)); });
    else for (auto& r : navDirty_) forTiles(r.clip(cur_.bounds()), [&](int x, int y) { ks.insert(tkey(x, y)); });
    navAll_ = false;
    navDirty_.clear();
    std::vector<uint64_t> v(ks.begin(), ks.end());
    beginRender();
    for (size_t off = 0; off < v.size(); off += 256) {
        parallelFor(int(std::min<size_t>(256, v.size() - off)), [&](int i) {
            IRect r = keyRect(v[off + size_t(i)]);
            r.x1 = std::min(r.x1, w << lod);
            r.y1 = std::min(r.y1, h << lod);
            renderDown(r, lod, nav_.data() + ((r.y0 >> lod) * w + (r.x0 >> lod)) * 4, w * 4);
        });
        TilePool::get().trim();
    }
    memcpy(out, nav_.data(), nav_.size());
}

// ---------------------------------------------------------------- state for the UI
std::string jsonEscape(const std::string& s) {
    std::string o;
    for (unsigned char c : s) {
        if (c == '"' || c == '\\') { o += '\\'; o += char(c); }
        else if (c < 32) { char b[8]; snprintf(b, sizeof b, "\\u%04x", c); o += b; }
        else o += char(c);
    }
    return o;
}

std::string Engine::stateJson() {
    char b[512];
    snprintf(b, sizeof b, "{\"w\":%d,\"h\":%d,\"dpi\":%d,\"paper\":%lld,\"paperOn\":%s,\"active\":%d,\"editMask\":%s,\"hasSel\":%s,"
             "\"canUndo\":%s,\"canRedo\":%s,\"rev\":%lld,\"undo\":[", cur_.w, cur_.h, cur_.dpi, (long long)cur_.paper,
             cur_.paperOn ? "true" : "false", cur_.active, cur_.editMask ? "true" : "false", cur_.sel ? "true" : "false",
             undo_.empty() ? "false" : "true", redo_.empty() ? "false" : "true", (long long)revision_);
    std::string s = b;
    size_t from = undo_.size() > 40 ? undo_.size() - 40 : 0;
    for (size_t i = from; i < undo_.size(); i++) s += (i > from ? ",\"" : "\"") + jsonEscape(undo_[i].name) + "\"";
    s += "],\"redo\":[";
    for (size_t i = redo_.size(); i-- > 0;) s += (i + 1 < redo_.size() ? ",\"" : "\"") + jsonEscape(redo_[i].name) + "\"";
    s += "],\"layers\":[";
    for (size_t i = 0; i < cur_.layers.size(); i++) {
        const Layer& l = *cur_.layers[i];
        if (i) s += ",";
        snprintf(b, sizeof b, "{\"id\":%d,\"parent\":%d,\"type\":%d,\"visible\":%s,\"locked\":%s,\"alphaLock\":%s,\"clip\":%s,\"reference\":%s,"
                 "\"draft\":%s,\"expanded\":%s,\"opacity\":%.4f,\"blend\":%d,\"tintOn\":%s,\"tint\":%lld,\"label\":%d,\"hasMask\":%s,\"maskOn\":%s,\"adj\":%d,\"adjP\":[",
                 l.id, l.parent, l.type, l.visible ? "true" : "false", l.locked ? "true" : "false", l.alphaLock ? "true" : "false",
                 l.clip ? "true" : "false", l.reference ? "true" : "false", l.draft ? "true" : "false", l.expanded ? "true" : "false",
                 double(l.opacity), l.blend, l.tintOn ? "true" : "false", (long long)l.tint, l.label, l.hasMask ? "true" : "false",
                 l.maskOn ? "true" : "false", l.adj);
        s += b;
        for (int k = 0; k < 8; k++) { snprintf(b, sizeof b, "%s%.5f", k ? "," : "", double(l.adjP[k])); s += b; }
        // identity of the pixel content, so thumbnails refresh only when needed
        uint64_t sig = 1469598103934665603ull;
        for (auto& e : l.px.t) sig ^= (uint64_t(uintptr_t(e.second.get())) * 31 + e.first) * 1099511628211ull;
        for (auto& e : l.mask.t) sig ^= (uint64_t(uintptr_t(e.second.get())) * 37 + e.first) * 1099511628211ull;
        snprintf(b, sizeof b, "],\"sig\":%lld,\"name\":\"", (long long)(sig & 0x1FFFFFFFFFFFFFull));
        s += b + jsonEscape(l.name) + "\"}";
    }
    return s + "]}";
}

std::string Engine::statsJson() {
    TilePool& p = TilePool::get();
    char b[256];
    snprintf(b, sizeof b, "{\"raw\":%lld,\"packed\":%lld,\"spill\":%lld,\"budget\":%lld,\"tiles\":%zu,\"undo\":%zu,\"threads\":%d}",
             (long long)p.rawBytes(), (long long)p.packedBytes(), (long long)p.spillBytes(), (long long)p.rawBudget(), p.tileCount(),
             undo_.size(), workerCount());
    return b;
}

}  // namespace ink
