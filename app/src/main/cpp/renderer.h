// OpenGL ES 3 canvas view. Holds composited tiles as textures at the detail level the
// current zoom needs, and re-renders only the regions the engine reports as changed.
#pragma once
#include <GLES3/gl3.h>

#include "engine.h"

namespace ink {

struct ViewParams {
    float m[6];           // canvas to screen: x' = m0 x + m1 y + m2, y' = m3 x + m4 y + m5
    float scale;
    int w, h;
    float bg[3];
    int grid;             // grid spacing in canvas pixels, 0 = off
    bool pixelGrid;
    float time;
};

class Renderer {
public:
    void contextLost();
    void resize(int w, int h);
    int frame(Engine& e, const ViewParams& v);     // returns FrameFlags
    float lastFrameMs = 0, lastComposeMs = 0;
    int tilesUploaded = 0, textures = 0;
private:
    struct Tex { GLuint id = 0; IRect dirty; uint64_t used = 0; bool ready = false; };
    struct SelTex { GLuint id = 0; bool empty = true; };
    void init();
    void draw(const ViewParams& v, int cw, int ch, int lod);
    void drawTile(GLuint tex, const IRect& r, int span, const ViewParams& v);
    void drawSelection(Engine* e, const ViewParams& v, int lod);
    void updateSelection(Engine& e, const ViewParams& v, int lod);
    void drop(Tex& t);
    static uint64_t key(int lod, int tx, int ty) { return uint64_t(lod) << 56 | (uint64_t(uint32_t(ty) & 0xFFFFFFF) << 28) | (uint32_t(tx) & 0xFFFFFFF); }
    std::unordered_map<uint64_t, Tex> tex_;
    std::unordered_map<uint64_t, SelTex> sel_;
    std::vector<GLuint> pool_;
    uint32_t selVer_ = 0;
    int selLod_ = -1;
    bool hasSel_ = false;
    GLuint prog_ = 0, lineProg_ = 0, selProg_ = 0, vbo_ = 0;
    int docW_ = 0, docH_ = 0;
    uint64_t clock_ = 0;
};

}  // namespace ink
