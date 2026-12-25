#include "renderer.h"

namespace ink {

static const char* VS = R"(#version 300 es
layout(location=0) in vec2 p;
uniform vec4 uRect;      // canvas rect: x, y, w, h
uniform vec4 uUv;        // uv origin and size
uniform vec3 uX, uY;     // canvas to clip space
out vec2 uv; out vec2 cp;
void main() {
  vec2 c = uRect.xy + p * uRect.zw;
  uv = uUv.xy + p * uUv.zw; cp = c;
  gl_Position = vec4(dot(uX, vec3(c, 1.0)), dot(uY, vec3(c, 1.0)), 0.0, 1.0);
})";
static const char* FS = R"(#version 300 es
precision highp float;
in vec2 uv; in vec2 cp; out vec4 o;
uniform sampler2D t; uniform float uScale; uniform float uGrid; uniform float uPixel;
void main() {
  vec4 c = texture(t, uv);
  vec2 q = floor(gl_FragCoord.xy / 12.0);
  float k = mod(q.x + q.y, 2.0) < 0.5 ? 0.82 : 0.95;
  vec3 r = c.rgb + vec3(k) * (1.0 - c.a);
  if (uPixel > 0.5) {
    vec2 f = abs(fract(cp + 0.5) - 0.5) * uScale;
    float g = 1.0 - smoothstep(0.3, 1.0, min(f.x, f.y));
    r = mix(r, vec3(dot(r, vec3(0.33)) > 0.5 ? 0.0 : 1.0), g * 0.16);
  }
  if (uGrid > 0.5) {
    vec2 f = abs(fract(cp / uGrid + 0.5) - 0.5) * uGrid * uScale;
    float g = 1.0 - smoothstep(0.4, 1.1, min(f.x, f.y));
    r = mix(r, vec3(0.15, 0.55, 0.95), g * 0.45);
  }
  o = vec4(r, 1.0);
})";
static const char* FS_SEL = R"(#version 300 es
precision highp float;
in vec2 uv; in vec2 cp; out vec4 o;
uniform sampler2D t; uniform float uTime; uniform float uTexel;
void main() {
  vec2 px = vec2(dFdx(uv.x), dFdy(uv.y)), py = vec2(dFdy(uv.x), dFdx(uv.y));
  float s = max(length(vec2(px.x, py.x)), uTexel * 0.5);
  float a = texture(t, uv).r;
  float l = texture(t, uv + vec2(s, 0.0)).r, r = texture(t, uv - vec2(s, 0.0)).r;
  float u = texture(t, uv + vec2(0.0, s)).r, d = texture(t, uv - vec2(0.0, s)).r;
  bool in0 = a > 0.5;
  bool e = in0 && (l <= 0.5 || r <= 0.5 || u <= 0.5 || d <= 0.5);
  if (!e) discard;
  float dash = mod(gl_FragCoord.x + gl_FragCoord.y - uTime * 18.0, 12.0);
  o = vec4(vec3(dash < 6.0 ? 0.05 : 1.0), 1.0);
})";

static GLuint program(const char* vs, const char* fs) {
    auto sh = [](GLenum t, const char* s) { GLuint i = glCreateShader(t); glShaderSource(i, 1, &s, nullptr); glCompileShader(i); return i; };
    GLuint p = glCreateProgram(), a = sh(GL_VERTEX_SHADER, vs), b = sh(GL_FRAGMENT_SHADER, fs);
    glAttachShader(p, a); glAttachShader(p, b);
    glLinkProgram(p);
    glDeleteShader(a); glDeleteShader(b);
    return p;
}

void Renderer::contextLost() { tex_.clear(); sel_.clear(); pool_.clear(); prog_ = 0; selVer_ = 0; selLod_ = -1; }

void Renderer::init() {
    prog_ = program(VS, FS);
    selProg_ = program(VS, FS_SEL);
    static const float q[8] = {0, 0, 1, 0, 0, 1, 1, 1};
    glGenBuffers(1, &vbo_);
    glBindBuffer(GL_ARRAY_BUFFER, vbo_);
    glBufferData(GL_ARRAY_BUFFER, sizeof q, q, GL_STATIC_DRAW);
}

void Renderer::resize(int w, int h) { glViewport(0, 0, w, h); }
void Renderer::drop(Tex& t) { if (t.id) pool_.push_back(t.id); t.id = 0; }

static void setView(GLuint p, const ViewParams& v) {
    glUniform3f(glGetUniformLocation(p, "uX"), v.m[0] * 2 / v.w, v.m[1] * 2 / v.w, v.m[2] * 2 / v.w - 1);
    glUniform3f(glGetUniformLocation(p, "uY"), -v.m[3] * 2 / v.h, -v.m[4] * 2 / v.h, 1 - v.m[5] * 2 / v.h);
}

void Renderer::drawTile(GLuint t, const IRect& r, int span, const ViewParams&) {
    IRect c = r.clip({0, 0, docW_, docH_});
    if (c.empty()) return;
    glBindTexture(GL_TEXTURE_2D, t);
    static GLint uRect, uUv;
    uRect = glGetUniformLocation(prog_, "uRect");
    uUv = glGetUniformLocation(prog_, "uUv");
    glUniform4f(uRect, float(c.x0), float(c.y0), float(c.w()), float(c.h()));
    glUniform4f(uUv, 0, 0, float(c.w()) / span, float(c.h()) / span);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
}

void Renderer::draw(const ViewParams& v, int, int, int lod) {
    glDisable(GL_BLEND);
    glClearColor(v.bg[0], v.bg[1], v.bg[2], 1);
    glClear(GL_COLOR_BUFFER_BIT);
    glUseProgram(prog_);
    glBindBuffer(GL_ARRAY_BUFFER, vbo_);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, nullptr);
    setView(prog_, v);
    glUniform1f(glGetUniformLocation(prog_, "uScale"), v.scale);
    glUniform1f(glGetUniformLocation(prog_, "uGrid"), v.grid * v.scale > 5 ? float(v.grid) : 0.f);
    glUniform1f(glGetUniformLocation(prog_, "uPixel"), v.pixelGrid && v.scale >= 10 ? 1.f : 0.f);
    glUniform1i(glGetUniformLocation(prog_, "t"), 0);
    glActiveTexture(GL_TEXTURE0);
    // Coarser or finer tiles that are already here stand in until the right level is ready.
    std::vector<std::pair<int, uint64_t>> order;
    for (auto& e : tex_) if (e.second.ready) { int l = int(e.first >> 56); order.push_back({l == lod ? 1000 : -std::abs(l - lod) * 2 - (l > lod ? 1 : 0), e.first}); }
    std::sort(order.begin(), order.end());
    for (auto& o : order) {
        int l = int(o.second >> 56), span = TS << l, tx = int(o.second & 0xFFFFFFF), ty = int(o.second >> 28 & 0xFFFFFFF);
        IRect r{tx * span, ty * span, tx * span + span, ty * span + span};
        Tex& t = tex_[o.second];
        glBindTexture(GL_TEXTURE_2D, t.id);
        GLint f = v.scale * (1 << l) >= 3 ? GL_NEAREST : GL_LINEAR;
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, f);
        drawTile(t.id, r, span, v);
    }
}

void Renderer::updateSelection(Engine& e, const ViewParams&, int lod) {
    const auto& sel = e.doc().sel;
    if (selVer_ == e.selVersion && selLod_ == lod) return;
    selVer_ = e.selVersion;
    selLod_ = lod;
    for (auto& s : sel_) if (s.second.id) glDeleteTextures(1, &s.second.id);
    sel_.clear();
    hasSel_ = sel != nullptr;
    if (!sel) return;
    // one texel of overlap on every side, so outlines continue across tile borders
    const int span = TS << lod, N = TS + 2;
    std::set<uint64_t> ks;
    for (auto& k : sel->t) forTiles(IRect{keyX(k.first) >> lod, keyY(k.first) >> lod, (keyX(k.first) >> lod) + 1, (keyY(k.first) >> lod) + 1}, [](int, int) {}), ks.insert(tkey(keyX(k.first) >> lod, keyY(k.first) >> lod));
    std::vector<uint64_t> v(ks.begin(), ks.end());
    std::vector<uint8_t> px(size_t(N * N));
    for (uint64_t k : v) {
        IRect full{keyX(k) * span, keyY(k) * span, keyX(k) * span + span, keyY(k) * span + span};
        parallelFor(N, [&](int y) {
            for (int x = 0; x < N; x++) {
                int cx = full.x0 + ((x - 1) << lod) + ((1 << lod) >> 1), cy = full.y0 + ((y - 1) << lod) + ((1 << lod) >> 1);
                px[size_t(y * N + x)] = cx < 0 || cy < 0 || cx >= docW_ || cy >= docH_ ? 0 : sel->at1(cx, cy);
            }
        });
        SelTex s;
        glGenTextures(1, &s.id);
        glBindTexture(GL_TEXTURE_2D, s.id);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, N, N, 0, GL_RED, GL_UNSIGNED_BYTE, px.data());
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        sel_[k] = s;
    }
}

void Renderer::drawSelection(Engine*, const ViewParams& v, int lod) {
    if (sel_.empty()) return;
    glUseProgram(selProg_);
    setView(selProg_, v);
    glUniform1f(glGetUniformLocation(selProg_, "uTime"), v.time);
    glUniform1f(glGetUniformLocation(selProg_, "uTexel"), 1.f / (TS + 2));
    GLint uRect = glGetUniformLocation(selProg_, "uRect"), uUv = glGetUniformLocation(selProg_, "uUv");
    const float N = TS + 2;
    int span = TS << lod;
    for (auto& s : sel_) {
        IRect r{keyX(s.first) * span, keyY(s.first) * span, keyX(s.first) * span + span, keyY(s.first) * span + span};
        glBindTexture(GL_TEXTURE_2D, s.second.id);
        glUniform4f(uRect, float(r.x0), float(r.y0), float(span), float(span));
        glUniform4f(uUv, 1 / N, 1 / N, TS / N, TS / N);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }
}

int Renderer::frame(Engine& e, const ViewParams& v) {
    double t0 = Stroke::nowMs();
    if (!prog_) init();
    clock_++;
    int flags = 0, lod = 0;
    while (lod < 7 && v.scale * (1 << lod) < 0.5f) lod++;
    // If a long operation holds the document, keep panning and zooming with what is on screen.
    std::unique_lock<std::recursive_timed_mutex> lock(e.mu, std::chrono::milliseconds(2));
    if (!lock.owns_lock()) {
        if (docW_) { draw(v, 0, 0, lod); drawSelection(nullptr, v, lod); }
        return FF_MORE;
    }
    TilePool::get().tick();
    if (docW_ != e.doc().w || docH_ != e.doc().h) { for (auto& t : tex_) drop(t.second); tex_.clear(); docW_ = e.doc().w; docH_ = e.doc().h; selLod_ = -1; }
    flags |= e.processInput(7) | e.lastFlags;
    e.lastFlags = 0;

    bool all;
    std::vector<IRect> dirty = e.takeDirty(all);
    for (auto it = tex_.begin(); it != tex_.end();) {
        Tex& t = it->second;
        int l = int(it->first >> 56), span = TS << l, tx = int(it->first & 0xFFFFFFF), ty = int(it->first >> 28 & 0xFFFFFFF);
        IRect r{tx * span, ty * span, tx * span + span, ty * span + span};
        if (all) t.dirty = r;
        else for (auto& d : dirty) { IRect c = d.clip(r); if (!c.empty()) t.dirty.add(c); }
        // stand-ins at other levels are not worth updating
        if (l != lod && !t.dirty.empty()) { drop(t); it = tex_.erase(it); continue; }
        ++it;
    }

    // visible canvas area
    const float det = v.m[0] * v.m[4] - v.m[1] * v.m[3];
    float x0 = 1e9f, y0 = 1e9f, x1 = -1e9f, y1 = -1e9f;
    for (int i = 0; i < 4; i++) {
        float sx = (i & 1 ? float(v.w) : 0.f) - v.m[2], sy = (i & 2 ? float(v.h) : 0.f) - v.m[5];
        float cx = (v.m[4] * sx - v.m[1] * sy) / det, cy = (-v.m[3] * sx + v.m[0] * sy) / det;
        x0 = std::min(x0, cx); x1 = std::max(x1, cx); y0 = std::min(y0, cy); y1 = std::max(y1, cy);
    }
    IRect vis = IRect{int(clampf(x0, -1e6f, 1e6f)) - 1, int(clampf(y0, -1e6f, 1e6f)) - 1, int(clampf(x1, -1e6f, 1e6f)) + 2, int(clampf(y1, -1e6f, 1e6f)) + 2}.clip(e.doc().bounds());
    struct Job { uint64_t k; IRect r; float d; std::vector<uint8_t> px; };
    std::vector<Job> jobs;
    const int span = TS << lod;
    if (!vis.empty()) {
        float mx = (vis.x0 + vis.x1) / 2.f, my = (vis.y0 + vis.y1) / 2.f;
        for (int ty = vis.y0 / span; ty <= (vis.y1 - 1) / span; ty++) for (int tx = vis.x0 / span; tx <= (vis.x1 - 1) / span; tx++) {
            uint64_t k = key(lod, tx, ty);
            Tex& t = tex_[k];
            t.used = clock_;
            IRect r{tx * span, ty * span, tx * span + span, ty * span + span};
            if (!t.ready) t.dirty = r;
            if (t.dirty.empty()) continue;
            int f = (1 << lod) - 1;
            IRect d{t.dirty.x0 & ~f, t.dirty.y0 & ~f, (t.dirty.x1 + f) & ~f, (t.dirty.y1 + f) & ~f};
            float dx = r.x0 + span / 2.f - mx, dy = r.y0 + span / 2.f - my;
            jobs.push_back({k, d, (t.ready ? -1e12f : 0.f) + dx * dx + dy * dy, {}});
        }
    }
    std::sort(jobs.begin(), jobs.end(), [](const Job& a, const Job& b) { return a.d < b.d; });
    tilesUploaded = 0;
    double c0 = Stroke::nowMs();
    if (!jobs.empty()) {
        e.beginRender();
        size_t batch = size_t(workerCount()) * 2;
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        for (size_t off = 0; off < jobs.size(); off += batch) {
            if (off && Stroke::nowMs() - c0 > 9) { flags |= FF_MORE; break; }
            size_t n = std::min(batch, jobs.size() - off);
            parallelFor(int(n), [&](int i) {
                Job& j = jobs[off + size_t(i)];
                int w = j.r.w() >> lod, h = j.r.h() >> lod;
                j.px.assign(size_t(w * h * 4), 0);
                if (lod == 0) { IRect c = j.r.clip(e.doc().bounds()); if (!c.empty()) e.renderRect(c, j.px.data(), w * 4); }
                else e.renderDown(j.r, lod, j.px.data(), w * 4);
            });
            for (size_t i = off; i < off + n; i++) {
                Job& j = jobs[i];
                Tex& t = tex_[j.k];
                if (!t.id) {
                    if (!pool_.empty()) { t.id = pool_.back(); pool_.pop_back(); glBindTexture(GL_TEXTURE_2D, t.id); }
                    else {
                        glGenTextures(1, &t.id);
                        glBindTexture(GL_TEXTURE_2D, t.id);
                        glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, TS, TS);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                    }
                } else glBindTexture(GL_TEXTURE_2D, t.id);
                int tx = int(j.k & 0xFFFFFFF), ty = int(j.k >> 28 & 0xFFFFFFF);
                glTexSubImage2D(GL_TEXTURE_2D, 0, (j.r.x0 - tx * span) >> lod, (j.r.y0 - ty * span) >> lod, j.r.w() >> lod, j.r.h() >> lod, GL_RGBA, GL_UNSIGNED_BYTE, j.px.data());
                t.ready = true;
                t.dirty = {};
                tilesUploaded++;
                j.px = {};
            }
            TilePool::get().trim();
        }
    }
    lastComposeMs = float(Stroke::nowMs() - c0);
    // once this level is complete the stand-ins can go; keep a bounded cache for panning back
    size_t limit = 900;
    if (tex_.size() > limit) {
        std::vector<std::pair<uint64_t, uint64_t>> old;
        for (auto& t : tex_) if (t.second.used != clock_) old.push_back({t.second.used, t.first});
        std::sort(old.begin(), old.end());
        for (size_t i = 0; i < old.size() && tex_.size() > limit * 3 / 4; i++) { drop(tex_[old[i].second]); tex_.erase(old[i].second); }
    }
    for (auto it = tex_.begin(); it != tex_.end();) { if (!it->second.ready && it->second.used != clock_) it = tex_.erase(it); else ++it; }
    while (pool_.size() > 200) { glDeleteTextures(1, &pool_.back()); pool_.pop_back(); }
    updateSelection(e, v, lod);
    lock.unlock();
    draw(v, 0, 0, lod);
    drawSelection(&e, v, lod);
    textures = int(tex_.size());
    lastFrameMs = float(Stroke::nowMs() - t0);
    return flags;
}

}  // namespace ink
