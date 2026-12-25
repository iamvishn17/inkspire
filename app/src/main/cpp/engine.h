// Inkspire document engine. One mutex guards the document. Pixels are shared
// copy-on-write, so an undo step is just another reference to the old state.
#pragma once
#include <deque>
#include <set>

#include "blend.h"
#include "brush.h"
#include "core.h"

namespace ink {

enum LayerType { LT_RASTER = 0, LT_GROUP = 1, LT_ADJUST = 2 };

struct Layer {
    int id = 0, parent = 0, type = LT_RASTER;
    std::string name;
    bool visible = true, locked = false, alphaLock = false, clip = false;
    bool reference = false, draft = false, expanded = true;
    float opacity = 1;
    int blend = BM_NORMAL;
    bool tintOn = false;
    uint32_t tint = 0xFF3B7DDD;
    int label = 0;
    Surface px{4};
    bool hasMask = false, maskOn = true;
    Surface mask{1};               // stores how much is HIDDEN, so an empty mask costs nothing
    int adj = 0;
    float adjP[8] = {0};
};
using LayerPtr = std::shared_ptr<Layer>;

struct DocState {
    int w = 0, h = 0, dpi = 300;
    uint32_t paper = 0xFFFFFFFF;   // ARGB
    bool paperOn = true;
    std::vector<LayerPtr> layers;  // bottom to top; a group's children sit directly below it
    std::shared_ptr<Surface> sel;  // null = nothing selected
    int active = 0;
    bool editMask = false;
    IRect bounds() const { return {0, 0, w, h}; }
    int64_t pixels() const { return int64_t(w) * h; }
};

struct Mat {                       // 3x3, row major, maps (x, y, 1)
    double m[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
    static Mat translate(double x, double y);
    static Mat scale(double x, double y);
    static Mat rotate(double rad);
    static bool quad(const IRect& from, const double* corners, Mat& out);  // tl tr br bl
    Mat operator*(const Mat& o) const;
    bool invert(Mat& out) const;
    void map(double x, double y, double& ox, double& oy) const;
    double scaleHint() const;
};

struct RNode {                     // resolved layer tree for rendering
    const Layer* l = nullptr;
    std::vector<RNode> kids, clips;
};

struct InputEvent { int type; float x, y, pressure, tilt, azimuth; double time; };
enum { IN_DOWN, IN_MOVE, IN_UP, IN_CANCEL };

struct PendingBrush { Brush b; uint32_t c1 = 0xFF000000, c2 = 0xFFFFFFFF; };

struct FillOptions {
    float tolerance = 0.1f;
    int expand = 0, gap = 0;
    int source = 0;                // 0 all layers, 1 current layer, 2 reference layers
    bool contiguous = true, antialias = true;
};

enum SelOp { SEL_REPLACE, SEL_ADD, SEL_SUBTRACT, SEL_INTERSECT };
enum FrameFlags { FF_MORE = 1, FF_STROKE_DONE = 2, FF_BUSY = 4, FF_BLOCKED = 8 };

class Engine {
public:
    std::recursive_timed_mutex mu;

    // document
    void newDoc(int w, int h, int dpi, uint32_t paper, bool paperOn);
    void setState(DocState s);
    const DocState& doc() const { return cur_; }
    std::string stateJson();
    std::string statsJson();
    int64_t revision() const { return revision_; }

    // history
    void push(const char* name, const std::string& tag = "");
    void endGesture() { lastTag_.clear(); }
    bool undo();
    bool redo();
    void clearHistory();
    void setHistoryLimit(int n);
    void packHistory();            // compress pixels only the undo list still needs

    // layers
    int addLayer(int type, const std::string& name, int adj = 0);
    int duplicateLayer(int id);
    void deleteLayer(int id);
    void selectLayer(int id);
    void moveLayer(int id, int ref, int where);   // 0 above, 1 below, 2 into
    void groupLayer(int id);
    void ungroup(int id);
    void mergeDown(int id);
    int mergeVisible(bool keep);
    void flatten();
    void setProp(int id, int prop, float v);
    void setName(int id, const std::string& s);
    void setTint(int id, bool on, uint32_t c);
    void setAdjust(int id, int adj, const float* p);
    void setPaper(uint32_t argb, bool on);
    void clearLayer(int id);
    void fillLayer(int id, uint32_t argb);
    void maskOp(int id, int op);  // 0 add 1 remove 2 apply 3 invert 4 from selection 5 toggle 6 edit on 7 edit off
    int layerFromSelection(bool cut);
    int pasteBitmap(const uint8_t* rgba, int w, int h, int stride, int x, int y, const std::string& name);
    bool copyToClipboard(bool cut, bool merged);
    int pasteClipboard();

    // drawing input
    void setBrush(const Brush& b, uint32_t c1, uint32_t c2);
    void setSymmetry(int mode, int count, float cx, float cy, float angle);
    void pushInput(const InputEvent* e, int n);
    void flushInput();
    bool strokeActive() const { return stroke_ != nullptr; }
    void strokePath(const float* xyp, int n);     // xyp triples, for shapes

    // fill, gradient, selection
    bool floodFill(int x, int y, uint32_t argb, const FillOptions& o);
    void gradient(float x0, float y0, float x1, float y1, int kind, const uint32_t* stops, const float* pos, int n,
                  bool live, int blend, float opacity);
    void fillPolygon(const float* xy, int n, uint32_t argb, bool aa, float opacity);
    void selectPolygon(const float* xy, int n, int op, bool aa, float feather);
    void selectWand(int x, int y, int op, const FillOptions& o);
    void selectAll();
    void deselect();
    void invertSelection();
    void growSelection(int px);
    void featherSelection(float radius);
    void selectFromLayer(int id, int op);
    void selectColor(uint32_t argb, float tolerance, int op);

    // geometry
    bool transformBegin(IRect& bounds);
    void transformUpdate(const Mat& m, bool preview);
    void transformEnd(bool commit);
    bool transforming() const { return bool(tf_); }
    void cropTo(int x, int y, int w, int h);
    void resizeImage(int w, int h);
    void rotateCanvas(int quarterTurns);
    void flipCanvas(bool horizontal);

    // filters: 0 gaussian, 1 motion, 2 sharpen, 3 noise, 4 mosaic, 5 line extract, 6 adjust,
    //          7 chromatic shift, 8 glow, 9 outline
    void filterBegin();
    void filterPreview(int kind, const float* p);   // p must hold 16 values
    void filterEnd(bool commit);

    // sampling and rendering
    uint32_t pickColor(int x, int y, int source, int radius);
    void renderRect(const IRect& r, uint8_t* out, int stride);                  // premultiplied RGBA
    void renderDown(const IRect& r, int lod, uint8_t* out, int stride);         // r aligned to 1<<lod
    bool layerThumb(int id, bool mask, uint8_t* out, int size, int& w, int& h);
    void navigator(uint8_t* out, int maxDim, int& w, int& h);
    void beginRender();            // snapshot the layer tree for worker threads

    // called from the GL thread with mu held
    int processInput(double budgetMs);
    std::vector<IRect> takeDirty(bool& all);
    void markDirty(const IRect& r) { dirty_.push_back(r); navDirty_.push_back(r); }
    void markAll() { dirtyAll_ = true; dirty_.clear(); navAll_ = true; navDirty_.clear(); }
    uint32_t selVersion = 1;

    Layer* find(int id) const;
    Layer& mut(int id);
    int indexOf(int id) const;
    bool canPaint(std::string& why) const;
    int lastFlags = 0;
    std::string blockReason_;

private:
    friend class Stroke;
    friend struct Io;
    struct HistoryItem { std::string name; DocState s; };
    void restore(DocState s);
    void changed() { revision_++; }
    int blockStart(int idx) const;
    std::vector<int> targets(int id) const;
    void composeNodes(const std::vector<RNode>& nodes, const IRect& r, uint8_t* dst, int depth);
    void composeNode(const RNode& n, const IRect& r, uint8_t* tmp, int depth);
    void paintMask(const Surface& m, uint32_t argb, float opacity, int blend);
    void remapAll(const char* name, const Mat& m, int w, int h, bool fine);
    std::shared_ptr<Surface> polygonMask(const float* xy, int n, bool aa);
    std::shared_ptr<Surface> floodMask(int x, int y, const FillOptions& o);
    void combineSelection(std::shared_ptr<Surface> m, int op, const char* name);
    void setSel(std::shared_ptr<Surface> s);
    Surface& strokeTarget();
    void trimHistory();
    void strokeStart(const PendingBrush& b);
    void strokeFinish(bool commit);

    DocState cur_;
    std::deque<HistoryItem> undo_, redo_;
    int historyLimit_ = 200;
    std::string lastTag_;
    int nextId_ = 1;
    int64_t revision_ = 0;

    std::vector<IRect> dirty_, navDirty_;
    bool dirtyAll_ = true, navAll_ = true;
    std::vector<uint8_t> nav_;
    int navLod_ = 0, navW_ = 0, navH_ = 0;
    std::vector<RNode> tree_;

    std::mutex inMu_;
    std::deque<InputEvent> in_;
    std::deque<PendingBrush> inBrush_;
    Brush brush_;
    uint32_t color1_ = 0xFF000000, color2_ = 0xFFFFFFFF;
    int symMode_ = 0, symCount_ = 2;
    float symX_ = 0, symY_ = 0, symA_ = 0;
    std::unique_ptr<Stroke> stroke_;
    bool swallow_ = false, finishing_ = false;
    int brushTarget_ = 0;

    struct Transform { std::vector<int> ids; std::map<int, Surface> src, rest, mask; IRect bounds; std::shared_ptr<Surface> sel; };
    std::unique_ptr<Transform> tf_;
    struct Filter { int id = 0; Surface src{4}; bool any = false; };
    std::unique_ptr<Filter> fx_;
    bool gradLive_ = false;

    Surface clip_{4};
    IRect clipBounds_;
};

// shared helpers
Surface transformSurface(const Surface& src, const Mat& m, const IRect& limit, bool fine);
Surface halve(const Surface& s);
Surface boxBlur(const Surface& s, float radius, const IRect& limit);
Surface morph(const Surface& s, int px, const IRect& limit);     // px > 0 grows, px < 0 shrinks
void applyFilter(const Surface& src, Surface& dst, int kind, const float* p, const IRect& limit);
std::string jsonEscape(const std::string& s);

}  // namespace ink
