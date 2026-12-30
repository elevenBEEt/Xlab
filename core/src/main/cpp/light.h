// Glow and light leaks, as Light.kt.
#pragma once

#include "crew.h"

/** java.util.Random, so a leak from C++ is the same leak as from Kotlin. */
struct JavaRandom {
    uint64_t seed;
    explicit JavaRandom(int64_t s) : seed(((uint64_t)s ^ 0x5DEECE66DULL) & ((1ULL << 48) - 1)) {}
    int next(int bits) {
        seed = (seed * 0x5DEECE66DULL + 0xBULL) & ((1ULL << 48) - 1);
        return (int)(seed >> (48 - bits));
    }
    int nextInt(int bound) {
        const int m = bound - 1;
        int r = next(31);
        if ((bound & m) == 0) return (int)(((int64_t)bound * r) >> 31);
        for (int u = r; u - (r = u % bound) + m < 0; u = next(31)) {}
        return r;
    }
    float nextFloat() { return next(24) / (float)(1 << 24); }
};

static int lightCell(int frameW, int frameH) {
    return max(1, (int)std::floor(max(frameW, frameH) / 510.f + 0.5f));
}

/** Three plain averages in a row, as blurred() in Light.kt. */
static void lightBlur(Floats& from, int w, int h, int reach) {
    Floats to(from.size());
    auto pass = [&](int lines, int length, int stride, int next) {
        for (int line = 0; line < lines; line++) {
            const int start = line * next;
            auto at = [&](int i) { return from[start + min(max(i, 0), length - 1) * stride]; };
            float sum = 0;
            for (int i = -reach; i <= reach; i++) sum += at(i);
            for (int i = 0; i < length; i++) {
                to[start + i * stride] = sum / (2 * reach + 1);
                sum += at(i + reach + 1) - at(i - reach);
            }
        }
        from.swap(to);
    };
    for (int n = 0; n < 3; n++) {
        pass(h, w, 1, w);
        pass(w, h, w, 1);
    }
}

/** How much of each square is glaringly bright, from 0 to 1. Empty when nothing is. As brightSpots() in Light.kt. */
static Floats lightSpots(const int32_t* src, int srcW, int frameX, int frameY, int frameW, int frameH, int cell, int w, int h) {
    Floats out((size_t)w * h, 0.f);
    const int step = cell >= 4 ? 2 : 1;
    const float bright = 0.9f;
    parallel(h, 16, [&](int from, int until) {
        for (int j = from; j < until; j++)
            for (int y = j * cell; y < min((j + 1) * cell, frameH); y += step) {
                const int32_t* line = src + (size_t)(y + frameY) * srcW + frameX;
                for (int x = 0; x < frameW; x += step) {
                    const int32_t v = line[x];
                    const int r = v >> 20 & 1023, g = v >> 10 & 1023, b = v & 1023;
                    const int light = max(max(r, g), b) * 4 + r + 2 * g + b;
                    if (light <= 8 * 1023 * bright) continue;
                    const float e = (light / (8 * 1023.f) - bright) / (1.f - bright);
                    out[(size_t)j * w + x / cell] += e * e;
                }
            }
    });
    bool any = false;
    for (float v : out) any |= v != 0;
    if (!any) return {};
    for (int j = 0; j < h; j++)
        for (int i = 0; i < w; i++) {
            const int high = (min((j + 1) * cell, frameH) - j * cell + step - 1) / step;
            int wide = 0;
            for (int x = (i * cell + step - 1) / step * step; x < min((i + 1) * cell, frameW); x += step) wide++;
            out[(size_t)j * w + i] /= max(1, high * wide);
        }
    return out;
}

/** Light that came in through a gap at one side of the camera, as addLeak() in Light.kt. */
static void lightLeak(Floats& out, int w, int h, float strength, int seed) {
    JavaRandom rnd((int64_t)seed * 7919);
    const int side = rnd.nextInt(4);
    const float center = 0.15f + 0.7f * rnd.nextFloat();
    const float spread = 0.2f + 0.25f * rnd.nextFloat();
    const float reach = 0.07f + 0.08f * rnd.nextFloat();
    const float slope = 0.5f * (rnd.nextFloat() - 0.5f);
    static const float LEAK[3] = {1.f, 0.3f, 0.06f};
    const size_t plane = (size_t)w * h;
    for (int j = 0; j < h; j++)
        for (int i = 0; i < w; i++) {
            const float x = (i + 0.5f) / w, y = (j + 0.5f) / h;
            const float along = side < 2 ? y : x;
            const float edge = side == 0 ? x : side == 1 ? 1.f - x : side == 2 ? y : 1.f - y;
            const float away = max(0.f, edge + slope * (along - center) * 0.3f);
            const float off = (along - center) / spread;
            const float v = strength * (std::exp(-away / reach - off * off) - 0.02f);
            if (v > 0) for (int c = 0; c < 3; c++) out[c * plane + (size_t)j * w + i] += v * LEAK[c];
        }
}

/** Blur, glow and leak from the bright-spot map. Does not read the packed frame. */
static Floats lightFromSpots(Floats spots, int w, int h, float glow, float leak, int seed) {
    if (spots.empty() && leak <= 0) return {};
    Floats out((size_t)3 * w * h, 0.f);
    if (!spots.empty()) {
        Floats near = spots, far = spots;
        lightBlur(near, w, h, 1);
        lightBlur(far, w, h, 6);
        static const float GLOW[3] = {1.f, 0.35f, 0.08f};
        const size_t plane = (size_t)w * h;
        for (size_t i = 0; i < plane; i++) {
            const float g = 0.7f * near[i] + 0.3f * far[i] - spots[i];
            if (g <= 1e-4f) continue;
            const float v = 0.5f * glow * 1.3f * g / (g + 0.3f);
            for (int c = 0; c < 3; c++) out[c * plane + i] = v * GLOW[c];
        }
    }
    if (leak > 0) lightLeak(out, w, h, leak, seed);
    return out;
}

/**
 * Halation and light leaks, as lightFor() in Light.kt. Empty when there is nothing to add.
 * Reads the packed frame in place.
 */
static Floats lightFor(const int32_t* src, int srcW, int frameX, int frameY, int frameW, int frameH, float glow, float leak, int seed) {
    const int cell = lightCell(frameW, frameH);
    const int w = (frameW + cell - 1) / cell, h = (frameH + cell - 1) / cell;
    Floats spots = glow <= 0 ? Floats{} : lightSpots(src, srcW, frameX, frameY, frameW, frameH, cell, w, h);
    return lightFromSpots(std::move(spots), w, h, glow, leak, seed);
}
