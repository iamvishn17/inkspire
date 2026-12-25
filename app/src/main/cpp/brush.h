// Brush parameters and the stroke rasteriser.
#pragma once
#include <deque>

#include "core.h"

namespace ink {

class Engine;

// Keep in the same order as BrushParam in Brush.kt.
enum BrushParam {
    BP_KIND, BP_SIZE, BP_OPACITY, BP_FLOW, BP_HARDNESS, BP_SPACING, BP_ROUNDNESS, BP_ANGLE, BP_ANGLE_MODE,
    BP_TIP, BP_GRAIN, BP_GRAIN_STRENGTH, BP_GRAIN_SCALE, BP_GRAIN_MODE,
    BP_SIZE_MIN, BP_SIZE_CURVE, BP_OPACITY_MIN, BP_FLOW_MIN, BP_TILT_SIZE, BP_TILT_OPACITY, BP_VELOCITY_SIZE,
    BP_JITTER_SIZE, BP_JITTER_ANGLE, BP_JITTER_FLOW, BP_SCATTER, BP_COUNT, BP_JITTER_HUE, BP_JITTER_SAT, BP_JITTER_VAL,
    BP_JITTER_SUB, BP_MIX, BP_STRETCH, BP_WET_EDGE, BP_BLEND, BP_STABILIZER, BP_TAPER_IN, BP_TAPER_OUT,
    BP_MAX_MODE, BP_AA, BP_STRENGTH, BP_AIRBRUSH, BP_TARGET,
    BP_FRAY, BP_STREAK, BP_POOL, BP_UNEVEN, BP_N
};
enum { BK_PAINT, BK_ERASE, BK_SMUDGE, BK_BLUR, BK_LIQUIFY, BK_BLOAT, BK_PINCH, BK_TWIRL };
// MULTIPLY tints, HEIGHT catches on peaks, TOOTH also limits how dark each spot of paper can ever get.
enum { GRAIN_MULTIPLY, GRAIN_HEIGHT, GRAIN_TOOTH };

struct Brush {
    float p[BP_N] = {0};
    float operator[](int i) const { return p[i]; }
};

constexpr int TIP_SIZE = 256, TIP_BUILTIN = 14, GRAIN_SIZE = 512, GRAIN_COUNT = 9;
void setCustomTip(int id, const uint8_t* alpha);     // 256x256, id >= 100
const uint8_t* builtinTip(int id);
const uint8_t* grainTexture(int id);

struct Dab { float x, y, size, angle, round, flow, cap, r, g, b, dist, press; };

class Stroke {
public:
    Stroke(Engine& e, const Brush& b, uint32_t c1, uint32_t c2);
    void point(float x, float y, float pressure, float tilt, float azimuth, double time);
    void finish();
    void resolve();                    // turn accumulated coverage into layer pixels
    IRect touched() const { return touched_; }
    bool pending() const { return !queue_.empty(); }
    void drain(double deadlineMs);     // rasterise queued dabs until the deadline (0 = all)
    void hold(double time);            // airbrush build-up while the pen rests
    static double nowMs();
private:
    struct P { float x, y, pr, tilt, az; double t; };
    void segment(const P& a, const P& c, const P& b);
    void emit(float x, float y, float pr, float tilt, float az, float dir, float speed);
    void release(bool all);
    void symmetric(const Dab& d);
    void raster(const Dab& d);
    void direct(const Dab& d);
    void sample(float x, float y, float r, float out[4]);
    struct Cell { std::vector<uint16_t> v; IRect dirty; };
    enum Target { T_LAYER, T_MASK, T_SEL };

    Engine& e_;
    Brush b_;
    float c1_[3], c2_[3];
    bool color_;                       // coverage carries colour per pixel
    int target_;
    bool alphaLock_ = false;
    float maskValue_ = 1;
    Surface base_{4};                  // target as it was before the stroke
    std::shared_ptr<Surface> sel_;
    std::unordered_map<uint64_t, Cell> cells_;
    std::deque<Dab> held_, queue_;
    void resolveCell(uint64_t key, const Cell& c, uint8_t* out, const uint8_t* before, const uint8_t* sel);
    uint16_t coverage(int x, int y) const;
    float smoothTo(const P& in);
    P s1_{}, s2_{}, last_{}, prev_{}, mid_{};
    std::vector<std::vector<uint8_t>> tipMip_;
    const uint8_t* grain_ = nullptr;
    const uint8_t* fibre_ = nullptr;   // paper that ink edges creep along
    float lanes_[2][257] = {{0}};       // how well each part of the nib is inked, fixed per stroke
    float wobble(float at, uint32_t salt) const;
    uint32_t seed_ = 1;
    bool blot_ = true;
    int wet_ = 0;
    int count_ = 0;
    float carry_ = 0, length_ = 0, dir_ = 0, speed_ = 0;
    float mix_[4] = {0, 0, 0, 0};
    bool mixInit_ = false;
    std::vector<float> smear_;
    float px_ = 0, py_ = 0;
    bool havePrev_ = false;
    uint32_t rng_;
    IRect touched_;
    float rnd() { rng_ ^= rng_ << 13; rng_ ^= rng_ >> 17; rng_ ^= rng_ << 5; return float(rng_ >> 8) * (1.f / 16777216.f); }
};

}  // namespace ink
