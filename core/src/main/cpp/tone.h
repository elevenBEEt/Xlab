// Brightness: the curve toward white and black, and local tone, as Tone.kt.
#pragma once

#include "simd.h"

static inline float fastLog2(float v) {
    int32_t i;
    memcpy(&i, &v, 4);
    float e = (float)((i >> 23) - 127);
    i = (i & 0x7fffff) | 0x3f800000;
    float m;
    memcpy(&m, &i, 4);
    return e + (m - 1) * (3.11684580f + m * (-3.32792526f + m * (2.60402449f + m * (-1.23507624f + m * (0.31940967f + m * -0.03459521f)))));
}

static inline float fastExp2(float v) {
    v = clamp(v, -120, 120);
    int32_t whole = (int32_t)(v + 128) - 128;
    float t = v - whole, m = 1 + t + t * (t - 1) * (0.30685115f + t * (0.06667901f + t * (0.01086463f + t * 0.00189782f))), scale;
    int32_t bits = (whole + 127) << 23;
    memcpy(&scale, &bits, 4);
    return m * scale;
}

static inline float stops(float v) { return fastLog2(max(v, 2.5e-4f)); }

static const float KNEE = 0.6f;

static float bendFor(float white) {
    if (white <= 1.001f) return 0;
    float low = 1e-4f, high = 1e4f;
    for (int i = 0; i < 60; i++) {
        float a = std::sqrt(low * high);
        ((1 - KNEE) * a < std::log(1 + a * (white - KNEE)) ? low : high) = a;
    }
    return low;
}

static float displayTone(float x, float white, float contrast, float bend) {
    float v = clamp(x, 0, white);
    float rolled = bend == 0 || v <= KNEE ? min(1.f, v / min(white, 1.f)) : KNEE + (1 - KNEE) * std::log(1 + bend * (v - KNEE)) / std::log(1 + bend * (white - KNEE));
    float s = rolled <= 0.0031308f ? 12.92f * rolled : 1.055f * std::pow(rolled, 1 / 2.4f) - 0.055f;
    return clamp(s + (s * s * (3 - 2 * s) - s) * contrast, 0, 1);
}

static const float KEEP = 0.7f, MIDDLE = -2.47f, BRIGHT = -0.515f;  // as in Develop.kt

struct ToneGrid {
    static const int BINS = 17;
    int cell, columns, rows;
    Floats sum, count, skin, sky, places, much, clear;
    ToneGrid(int w, int h, int cell) : cell(cell), columns(w / cell + 3), rows(h / cell + 3), sum(columns * rows * BINS), count(sum.size()) {}

    /** Whether the place at [x] and [y] is night sky, how much is to be done to it and how much light it has. */
    void mark(int x, int y, bool is, float how, float light) {
        if (sky.empty()) for (Floats* a : {&sky, &places, &much, &clear}) a->resize((size_t)columns * rows);
        const size_t i = (size_t)((y + cell / 2) / cell) * columns + (x + cell / 2) / cell;
        sky[i] += is;
        much[i] += how;
        if (is) clear[i] += stops(light);
        places[i] += 1;
    }

    size_t add(int x, int y, float s) {
        int bin = min(max((int)(s + 12.5f), 0), BINS - 1);
        size_t i = ((size_t)((y + cell / 2) / cell) * columns + (x + cell / 2) / cell) * BINS + bin;
        sum[i] += s;
        count[i] += 1;
        return i;
    }

    static Floats blur(const Floats& a, int stride, bool bins) {
        Floats out(a.size());
        for (int i = 0; i < (int)a.size(); i++) {
            float before = (bins ? i % BINS > 0 : i >= stride) ? a[i - stride] : 0;
            float after = (bins ? i % BINS < BINS - 1 : i + stride < (int)a.size()) ? a[i + stride] : 0;
            out[i] = a[i] * 0.5f + (before + after) * 0.25f;
        }
        return out;
    }

    void smooth() {
        for (Floats* a : {&sum, &count, &skin}) if (!a->empty()) {
            for (int stride : {BINS, columns * BINS}) for (int k = 0; k < 2; k++) *a = blur(*a, stride, false);
            *a = blur(*a, 1, true);
        }
        for (Floats* a : {&sky, &places, &much, &clear}) if (!a->empty()) for (int stride : {1, columns}) *a = blur(*a, stride, false);
    }

    /** As decide() in Develop.kt: by how many stops light changes, given its average brightness, how much is skin, how much of the place is sky and the light of that. */
    template <class F> void decide(F change, float usual) {
        float light = 0;
        for (size_t i = 0; i < sum.size(); i++) {
            const bool some = count[i] > 1e-6f;
            const float s = some ? sum[i] / count[i] : (float)(i % BINS) - 12;
            if (i % BINS == 0) light = paleAt(i, usual);
            count[i] += 1e-4f;
            const size_t k = i / BINS;
            const bool above = !sky.empty() && sky[k] > 0;
            sum[i] = change(k, light, s, some && !skin.empty() ? skin[i] / count[i] : 0, above ? min(1.f, 4 * sky[k] / max(places[k], 1e-6f)) * much[k] / sky[k] : 0, above ? clear[k] / max(sky[k], 1e-6f) : 0) * count[i];
        }
    }

    static float besideLamp(float s) {
        const float t = clamp((s + 0.5f) / 1.5f, 0, 1);
        return 1 - t * t * (3 - 2 * t);
    }

    /** As paleAt() in Develop.kt: how light a place is on average, without lamps and without what is far darker than [usual]. */
    float paleAt(size_t from, float usual) const {
        float light = 0, spread = 0, all = 1e-6f;
        for (size_t i = from; i < from + BINS; i++) {
            if (count[i] <= 1e-6f) continue;
            const float s = sum[i] / count[i], t = clamp(s - usual + 2, 0, 1), counts = count[i] * besideLamp(s) * t * t * (3 - 2 * t);
            light += counts * (s - usual);
            spread += counts * (s - usual) * (s - usual);
            all += counts;
        }
        light /= all;
        return usual + light - std::sqrt(max(0.f, spread / all - light * light));
    }

    /** What columns [from] until [until] of a picture row need, already blended between the grid rows above and below. */
    void row(int y, int from, int until, Work& line) const {
        float fy = y / (float)cell;
        int y0 = (int)fy;
        float ay = fy - y0;
        const size_t n = (size_t)columns * BINS, at = (size_t)y0 * n + (size_t)from * BINS;
        const float *s0 = &sum[at], *s1 = s0 + n, *c0 = &count[at], *c1 = c0 + n;
        const int many = (until - from) * BINS;
        line.resize((size_t)2 * many);
        float* __restrict o = line.data();
        for (int i = 0; i < many; i++) {
            o[2 * i] = s0[i] + (s1[i] - s0[i]) * ay;
            o[2 * i + 1] = c0[i] + (c1[i] - c0[i]) * ay;
        }
    }

    /** By how many stops [n] pixels of level [s] change that lie in the same grid column: the weighted sum and the weight. */
    static inline void change(const float* line, int n, const float* s, const float* along, float* __restrict sum, float* __restrict count) {
        typedef float V4 __attribute__((vector_size(16)));
        typedef float V2 __attribute__((vector_size(8)));
        for (int x = 0; x < n; x++) {
            const float fz = clamp(s[x] + 12, 0, BINS - 1.001f);
            const int z = (int)fz;
            V4 p, q;
            memcpy(&p, line + 2 * z, sizeof p);
            memcpy(&q, line + 2 * (z + BINS), sizeof q);
            p += (q - p) * along[x];
            V2 pair[2];
            memcpy(pair, &p, sizeof p);
            pair[0] += (pair[1] - pair[0]) * (fz - z);
            sum[x] = pair[0][0];
            count[x] = pair[0][1];
        }
    }
};

static inline float smoothStep(float from, float to, float x) {
    float t = clamp((x - from) / (to - from), 0, 1);
    return t * t * (3 - 2 * t);
}
