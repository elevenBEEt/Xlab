// Noise reduction in the sensor frame, as DenoiseDevelop.kt.
#pragma once

#include "simd.h"

#ifdef __aarch64__
// The phone's processor can add up eight half-precision numbers at once, which takes half the work of four full ones
#define HALF __attribute__((target("arch=armv8.2-a+fp16")))
typedef __fp16 Half;
static bool hasHalf() {
    static const bool yes = getauxval(AT_HWCAP) & (1 << 10);  // HWCAP_ASIMDHP
    return yes;
}
#endif

/**
 * Averages every pixel with the ones around it that look the same within the expected noise. Works on scaled-up copies
 * with a border that never looks the same, and adds up differences to the pixel, so half precision loses nothing visible.
 */
class Averager {
    static const int PAD = 16;
    static constexpr float SCALE = 64, OUTSIDE = 3e4f, MOST = 1e4f;
    const int w, n, stride, last;
    bool half = false;
    std::vector<uint32_t, Reuse<uint32_t>> store;

    template <class T>
    T* row(int plane, int y) { return (T*)store.data() + ((size_t)plane * n + y % n) * stride + PAD; }

    // T is the number type and V sixteen bytes of them. COLOR compares all three planes and averages the last two;
    // otherwise plane 0 is compared and plane 1 averaged.
    template <class T, class V, bool COLOR, int RADIUS>
    __attribute__((always_inline)) inline void run(int y, const T* limit, T* const* change) {
        const int lanes = sizeof(V) / sizeof(T), y0 = max(0, y - RADIUS), rows = min(last, y + RADIUS) - y0 + 1;
        auto load = [](const T* p) __attribute__((always_inline)) { V v; memcpy(&v, p, sizeof(V)); return v; };
        const T *a = row<T>(0, y), *b = row<T>(1, y), *c = COLOR ? row<T>(2, y) : nullptr;
        const V zero = V{}, one = zero + (T)1;
        const T *as[2 * RADIUS + 1], *bs[2 * RADIUS + 1], *cs[2 * RADIUS + 1];
        for (int j = 0; j < rows; j++) {
            as[j] = row<T>(0, y0 + j);
            bs[j] = row<T>(1, y0 + j);
            cs[j] = COLOR ? row<T>(2, y0 + j) : nullptr;
        }
        for (int x = 0; x < w; x += lanes) {
            const V ha = load(a + x), hb = load(b + x), hc = COLOR ? load(c + x) : zero, most = load(limit + x);
            V count = zero, sb = zero, sc = zero;
            for (int j = 0; j < rows; j++) {
                const T *pa = as[j] + x, *pb = bs[j] + x, *pc = COLOR ? cs[j] + x : nullptr;
#pragma clang loop unroll(full)
                for (int i = -RADIUS; i <= RADIUS; i++) {
                    V da = load(pa + i) - ha, db = load(pb + i) - hb, dc = zero, d = da * da;
                    if (COLOR) {
                        dc = load(pc + i) - hc;
                        d += db * db + dc * dc;
                    }
                    V t = one - d * most;
                    t = t > zero ? t : zero;
                    count += t;
                    sb += db * t;
                    if (COLOR) sc += dc * t;
                }
            }
            sb /= count;
            memcpy(change[0] + x, &sb, sizeof(V));
            if (COLOR) {
                sc /= count;
                memcpy(change[1] + x, &sc, sizeof(V));
            }
        }
    }

    typedef float V4 __attribute__((vector_size(16)));
    Work lines;

    template <class T, class V, bool COLOR, int RADIUS>
    __attribute__((always_inline)) inline void whole(int y, const float* limit, float* const* change) {
        T* work = (T*)lines.data();
        T* parts[] = {work + stride, work + 2 * stride};
        for (int x = 0; x < w; x++) work[x] = (T)min(limit[x] * (1 / (SCALE * SCALE)), sizeof(T) == 2 ? MOST : 1e20f);
        run<T, V, COLOR, RADIUS>(y, work, parts);
        for (int k = 0; k < (COLOR ? 2 : 1); k++) for (int x = 0; x < w; x++) change[k][x] = (float)parts[k][x] * (1 / SCALE);
    }

    template <class T>
    __attribute__((always_inline)) inline void fillAs(int plane, int y, const float* from) {
        T* o = row<T>(plane, y);
        const T outside = plane == 0 ? (T)OUTSIDE : (T)0;
        for (int x = 0; x < PAD; x++) o[x - PAD] = o[w + x] = outside;
        for (int x = 0; x < w; x++) o[x] = (T)(from[x] * SCALE);
    }

#ifdef __aarch64__
    typedef Half V8 __attribute__((vector_size(16)));
    HALF void fillHalf(int plane, int y, const float* from) { fillAs<Half>(plane, y, from); }
    HALF void lumaHalf(int y, const float* limit, float* const* change) { whole<Half, V8, false, 3>(y, limit, change); }
    HALF void colorHalf(int y, const float* limit, float* const* change) { whole<Half, V8, true, 4>(y, limit, change); }
#endif

public:
    /** Remembers the [n] rows filled last, of a picture that ends at row [last]. [exact] for tiny differences. */
    Averager(int w, int n, int planes, int last, bool exact = false) : w(w), n(n), stride(w + 2 * PAD), last(last), lines((size_t)3 * (w + 2 * PAD)) {
#ifdef __aarch64__
        half = !exact && hasHalf();
#endif
        store.resize(((size_t)planes * n * stride) / (half ? 2 : 1) + 1);
    }

    /** Hands over a row of a plane. Rows must be filled before they are averaged. */
    void fill(int plane, int y, const float* from) {
#ifdef __aarch64__
        if (half) return fillHalf(plane, y, from);
#endif
        fillAs<float>(plane, y, from);
    }

    void luma(int y, const float* limit, float* const* change) {
#ifdef __aarch64__
        if (half) return lumaHalf(y, limit, change);
#endif
        whole<float, V4, false, 3>(y, limit, change);
    }

    void color(int y, const float* limit, float* const* change) {
#ifdef __aarch64__
        if (half) return colorHalf(y, limit, change);
#endif
        whole<float, V4, true, 4>(y, limit, change);
    }
};
