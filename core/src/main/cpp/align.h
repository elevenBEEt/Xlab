// How far two frames are apart, as Align.kt.
#pragma once

#include "simd.h"

// Brightness per 2x2 block as whole numbers up to 4095, so sixteen rows of differences fit in 16 bits
struct Gray {
    int w = 0, h = 0;
    std::vector<uint16_t, Reuse<uint16_t>> d;
    Gray() = default;
    Gray(int w, int h) : w(w), h(h), d((size_t)w * h) {}
};

struct Motion {
    int columns, rows;
    std::vector<int> x, y;
    Motion(int c, int r) : columns(c), rows(r), x(c * r), y(c * r) {}
};

/** A picture at full, half, quarter and eighth size. The full one is kept elsewhere. */
struct Pyramid {
    const Gray* full = nullptr;
    std::vector<Gray> less;
    int size() const { return 1 + (int)less.size(); }
    const Gray& operator[](int level) const { return level == 0 ? *full : less[level - 1]; }
};

static void halveRows(const Gray& g, Gray& n, int from, int until) {
    for (int y = from; y < until; y++) {
        const uint16_t* a = &g.d[(size_t)2 * y * g.w];
        const uint16_t* b = a + g.w;
        uint16_t* o = &n.d[(size_t)y * n.w];
        for (int x = 0; x < n.w; x++) o[x] = (uint16_t)((a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1] + 2) >> 2);
    }
}

/** Whether a level this big gets another one below it. */
static bool goesOn(int levels, const Gray& last) { return levels < 4 && min(last.w, last.h) >= 48; }

/** Adds the smaller levels to a pyramid that has its full size and perhaps its half. */
static void complete(Pyramid& p) {
    while (goesOn(p.size(), p[p.size() - 1])) {
        const Gray& g = p[p.size() - 1];
        Gray n(g.w / 2, g.h / 2);
        parallel(n.h, 32, [&](int from, int until) { halveRows(g, n, from, until); });
        p.less.push_back(std::move(n));
    }
}

static const float NONE = 3.4e38f;

/** Sum of absolute differences of [n] neighboring blocks, eight at a time where the processor can. */
static inline uint32_t sadRow(const uint16_t* a, const uint16_t* b, int n) {
    uint32_t sum = 0;
    int x = 0;
#ifdef __aarch64__
    uint32x4_t acc = vdupq_n_u32(0);
    for (; x + 8 <= n; x += 8) acc = vaddq_u32(acc, vpaddlq_u16(vabdq_u16(vld1q_u16(a + x), vld1q_u16(b + x))));
    sum = vaddvq_u32(acc);
#elif defined(__SSE2__)
    __m128i acc = _mm_setzero_si128();
    for (; x + 8 <= n; x += 8) {
        const __m128i va = _mm_loadu_si128((const __m128i*)(a + x)), vb = _mm_loadu_si128((const __m128i*)(b + x));
        const __m128i d = _mm_or_si128(_mm_subs_epu16(va, vb), _mm_subs_epu16(vb, va));
        acc = _mm_add_epi32(acc, _mm_unpacklo_epi16(d, _mm_setzero_si128()));
        acc = _mm_add_epi32(acc, _mm_unpackhi_epi16(d, _mm_setzero_si128()));
    }
    alignas(16) uint32_t parts[4];
    _mm_store_si128((__m128i*)parts, acc);
    sum = parts[0] + parts[1] + parts[2] + parts[3];
#endif
    for (; x < n; x++) sum += (uint32_t)std::abs(a[x] - b[x]);
    return sum;
}

/** Sum of differences over a 16x16 tile, or anything above [stop] once it is past that. */
static inline uint32_t tileDifference(const uint16_t* a, int aw, const uint16_t* b, int bw, uint32_t stop) {
#ifdef __aarch64__
    uint16x8_t l = vdupq_n_u16(0), r = l;
    uint32_t sum = 0;
    for (int y = 0; y < 16; y += 4) {
        for (int k = 0; k < 4; k++, a += aw, b += bw) {
            l = vabaq_u16(l, vld1q_u16(a), vld1q_u16(b));
            r = vabaq_u16(r, vld1q_u16(a + 8), vld1q_u16(b + 8));
        }
        sum = vaddlvq_u16(l) + vaddlvq_u16(r);
        if (sum > stop) break;
    }
    return sum;
#else
    uint32_t sum = 0;
    for (int y = 0; y < 16 && sum <= stop; y++, a += aw, b += bw) sum += sadRow(a, b, 16);
    return sum;
#endif
}

static float difference(const Gray& ref, const Gray& alt, int x0, int y0, int x1, int y1, int dx, int dy, int step, float limit) {
    int left = max(x0, -dx), right = min(x1, alt.w - dx), top = max(y0, -dy), bottom = min(y1, alt.h - dy);
    if (right <= left || bottom <= top || (int64_t)(right - left) * (bottom - top) * 2 < (int64_t)(x1 - x0) * (y1 - y0)) return NONE;
    float count = (float)((right - left + step - 1) / step) * (float)((bottom - top + step - 1) / step);
    float stop = limit >= NONE ? NONE : limit * count;
    if (step == 1 && right - left == 16 && bottom - top == 16) {
        const uint32_t most = (uint32_t)min(stop, 4e9f), sum = tileDifference(&ref.d[(size_t)top * ref.w + left], ref.w, &alt.d[(size_t)(top + dy) * alt.w + left + dx], alt.w, most);
        return sum > most ? NONE : sum / count;
    }
    float sum = 0;
    for (int y = top; y < bottom; y += step) {
        const uint16_t* a = &ref.d[(size_t)y * ref.w];
        const uint16_t* b = &alt.d[(size_t)(y + dy) * alt.w] + dx;
        uint32_t line = 0;
        if (step == 1) line = sadRow(a + left, b + left, right - left);
        else for (int x = left; x < right; x += step) line += (uint32_t)std::abs(a[x] - b[x]);
        sum += line;
        if (sum > stop) return NONE;
    }
    return sum / count;
}

static Motion align(const Pyramid& ref, const Pyramid& alt) {
    const int tile = 16, search = 3, last = ref.size() - 1;
    int gx = 0, gy = 0;
    for (int level = last; level >= 0; level--) {
        const Gray& r = ref[level];
        int reach = level == last ? min(16, min(r.w, r.h) / 4) : 2;
        gx *= 2;
        gy *= 2;
        int step = level == 0 ? 4 : level == 1 ? 2 : 1, mx = r.w / 8, my = r.h / 8, side = 2 * reach + 1;
        Floats cost(side * side);
        parallel(side, 1, [&](int from, int until) {
            for (int j = from; j < until; j++) {
                float best = NONE;
                for (int i = 0; i < side; i++) {
                    float d = difference(r, alt[level], mx, my, r.w - mx, r.h - my, gx + i - reach, gy + j - reach, step, best);
                    cost[j * side + i] = d;
                    best = min(best, d);
                }
            }
        });
        int at = (int)(std::min_element(cost.begin(), cost.end()) - cost.begin());
        gx += at % side - reach;
        gy += at / side - reach;
    }
    int start = min(2, last);
    Motion coarse(1, 1);
    for (int level = start; level >= 0; level--) {
        const Gray& r = ref[level];
        const Gray& a = alt[level];
        Motion field((r.w + tile - 1) / tile, (r.h + tile - 1) / tile);
        int wholeX = gx >> level, wholeY = gy >> level;
        parallel(field.rows, 2, [&](int from, int until) {
            for (int ty = from; ty < until; ty++) for (int tx = 0; tx < field.columns; tx++) {
                int x0 = min(tx * tile, max(0, r.w - tile)), y0 = min(ty * tile, max(0, r.h - tile));
                int x1 = min(x0 + tile, r.w), y1 = min(y0 + tile, r.h);
                int bx = wholeX, by = wholeY;
                float best = difference(r, a, x0, y0, x1, y1, bx, by, 1, NONE);
                auto consider = [&](int dx, int dy) {
                    float d = difference(r, a, x0, y0, x1, y1, dx, dy, 1, best * 0.97f);
                    if (d < best * 0.97f) {
                        best = d;
                        bx = dx;
                        by = dy;
                    }
                };
                if (level != start) {
                    int p = min(ty / 2, coarse.rows - 1) * coarse.columns + min(tx / 2, coarse.columns - 1);
                    consider(coarse.x[p] * 2, coarse.y[p] * 2);
                }
                int cx = bx, cy = by, reach = level == start ? search + 1 : 2;
                for (int dy = cy - reach; dy <= cy + reach; dy++) for (int dx = cx - reach; dx <= cx + reach; dx++)
                    if (dx != cx || dy != cy) consider(dx, dy);
                field.x[ty * field.columns + tx] = bx;
                field.y[ty * field.columns + tx] = by;
            }
        });
        coarse = std::move(field);
    }
    return coarse;
}
