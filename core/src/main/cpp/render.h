// The look and what lies over it, as RenderPhoto.kt.
#pragma once

#include "simd.h"

static const float GRAIN = 0.42f;  // as in RenderPhoto.kt

static inline float hashed(int32_t x, int32_t y, int32_t seed) {
    uint32_t h = (uint32_t)x * 374761393u + (uint32_t)y * 668265263u + (uint32_t)seed * 1274126177u;
    h = (h ^ (h >> 13)) * 1274126177u;
    return (float)(int32_t)((h ^ (h >> 16)) & 0xffff) * (1 / 65535.f) - 0.5f;
}

static inline float grainAt(int x, int y, float each, int seed) {
    float fx = (0.8f * x + 0.6f * y) * each, fy = (0.8f * y - 0.6f * x) * each;
    float wx = std::floor(fx), wy = std::floor(fy), ax = fx - wx, ay = fy - wy;
    int x0 = (int)wx, y0 = (int)wy;
    ax *= ax * (3 - 2 * ax);
    ay *= ay * (3 - 2 * ay);
    float t = hashed(x0, y0, seed) * (1 - ax) + hashed(x0 + 1, y0, seed) * ax;
    float b = hashed(x0, y0 + 1, seed) * (1 - ax) + hashed(x0 + 1, y0 + 1, seed) * ax;
    return t * (1 - ay) + b * ay;
}

/** Applies a look, one row after another. Every step does a whole row, so the processor can do several pixels at once. */
struct Render {
    const int32_t* src;
    int srcW, srcH, tableSize, frameX, frameY, frameW, frameH;
    float amount, cell, vignette, grain, rough;
    int seed;
    const float* table;  // must have one number to spare at its end
    bool same;           // the untouched original has nothing to look up
    // light that falls on the film besides the picture, see Light.kt: all of red, then green, then blue
    const float* extra = nullptr;
    int lightW = 0, lightH = 0, lightCell = 1;
    int border = 0, borderLevel = 0;

    int outW() const { return frameW + 2 * border; }
    int outH() const { return frameH + 2 * border; }

    static bool isPlain(const float* table, int size) {
        for (int i = 0; i < 24; i++) if (size != 2 || table[i] != (float)(i / 3 >> i % 3 & 1)) return false;
        return true;
    }

    /** Working memory of one thread. */
    struct Lines {
        Work light[3], detail, x, y, z, noise;
        std::vector<int32_t> at;
        int have = -2;
        Work wide[2];  // two rows of the light map, as wide as the picture
        int shown[2] = {-1, -1};
        bool lit[2] = {};
        explicit Lines(const Render& r) : detail(r.frameW, 0.f), x(r.frameW), y(r.frameW), z(r.frameW), noise(r.frameW), at(r.frameW) {
            for (Work& l : light) l.resize(r.srcW + 2);
        }
    };

    void light(Work& a, int y) const {
        const int32_t* p = src + (size_t)min(max(y, 0), srcH - 1) * srcW;
        float* __restrict o = a.data() + 1;
        for (int x = 0; x < srcW; x++) o[x] = 0.2126f * (p[x] >> 20 & 1023) + 0.7152f * (p[x] >> 10 & 1023) + 0.0722f * (p[x] & 1023);
        o[-1] = o[0];
        o[srcW] = o[srcW - 1];
    }

    /** Row [y] of the light map for every pixel across. False when it is dark. */
    bool widen(int y, float* __restrict o) const {
        const size_t plane = (size_t)lightW * lightH;
        float most = 0;
        for (int c = 0; c < 3; c++) for (int i = 0; i < lightW; i++) most = max(most, extra[c * plane + (size_t)y * lightW + i]);
        if (most <= 0) return false;
        const float each = 1.f / lightCell;
        for (int c = 0; c < 3; c++) {
            const float* p = extra + c * plane + (size_t)y * lightW;
            float* __restrict to = o + (size_t)c * frameW;
            for (int x = 0; x < frameW; x++) {
                const float f = clamp((x + 0.5f) * each - 0.5f, 0, lightW - 1.f);
                const int i = (int)f, j = min(i + 1, lightW - 1);
                to[x] = p[i] + (p[j] - p[i]) * (f - i);
            }
        }
        return true;
    }

    void shine(int row, Lines& l, float* R, float* G, float* B) const {
        const float f = clamp((row + 0.5f) / lightCell - 0.5f, 0, lightH - 1.f), part = f - (int)f;
        const int up = (int)f, need[2] = {up, min(up + 1, lightH - 1)};
        if (l.shown[1] == need[0]) {
            std::swap(l.wide[0], l.wide[1]);
            std::swap(l.shown[0], l.shown[1]);
            std::swap(l.lit[0], l.lit[1]);
        }
        for (int k = 0; k < 2; k++) if (l.shown[k] != need[k]) {
            l.wide[k].resize((size_t)3 * frameW);
            l.lit[k] = widen(need[k], l.wide[k].data());
            if (!l.lit[k]) std::fill(l.wide[k].begin(), l.wide[k].end(), 0.f);
            l.shown[k] = need[k];
        }
        if (!l.lit[0] && !l.lit[1]) return;
        float* to[3] = {R, G, B};
        for (int c = 0; c < 3; c++) {
            const float *a = &l.wide[0][(size_t)c * frameW], *b = &l.wide[1][(size_t)c * frameW];
            float* __restrict o = to[c];
            for (int x = 0; x < frameW; x++) {
                const float more = a[x] + (b[x] - a[x]) * part, v = max(o[x], 0.f);
                // squares are close enough to linear light
                o[x] = more > 0 ? std::sqrt(v * v + more) : o[x];
            }
        }
    }

    /** As row(), with the border around it. */
    void framed(int y, Lines& l, float* R, float* G, float* B) const {
        if (border == 0) return row(y, l, R, G, B);
        const bool inside = y >= border && y < border + frameH;
        if (inside) row(y - border, l, R + border, G + border, B + border);
        for (float* c : {R, G, B}) {
            std::fill(c, c + (inside ? border : outW()), (float)borderLevel);
            if (inside) std::fill(c + border + frameW, c + outW(), (float)borderLevel);
        }
    }

    /** One row as red, green and blue from 0 to 255, not rounded and not yet limited. */
    void row(int row, Lines& l, float* __restrict R, float* __restrict G, float* __restrict B) const {
        const int sy = row + frameY, n = frameW;
        const int32_t* mid = src + (size_t)sy * srcW + frameX;
        for (int x = 0; x < n; x++) {
            R[x] = (float)(mid[x] >> 20 & 1023) * (1 / 1023.f);
            G[x] = (float)(mid[x] >> 10 & 1023) * (1 / 1023.f);
            B[x] = (float)(mid[x] & 1023) * (1 / 1023.f);
        }
        if (amount > 0) {
            if (l.have == sy - 1) {
                std::swap(l.light[0], l.light[1]);
                std::swap(l.light[1], l.light[2]);
                light(l.light[2], sy + 1);
            } else for (int k = 0; k < 3; k++) light(l.light[k], sy - 1 + k);
            l.have = sy;
            const float *a = &l.light[0][frameX + 1], *b = &l.light[1][frameX + 1], *d = &l.light[2][frameX + 1], strength = amount / 1023;
            for (int x = 0; x < n; x++) {
                const float around = (a[x] + d[x] + b[x - 1] + b[x + 1]) * 2 + a[x - 1] + a[x + 1] + d[x - 1] + d[x + 1];
                const float more = clamp((b[x] - around * (1 / 12.f)) * strength, -0.06f, 0.06f);
                R[x] += more;
                G[x] += more;
                B[x] += more;
            }
        }
        if (extra) shine(row, l, R, G, B);
        if (!same) lookUp(n, l, R, G, B);
        if (vignette > 0) {
            const float halfW = frameW / 2.f, halfH = frameH / 2.f, dy = (row + 0.5f - halfH) / halfH, each = 1 / halfW, most = 0.55f * vignette / 4;
            for (int x = 0; x < n; x++) {
                const float dx = (x + 0.5f - halfW) * each, q = dx * dx + dy * dy, k = 1 - most * q * q;
                R[x] *= k;
                G[x] *= k;
                B[x] *= k;
            }
        }
        float* __restrict add = l.noise.data();
        for (int x = 0; x < n; x++) add[x] = hashed(x + frameX, sy, seed);
        if (grain > 0) {
            const float strength = GRAIN * grain * 255, each = 1 / cell;
            for (int x = 0; x < n; x++) {
                const float v = 0.2126f * R[x] + 0.7152f * G[x] + 0.0722f * B[x];
                float speck = grainAt(x, row, each, seed + 1);
                if (rough != 0) speck = speck * (1 - 0.5f * rough) + 0.9f * rough * grainAt(x, row, each / 2.7f, seed + 7);
                add[x] += speck * strength * std::sqrt(max(0.f, 4 * v * (1 - v)));
            }
        }
        for (int x = 0; x < n; x++) {
            R[x] = R[x] * 255 + add[x];
            G[x] = G[x] * 255 + add[x];
            B[x] = B[x] * 255 + add[x];
        }
    }

    /** As CubeLut.sample(). */
    void lookUp(int n, Lines& l, float* __restrict R, float* __restrict G, float* __restrict B) const {
        typedef float V4 __attribute__((vector_size(16)));
        const int top = tableSize - 1, dy = tableSize * 3, dz = tableSize * dy;
        float *__restrict fx = l.x.data(), *__restrict fy = l.y.data(), *__restrict fz = l.z.data();
        int32_t* __restrict at = l.at.data();
        for (int x = 0; x < n; x++) {
            const float r = clamp(R[x], 0, 1) * top, g = clamp(G[x], 0, 1) * top, b = clamp(B[x], 0, 1) * top;
            const int i = min((int)r, top - 1), j = min((int)g, top - 1), k = min((int)b, top - 1);
            fx[x] = r - i;
            fy[x] = g - j;
            fz[x] = b - k;
            at[x] = k * dz + j * dy + i * 3;
        }
        auto load = [](const float* p) __attribute__((always_inline)) { V4 v; memcpy(&v, p, sizeof v); return v; };
        for (int x = 0; x < n; x++) {
            const float* p = table + at[x];
            V4 a = load(p), b = load(p + dy), c = load(p + dz), d = load(p + dz + dy);
            a += (load(p + 3) - a) * fx[x];
            b += (load(p + dy + 3) - b) * fx[x];
            c += (load(p + dz + 3) - c) * fx[x];
            d += (load(p + dz + dy + 3) - d) * fx[x];
            a += (b - a) * fy[x];
            c += (d - c) * fy[x];
            a += (c - a) * fz[x];
            R[x] = a[0];
            G[x] = a[1];
            B[x] = a[2];
        }
    }
};
