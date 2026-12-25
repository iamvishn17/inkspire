#include "brush.h"

#include <chrono>

#include "engine.h"

namespace ink {

double Stroke::nowMs() {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

static void unpackRgb(uint32_t c, float o[3]) {
    o[0] = float((c >> 16) & 255) / 255.f; o[1] = float((c >> 8) & 255) / 255.f; o[2] = float(c & 255) / 255.f;
}

Stroke::Stroke(Engine& e, const Brush& b, uint32_t c1, uint32_t c2) : e_(e), b_(b) {
    unpackRgb(c1, c1_);
    unpackRgb(c2, c2_);
    const Layer* l = e.find(e.cur_.active);
    target_ = b[BP_TARGET] > 0.5f ? T_SEL : (e.cur_.editMask && l && l->hasMask) ? T_MASK : T_LAYER;
    base_ = e.strokeTarget();
    if (target_ != T_SEL) sel_ = e.cur_.sel;
    alphaLock_ = target_ == T_LAYER && l && l->alphaLock;
    int kind = int(b_[BP_KIND]);
    float luma = 0.3f * c1_[0] + 0.59f * c1_[1] + 0.11f * c1_[2];
    if (target_ == T_MASK) maskValue_ = kind == BK_ERASE ? 1.f : 1.f - luma;   // masks store the hidden amount
    if (target_ == T_SEL) maskValue_ = kind == BK_ERASE ? 0.f : 1.f;
    color_ = target_ == T_LAYER && kind == BK_PAINT &&
             (b_[BP_JITTER_HUE] > 0 || b_[BP_JITTER_SAT] > 0 || b_[BP_JITTER_VAL] > 0 || b_[BP_JITTER_SUB] > 0 || b_[BP_MIX] > 0);
    if (target_ == T_LAYER && b_[BP_WET_EDGE] > 0) wet_ = clampi(int(b_[BP_SIZE] * 0.045f + 1.5f), 1, 14);
    rng_ = uint32_t(nowMs() * 1000) | 1u;
    seed_ = rng_;
    if (b_[BP_FRAY] > 0) fibre_ = grainTexture(1);
    if (b_[BP_STREAK] > 0) for (auto& t : lanes_) {
        float a = rnd(), b = rnd(), c = rnd();
        for (int i = 0; i <= 256; i++) {      // broad dry bands with finer lines inside them
            if (i % 37 == 0) a = rnd();
            if (i % 11 == 0) b = rnd();
            if (i % 4 == 0) c = rnd();
            float want = 0.45f * a + 0.35f * b + 0.2f * c;
            t[i] = i ? t[i - 1] + (want - t[i - 1]) * 0.45f : want;
        }
    }
    int tip = int(b_[BP_TIP]);
    if (tip > 0) {
        const uint8_t* t = builtinTip(tip);
        tipMip_.emplace_back(t, t + TIP_SIZE * TIP_SIZE);
        for (int n = TIP_SIZE / 2; n >= 8; n /= 2) {
            const auto& p = tipMip_.back();
            std::vector<uint8_t> q(size_t(n * n));
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
                const uint8_t* s = p.data() + (y * 2 * n * 2 + x * 2);
                q[size_t(y * n + x)] = uint8_t((s[0] + s[1] + s[n * 2] + s[n * 2 + 1] + 2) / 4);
            }
            tipMip_.push_back(std::move(q));
        }
    }
    if (int(b_[BP_GRAIN]) > 0 && b_[BP_GRAIN_STRENGTH] > 0) grain_ = grainTexture(int(b_[BP_GRAIN]));
}

// ---------------------------------------------------------------- input smoothing and spacing
float Stroke::smoothTo(const P& in) {
    float s = clampf(b_[BP_STABILIZER], 0, 100), k = 1.f / (1.f + s * 0.22f);
    float kp = std::max(k, 0.7f);      // steady the line, not the hand's pressure
    auto ease = [&](P& a, const P& b) {
        a.x += (b.x - a.x) * k; a.y += (b.y - a.y) * k;
        a.pr += (b.pr - a.pr) * kp; a.tilt += (b.tilt - a.tilt) * kp; a.az = b.az; a.t = b.t;
    };
    ease(s1_, in);
    if (s > 0) ease(s2_, s1_); else s2_ = s1_;
    P cur = s2_;
    P m = {(prev_.x + cur.x) / 2, (prev_.y + cur.y) / 2, (prev_.pr + cur.pr) / 2, (prev_.tilt + cur.tilt) / 2, cur.az, cur.t};
    segment(mid_, prev_, m);
    mid_ = m;
    prev_ = cur;
    return std::hypot(in.x - cur.x, in.y - cur.y);
}

void Stroke::point(float x, float y, float pr, float tilt, float az, double t) {
    P in{x, y, clampf(pr, 0, 1), clampf(tilt, 0, 1), az, t};
    if (count_++ == 0) { s1_ = s2_ = prev_ = mid_ = last_ = in; return; }
    float d = std::hypot(in.x - last_.x, in.y - last_.y), dt = float(std::max(0.5, in.t - last_.t));
    if (d < 0.01f && std::fabs(in.pr - last_.pr) < 0.004f) return;
    speed_ += (d / dt - speed_) * 0.25f;
    last_ = in;
    smoothTo(in);
}

void Stroke::hold(double) {
    if (count_ > 0 && b_[BP_AIRBRUSH] > 0.5f) { P p = prev_; emit(p.x, p.y, p.pr, p.tilt, p.az, dir_, 0); release(false); }
}

void Stroke::finish() {
    if (count_ == 0) return;
    if (count_ == 1 || (length_ == 0 && std::hypot(last_.x - prev_.x, last_.y - prev_.y) < 0.05f)) {
        P p = last_;
        carry_ = 1e9f;
        if (queue_.empty() && held_.empty()) emit(p.x, p.y, std::max(p.pr, 0.12f), p.tilt, p.az, 0, 0);
    } else {
        if (b_[BP_STABILIZER] > 0) for (int i = 0; i < 160 && smoothTo(last_) > 0.4f; i++) {}
        segment(mid_, prev_, last_);
        if (b_[BP_POOL] > 0 && b_[BP_FLOW] < 0.5f && length_ > 0) { blot_ = true; P p = last_; emit(p.x, p.y, prev_.pr, p.tilt, p.az, dir_, speed_); }
    }
    release(true);
}

void Stroke::segment(const P& a, const P& c, const P& b) {
    float len = std::hypot(c.x - a.x, c.y - a.y) + std::hypot(b.x - c.x, b.y - c.y);
    if (len < 1e-4f) return;
    int n = clampi(int(len / 3) + 1, 1, 64);
    float px = a.x, py = a.y;
    for (int i = 1; i <= n; i++) {
        float t = float(i) / n, u = 1 - t;
        float x = u * u * a.x + 2 * u * t * c.x + t * t * b.x, y = u * u * a.y + 2 * u * t * c.y + t * t * b.y;
        float d = std::hypot(x - px, y - py);
        if (d < 1e-5f) continue;
        float dir = std::atan2(y - py, x - px);
        if (length_ == 0) dir_ = dir;
        else { float dd = dir - dir_; while (dd > 3.14159f) dd -= 6.28319f; while (dd < -3.14159f) dd += 6.28319f; dir_ += dd * 0.35f; }
        float pos = 0;
        while (pos + carry_ <= d) {
            pos += carry_;
            float k = pos / d, tt = (i - 1 + k) / n;
            float pr = a.pr + (b.pr - a.pr) * tt, ti = a.tilt + (b.tilt - a.tilt) * tt;
            float l0 = length_;
            length_ += pos;
            emit(px + (x - px) * k, py + (y - py) * k, pr, ti, b.az, dir_, speed_);
            length_ = l0;
        }
        carry_ -= d - pos;
        length_ += d;
        px = x; py = y;
    }
    release(false);
}

// Slow drift along the stroke, -1..1.
float Stroke::wobble(float at, uint32_t salt) const {
    auto h = [&](int i) { uint32_t v = (uint32_t(i) + salt) * 2654435761u ^ seed_; v ^= v >> 15; v *= 2246822519u; v ^= v >> 13; return float(v & 0xFFFF) / 32767.5f - 1; };
    int i = int(std::floor(at));
    float f = at - i;
    f = f * f * (3 - 2 * f);
    return h(i) + (h(i + 1) - h(i)) * f;
}

void Stroke::emit(float x, float y, float pr, float tilt, float az, float dir, float speed) {
    const float S = std::max(0.3f, b_[BP_SIZE]);
    float pc = std::pow(clampf(pr, 0, 1), clampf(b_[BP_SIZE_CURVE], 0.1f, 6.f));
    float size = S * (b_[BP_SIZE_MIN] + (1 - b_[BP_SIZE_MIN]) * pc);
    size *= 1 + b_[BP_TILT_SIZE] * tilt * 3;
    size *= 1 - clampf(b_[BP_VELOCITY_SIZE], -1, 1) * 0.8f * (speed / (speed + 1.5f));
    const float slow = 1 - speed / (speed + 0.9f), pool = clampf(b_[BP_POOL], 0, 1), un = clampf(b_[BP_UNEVEN], 0, 1);
    size *= 1 + pool * 0.16f * (slow - 0.45f);
    if (un > 0) size *= 1 + un * 0.22f * wobble(length_ / (S * 1.6f + 14), 1);
    if (b_[BP_TAPER_IN] > 0) size *= clampf(0.04f + length_ / (b_[BP_TAPER_IN] * S), 0, 1);
    size = std::max(size, 0.25f);
    carry_ = std::max(size < 4 ? 0.35f : 0.6f, clampf(b_[BP_SPACING], 0.01f, 10.f) * size);
    float flow = b_[BP_FLOW] * (b_[BP_FLOW_MIN] + (1 - b_[BP_FLOW_MIN]) * pr);
    flow *= 1 + pool * 0.9f * (slow - 0.45f);          // a resting tip keeps giving ink
    if (un > 0) flow *= 1 + un * 0.55f * wobble(length_ / (S * 2.5f + 22), 77);
    if (blot_ && pool > 0 && flow < 0.5f) flow = std::max(flow, 1 - std::pow(1 - clampf(flow, 0, 0.99f), 1 + 3 * pool));   // ink wells up where the tip lands and lifts
    blot_ = false;
    float cap = (b_[BP_OPACITY_MIN] + (1 - b_[BP_OPACITY_MIN]) * pr) * (1 - 0.7f * b_[BP_TILT_OPACITY] * tilt);
    int n = clampi(int(b_[BP_COUNT] + 0.5f), 1, 32);
    for (int i = 0; i < n; i++) {
        Dab d{};
        d.size = size * (1 - b_[BP_JITTER_SIZE] * rnd());
        d.flow = clampf(flow * (1 - b_[BP_JITTER_FLOW] * rnd()), 0, 1);
        d.cap = clampf(cap, 0, 1);
        d.press = pr;
        d.round = clampf(b_[BP_ROUNDNESS], 0.03f, 1);
        float ang = b_[BP_ANGLE] * 0.0174533f;
        int mode = int(b_[BP_ANGLE_MODE]);
        if (mode == 1) ang += dir;
        else if (mode == 2) ang += az;
        else if (mode == 3) ang += rnd() * 6.28319f;
        d.angle = ang + (rnd() - 0.5f) * 6.28319f * b_[BP_JITTER_ANGLE];
        d.x = x; d.y = y;
        if (b_[BP_TILT_SIZE] > 0 && tilt > 0.25f) { float o = (tilt - 0.25f) * 0.35f * size; d.x += std::cos(az) * o; d.y += std::sin(az) * o; }   // the side of the lead
        if (b_[BP_SCATTER] > 0) {
            float a = rnd() * 6.28319f, r = std::sqrt(rnd()) * b_[BP_SCATTER] * S;
            d.x += std::cos(a) * r; d.y += std::sin(a) * r;
        }
        d.r = c1_[0]; d.g = c1_[1]; d.b = c1_[2];
        if (color_) {
            if (b_[BP_JITTER_SUB] > 0) { float k = rnd() * b_[BP_JITTER_SUB]; d.r += (c2_[0] - d.r) * k; d.g += (c2_[1] - d.g) * k; d.b += (c2_[2] - d.b) * k; }
            if (b_[BP_JITTER_HUE] > 0 || b_[BP_JITTER_SAT] > 0 || b_[BP_JITTER_VAL] > 0) {
                float h, s, l;
                rgbToHsl(d.r, d.g, d.b, h, s, l);
                h += (rnd() - 0.5f) * b_[BP_JITTER_HUE]; h -= std::floor(h);
                s = clampf(s + (rnd() - 0.5f) * b_[BP_JITTER_SAT], 0, 1);
                l = clampf(l + (rnd() - 0.5f) * b_[BP_JITTER_VAL], 0, 1);
                hslToRgb(h, s, l, d.r, d.g, d.b);
            }
        }
        d.dist = length_;
        held_.push_back(d);
    }
}

void Stroke::release(bool all) {
    float tail = b_[BP_TAPER_OUT] * b_[BP_SIZE];
    while (!held_.empty()) {
        Dab d = held_.front();
        if (!all && tail > 0 && length_ - d.dist < tail) break;
        held_.pop_front();
        if (tail > 0) d.size = std::max(0.25f, d.size * clampf(0.04f + (length_ - d.dist) / tail, 0, 1));
        symmetric(d);
    }
}

void Stroke::symmetric(const Dab& d) {
    int mode = e_.symMode_;
    if (mode == 0 || int(b_[BP_KIND]) >= BK_SMUDGE) { queue_.push_back(d); return; }
    float cx = e_.symX_, cy = e_.symY_, A = e_.symA_, ca = std::cos(A), sa = std::sin(A);
    auto put = [&](bool mx, bool my, float rot) {
        float x = d.x - cx, y = d.y - cy, u = x * ca + y * sa, v = -x * sa + y * ca;   // axis space
        Dab q = d;
        float ang = d.angle - A;
        if (mx) { u = -u; ang = 3.14159265f - ang; }
        if (my) { v = -v; ang = -ang; }
        float c = std::cos(rot + A), s = std::sin(rot + A);
        q.x = cx + u * c - v * s; q.y = cy + u * s + v * c;
        q.angle = ang + rot + A;
        queue_.push_back(q);
    };
    put(false, false, 0);
    if (mode == 1) put(true, false, 0);                       // left / right
    else if (mode == 2) put(false, true, 0);                  // top / bottom
    else if (mode == 3) { put(true, false, 0); put(false, true, 0); put(true, true, 0); }
    else {
        int n = clampi(e_.symCount_, 2, 32);
        for (int i = 1; i < n; i++) put(false, false, 6.2831853f * i / n);
        if (mode == 5) for (int i = 0; i < n; i++) put(true, false, 6.2831853f * i / n);   // kaleidoscope
    }
}

void Stroke::drain(double deadline) {
    bool direct_ = int(b_[BP_KIND]) >= BK_SMUDGE;
    int n = 0;
    while (!queue_.empty()) {
        Dab d = queue_.front();
        queue_.pop_front();
        if (direct_) direct(d); else raster(d);
        if (deadline > 0 && (++n & 3) == 0 && nowMs() > deadline) break;
    }
}

// ---------------------------------------------------------------- dab shape
namespace {
struct DabShape {
    float cx, cy, ca, sa, iu, iv, rad, hard, half;
    bool aa;
    const uint8_t* tip = nullptr;
    int tn = 0;
    IRect box;
    DabShape(const Dab& d, const Brush& b, const std::vector<std::vector<uint8_t>>& mips) {
        float R = std::max(0.5f, d.size / 2);
        cx = d.x; cy = d.y; ca = std::cos(d.angle); sa = std::sin(d.angle);
        iu = 1 / R; iv = 1 / (R * d.round);
        rad = R * std::sqrt(d.round);
        hard = clampf(b[BP_HARDNESS], 0, 1);
        aa = b[BP_AA] > 0.5f;
        half = R + 1;
        if (!mips.empty()) {
            size_t l = 0;
            while (l + 1 < mips.size() && float(TIP_SIZE >> (l + 1)) >= d.size) l++;
            tip = mips[l].data();
            tn = TIP_SIZE >> l;
            half = R * 1.42f + 1;
        }
        box = {int(std::floor(cx - half)), int(std::floor(cy - half)), int(std::ceil(cx + half)) + 1, int(std::ceil(cy + half)) + 1};
    }
    void row(int x0, int n, int y, float* m) const {
        float dy = y + 0.5f - cy;
        if (tip) {
            // walk the tip image in 16.16 steps
            float k = 0.5f * tn, dx0 = x0 + 0.5f - cx;
            float u0 = (dx0 * ca + dy * sa) * iu * k + k - 0.5f, v0 = (-dx0 * sa + dy * ca) * iv * k + k - 0.5f, du = ca * iu * k, dv = -sa * iv * k;
            // clip the row to the tip square so empty corners cost nothing
            float a = 0, b = float(n);
            auto cut = [&](float p, float d) {
                if (std::fabs(d) < 1e-7f) { if (p <= -1 || p >= tn) b = -1; return; }
                float t0 = (-1 - p) / d, t1 = (tn - p) / d;
                if (t0 > t1) std::swap(t0, t1);
                a = std::max(a, t0); b = std::min(b, t1);
            };
            cut(u0, du); cut(v0, dv);
            int i0 = clampi(int(a), 0, n), i1 = clampi(int(b) + 1, i0, n);
            memset(m, 0, size_t(n) * sizeof(float));
            for (int i = i0; i < i1; i++) {
                float u = u0 + du * i, v = v0 + dv * i;
                if (u <= -1 || v <= -1 || u >= tn || v >= tn) continue;
                int xi = int(u + 1) - 1, yi = int(v + 1) - 1;
                float fx = u - xi, fy = v - yi, t;
                if (xi >= 0 && yi >= 0 && xi < tn - 1 && yi < tn - 1) {
                    const uint8_t* q = tip + yi * tn + xi;
                    float p0 = q[0] + (q[1] - q[0]) * fx, p1 = q[tn] + (q[tn + 1] - q[tn]) * fx;
                    t = p0 + (p1 - p0) * fy;
                } else {
                    auto at = [&](int A, int B) { return A < 0 || B < 0 || A >= tn || B >= tn ? 0.f : float(tip[B * tn + A]); };
                    t = at(xi, yi) * (1 - fx) * (1 - fy) + at(xi + 1, yi) * fx * (1 - fy) + at(xi, yi + 1) * (1 - fx) * fy + at(xi + 1, yi + 1) * fx * fy;
                }
                m[i] = t * (1.f / 255.f);
            }
        } else {
            float inv = 1.f / std::max(0.001f, 1 - hard), bu = dy * sa * iu, bv = dy * ca * iv, au = ca * iu, av = -sa * iv;
            float dx0 = x0 + 0.5f - cx;
            if (hard > 0.985f) for (int i = 0; i < n; i++) {
                float dx = dx0 + i, u = dx * au + bu, v = dx * av + bv, r = std::sqrt(u * u + v * v);
                m[i] = std::min(1.f, std::max(0.f, (1 - r) * rad + 0.5f));
            } else for (int i = 0; i < n; i++) {
                float dx = dx0 + i, u = dx * au + bu, v = dx * av + bv, r = std::sqrt(u * u + v * v);
                float t = std::min(1.f, std::max(0.f, (r - hard) * inv)), f = 1 - t * t;
                float e = std::min(1.f, std::max(0.f, (1 - r) * rad + 0.5f));
                m[i] = std::min(e, f * f);
            }
        }
        if (!aa) for (int i = 0; i < n; i++) m[i] = m[i] >= 0.5f ? 1.f : 0.f;
    }
};
}  // namespace

void Stroke::sample(float x, float y, float r, float o[4]) {
    float s[4] = {0, 0, 0, 0};
    int n = 0;
    for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
        if (i * i + j * j > 5) continue;
        int px = int(std::floor(x + i * r * 0.36f)), py = int(std::floor(y + j * r * 0.36f));
        n++;
        if (px < 0 || py < 0 || px >= e_.cur_.w || py >= e_.cur_.h) continue;
        uint64_t k = tkey(px >> TSH, py >> TSH);
        int at = (py & 255) * TS + (px & 255);
        float b[4] = {0, 0, 0, 0};
        if (const uint8_t* p = base_.get(k)) for (int c = 0; c < 4; c++) b[c] = p[at * 4 + c] * (1 / 255.f);
        auto it = cells_.find(k);
        if (it != cells_.end() && color_) {
            const uint16_t* q = it->second.v.data() + at * 4;
            float op = b_[BP_OPACITY] * (1 / 65535.f), a = q[3] * op;
            for (int c = 0; c < 4; c++) b[c] = q[c] * op + b[c] * (1 - a);
        }
        for (int c = 0; c < 4; c++) s[c] += b[c];
    }
    for (int c = 0; c < 4; c++) o[c] = s[c] / n;
}

void Stroke::raster(const Dab& d0) {
    Dab d = d0;
    if (d.size < 1) { d.flow *= d.size * d.size; d.size = 1; }
    float mixAmt = b_[BP_MIX];
    if (color_ && mixAmt > 0) {
        float s[4];
        sample(d.x, d.y, d.size / 2, s);
        if (!mixInit_) { memcpy(mix_, s, sizeof mix_); mixInit_ = true; }
        float keep = clampf(b_[BP_STRETCH], 0, 0.98f);
        for (int c = 0; c < 4; c++) mix_[c] = s[c] + (mix_[c] - s[c]) * keep;
        float own = 1 - mixAmt, w = own + mixAmt * mix_[3];
        if (w < 0.002f) return;
        d.r = (d.r * own + mix_[0] * mixAmt) / w;
        d.g = (d.g * own + mix_[1] * mixAmt) / w;
        d.b = (d.b * own + mix_[2] * mixAmt) / w;
        d.flow *= clampf(w * 1.15f, 0, 1);
    }
    DabShape sh(d, b_, tipMip_);
    IRect box = sh.box.clip(e_.cur_.bounds());
    if (box.empty()) return;
    const bool maxMode = b_[BP_MAX_MODE] > 0.5f;
    const float cap = d.cap * 65535.f, flow = d.flow, gs = clampf(b_[BP_GRAIN_STRENGTH], 0, 1);
    const float inv = 1.f / clampf(b_[BP_GRAIN_SCALE], 0.1f, 8.f);
    const bool height = int(b_[BP_GRAIN_MODE]) == GRAIN_HEIGHT, tooth = grain_ && int(b_[BP_GRAIN_MODE]) == GRAIN_TOOTH;
    const float fray = clampf(b_[BP_FRAY], 0, 1), streak = clampf(b_[BP_STREAK], 0, 1);
    const float reach = (1 - std::pow(clampf(d.press, 0, 1), 0.75f)) * gs * 0.85f + gs * 0.06f;
    const bool across = int(b_[BP_ANGLE_MODE]) == 1;
    const float lane2 = 0.5f + 0.5f * wobble(d.dist / (b_[BP_SIZE] * 3 + 40), 501);
    const float col[3] = {d.r, d.g, d.b};

    struct Job { Cell* c; IRect r; };
    std::vector<Job> jobs;
    forTiles(box, [&](int tx, int ty) {
        if (sel_ && !sel_->t.count(tkey(tx, ty))) return;
        Cell& c = cells_[tkey(tx, ty)];
        if (c.v.empty()) c.v.assign(size_t(TS * TS * (color_ ? 4 : 1)), 0);
        jobs.push_back({&c, tileRect(tx, ty).clip(box)});
        c.dirty.add(jobs.back().r);
    });
    auto work = [&](int ji) {
        const Job& j = jobs[size_t(ji)];
        const IRect r = j.r;
        float m[TS];
        for (int y = r.y0; y < r.y1; y++) {
            int n = r.w();
            sh.row(r.x0, n, y, m);
            float top = 0;
            for (int i = 0; i < n; i++) top = std::max(top, m[i]);
            if (top <= 0) continue;
            float cv[TS];
            for (int i = 0; i < n; i++) cv[i] = cap;
            if (fibre_) {
                const uint8_t* fr = fibre_ + (y & 511) * 512;
                for (int i = 0; i < n; i++) if (m[i] > 0) m[i] = clampf((m[i] - 0.5f + (fr[(r.x0 + i) & 511] * (1 / 255.f) - 0.5f) * fray) * 3.2f + 0.5f, 0, 1);
            }
            if (streak > 0) {
                float dy = y + 0.5f - sh.cy;
                for (int i = 0; i < n; i++) {
                    if (m[i] <= 0) continue;
                    float dx = r.x0 + i + 0.5f - sh.cx, q = across ? (-dx * sh.sa + dy * sh.ca) * sh.iv : (dx * sh.ca + dy * sh.sa) * sh.iu;
                    int k = clampi(int((q * 0.5f + 0.5f) * 256), 0, 256);
                    m[i] *= 1 - streak * (lanes_[0][k] + (lanes_[1][k] - lanes_[0][k]) * lane2);
                }
            }
            if (grain_) {
                float gy = y * inv;
                int y0 = int(std::floor(gy));
                float fy = gy - y0;
                const uint8_t* ga = grain_ + (y0 & 511) * 512;
                const uint8_t* gb = grain_ + ((y0 + 1) & 511) * 512;
                for (int i = 0; i < n; i++) {
                    if (m[i] <= 0) continue;
                    float gx = (r.x0 + i) * inv;
                    int x0 = int(gx);
                    float fx = gx - x0;
                    int a = x0 & 511, b = (x0 + 1) & 511;
                    float g = ((ga[a] * (1 - fx) + ga[b] * fx) * (1 - fy) + (gb[a] * (1 - fx) + gb[b] * fx) * fy) * (1 / 255.f);
                    if (tooth) { float t = clampf((g - reach) * 2.1f + 0.12f, 0, 1); cv[i] = cap * (1 - gs + gs * t * t * (3 - 2 * t)); }
                    else if (height) m[i] = clampf((m[i] * (0.45f + 0.55f * d.cap) - (1 - g) * gs) * 2.4f, 0, 1);
                    else m[i] *= 1 - gs * (1 - g);
                }
            }
            int at = (y & 255) * TS + (r.x0 & 255);
            if (!color_) {
                uint16_t* p = j.c->v.data() + at;
                if (maxMode) for (int i = 0; i < n; i++) p[i] = uint16_t(std::max(float(p[i]), cv[i] * flow * m[i] + 0.5f));
                else for (int i = 0; i < n; i++) { float v = p[i]; p[i] = uint16_t(v + std::max(0.f, cv[i] - v) * m[i] * flow + 0.5f); }
            } else {
                uint16_t* p = j.c->v.data() + at * 4;
                for (int i = 0; i < n; i++, p += 4) {
                    float k = m[i] * flow;
                    if (k <= 0.00002f) continue;
                    float a0 = p[3], a1 = maxMode ? std::max(a0, cv[i] * k) : a0 + std::max(0.f, cv[i] - a0) * k;
                    // new paint replaces what is there in proportion to its strength
                    float un = a0 > 0 ? 1.f / a0 : 0.f, t = a1 > 0 ? std::max(k, (a1 - a0) / a1) : 0.f;
                    for (int c = 0; c < 3; c++) { float cur = p[c] * un; p[c] = uint16_t(std::min(a1, (cur + (col[c] - cur) * t) * a1) + 0.5f); }
                    p[3] = uint16_t(a1 + 0.5f);
                }
            }
        }
    };
    if (box.w() * box.h() > 60000 && jobs.size() > 1) parallelFor(int(jobs.size()), work);
    else for (int i = 0; i < int(jobs.size()); i++) work(i);
}

// ---------------------------------------------------------------- coverage to pixels
uint16_t Stroke::coverage(int x, int y) const {
    auto it = cells_.find(tkey(x >> TSH, y >> TSH));
    if (it == cells_.end()) return 0;
    int at = (y & 255) * TS + (x & 255);
    return color_ ? it->second.v[size_t(at * 4 + 3)] : it->second.v[size_t(at)];
}

static const uint8_t* ditherTable() {
    static uint8_t* t = [] {
        auto* p = new uint8_t[64 * 64];
        // interleaved gradient noise: even, without visible clumps
        for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) {
            float f = 0.06711056f * x + 0.00583715f * y;
            f = 52.9829189f * (f - std::floor(f));
            p[y * 64 + x] = uint8_t((f - std::floor(f)) * 255.f);
        }
        return p;
    }();
    return t;
}

void Stroke::resolveCell(uint64_t key, const Cell& c, uint8_t* out, const uint8_t* before, const uint8_t* sel) {
    const IRect r = c.dirty;
    const int n = r.w(), ox = r.x0 & 255;
    const float op = clampf(b_[BP_OPACITY], 0, 1), wet = clampf(b_[BP_WET_EDGE], 0, 1);
    const uint8_t* dt = ditherTable();
    (void)key;
    float cov[TS];
    uint8_t src[TS * 4];
    for (int y = r.y0; y < r.y1; y++) {
        int oy = y & 255;
        const uint16_t* q = c.v.data() + (oy * TS + ox) * (color_ ? 4 : 1);
        const uint8_t* dr = dt + (y & 63) * 64;
        if (color_) for (int i = 0; i < n; i++) cov[i] = q[i * 4 + 3];
        else for (int i = 0; i < n; i++) cov[i] = q[i];
        if (wet_) {
            for (int i = 0; i < n; i++) {
                if (cov[i] <= 0) continue;
                int x = r.x0 + i, w = wet_, dg = (w * 7 + 5) / 10;
                float s = float(coverage(x - w, y)) + coverage(x + w, y) + coverage(x, y - w) + coverage(x, y + w) +
                          coverage(x - dg, y - dg) + coverage(x + dg, y - dg) + coverage(x - dg, y + dg) + coverage(x + dg, y + dg);
                float edge = std::max(0.f, cov[i] - s / 8) / 65535.f * 2.2f;
                cov[i] = std::min(65535.f, cov[i] * (1 - 0.45f * wet + edge * wet * 1.5f));
            }
        }
        if (target_ != T_LAYER) {
            uint8_t* d = out + oy * TS + ox;
            const uint8_t* b = before ? before + oy * TS + ox : nullptr;
            const uint8_t* s = sel ? sel + oy * TS + ox : nullptr;
            float v = maskValue_ * 255.f;
            for (int i = 0; i < n; i++) {
                float a = cov[i] * op * (1 / 65535.f) * (s ? s[i] * (1 / 255.f) : 1.f), o = b ? b[i] : 0.f;
                d[i] = uint8_t(o + (v - o) * a + 0.5f);
            }
            continue;
        }
        uint8_t* d = out + (oy * TS + ox) * 4;
        if (before) memcpy(d, before + (oy * TS + ox) * 4, size_t(n * 4));
        else memset(d, 0, size_t(n * 4));
        const float k = op * (255.f / 65535.f), z = 1 / 256.f;
        if (color_) {
            for (int i = 0; i < n; i++) {
                float un = q[i * 4 + 3] ? 1.f / q[i * 4 + 3] : 0.f;
                int a = int(cov[i] * k + dr[(r.x0 + i) & 63] * z);
                for (int ch = 0; ch < 3; ch++) src[i * 4 + ch] = uint8_t(std::min(float(a), q[i * 4 + ch] * un * a + 0.5f));
                src[i * 4 + 3] = uint8_t(a);
            }
        } else {
            for (int i = 0; i < n; i++) {
                int a = int(cov[i] * k + dr[(r.x0 + i) & 63] * z);
                src[i * 4] = uint8_t(c1_[0] * a + 0.5f); src[i * 4 + 1] = uint8_t(c1_[1] * a + 0.5f);
                src[i * 4 + 2] = uint8_t(c1_[2] * a + 0.5f); src[i * 4 + 3] = uint8_t(a);
            }
        }
        int mode = int(b_[BP_KIND]) == BK_ERASE ? int(BM_ERASE) : int(b_[BP_BLEND]);
        blendRow(d, src, n, mode, 255, sel ? sel + oy * TS + ox : nullptr, alphaLock_);
    }
}

void Stroke::resolve() {
    if (cells_.empty()) return;
    if (wet_) {   // the rim depends on neighbours, so widen what gets recomputed
        std::vector<std::pair<uint64_t, IRect>> more;
        for (auto& e : cells_) if (!e.second.dirty.empty()) forTiles(e.second.dirty.grow(wet_), [&](int tx, int ty) {
            more.push_back({tkey(tx, ty), e.second.dirty.grow(wet_).clip(tileRect(tx, ty)).clip(e_.cur_.bounds())}); });
        for (auto& m : more) { auto it = cells_.find(m.first); if (it != cells_.end()) it->second.dirty.add(m.second); }
    }
    struct Job { uint64_t k; Cell* c; uint8_t* out; const uint8_t* before; const uint8_t* sel; };
    std::vector<Job> jobs;
    Surface& t = e_.strokeTarget();
    int area = 0;
    for (auto& e : cells_) {
        if (e.second.dirty.empty()) continue;
        const uint8_t* before = base_.get(e.first);
        if (alphaLock_ && !before) { e.second.dirty = {}; continue; }
        jobs.push_back({e.first, &e.second, t.edit(e.first), before, sel_ ? sel_->get(e.first) : nullptr});
        area += e.second.dirty.w() * e.second.dirty.h();
    }
    auto work = [&](int i) { Job& j = jobs[size_t(i)]; resolveCell(j.k, *j.c, j.out, j.before, j.sel); };
    if (area > 30000) parallelFor(int(jobs.size()), work);
    else for (int i = 0; i < int(jobs.size()); i++) work(i);
    for (Job& j : jobs) {
        touched_.add(j.c->dirty);
        if (target_ != T_SEL) e_.markDirty(j.c->dirty);
        j.c->dirty = {};
    }
    if (target_ == T_SEL && !jobs.empty()) e_.selVersion++;
    // One endless stroke over a huge canvas must not hoard memory: bake it and carry on.
    if (cells_.size() * size_t(TS * TS * (color_ ? 8 : 2)) > (192u << 20)) { base_ = t; cells_.clear(); }
}

// ---------------------------------------------------------------- tools that move existing pixels
void Stroke::direct(const Dab& d) {
    int kind = int(b_[BP_KIND]);
    if (target_ == T_SEL) return;
    Surface& t = e_.strokeTarget();
    const int ch = t.ch;
    DabShape sh(d, b_, tipMip_);
    float dx = havePrev_ ? d.x - px_ : 0, dy = havePrev_ ? d.y - py_ : 0;
    bool first = !havePrev_;
    px_ = d.x; py_ = d.y; havePrev_ = true;
    IRect box = sh.box.clip(e_.cur_.bounds());
    if (box.empty()) return;
    const float str = clampf(b_[BP_STRENGTH], 0, 1) * d.flow * d.cap;
    int pad = 0;
    float R = d.size / 2;
    if (kind == BK_BLUR) pad = clampi(int(R * 0.18f + 1), 1, 24);
    if (kind >= BK_LIQUIFY) pad = kind == BK_LIQUIFY ? int(std::min(510.f, std::hypot(dx, dy))) + 2 : int(R * 0.35f) + 2;
    pad = std::min(pad, 512);
    IRect in = box.grow(pad);
    int iw = in.w(), w = box.w(), h = box.h();
    std::vector<uint8_t> src(size_t(iw * in.h() * ch)), out(size_t(w * h * ch));
    t.fetch(in, src.data(), iw * ch);
    auto S = [&](int x, int y) { return src.data() + ((y + pad) * iw + x + pad) * ch; };

    int sn = 0, so = 0;
    if (kind == BK_SMUDGE) {
        sn = int(b_[BP_SIZE] * (1 + 3 * b_[BP_TILT_SIZE]) * 1.42f) + 8;
        if (smear_.empty()) smear_.assign(size_t(sn * sn * ch), 0.f);
        so = sn / 2;
    }
    std::vector<float> blurred;
    if (kind == BK_BLUR) {   // two box passes over the padded region
        int k = std::max(1, pad / 2);
        std::vector<float> a(src.begin(), src.end()), b(a.size());
        int H = in.h();
        for (int pass = 0; pass < 2; pass++) {
            for (int y = 0; y < H; y++) for (int c = 0; c < ch; c++) {
                float s = 0; const float* p = a.data() + y * iw * ch + c; float* q = b.data() + y * iw * ch + c;
                for (int x = -k; x <= k; x++) s += p[clampi(x, 0, iw - 1) * ch];
                for (int x = 0; x < iw; x++) { q[x * ch] = s / (2 * k + 1); s += p[std::min(iw - 1, x + k + 1) * ch] - p[std::max(0, x - k) * ch]; }
            }
            for (int x = 0; x < iw * ch; x++) {
                float s = 0; const float* p = b.data() + x; float* q = a.data() + x;
                for (int y = -k; y <= k; y++) s += p[clampi(y, 0, H - 1) * iw * ch];
                for (int y = 0; y < H; y++) { q[y * iw * ch] = s / (2 * k + 1); s += p[std::min(H - 1, y + k + 1) * iw * ch] - p[std::max(0, y - k) * iw * ch]; }
            }
        }
        blurred = std::move(a);
    }
    const uint8_t* dt = ditherTable();
    std::vector<float> m(size_t(w), 0.f);
    std::vector<uint8_t> sel(size_t(w), 255);
    for (int y = 0; y < h; y++) {
        sh.row(box.x0, w, box.y0 + y, m.data());
        if (sel_) sel_->fetch({box.x0, box.y0 + y, box.x1, box.y0 + y + 1}, sel.data(), w);
        for (int x = 0; x < w; x++) {
            const uint8_t* c = S(x, y);
            uint8_t* o = out.data() + (y * w + x) * ch;
            float k = m[size_t(x)] * (sel[size_t(x)] / 255.f), v[4];
            if (kind == BK_SMUDGE) {
                int sx = box.x0 + x - int(std::floor(d.x)) + so, sy = box.y0 + y - int(std::floor(d.y)) + so;
                if (sx < 0 || sy < 0 || sx >= sn || sy >= sn) { memcpy(o, c, size_t(ch)); continue; }
                float* q = smear_.data() + (sy * sn + sx) * ch;
                float keep = 0.35f + 0.64f * str;
                for (int i = 0; i < ch; i++) {
                    if (first) q[i] = c[i];
                    float carried = q[i];
                    v[i] = c[i] + (carried - c[i]) * k * str;
                    q[i] = c[i] + (carried - c[i]) * keep;
                }
            } else if (kind == BK_BLUR) {
                const float* q = blurred.data() + ((y + pad) * iw + x + pad) * ch;
                for (int i = 0; i < ch; i++) v[i] = c[i] + (q[i] - c[i]) * k * str;
            } else {
                float ox = 0, oy = 0, rx = box.x0 + x + 0.5f - d.x, ry = box.y0 + y + 0.5f - d.y;
                if (kind == BK_LIQUIFY) { ox = -dx * k * str; oy = -dy * k * str; }
                else if (kind == BK_BLOAT) { ox = -rx * k * str * 0.10f; oy = -ry * k * str * 0.10f; }
                else if (kind == BK_PINCH) { ox = rx * k * str * 0.10f; oy = ry * k * str * 0.10f; }
                else { float a = 0.12f * k * str; ox = rx * (std::cos(a) - 1) + ry * std::sin(a); oy = -rx * std::sin(a) + ry * (std::cos(a) - 1); }
                float fx = clampf(x + ox + pad, 0, iw - 1.001f), fy = clampf(y + oy + pad, 0, in.h() - 1.001f);
                int xi = int(fx), yi = int(fy);
                fx -= xi; fy -= yi;
                const uint8_t* a = src.data() + (yi * iw + xi) * ch;
                for (int i = 0; i < ch; i++)
                    v[i] = (a[i] * (1 - fx) + a[i + ch] * fx) * (1 - fy) + (a[i + iw * ch] * (1 - fx) + a[i + iw * ch + ch] * fx) * fy;
            }
            float dz = dt[((box.y0 + y) & 63) * 64 + ((box.x0 + x) & 63)] * (1 / 257.f) + 0.003f;
            for (int i = 0; i < ch; i++) o[i] = uint8_t(clampf(v[i] + dz, 0, 255));
            if (ch == 4) {
                if (alphaLock_) {
                    int a0 = c[3], a1 = o[3];
                    for (int i = 0; i < 3; i++) o[i] = a1 ? uint8_t(std::min(a0, o[i] * a0 / a1)) : c[i];
                    o[3] = uint8_t(a0);
                } else for (int i = 0; i < 3; i++) o[i] = std::min(o[i], o[3]);
            }
        }
    }
    t.store(box, out.data(), w * ch);
    touched_.add(box);
    e_.markDirty(box);
}

// ---------------------------------------------------------------- engine side
Surface& Engine::strokeTarget() {
    if (brushTarget_ == 1) {
        if (!cur_.sel) cur_.sel = std::make_shared<Surface>(1);
        else if (cur_.sel.use_count() > 1) cur_.sel = std::make_shared<Surface>(*cur_.sel);
        return *cur_.sel;
    }
    Layer& l = mut(cur_.active);
    return cur_.editMask && l.hasMask ? l.mask : l.px;
}

void Engine::setBrush(const Brush& b, uint32_t c1, uint32_t c2) {
    std::lock_guard<std::mutex> g(inMu_);
    brush_ = b;
    color1_ = c1;
    color2_ = c2;
}

void Engine::setSymmetry(int mode, int count, float cx, float cy, float angle) {
    symMode_ = mode; symCount_ = count; symX_ = cx; symY_ = cy; symA_ = angle;
}

void Engine::pushInput(const InputEvent* e, int n) {
    std::lock_guard<std::mutex> g(inMu_);
    for (int i = 0; i < n; i++) {
        if (e[i].type == IN_DOWN) inBrush_.push_back({brush_, color1_, color2_});
        InputEvent v = e[i];
        auto finite = [](float f) { uint32_t u; memcpy(&u, &f, 4); return (u & 0x7F800000u) != 0x7F800000u; };
        if (!finite(v.x) || !finite(v.y)) { if (v.type == IN_MOVE) continue; v.x = v.y = 0; }
        if (!finite(v.pressure)) v.pressure = 0.5f;
        if (!finite(v.tilt)) v.tilt = 0;
        if (!finite(v.azimuth)) v.azimuth = 0;
        v.x = clampf(v.x, -100000, 100000);
        v.y = clampf(v.y, -100000, 100000);
        in_.push_back(v);
    }
}

void Engine::strokeStart(const PendingBrush& pb) {
    static const char* names[] = {"Brush", "Eraser", "Blend", "Blur", "Liquify", "Liquify", "Liquify", "Liquify"};
    int kind = clampi(int(pb.b[BP_KIND]), 0, 7);
    brushTarget_ = pb.b[BP_TARGET] > 0.5f ? 1 : 0;
    push(brushTarget_ ? "Selection pen" : names[kind]);
    stroke_.reset(new Stroke(*this, pb.b, pb.c1, pb.c2));
    finishing_ = false;
}

void Engine::strokeFinish(bool commit) {
    if (!stroke_) return;
    if (commit) {
        IRect t = stroke_->touched();
        Surface& s = strokeTarget();
        if (!t.empty()) forTiles(t, [&](int x, int y) { s.pruneIfEmpty(tkey(x, y)); });
        if (brushTarget_ && cur_.sel && cur_.sel->t.empty()) { cur_.sel.reset(); selVersion++; }
        stroke_.reset();
        if (t.empty() && !undo_.empty()) { cur_ = undo_.back().s; undo_.pop_back(); }
    } else {
        stroke_.reset();
        if (!undo_.empty()) { DocState s = undo_.back().s; undo_.pop_back(); restore(std::move(s)); }
    }
    finishing_ = false;
    lastTag_.clear();
    changed();
    packHistory();
    TilePool::get().trim();
}

int Engine::processInput(double budgetMs) {
    double deadline = budgetMs > 0 ? Stroke::nowMs() + budgetMs : 0;
    int flags = 0;
    for (;;) {
        if (stroke_ && finishing_) {
            stroke_->drain(deadline);
            stroke_->resolve();
            if (stroke_->pending()) return flags | FF_MORE;
            strokeFinish(true);
            flags |= FF_STROKE_DONE;
        }
        InputEvent ev;
        PendingBrush pb;
        {
            std::lock_guard<std::mutex> g(inMu_);
            if (in_.empty()) break;
            ev = in_.front();
            in_.pop_front();
            if (ev.type == IN_DOWN && !inBrush_.empty()) { pb = inBrush_.front(); inBrush_.pop_front(); }
        }
        switch (ev.type) {
            case IN_DOWN: {
                std::string why;
                swallow_ = tf_ || fx_ || (!(pb.b[BP_TARGET] > 0.5f) && !canPaint(why));
                if (swallow_) { blockReason_ = tf_ ? "Finish the transform first" : why; flags |= FF_BLOCKED; break; }
                if (stroke_) { stroke_->finish(); stroke_->drain(0); stroke_->resolve(); strokeFinish(true); }
                strokeStart(pb);
                stroke_->point(ev.x, ev.y, ev.pressure, ev.tilt, ev.azimuth, ev.time);
                break;
            }
            case IN_MOVE: if (stroke_ && !swallow_) stroke_->point(ev.x, ev.y, ev.pressure, ev.tilt, ev.azimuth, ev.time); break;
            case IN_UP: if (stroke_ && !swallow_) { stroke_->finish(); finishing_ = true; } swallow_ = false; break;
            case IN_CANCEL: if (stroke_) { strokeFinish(false); flags |= FF_STROKE_DONE; } swallow_ = false; break;
        }
    }
    if (stroke_) {
        if (budgetMs > 0) stroke_->hold(Stroke::nowMs());
        stroke_->drain(deadline);
        stroke_->resolve();
        flags |= FF_BUSY;
        if (stroke_->pending()) flags |= FF_MORE;
    }
    return flags;
}

void Engine::flushInput() {
    int f = processInput(0);
    if (stroke_) {      // a button was pressed mid-stroke: keep what is drawn, ignore the rest of the stroke
        stroke_->finish();
        stroke_->drain(0);
        stroke_->resolve();
        strokeFinish(true);
        swallow_ = true;
        f |= FF_STROKE_DONE;
    }
    lastFlags |= f;
}

void Engine::strokePath(const float* xyp, int n) {
    std::string why;
    PendingBrush pb;
    { std::lock_guard<std::mutex> g(inMu_); pb = {brush_, color1_, color2_}; }
    if (n < 1 || (!(pb.b[BP_TARGET] > 0.5f) && !canPaint(why))) return;
    pb.b.p[BP_STABILIZER] = 0;
    strokeStart(pb);
    undo_.back().name = "Shape";
    for (int i = 0; i < n; i++) stroke_->point(xyp[i * 3], xyp[i * 3 + 1], xyp[i * 3 + 2], 0, 0, i * 4.0);
    stroke_->finish();
    stroke_->drain(0);
    stroke_->resolve();
    strokeFinish(true);
}

}  // namespace ink
