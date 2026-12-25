// The heavy image math. It does the same as the Kotlin in Merge.kt, Align.kt, Develop.kt and
// RenderPhoto.kt, which stays as the readable reference that NativeTest compares this with.
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <exception>
#include <mutex>
#include <new>
#include <stdexcept>
#include <thread>
#include <unordered_map>
#include <vector>

#ifdef __aarch64__
#include <arm_neon.h>
#include <sys/auxv.h>
#endif

using std::max;
using std::min;
using Floats = std::vector<float>;

/**
 * Working memory that is handed on instead of given back. Asking Android for the same megabytes again for every strip of a
 * photo costs time and heat, because it clears each page first. Everything is given back when the photo is done.
 */
class Pool {
    std::mutex guard;
    std::unordered_map<size_t, std::vector<void*>> idle;
    int users = 0;

public:
    void* take(size_t bytes) {
        {
            std::lock_guard<std::mutex> hold(guard);
            auto& list = idle[bytes];
            if (!list.empty()) {
                void* p = list.back();
                list.pop_back();
                return p;
            }
        }
        return ::operator new(bytes);
    }
    void give(void* p, size_t bytes) noexcept {
        std::lock_guard<std::mutex> hold(guard);
        if (users > 0) try {
            idle[bytes].push_back(p);
            return;
        } catch (...) {
        }
        ::operator delete(p);
    }
    void enter() {
        std::lock_guard<std::mutex> hold(guard);
        users++;
    }
    void leave() {
        std::lock_guard<std::mutex> hold(guard);
        if (--users > 0) return;
        for (auto& list : idle) for (void* p : list.second) ::operator delete(p);
        idle.clear();
    }
};
static Pool pool;
struct PoolUser {
    PoolUser() { pool.enter(); }
    ~PoolUser() { pool.leave(); }
};

/** Memory from the pool. New elements are NOT zero: whoever makes a Work fills all of it. */
template <class T>
struct Reuse {
    typedef T value_type;
    Reuse() = default;
    template <class U> Reuse(const Reuse<U>&) {}
    T* allocate(size_t n) { return (T*)pool.take(n * sizeof(T)); }
    void deallocate(T* p, size_t n) { pool.give(p, n * sizeof(T)); }
    template <class U> void construct(U* p) { ::new ((void*)p) U; }
    template <class U, class... A> void construct(U* p, A&&... a) { ::new ((void*)p) U(std::forward<A>(a)...); }
    template <class U> bool operator==(const Reuse<U>&) const { return true; }
    template <class U> bool operator!=(const Reuse<U>&) const { return false; }
};
using Work = std::vector<float, Reuse<float>>;

template <class F>
static void parallel(int total, int step, F work) {
    std::atomic<int> next{0};
    std::exception_ptr failure;
    std::mutex guard;
    auto body = [&] {
        try {
            for (;;) {
                int from = next.fetch_add(step);
                if (from >= total) break;
                work(from, min(from + step, total));
            }
        } catch (...) {
            std::lock_guard<std::mutex> hold(guard);
            failure = std::current_exception();
            next = total;
        }
    };
    int count = min(max((int)std::thread::hardware_concurrency(), 1), 8);
    std::vector<std::thread> helpers;
    for (int i = 1; i < count; i++) helpers.emplace_back(body);
    body();
    for (auto& t : helpers) t.join();
    if (failure) std::rethrow_exception(failure);
}

static inline float clamp(float v, float lo, float hi) { return min(max(v, lo), hi); }

// ---------------------------------------------------------------- alignment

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

static std::vector<Gray> pyramid(Gray base) {
    std::vector<Gray> out;
    out.push_back(std::move(base));
    while (out.size() < 4 && min(out.back().w, out.back().h) >= 48) {
        const Gray& g = out.back();
        Gray n(g.w / 2, g.h / 2);
        parallel(n.h, 32, [&](int from, int until) {
            for (int y = from; y < until; y++) {
                const uint16_t* a = &g.d[(size_t)2 * y * g.w];
                const uint16_t* b = a + g.w;
                uint16_t* o = &n.d[(size_t)y * n.w];
                for (int x = 0; x < n.w; x++) o[x] = (uint16_t)((a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1] + 2) >> 2);
            }
        });
        out.push_back(std::move(n));
    }
    return out;
}

static const float NONE = 3.4e38f;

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
    for (int y = 0; y < 16 && sum <= stop; y++, a += aw, b += bw) for (int x = 0; x < 16; x++) sum += (uint32_t)std::abs(a[x] - b[x]);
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
        if (step == 1) for (int x = left; x < right; x++) line += (uint32_t)std::abs(a[x] - b[x]);
        else for (int x = left; x < right; x += step) line += (uint32_t)std::abs(a[x] - b[x]);
        sum += line;
        if (sum > stop) return NONE;
    }
    return sum / count;
}

static Motion align(const std::vector<Gray>& ref, const std::vector<Gray>& alt) {
    const int tile = 16, search = 3, last = (int)ref.size() - 1;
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

// ---------------------------------------------------------------- merge

struct Frame {
    const uint8_t* data;
    int stride;
    float ratio = 1, noiseS = 0, noiseO = 0;  // as FrameLight in Merge.kt
};

static const float SHADE = 0.002f, SLACK = 0.1f;  // as in Merge.kt

struct Merge {
    int width, height;
    float black[4], white, noiseS, noiseO;
    float *sum, *weight;
    std::vector<uint16_t, Reuse<uint16_t>> raw;
    bool bracketed = false;

    // Camera memory is slow to read, so each frame is copied once, in order
    void load(const Frame& f) {
        parallel(height, 32, [&](int from, int until) {
            for (int y = from; y < until; y++) memcpy(&raw[(size_t)y * width], f.data + (size_t)y * f.stride, (size_t)width * 2);
        });
        removeStuckPixels(bracketed ? f.noiseS : noiseS, bracketed ? f.noiseO : noiseO);
    }

    // As in Merge.kt: single pixels far brighter than everything around them are the sensor's fault
    void removeStuckPixels(const float noiseS, const float noiseO) {
        const float range = white - (black[0] + black[1] + black[2] + black[3]) / 4, floor = 6 * std::sqrt(noiseO) * range;
        std::vector<std::pair<size_t, uint16_t>> found;
        std::mutex guard;
        parallel(height, 32, [&](int from, int until) {
            std::vector<uint16_t> odd(width);
            std::vector<std::pair<size_t, uint16_t>> mine;
            for (int y = max(from, 2); y < min(until, height - 2); y++) {
                const uint16_t* a = &raw[(size_t)y * width];
                // a quick test for the whole row first; almost nothing passes it
                uint16_t* __restrict o = odd.data();
                uint16_t any = 0;
                const float b0 = black[(y & 1) * 2], b1 = black[(y & 1) * 2 + 1];
                const int low = (int)min(b0, b1), extra = (int)floor, start = low + extra, shift = low - 2 * (int)std::ceil(max(b0, b1)) + extra;
                for (int x = 2; x < width - 2; x++) {
                    int v = a[x], sides = max(a[x - 2], a[x + 2]);
                    o[x] = (v > 2 * sides + shift) & (v > start);
                    any |= o[x];
                }
                if (!any) continue;
                for (int x = 2; x < width - 2; x++) {
                    if (!o[x]) continue;
                    auto at = [&](int i, int j) { return raw[(size_t)j * width + i] - black[(j & 1) * 2 + (i & 1)]; };
                    float v = at(x, y), top = max(max(at(x - 2, y), at(x + 2, y)), 0.f);
                    if (v <= 2 * top + floor) continue;
                    for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) if (i || j) top = max(top, max(at(x + i, y + j), at(x + 2 * i, y + 2 * j)));
                    if (v <= 2 * top + 6 * std::sqrt(noiseS * range * top + noiseO * range * range)) continue;
                    mine.emplace_back((size_t)y * width + x, (uint16_t)((a[x - 2] + a[x + 2] + a[x - 2 * width] + a[x + 2 * width] + 2) / 4));
                }
            }
            std::lock_guard<std::mutex> hold(guard);
            found.insert(found.end(), mine.begin(), mine.end());
        });
        // changed only now, so the threads above never read a pixel while it changes
        for (auto& p : found) raw[p.first] = p.second;
    }

    /** How many bits to drop so that four pixels together stay below 4096. */
    int spare() const {
        int s = 0;
        while (4 * white / (1 << s) > 4095) s++;
        return s;
    }

    Gray gray() const {
        Gray out(width / 2, height / 2);
        const int drop = spare();
        parallel(out.h, 32, [&](int from, int until) {
            for (int y = from; y < until; y++) {
                const uint16_t* a = &raw[(size_t)2 * y * width];
                const uint16_t* b = a + width;
                uint16_t* o = &out.d[(size_t)y * out.w];
                for (int x = 0; x < out.w; x++) o[x] = (uint16_t)min((a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1]) >> drop, 4095);
            }
        });
        return out;
    }

    /** Average of 3x3 blocks, from 0 for black to 1 for white. */
    Work blur(const Gray& g) const {
        Work out(g.d.size());
        const int w = g.w;
        const float mean = (black[0] + black[1] + black[2] + black[3]) / 4, scale = (float)(1 << spare()) / (white - mean) / 36, zero = mean / (white - mean);
        parallel(g.h, 32, [&](int from, int until) {
            std::vector<uint16_t> s(w);
            for (int y = from; y < until; y++) {
                const uint16_t *a = &g.d[(size_t)max(y - 1, 0) * w], *b = &g.d[(size_t)y * w], *c = &g.d[(size_t)min(y + 1, g.h - 1) * w];
                for (int x = 0; x < w; x++) s[x] = (uint16_t)(a[x] + b[x] + c[x]);
                float* o = &out[(size_t)y * w];
                for (int x = 1; x < w - 1; x++) o[x] = (float)(uint16_t)(s[x - 1] + s[x] + s[x + 1]) * scale - zero;
                o[0] = (float)(2 * s[0] + s[1]) * scale - zero;
                o[w - 1] = (float)(2 * s[w - 1] + s[w - 2]) * scale - zero;
            }
        });
        return out;
    }

    /** Lowest value within two blocks, then the average within two: a frame takes over for a whole area, not for single pixels. */
    static void spread(Work& a, int w, int h) {
        Work t(a.size());
        auto pass = [&](const Work& in, Work& out, bool across, bool lowest) {
            parallel(h, 32, [&](int from, int until) {
                Work edge(w + 4);
                for (int y = from; y < until; y++) {
                    const float* p[5];
                    float* o = &out[(size_t)y * w];
                    if (across) {
                        memcpy(&edge[2], &in[(size_t)y * w], w * sizeof(float));
                        edge[0] = edge[1] = edge[2];
                        edge[w + 2] = edge[w + 3] = edge[w + 1];
                        for (int k = 0; k < 5; k++) p[k] = &edge[k];
                    } else for (int k = 0; k < 5; k++) p[k] = &in[(size_t)min(max(y + k - 2, 0), h - 1) * w];
                    if (lowest) for (int x = 0; x < w; x++) o[x] = min(min(min(p[0][x], p[1][x]), min(p[2][x], p[3][x])), p[4][x]);
                    else for (int x = 0; x < w; x++) o[x] = (p[0][x] + p[1][x] + p[2][x] + p[3][x] + p[4][x]) * 0.2f;
                }
            });
        };
        pass(a, t, true, true);
        pass(t, a, false, true);
        pass(a, t, true, false);
        pass(t, a, false, false);
    }

    /** As matched() in Merge.kt: shows a frame [times] as bright, for comparing positions only. */
    Gray matched(Gray g, float times) const {
        if (!bracketed) return g;
        const float k = (float)(1 << spare()), black4 = (black[0] + black[1] + black[2] + black[3]) / k, f = times * 4095 / (4 * white / k - black4);
        parallel(g.h, 32, [&](int from, int until) {
            for (int y = from; y < until; y++) {
                uint16_t* p = &g.d[(size_t)y * g.w];
                for (int x = 0; x < g.w; x++) p[x] = (uint16_t)(int)min(max((p[x] - black4) * f, 0.f) + 0.5f, 4095.f);
            }
        });
        return g;
    }

    /** As measuredRatio() in Merge.kt. */
    float measuredRatio(const Gray& ref, const Gray& alt, const Motion& m, float claimed) const {
        const float k = (float)(1 << spare()), black4 = (black[0] + black[1] + black[2] + black[3]) / k, one = 1 / (4 * white / k - black4);
        double a = 0, r = 0;
        for (int y = 2; y < ref.h - 2; y += 4) for (int x = 2; x < ref.w - 2; x += 4) {
            int t = min(y / 16, m.rows - 1) * m.columns + min(x / 16, m.columns - 1), ax = x + m.x[t], ay = y + m.y[t];
            if (ax < 0 || ay < 0 || ax >= ref.w || ay >= ref.h) continue;
            float v = (alt.d[(size_t)ay * ref.w + ax] - black4) * one;
            float u = (ref.d[(size_t)y * ref.w + x] - black4) * one;
            if (min(v, u) < 0.02f || max(v, u) > 0.48f) continue;
            a += v;
            r += u;
        }
        float measured = r > 1 ? (float)(a / r) : claimed;
        return measured / claimed >= 0.8f && measured / claimed <= 1.25f ? measured : claimed;
    }

    int64_t sharpness(const Frame& f) const {
        std::atomic<int64_t> total{0};
        parallel(height / 2, 64, [&](int from, int until) {
            std::vector<uint16_t> rows((size_t)2 * width);
            std::vector<int> block(width / 2);
            int64_t sum = 0;
            for (int y = from + 4; y < until; y += 8) {
                for (int k = 0; k < 2; k++) memcpy(&rows[(size_t)k * width], f.data + (size_t)(2 * y + k) * f.stride, (size_t)width * 2);
                const uint16_t *a = rows.data(), *b = a + width;
                for (int x = 0; x < width / 2; x++) block[x] = a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1];
                for (int x = 1; x < width / 2; x++) sum += std::abs(block[x] - block[x - 1]);
            }
            total += sum;
        });
        return total;
    }

    void run(const std::vector<Frame>& frames, int reference) {
        raw.resize((size_t)width * height);
        float brightest = 1;
        if (bracketed) for (const Frame& f : frames) brightest = max(brightest, f.ratio);
        if (reference < 0) {
            int64_t best = -1;
            for (int i = 0, tried = 0; i < (int)frames.size() && tried < 3; i++) {
                if (bracketed && frames[i].ratio <= 0.9f * brightest) continue;
                tried++;
                int64_t s = sharpness(frames[i]);
                if (s > best) {
                    best = s;
                    reference = i;
                }
            }
        }
        load(frames[reference]);
        // all sums are in the light of the darkest frame
        const float refInverse = bracketed ? 1 / frames[reference].ratio : 1;
        const float refS = (bracketed ? frames[reference].noiseS : noiseS) * refInverse, refO = (bracketed ? frames[reference].noiseO : noiseO) * refInverse * refInverse;
        Gray refGray = gray();
        Work refBlur = blur(refGray);
        if (bracketed) for (float& v : refBlur) v *= refInverse;
        const int w = refGray.w, h = refGray.h, tile = 16;
        const std::vector<Gray> refPyramid = pyramid(matched(refGray, brightest * refInverse));
        float scale[4];
        for (int i = 0; i < 4; i++) scale[i] = 1 / (white - black[i]);
        parallel(height, 32, [&](int from, int until) {
            for (int y = from; y < until; y++) {
                const uint16_t* a = &raw[(size_t)y * width];
                float* o = sum + (size_t)y * width;
                const float *k = black + (y & 1) * 2, *s = scale + (y & 1) * 2;
                for (int x = 0; x < w; x++) {
                    o[2 * x] = (a[2 * x] - k[0]) * s[0];
                    o[2 * x + 1] = (a[2 * x + 1] - k[1]) * s[1];
                }
            }
        });
        // the noise that adds up in each block, needed only when the frames are not alike
        Work noise(bracketed ? (size_t)w * h : 0), clear(noise.size());
        auto worthOf = [](const Frame& f) { return 1e-6f / (f.noiseS * SHADE / f.ratio + f.noiseO / (f.ratio * f.ratio)); };
        if (!bracketed) std::fill(weight, weight + (size_t)w * h, 1.f);
        else parallel(h, 32, [&](int from, int until) {
            // where the reference is blown out it counts for next to nothing, and only the darkest frame is asked
            const float zero = black[0], one = scale[0];
            for (int y = from; y < until; y++) {
                const uint16_t *a = &raw[(size_t)2 * y * width], *b = a + width;
                float* c = &clear[(size_t)y * w];
                for (int x = 0; x < w; x++) {
                    int most = max(max(a[2 * x], a[2 * x + 1]), max(b[2 * x], b[2 * x + 1]));
                    c[x] = min(max((0.95f - (most - zero) * one) * 10, 0.f), 1.f);
                }
            }
        });
        if (bracketed) spread(clear, w, h);
        if (bracketed) parallel(h, 32, [&](int from, int until) {
            const float worth = worthOf(frames[reference]);
            for (int y = from; y < until; y++) {
                float *c = &clear[(size_t)y * w], *k = weight + (size_t)y * w, *n = &noise[(size_t)y * w], *top = sum + (size_t)2 * y * width, *low = top + width;
                const float* here = &refBlur[(size_t)y * w];
                for (int x = 0; x < w; x++) {
                    k[x] = max(c[x] * worth, 1e-6f);
                    n[x] = k[x] * k[x] * (refS * max(here[x], 0.f) + refO);
                }
                for (int x = 0; x < w; x++) {
                    float t = k[x] * refInverse;
                    top[2 * x] *= t;
                    top[2 * x + 1] *= t;
                    low[2 * x] *= t;
                    low[2 * x + 1] *= t;
                }
            }
        });
        const float mean4 = (black[0] + black[1] + black[2] + black[3]) / (1 << spare()), unit = 1 / (4 * white / (1 << spare()) - mean4);
        float fade[tile];
        for (int i = 0; i < tile; i++) fade[i] = 0.5f - 0.5f * std::cos((float)M_PI * (i + 0.5f) / tile);

        // the darkest frame keeps its own numbers, or its blown out places would no longer read as full
        float anchor = 1;
        for (int n = 0; n < (int)frames.size(); n++) {
            if (n == reference) continue;
            load(frames[n]);
            Gray altGray = gray();
            const Work altBlur = blur(altGray);
            const Frame& own = frames[n];
            const Motion motion = align(refPyramid, pyramid(matched(altGray, bracketed ? brightest / own.ratio : 1)));
            const float ratio = bracketed ? measuredRatio(refGray, altGray, motion, own.ratio * refInverse) / refInverse : 1, inverse = 1 / ratio;
            const bool darkest = bracketed && own.ratio <= 1;
            if (darkest) anchor = ratio;
            const float altS = (bracketed ? own.noiseS : noiseS) * inverse, altO = (bracketed ? own.noiseO : noiseO) * inverse * inverse;
            const float worth = bracketed ? worthOf(own) : 1;
            // beyond its border the darkest frame still knows better what a blown out place looks like
            auto fill = [&](int x, int y, int ax, int ay, float part) {
                const size_t q = (size_t)y * w + x;
                float trust = (1 - clear[q]) * part * part * part * part * worth;
                if (trust <= 0) return;
                weight[q] += trust;
                noise[q] += trust * trust * (altS * max(refBlur[q], 0.f) + altO);
                trust *= inverse;
                const uint16_t* a = &raw[(size_t)2 * min(max(ay, 0), h - 1) * width] + 2 * min(max(ax, 0), w - 1);
                float* o = sum + (size_t)2 * y * width + 2 * x;
                o[0] += trust * (a[0] - black[0]) * scale[0];
                o[1] += trust * (a[1] - black[1]) * scale[1];
                o[width] += trust * (a[width] - black[2]) * scale[2];
                o[width + 1] += trust * (a[width + 1] - black[3]) * scale[3];
            };
            parallel(h, 32, [&](int from, int until) {
                Work allowed(w), alone(w);
                for (int y = from; y < until; y++) {
                    const float *here = &refBlur[(size_t)y * w], *up = &refBlur[(size_t)max(y - 1, 0) * w], *down = &refBlur[(size_t)min(y + 1, h - 1) * w];
                    for (int x = 0; x < w; x++) {
                        float slope = std::fabs(here[min(x + 1, w - 1)] - here[max(x - 1, 0)]) + std::fabs(down[x] - up[x]);
                        float expected = (refS + altS) * max(here[x], 0.f) + refO + altO;
                        allowed[x] = 0.5f / (6 * expected / 36 + SLACK * SLACK * slope * slope);
                        alone[x] = 0.5f / (6 * expected / 4);
                    }
                    int yy = y + tile / 2, ty = yy / tile - 1;
                    float fy = fade[yy % tile];
                    int ty0 = min(max(ty, 0), motion.rows - 1), ty1 = min(ty + 1, motion.rows - 1);
                    float* top = sum + (size_t)2 * y * width;
                    float* low = top + width;
                    float* wy = weight + (size_t)y * w;
                    // between two tile centers the same four tiles apply
                    for (int start = -tile / 2; start < w; start += tile) {
                        int tx = (start + tile / 2) / tile - 1, x0 = max(start, 0), x1 = min(start + tile, w);
                        int tx0 = min(max(tx, 0), motion.columns - 1), tx1 = min(tx + 1, motion.columns - 1);
                        int at[4] = {ty0 * motion.columns + tx0, ty0 * motion.columns + tx1, ty1 * motion.columns + tx0, ty1 * motion.columns + tx1};
                        bool same = true;
                        for (int k = 1; k < 4; k++) same = same && motion.x[at[k]] == motion.x[at[0]] && motion.y[at[k]] == motion.y[at[0]];
                        for (int k = 0; k < (same ? 1 : 4); k++) {
                            int mx = motion.x[at[k]], ay = y + motion.y[at[k]];
                            const bool inside = ay >= 0 && ay < h;
                            if (!inside && !darkest) continue;
                            float part[tile];
                            float across = k < 2 ? 1 - fy : fy;
                            for (int i = 0; i < tile; i++) part[i] = same ? 1.f : (k & 1 ? fade[i] : 1 - fade[i]) * across;
                            int xa = max(x0, -mx), xb = min(x1, w - mx);
                            if (darkest) for (int x = x0; x < x1; x++) if (!inside || x < xa || x >= xb) fill(x, y, x + mx, ay, part[x - start]);
                            if (!inside) continue;
                            const float* ab = &altBlur[(size_t)ay * w] + mx;
                            // the average of 3x3 blocks shows what moved, one block alone shows fine texture that does not line up
                            const uint16_t *ag = &altGray.d[(size_t)ay * w] + mx, *rg = &refGray.d[(size_t)y * w];
                            const float altUnit = unit * inverse, refUnit = unit * refInverse;
                            const uint16_t* a = &raw[(size_t)2 * ay * width] + 2 * mx;
                            const uint16_t* b = a + width;
                            if (bracketed) {
                                float* ny = &noise[(size_t)y * w];
                                const float* cy = &clear[(size_t)y * w];
                                const float always = darkest ? 1 : 0;
                                const float zero = black[0], one = scale[0];
                                for (int x = xa; x < xb; x++) {
                                    float d = ab[x] * inverse - here[x];
                                    int most = max(max(a[2 * x], a[2 * x + 1]), max(b[2 * x], b[2 * x + 1]));
                                    float open = min(max((0.95f - (most - zero) * one) * 10, 0.f), 1.f);
                                    float e = (ag[x] - mean4) * altUnit - (rg[x] - mean4) * refUnit;
                                    float trust = min(max(1.5f - max(d * d * allowed[x], e * e * alone[x]), 0.f), 1.f);
                                    // a brighter frame has nothing to say where it is blown out, nor where the reference is and cannot check it.
                                    // what the reference blew out comes from the darkest frame, but not what is full only there: that lies elsewhere.
                                    // where tiles disagree the nearest one decides, as mixing full and not full gives a false color
                                    const float share = part[x - start];
                                    float forced = (1 - cy[x]) * (cy[x] > 0 ? open : 1.f) * share * share * share;
                                    trust = trust * max(min(open, cy[x]), always) + (1 - trust) * forced * always;
                                    trust *= part[x - start] * worth;
                                    wy[x] += trust;
                                    ny[x] += trust * trust * (altS * max(here[x], 0.f) + altO);
                                    trust *= inverse;
                                    top[2 * x] += trust * (a[2 * x] - black[0]) * scale[0];
                                    top[2 * x + 1] += trust * (a[2 * x + 1] - black[1]) * scale[1];
                                    low[2 * x] += trust * (b[2 * x] - black[2]) * scale[2];
                                    low[2 * x + 1] += trust * (b[2 * x + 1] - black[3]) * scale[3];
                                }
                            } else for (int x = xa; x < xb; x++) {
                                float d = ab[x] - here[x];
                                float e = ((float)ag[x] - (float)rg[x]) * unit;
                                float trust = min(max(1.5f - max(d * d * allowed[x], e * e * alone[x]), 0.f), 1.f) * part[x - start];
                                wy[x] += trust;
                                top[2 * x] += trust * (a[2 * x] - black[0]) * scale[0];
                                top[2 * x + 1] += trust * (a[2 * x + 1] - black[1]) * scale[1];
                                low[2 * x] += trust * (b[2 * x] - black[2]) * scale[2];
                                low[2 * x + 1] += trust * (b[2 * x + 1] - black[3]) * scale[3];
                            }
                        }
                    }
                }
            });
        }
        parallel(height, 32, [&](int from, int until) {
            for (int y = from; y < until; y++) {
                float* o = sum + (size_t)y * width;
                const float* k = weight + (size_t)(y / 2) * w;
                for (int x = 0; x < w; x++) {
                    float r = anchor / k[x];
                    o[2 * x] *= r;
                    o[2 * x + 1] *= r;
                }
            }
        });
        // from here on a weight means: as clean as this many of the darkest frame
        for (size_t q = 0; q < noise.size(); q++) weight[q] = weight[q] * weight[q] * (noiseS * max(refBlur[q], 0.f) + noiseO) / noise[q];
    }
};

// ---------------------------------------------------------------- develop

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
    Floats sum, count;
    ToneGrid(int w, int h, int cell) : cell(cell), columns(w / cell + 3), rows(h / cell + 3), sum(columns * rows * BINS), count(sum.size()) {}

    void add(int x, int y, float s) {
        int bin = min(max((int)(s + 12.5f), 0), BINS - 1);
        size_t i = ((size_t)((y + cell / 2) / cell) * columns + (x + cell / 2) / cell) * BINS + bin;
        sum[i] += s;
        count[i] += 1;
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
        for (Floats* a : {&sum, &count}) {
            for (int stride : {BINS, columns * BINS}) for (int k = 0; k < 2; k++) *a = blur(*a, stride, false);
            *a = blur(*a, 1, true);
        }
    }

    /** Everything a picture row needs, already blended between the grid rows above and below. */
    void row(int y, Work& line) const {
        float fy = y / (float)cell;
        int y0 = (int)fy;
        float ay = fy - y0;
        const size_t n = (size_t)columns * BINS, at = (size_t)y0 * n;
        line.resize(2 * n);
        for (size_t i = 0; i < n; i++) {
            line[2 * i] = sum[at + i] + (sum[at + n + i] - sum[at + i]) * ay;
            line[2 * i + 1] = count[at + i] + (count[at + n + i] - count[at + i]) * ay;
        }
    }

    static inline float base(const float* line, int x0, float ax, float s) {
        float fz = clamp(s + 12, 0, BINS - 1.001f);
        int z0 = (int)fz;
        float az = fz - z0;
        const float *p = line + 2 * ((size_t)x0 * BINS + z0), *q = p + 2 * BINS;
        float t0 = p[0] + (p[2] - p[0]) * az, t1 = q[0] + (q[2] - q[0]) * az;
        float c0 = p[1] + (p[3] - p[1]) * az, c1 = q[1] + (q[3] - q[1]) * az;
        float t = t0 + (t1 - t0) * ax, c = c0 + (c1 - c0) * ax;
        return c > 1e-3f ? t / c : s;
    }
};

static inline float smoothStep(float from, float to, float x) {
    float t = clamp((x - from) / (to - from), 0, 1);
    return t * t * (3 - 2 * t);
}

// ---------------------------------------------------------------- noise reduction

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
    const int w, n, planes, stride;
    bool half = false;
    std::vector<uint32_t, Reuse<uint32_t>> store;

    template <class T>
    T* row(int plane, int y) { return (T*)store.data() + ((size_t)plane * n + y) * stride + PAD; }

    // T is the number type and V sixteen bytes of them. COLOR compares all three planes and averages the last two;
    // otherwise plane 0 is compared and plane 1 averaged.
    template <class T, class V, bool COLOR>
    __attribute__((always_inline)) inline void run(int y, int radius, const T* limit, T* const* change) {
        const int lanes = sizeof(V) / sizeof(T), y0 = max(0, y - radius), y1 = min(n - 1, y + radius);
        auto load = [](const T* p) __attribute__((always_inline)) { V v; memcpy(&v, p, sizeof(V)); return v; };
        const T *a = row<T>(0, y), *b = row<T>(1, y), *c = COLOR ? row<T>(2, y) : nullptr;
        const V zero = V{}, one = zero + (T)1;
        for (int x = 0; x < w; x += lanes) {
            const V ha = load(a + x), hb = load(b + x), hc = COLOR ? load(c + x) : zero, most = load(limit + x);
            V count = zero, sb = zero, sc = zero;
            for (int j = y0; j <= y1; j++) {
                const T *pa = row<T>(0, j) + x, *pb = row<T>(1, j) + x, *pc = COLOR ? row<T>(2, j) + x : nullptr;
                for (int i = -radius; i <= radius; i++) {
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

    template <class T, class V, bool COLOR>
    __attribute__((always_inline)) inline void whole(int y, int radius, const float* limit, float* const* change) {
        T* work = (T*)lines.data();
        T* parts[] = {work + stride, work + 2 * stride};
        for (int x = 0; x < w; x++) work[x] = (T)min(limit[x] * (1 / (SCALE * SCALE)), MOST);
        run<T, V, COLOR>(y, radius, work, parts);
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
    HALF void lumaHalf(int y, int radius, const float* limit, float* const* change) { whole<Half, V8, false>(y, radius, limit, change); }
    HALF void colorHalf(int y, int radius, const float* limit, float* const* change) { whole<Half, V8, true>(y, radius, limit, change); }
#endif

public:
    Averager(int w, int n, int planes) : w(w), n(n), planes(planes), stride(w + 2 * PAD), lines((size_t)3 * (w + 2 * PAD)) {
#ifdef __aarch64__
        half = hasHalf();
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

    void luma(int y, int radius, const float* limit, float* const* change) {
#ifdef __aarch64__
        if (half) return lumaHalf(y, radius, limit, change);
#endif
        whole<float, V4, false>(y, radius, limit, change);
    }

    void color(int y, int radius, const float* limit, float* const* change) {
#ifdef __aarch64__
        if (half) return colorHalf(y, radius, limit, change);
#endif
        whole<float, V4, true>(y, radius, limit, change);
    }
};

struct Develop {
    int w, h;
    const float *image, *weights;  // weights may be null
    float frames;
    int cfa[4], plane[4];
    float wb[4], matrix[9], noiseS, noiseO;
    int mapColumns = 0, mapRows = 0;
    const float* map = nullptr;
    float gain, localTone, denoise, contrast;
    int32_t* out;

    static constexpr int STRIP = 64, MARGIN = 12, TONES = 8192, AROUND = 6;
    float noiseGain, white, blackPoint = 0;

    float lift = 0, squeeze = 0, boost = 1, crisp = 0, whiteStops = 0;

    static inline float pull(float base, float lift, float squeeze) {
        float away = min(MIDDLE - base, 4.f);
        return fastExp2(away * (away > 0 ? lift : squeeze));
    }

    int first;  // the color that reaches the sensor's limit first, usually green
    int firstPlanes[2], otherPlanes[3], others;

    void findFirst() {
        first = min(wb[1], wb[2]) <= min(wb[0], wb[3]) ? 1 : wb[0] <= wb[3] ? 0 : 2;
        firstPlanes[0] = first == 1 ? 1 : first == 0 ? 0 : 3;
        firstPlanes[1] = first == 1 ? 2 : firstPlanes[0];
        others = 0;
        for (int p = 0; p < 4; p++) if (p != firstPlanes[0] && p != firstPlanes[1]) otherPlanes[others++] = p;
    }

    void limitRow(const Work& shade, const int* planes, int n, float* __restrict o) const {
        for (int i = 0; i < n; i++) {
            const float *s = &shade[(size_t)planes[i] * w], k = wb[planes[i]];
            if (i == 0) for (int x = 0; x < w; x++) o[x] = k * s[x];
            else for (int x = 0; x < w; x++) o[x] = min(o[x], k * s[x]);
        }
    }

    /** The brightest value the other two colors can still show, for one row of lens shading. */
    void fullRow(const Work& shade, float* o) const { limitRow(shade, otherPlanes, others, o); }

    /** Rebuilds the color that is full first from the two that still see a difference. */
    template <int FIRST>
    static void rebuildRow(int w, const float* __restrict limit, float* __restrict L, float* __restrict R, float* __restrict B) {
        for (int x = 0; x < w; x++) {
            float g = L[x] - (R[x] + B[x]) / 4, r = R[x] + g, b = B[x] + g;
            float own = FIRST == 0 ? r : FIRST == 1 ? g : b, rest = (r + g + b - own) / 2;
            float add = max(0.f, rest - own) * smoothStep(0.9f, 1, own / limit[x]);
            L[x] += add * (FIRST == 1 ? 0.5f : 0.25f);
            R[x] += FIRST == 0 ? add : FIRST == 1 ? -add : 0;
            B[x] += FIRST == 2 ? add : FIRST == 1 ? -add : 0;
        }
    }

    std::vector<int> mapX;
    Floats mapA, tone, rolled, plain;

    /** Lens shading of one plane for one row, w long. */
    void shadePlane(int y, int p, float* __restrict o) const {
        if (!map) {
            std::fill(o, o + w, 1.f);
            return;
        }
        float v = y / (h - 1.f) * (mapRows - 1);
        int y0 = min((int)v, max(mapRows - 2, 0)), y1 = min(y0 + 1, mapRows - 1);
        float ay = v - y0;
        // blend the two map rows once, then only walk along the row
        float line[256];
        const int columns = min(mapColumns, 255);
        for (int i = 0; i < columns; i++) {
            float t = map[(y0 * mapColumns + i) * 4 + p], u = map[(y1 * mapColumns + i) * 4 + p];
            line[i] = t + (u - t) * ay;
        }
        line[columns] = line[columns - 1];
        const int* mx = mapX.data();
        const float* ma = mapA.data();
        for (int x = 0; x < w; x++) o[x] = line[mx[x]] + (line[mx[x] + 1] - line[mx[x]]) * ma[x];
    }

    /** All four planes, one after another. */
    void shadeRow(int y, Work& line) const {
        for (int p = 0; p < 4; p++) shadePlane(y, p, &line[(size_t)p * w]);
    }

    void run() {
        noiseGain = (wb[0] + wb[1] + wb[2] + wb[3]) / 4;
        findFirst();
        float peak = 0;
        for (int i = 0; i < (map ? mapColumns * mapRows : 1); i++) {
            float low = 1e9f;
            for (int k = 0; k < others; k++) low = min(low, wb[otherPlanes[k]] * (map ? map[i * 4 + otherPlanes[k]] : 1));
            peak = max(peak, low);
        }
        peak *= gain;
        white = peak;
        if (map) {
            mapX.resize(w);
            mapA.resize(w);
            for (int x = 0; x < w; x++) {
                float u = x / (w - 1.f) * (mapColumns - 1);
                mapX[x] = min((int)u, max(mapColumns - 2, 0));
                mapA[x] = u - mapX[x];
            }
        }
        ToneGrid grid(w, h, max(16, max(w, h) / 48));
        if (localTone > 0) {
            Work shade((size_t)4 * w), full(w);
            int dark[68] = {}, all = 0;
            for (int y = 0; y < h - 1; y += 4) {
                shadeRow(y, shade);
                fullRow(shade, full.data());
                for (int x = 0; x < w - 1; x += 4) {
                    float v = 0;
                    for (int k = 0; k < 4; k++) {
                        int p = plane[k];
                        v += min(full[x], image[(size_t)(y + k / 2) * w + x + k % 2] * wb[p] * shade[(size_t)p * w + x]) * 0.25f;
                    }
                    float s = stops(v * gain);
                    grid.add(x, y, s);
                    dark[min(max((int)((s + 12) * 4), 0), 67)]++;
                    all++;
                }
            }
            auto level = [&](float share) {
                int left = (int)(all * share), bin = 0;
                while (bin < 67 && left >= dark[bin]) left -= dark[bin++];
                return bin / 4.f - 12;
            };
            lift = 0.45f * localTone;
            squeeze = min(0.8f, 2 * localTone * clamp(1 - (BRIGHT - MIDDLE) / max(level(0.95f) - MIDDLE, 1e-3f), 0.15f, 0.55f));
            // as brighten() in Develop.kt
            auto wish = [&](float aim, float now, float most) { return clamp(aim / (fastExp2(now) * pull(now, lift, squeeze)), 1, most); };
            boost = max(wish(0.74f, level(0.95f), 1.5f), wish(0.36f, level(0.5f), 1.6f));
            float s = level(0.005f);
            blackPoint = min(0.015f, fastExp2(s) * pull(s, lift, squeeze) * boost);
            // room for the brightest light that is really there, see Develop.kt
            float top = min(peak, fastExp2(level(0.998f) + 1));
            white = top * pull(stops(top), lift, squeeze) * boost;
            grid.smooth();
        }
        white = max(1.f, white);
        const float bend = bendFor(white);
        if (bend != 0) {
            // as crispFor() in Develop.kt
            const float a = 1 + bend * (white - KNEE), slope = white * (1 - KNEE) * bend / (a * std::log(a));
            crisp = clamp(0.6f * (1 / slope - 1), 0, 1.5f);
        }
        whiteStops = std::log2(white);
        for (Floats* t : {&tone, &rolled, &plain}) t->resize(TONES);
        for (int i = 0; i < TONES; i++) {
            float q = i / (TONES - 1.f), v = q * q * white;
            tone[i] = displayTone(v, white, contrast, bend);
            plain[i] = displayTone(q * q, 1, contrast, 0);
            // how far a color moves along the square-root scale of [plain] when its brightest part is at i
            rolled[i] = bend == 0 || v <= KNEE ? 0 : std::sqrt((KNEE + (1 - KNEE) * std::log(1 + bend * (v - KNEE)) / std::log(1 + bend * (white - KNEE))) / (q * q));
        }
        parallel(h, STRIP, [&](int from, int until) { strip(from, until, localTone > 0 ? &grid : nullptr); });
    }

    void strip(int from, int until, const ToneGrid* grid) const {
        const int top = max(0, from - MARGIN), bottom = min(h, until + MARGIN + ((until + MARGIN) & 1)), n = bottom - top;
        const size_t size = (size_t)w * n;
        // two mirrored pixels on every side keep the color filling free of special cases
        const int pw = w + 4;
        Work bayer((size_t)pw * (n + 4)), shade((size_t)4 * w), noise(size), fullAll(size), firstAll(size);
        for (int y = 0; y < n; y++) {
            int sy = y + top;
            shadeRow(sy, shade);
            float* full = &fullAll[(size_t)y * w];
            fullRow(shade, full);
            limitRow(shade, firstPlanes, first == 1 ? 2 : 1, &firstAll[(size_t)y * w]);
            const float* in = image + (size_t)sy * w;
            float* o = &bayer[(size_t)(y + 2) * pw + 2];
            for (int k = 0; k < 2; k++) {
                int p = plane[(sy & 1) * 2 + k];
                const float* s = &shade[(size_t)p * w];
                for (int x = k; x < w; x += 2) o[x] = min(full[x], in[x] * wb[p] * s[x]);
            }
            o[-1] = o[1];
            o[-2] = o[2];
            o[w] = o[w - 2];
            o[w + 1] = o[w - 3];
            const float* g = &shade[(size_t)w];
            const float* k = weights ? weights + (size_t)(sy / 2) * (w / 2) : nullptr;
            for (int x = 0; x < w; x++) noise[(size_t)y * w + x] = noiseGain * g[x];
            float* v = &noise[(size_t)y * w];
            // packed as a = S*k/frames and rebuilt with O below: variance = a * signal + a*k*O/S
            if (k) for (int x = 0; x < w; x++) v[x] = v[x] / k[min(x / 2, w / 2 - 1)];
            else for (int x = 0; x < w; x++) v[x] = v[x] / frames;
        }
        auto copyRow = [&](int to, int source) { memcpy(&bayer[(size_t)(to + 2) * pw], &bayer[(size_t)(source + 2) * pw], pw * sizeof(float)); };
        copyRow(-1, 1);
        copyRow(-2, 2);
        copyRow(n, n - 2);
        copyRow(n + 1, n - 3);

        Work luma(size), red(size), blue(size);
        for (int y = 0; y < n; y++) {
            const float* b = &bayer[(size_t)(y + 2) * pw + 2];
            for (int phase = 0; phase < 2; phase++) {
                int own = cfa[((y + top) & 1) * 2 + phase], side = cfa[((y + top) & 1) * 2 + (phase ^ 1)];
                float *L = &luma[(size_t)y * w], *R = &red[(size_t)y * w], *B = &blue[(size_t)y * w];
                for (int x = phase; x < w; x += 2) {
                    const float* c = b + x;
                    float sides = c[-1] + c[1], ends = c[-pw] + c[pw], corners = c[-pw - 1] + c[-pw + 1] + c[pw - 1] + c[pw + 1];
                    float farSides = c[-2] + c[2], farEnds = c[-2 * pw] + c[2 * pw];
                    float r, g, bl;
                    if (own == 1) {
                        float across = (5 * c[0] + 4 * sides - corners - farSides + 0.5f * farEnds) / 8;
                        float along = (5 * c[0] + 4 * ends - corners - farEnds + 0.5f * farSides) / 8;
                        g = c[0];
                        r = side == 0 ? across : along;
                        bl = side == 0 ? along : across;
                    } else {
                        g = (4 * c[0] + 2 * (sides + ends) - farSides - farEnds) / 8;
                        float other = (6 * c[0] + 2 * corners - 1.5f * (farSides + farEnds)) / 8;
                        r = own == 0 ? c[0] : other;
                        bl = own == 0 ? other : c[0];
                    }
                    L[x] = (r + 2 * g + bl) / 4;
                    R[x] = r - g;
                    B[x] = bl - g;
                }
            }
            const size_t at = (size_t)y * w;
            auto rebuild = first == 0 ? rebuildRow<0> : first == 1 ? rebuildRow<1> : rebuildRow<2>;
            rebuild(w, &firstAll[at], &luma[at], &red[at], &blue[at]);
        }
        Work clean;
        if (denoise > 0) {
            clean = cleanLuma(luma, noise, shade, top, from, until, n);
            cleanColor(luma, red, blue, noise, top, from, until, n);
        } else {
            clean = luma;
        }

        Work around, detail(w, 0.f);
        const bool texture = grid && crisp > 0;
        if (texture) around = surroundings(luma, from - top, until - top, n);
        const float* c = matrix;
        Work lift(w, gain), own(w), slice, rgb((size_t)3 * w);
        float *R = &rgb[0], *G = &rgb[w], *B = &rgb[(size_t)2 * w];
        for (int row = from; row < until; row++) {
            const size_t at = (size_t)(row - top) * w;
            const float *L = &clean[at], *cr = &red[at], *cb = &blue[at];
            if (grid) {
                for (int x = 0; x < w; x++) lift[x] = own[x] = stops(L[x] * gain);
                grid->row(row, slice);
                for (int start = 0; start < w; start += grid->cell) {
                    const int end = min(start + grid->cell, w), x0 = start / grid->cell;
                    for (int x = start; x < end; x++) lift[x] = ToneGrid::base(slice.data(), x0, (x - start) * (1.f / grid->cell), lift[x]);
                }
                if (texture) {
                    // as texture() in Develop.kt
                    const float *up = &around[(size_t)max(0, row - top - AROUND) * w], *down = &around[(size_t)min(n - 1, row - top + AROUND) * w];
                    auto stand = [&](int x, int left, int right) {
                        float low = min(min(up[left], up[right]), min(down[left], down[right])), high = max(max(up[left], up[right]), max(down[left], down[right]));
                        detail[x] = clamp(max(0.f, own[x] - high) + min(0.f, own[x] - low), -1.5f, 1);
                    };
                    for (int x = 0; x < min(AROUND, w); x++) stand(x, 0, min(w - 1, x + AROUND));
                    for (int x = AROUND; x < w - AROUND; x++) stand(x, x - AROUND, x + AROUND);
                    for (int x = max(AROUND, w - AROUND); x < w; x++) stand(x, x - AROUND, w - 1);
                }
                const float more = fastLog2(boost), up = this->lift, down = squeeze, most = crisp, range = 1 / (whiteStops + 1);
                for (int x = 0; x < w; x++) {
                    float base = lift[x], away = min(MIDDLE - base, 4.f), change = away * (away > 0 ? up : down) + more;
                    float t = clamp((base + change + 1) * range, 0, 1);
                    lift[x] = gain * fastExp2(change + most * t * t * (3 - 2 * t) * detail[x]);
                }
            }
            // copies, so the compiler knows they stay the same and can do eight pixels at once
            const float scale = 1 / white, brightest = white, darkest = blackPoint, *fu = &fullAll[at], *li = lift.data();
            for (int x = 0; x < w; x++) {
                float top = L[x] - (cr[x] + cb[x]) / 4 + max(max(cr[x], cb[x]), 0.f), limit = 1 / fu[x];
                float color = 1 - smoothStep(0.85f, 1, top * limit);
                float g = L[x] - (cr[x] + cb[x]) * color / 4, r = cr[x] * color + g, b = cb[x] * color + g;
                float lr = c[0] * r + c[1] * g + c[2] * b, lg = c[3] * r + c[4] * g + c[5] * b, lb = c[6] * r + c[7] * g + c[8] * b;
                // pull out-of-range colors toward grey instead of clipping them to a wrong hue
                float y = max(0.f, 0.2126f * lr + 0.7152f * lg + 0.0722f * lb), low = min(lr, min(lg, lb));
                float q = low < 0 ? y / (y - low + 1e-20f) : 1.f;
                float k = li[x];
                k *= 1 + max(0.f, brightest * limit / k - 1) * smoothStep(0.9f, 1, L[x] * limit);
                k *= max(0.f, 1 - darkest / max(y * k, 1e-6f)) * scale;
                R[x] = std::sqrt(clamp((y + (lr - y) * q) * k, 0, 1)) * (TONES - 1);
                G[x] = std::sqrt(clamp((y + (lg - y) * q) * k, 0, 1)) * (TONES - 1);
                B[x] = std::sqrt(clamp((y + (lb - y) * q) * k, 0, 1)) * (TONES - 1);
            }
            auto read = [](const Floats& t, float at) {
                int i = min((int)at, TONES - 2);
                return t[i] + (t[i + 1] - t[i]) * (at - i);
            };
            auto level = [](float v) { return (int32_t)(v * 1023 + 0.5f); };
            const float knee = std::sqrt(KNEE / white) * (TONES - 1);
            int32_t* o = out + (size_t)row * w;
            for (int x = 0; x < w; x++) {
                float r = read(tone, R[x]), g = read(tone, G[x]), b = read(tone, B[x]), most = max(R[x], max(G[x], B[x]));
                // bright colors keep most of their hue, see displayColor in Develop.kt
                if (float k = most > knee ? rolled[(int)(most + 0.5f)] : 0.f) {
                    r += (read(plain, R[x] * k) - r) * KEEP;
                    g += (read(plain, G[x] * k) - g) * KEEP;
                    b += (read(plain, B[x] * k) - b) * KEEP;
                }
                o[x] = level(r) << 20 | level(g) << 10 | level(b);
            }
        }
    }

    // noise[] holds k/frames; the variance of a signal s is (S*s + O*k) * k/frames
    float variance(float signal, float perFrame, float k) const { return (noiseS * max(signal, 0.f) + noiseO * k) * perFrame; }

    /** As surroundings() in Develop.kt. */
    Work surroundings(const Work& luma, int from, int until, int n) const {
        Work result((size_t)w * n), column(w);
        const int y0 = max(0, from - AROUND), y1 = min(n - 1, until - 1 + AROUND);
        for (int y = y0; y <= y1; y++) {
            const int j0 = max(0, y - AROUND), j1 = min(n - 1, y + AROUND);
            if (y == y0) {
                std::fill(column.begin(), column.end(), 0.f);
                for (int j = j0; j <= j1; j++) for (int x = 0; x < w; x++) column[x] += luma[(size_t)j * w + x];
            } else {
                if (y + AROUND < n) for (int x = 0; x < w; x++) column[x] += luma[(size_t)j1 * w + x];
                if (y - AROUND > 0) for (int x = 0; x < w; x++) column[x] -= luma[(size_t)(j0 - 1) * w + x];
            }
            float* o = &result[(size_t)y * w];
            float sum = 0;
            for (int x = 0; x < min(AROUND, w); x++) sum += column[x];
            for (int x = 0; x < w; x++) {
                if (x + AROUND < w) sum += column[x + AROUND];
                if (x - AROUND > 0) sum -= column[x - AROUND - 1];
                o[x] = sum / (float)((j1 - j0 + 1) * (min(w - 1, x + AROUND) - max(0, x - AROUND) + 1));
            }
            for (int x = 0; x < w; x++) o[x] = stops(o[x] * gain);
        }
        return result;
    }

    Work cleanLuma(const Work& luma, const Work& noise, Work& shade, int top, int from, int until, int n) const {
        Work smooth(luma.size()), s(w), limit(w), expected(w);
        for (int y = 0; y < n; y++) {
            int y0 = max(0, y - 1), y1 = min(n - 1, y + 1);
            std::fill(s.begin(), s.end(), 0.f);
            for (int j = y0; j <= y1; j++) for (int x = 0; x < w; x++) s[x] += luma[(size_t)j * w + x];
            const float rows = (float)(y1 - y0 + 1), third = 1 / (3 * rows);
            float* o = &smooth[(size_t)y * w];
            for (int x = 1; x < w - 1; x++) o[x] = (s[x - 1] + s[x] + s[x + 1]) * third;
            o[0] = (s[0] + s[1]) / (2 * rows);
            o[w - 1] = (s[w - 1] + s[w - 2]) / (2 * rows);
        }
        Work result = luma;
        const float mix = min(1.f, 0.3f + 0.7f * denoise);
        const int radius = 3;
        Averager average(w, n, 2);
        for (int y = max(0, from - top - radius); y < min(n, until - top + radius); y++) {
            average.fill(0, y, &smooth[(size_t)y * w]);
            average.fill(1, y, &luma[(size_t)y * w]);
        }
        for (int y = from - top; y < until - top; y++) {
            const size_t at = (size_t)y * w;
            shadePlane(y + top, 1, &shade[w]);
            for (int x = 0; x < w; x++) expected[x] = variance(smooth[at + x], noise[at + x], noiseGain * shade[(size_t)w + x]);
            for (int x = 0; x < w; x++) limit[x] = 1 / (3 * denoise * expected[x] + 1e-12f);
            float* change[] = {s.data()};
            average.luma(y, radius, limit.data(), change);
            float* o = &result[at];
            const float* here = &smooth[at];
            // where it is dark enough to be mostly noise, nothing of the untouched pixel stays: see MOSTLY_NOISE in Develop.kt
            for (int x = 0; x < w; x++) o[x] += s[x] * (mix + (1 - mix) * min(1.f, 16 * expected[x] / (here[x] * here[x] + 1e-12f)));
        }
        return result;
    }

    void cleanColor(const Work& luma, Work& red, Work& blue, const Work& noise, int top, int from, int until, int n) const {
        const int hw = w / 2, hh = n / 2, radius = 4;
        const size_t size = (size_t)hw * hh;
        // color differences count for less than brightness, so they are stored smaller by this
        static const float LESS = 0.5916f;  // square root of 0.35
        Work l(size), r(size), b(size), limit(hw), dr(hw), db(hw), shade((size_t)4 * w);
        auto shrink = [&](const Work& a, Work& o, float scale) {
            for (int y = 0; y < hh; y++) {
                const float *p = &a[(size_t)2 * y * w], *q = p + w;
                float* t = &o[(size_t)y * hw];
                for (int x = 0; x < hw; x++) t[x] = (p[2 * x] + p[2 * x + 1] + q[2 * x] + q[2 * x + 1]) * scale;
            }
        };
        shrink(luma, l, 0.25f);
        shrink(red, r, 0.25f * LESS);
        shrink(blue, b, 0.25f * LESS);
        Averager average(hw, hh, 3);
        for (int y = 0; y < hh; y++) {
            average.fill(0, y, &l[(size_t)y * hw]);
            average.fill(1, y, &r[(size_t)y * hw]);
            average.fill(2, y, &b[(size_t)y * hw]);
        }
        // only the rows the strip will read back
        const int y0 = max(0, (from - top) / 2 - 1), y1 = min(hh, (until - top) / 2 + 2);
        for (int y = y0; y < y1; y++) {
            const size_t at = (size_t)y * hw;
            shadePlane(2 * y + top, 1, &shade[w]);
            for (int x = 0; x < hw; x++)
                limit[x] = 1 / (12 * denoise * variance(l[at + x], noise[(size_t)2 * y * w + 2 * x], noiseGain * shade[(size_t)w + 2 * x]) + 1e-12f);
            float* change[] = {dr.data(), db.data()};
            average.color(y, radius, limit.data(), change);
            for (int x = 0; x < hw; x++) {
                r[at + x] = (r[at + x] + dr[x]) / LESS;
                b[at + x] = (b[at + x] + db[x]) / LESS;
            }
        }
        // back to full size: every pixel lies a quarter of the way from its own block to the next
        Work line(hw + 2);
        for (int y = from - top; y < until - top; y++) {
            float fy = clamp((y - 0.5f) / 2, 0, hh - 1.f);
            int a = (int)fy, c = min(a + 1, hh - 1);
            float ay = fy - a;
            for (auto pair : {std::make_pair(&r, &red), std::make_pair(&b, &blue)}) {
                const float *p = &(*pair.first)[(size_t)a * hw], *q = &(*pair.first)[(size_t)c * hw];
                float *o = &(*pair.second)[(size_t)y * w], *t = line.data() + 1;
                for (int x = 0; x < hw; x++) t[x] = p[x] + (q[x] - p[x]) * ay;
                t[-1] = t[0];
                t[hw] = t[hw - 1];
                for (int x = 0; x < hw; x++) {
                    o[2 * x] = 0.75f * t[x] + 0.25f * t[x - 1];
                    o[2 * x + 1] = 0.75f * t[x] + 0.25f * t[x + 1];
                }
                if (w & 1) o[w - 1] = t[hw - 1];
            }
        }
    }
};

// ---------------------------------------------------------------- final picture

static const float GRAIN = 0.42f;  // as in RenderPhoto.kt

static inline float hashed(int32_t x, int32_t y, int32_t seed) {
    uint32_t h = (uint32_t)x * 374761393u + (uint32_t)y * 668265263u + (uint32_t)seed * 1274126177u;
    h = (h ^ (h >> 13)) * 1274126177u;
    return ((h ^ (h >> 16)) & 0xffff) / 65535.f - 0.5f;
}

static float grainAt(int x, int y, float cell, int seed) {
    float fx = (0.8f * x + 0.6f * y) / cell, fy = (0.8f * y - 0.6f * x) / cell;
    int x0 = (int)std::floor(fx), y0 = (int)std::floor(fy);
    float ax = fx - x0, ay = fy - y0;
    ax *= ax * (3 - 2 * ax);
    ay *= ay * (3 - 2 * ay);
    float t = hashed(x0, y0, seed) * (1 - ax) + hashed(x0 + 1, y0, seed) * ax;
    float b = hashed(x0, y0 + 1, seed) * (1 - ax) + hashed(x0 + 1, y0 + 1, seed) * ax;
    return t * (1 - ay) + b * ay;
}

static void sampleTable(const float* data, int size, float* c) {
    int top = size - 1, i[3];
    float f[3];
    for (int k = 0; k < 3; k++) {
        float v = clamp(c[k], 0, 1) * top;
        i[k] = min((int)v, top - 1);
        f[k] = v - i[k];
    }
    const int dy = size * 3, dz = size * size * 3;
    const float* p = data + (size_t)i[2] * dz + i[1] * dy + i[0] * 3;
    for (int k = 0; k < 3; k++, p++) {
        float a = p[0] + (p[3] - p[0]) * f[0], b = p[dy] + (p[dy + 3] - p[dy]) * f[0];
        float d = p[dz] + (p[dz + 3] - p[dz]) * f[0], e = p[dz + dy] + (p[dz + dy + 3] - p[dz + dy]) * f[0];
        float near = a + (b - a) * f[1], far = d + (e - d) * f[1];
        c[k] = near + (far - near) * f[2];
    }
}

// ---------------------------------------------------------------- Java side

static void raise(JNIEnv* env) {
    try {
        throw;
    } catch (const std::bad_alloc&) {
        env->ThrowNew(env->FindClass("java/lang/OutOfMemoryError"), "Not enough memory for this photo");
    } catch (const std::exception& e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
    }
}

struct FloatArg {
    JNIEnv* env;
    jfloatArray array;
    jfloat* p;
    jint mode;
    FloatArg(JNIEnv* env, jfloatArray a, bool write = false) : env(env), array(a), p(a ? env->GetFloatArrayElements(a, nullptr) : nullptr), mode(write ? 0 : JNI_ABORT) {
        if (a && !p) throw std::bad_alloc();
    }
    ~FloatArg() { if (p) env->ReleaseFloatArrayElements(array, p, mode); }
};

struct IntArg {
    JNIEnv* env;
    jintArray array;
    jint* p;
    jint mode;
    IntArg(JNIEnv* env, jintArray a, bool write = false) : env(env), array(a), p(env->GetIntArrayElements(a, nullptr)), mode(write ? 0 : JNI_ABORT) {
        if (!p) throw std::bad_alloc();
    }
    ~IntArg() { env->ReleaseIntArrayElements(array, p, mode); }
};

// Held only for one short band of rows
struct Pinned {
    JNIEnv* env;
    jarray array;
    void* p;
    jint mode;
    Pinned(JNIEnv* env, jarray a, bool write = false) : env(env), array(a), p(env->GetPrimitiveArrayCritical(a, nullptr)), mode(write ? 0 : JNI_ABORT) {}
    ~Pinned() { if (p) env->ReleasePrimitiveArrayCritical(array, p, mode); }
};

extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_merge(
    JNIEnv* env, jclass, jobjectArray buffers, jint stride, jint width, jint height, jfloatArray black, jfloat white, jfloat noiseS, jfloat noiseO,
    jint reference, jfloatArray sum, jfloatArray weight, jfloatArray light) {
    try {
        PoolUser user;
        FloatArg each(env, light);
        std::vector<Frame> frames;
        for (int i = 0; i < env->GetArrayLength(buffers); i++) {
            jobject b = env->GetObjectArrayElement(buffers, i);
            auto* p = (const uint8_t*)env->GetDirectBufferAddress(b);
            if (!p || env->GetDirectBufferCapacity(b) < (jlong)stride * (height - 1) + width * 2) throw std::runtime_error("A RAW frame is too small");
            frames.push_back({p, stride});
            if (each.p) frames.back() = {p, stride, each.p[3 * i], each.p[3 * i + 1], each.p[3 * i + 2]};
            env->DeleteLocalRef(b);
        }
        FloatArg k(env, black), s(env, sum, true), w(env, weight, true);
        Merge m{width, height, {k.p[0], k.p[1], k.p[2], k.p[3]}, white, noiseS, noiseO, s.p, w.p, {}, each.p != nullptr};
        m.run(frames, reference);
    } catch (...) {
        raise(env);
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_develop(
    JNIEnv* env, jclass, jfloatArray image, jint width, jint height, jfloat frames, jfloatArray weights, jintArray cfa, jintArray plane, jfloatArray wb,
    jfloatArray matrix, jfloat noiseS, jfloat noiseO, jint mapColumns, jint mapRows, jfloatArray map, jfloatArray params, jintArray out) {
    try {
        PoolUser user;
        FloatArg im(env, image), we(env, weights), w(env, wb), mx(env, matrix), mp(env, map), pr(env, params);
        IntArg c(env, cfa), pl(env, plane), o(env, out, true);
        Develop d;
        d.w = width;
        d.h = height;
        d.image = im.p;
        d.weights = we.p;
        d.frames = frames;
        for (int i = 0; i < 4; i++) {
            d.cfa[i] = c.p[i];
            d.plane[i] = pl.p[i];
            d.wb[i] = w.p[i];
        }
        for (int i = 0; i < 9; i++) d.matrix[i] = mx.p[i];
        d.noiseS = noiseS;
        d.noiseO = noiseO;
        d.mapColumns = mapColumns;
        d.mapRows = mapRows;
        d.map = mp.p;
        d.gain = pr.p[0];
        d.localTone = pr.p[1];
        d.denoise = pr.p[2];
        d.contrast = pr.p[3];
        d.out = o.p;
        d.run();
    } catch (...) {
        raise(env);
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_renderRows(
    JNIEnv* env, jclass, jintArray source, jint srcW, jint srcH, jfloatArray table, jint tableSize, jint frameX, jint frameY, jint frameW, jint frameH,
    jfloat amount, jfloat cell, jfloat vignette, jfloat grain, jint seed, jint from, jint until, jintArray target) {
    Pinned s(env, source), t(env, table), o(env, target, true);
    if (!s.p || !t.p || !o.p) return;
    auto* src = (const int32_t*)s.p;
    auto* lut = (const float*)t.p;
    auto* out = (int32_t*)o.p;
    const float halfW = frameW / 2.f, halfH = frameH / 2.f;
    // the untouched original has nothing to look up
    bool same = tableSize == 2;
    for (int i = 0; same && i < 24; i++) same = lut[i] == (float)(i / 3 >> i % 3 & 1);
    auto light = [](int32_t v) { return 0.2126f * (v >> 20 & 1023) + 0.7152f * (v >> 10 & 1023) + 0.0722f * (v & 1023); };
    // brightness of three rows, computed once per row instead of nine times per pixel
    Floats lines[3];
    int have = -2;
    auto fill = [&](Floats& a, int y) {
        a.resize(srcW);
        const int32_t* p = src + (size_t)min(max(y, 0), srcH - 1) * srcW;
        for (int x = 0; x < srcW; x++) a[x] = light(p[x]);
    };
    for (int row = from; row < until; row++) {
        const int sy = row + frameY;
        const int32_t* mid = src + (size_t)sy * srcW;
        if (amount > 0) {
            if (have == sy - 1) {
                std::swap(lines[0], lines[1]);
                std::swap(lines[1], lines[2]);
                fill(lines[2], sy + 1);
            } else for (int k = 0; k < 3; k++) fill(lines[k], sy - 1 + k);
            have = sy;
        }
        for (int col = 0; col < frameW; col++) {
            const int sx = col + frameX;
            const int32_t v = mid[sx];
            float c[3] = {(v >> 20 & 1023) / 1023.f, (v >> 10 & 1023) / 1023.f, (v & 1023) / 1023.f};
            if (amount > 0) {
                const int l = max(sx - 1, 0), r = min(sx + 1, srcW - 1);
                const float *a = lines[0].data(), *b = lines[1].data(), *d = lines[2].data();
                float around = (a[sx] + d[sx] + b[l] + b[r]) * 2 + a[l] + a[r] + d[l] + d[r];
                float detail = clamp((b[sx] - around / 12) / 1023 * amount, -0.06f, 0.06f);
                for (float& k : c) k += detail;
            }
            if (!same) sampleTable(lut, tableSize, c);
            if (vignette > 0) {
                float dx = (col + 0.5f - halfW) / halfW, dy = (row + 0.5f - halfH) / halfH, q = (dx * dx + dy * dy) / 2;
                float k = 1 - 0.55f * vignette * q * q;
                for (float& i : c) i *= k;
            }
            float add = hashed(sx, sy, seed) / 255;
            if (grain > 0) {
                float l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
                add += grainAt(col, row, cell, seed + 1) * GRAIN * grain * std::sqrt(max(0.f, 4 * l * (1 - l)));
            }
            int32_t argb = 255;
            for (float k : c) argb = (int32_t)((uint32_t)argb << 8) | min(max((int)((k + add) * 255 + 0.5f), 0), 255);
            out[(size_t)(row - from) * frameW + col] = argb;
        }
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_yuvRows(
    JNIEnv* env, jclass, jobject yBuffer, jint yStride, jobject uBuffer, jobject vBuffer, jint cStride, jint cStep, jint width, jint height, jint from, jint until,
    jintArray target) {
    auto* Y = (const uint8_t*)env->GetDirectBufferAddress(yBuffer);
    auto* U = (const uint8_t*)env->GetDirectBufferAddress(uBuffer);
    auto* V = (const uint8_t*)env->GetDirectBufferAddress(vBuffer);
    const int cw = width / 2, ch = height / 2;
    Floats us(cw), vs(cw);
    std::vector<uint8_t> line(width);
    Pinned o(env, target, true);
    if (!Y || !U || !V || !o.p) return;
    auto pack = [](float v) { return min(max((int)(v * (1023 / 255.f) + 0.5f), 0), 1023); };
    for (int row = from; row < until; row++) {
        memcpy(line.data(), Y + (size_t)row * yStride, width);
        float fy = clamp((row - 0.5f) / 2, 0, ch - 1.f);
        int c0 = (int)fy, c1 = min(c0 + 1, ch - 1);
        float ay = fy - c0;
        for (int i = 0; i < cw; i++) {
            size_t a = (size_t)c0 * cStride + i * cStep, b = (size_t)c1 * cStride + i * cStep;
            us[i] = U[a] * (1 - ay) + U[b] * ay - 128;
            vs[i] = V[a] * (1 - ay) + V[b] * ay - 128;
        }
        int32_t* out = (int32_t*)o.p + (size_t)row * width;
        for (int x = 0; x < width; x++) {
            float fx = clamp((x - 0.5f) / 2, 0, cw - 1.f);
            int x0 = (int)fx, x1 = min(x0 + 1, cw - 1);
            float ax = fx - x0, cb = us[x0] + (us[x1] - us[x0]) * ax, cr = vs[x0] + (vs[x1] - vs[x0]) * ax, l = line[x];
            out[x] = pack(l + 1.402f * cr) << 20 | pack(l - 0.344136f * cb - 0.714136f * cr) << 10 | pack(l + 1.772f * cb);
        }
    }
}
