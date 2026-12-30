// Several frames into one, as Merge.kt.
#pragma once

#include "align.h"

struct Frame {
    const uint8_t* data;
    int stride;
    float ratio = 1, noiseS = 0, noiseO = 0;  // as FrameLight in Merge.kt
    int index = 0, amount = 0;  // which one it is, and how much of the sensor's pattern it holds
};

static const float SHADE = 0.002f, SLACK = 0.1f, BLOWN = 0.95f, TINT = 0.03f;  // as in Merge.kt
static const int REACH = 3;

struct Merge {
    int width, height;
    float black[4], white, noiseS, noiseO, whiteLight[4], tints = 0;
    float *sum, *weight;
    bool bracketed = false;
    const int8_t* pattern = nullptr;  // as SensorPattern.kt
    int patternStride = 0;

    typedef std::vector<uint16_t, Reuse<uint16_t>> Numbers;

    /** A frame in fast memory, with everything needed to line it up. */
    struct Loaded {
        Frame frame;
        Numbers raw, blur;  // blur holds the sums of 3x3 blocks
        Gray gray, shown;   // shown only when it differs from gray
        Pyramid pyramid;
        Motion motion{1, 1};
        Floats placeX, placeY;  // where each tile of the darkest frame lies, to a fraction of a block
        Floats seen;            // shown() of every block, filled for the reference and the darkest frame
        float ratio = 1, inverse = 1, altS = 0, altO = 0, worth = 1;
        bool darkest = false;
        float shaken = 0;            // 1 when the hand shook differently than in the reference
        Floats alike;                // 0 for tiles that show another color than the reference. Empty when all are 1
        std::vector<uint8_t> moved;  // tiles in or beside which something moved by itself
    };

    /** What the pixels around one say about it, as Around in Merge.kt: their average, and how bright they are at most. */
    template <class At>
    std::pair<float, float> around(int x, int y, At at) const {
        const float own = whiteLight[(y & 1) * 2 + (x & 1)];
        float average = 0, most = 0, lit = 0, next = 0;
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) if (i || j) {
            const float far = at(x + 2 * i, y + 2 * j), away = (at(x + 3 * i, y + 3 * j) + at(x - 3 * i, y - 3 * j)) / 2;
            average += far * 0.125f;
            most = max(most, far);
            const float beside = (at(x + i, y + j) - away) * own / whiteLight[((y + j) & 1) * 2 + ((x + i) & 1)];
            if (beside > lit) { next = lit; lit = beside; } else next = max(next, beside);
        }
        if (next < lit * 0.25f) lit = next;  // a lamp shines on more than one of them
        return {average, max(most, average + lit)};
    }

    static int inside(int i, int size) { return i < 0 ? i + 6 : i >= size ? i - 6 : i; }

    /** Goes through the three outermost rows and columns, where some of the pixels around are missing. */
    template <class Use>
    void alongTheEdge(Use use) const {
        for (int y = 0; y < height; y++) {
            const bool whole = y < 3 || y >= height - 3;
            for (int x = 0; x < width; x++) {
                if (!whole && x == 3) x = width - 3;
                use(x, y);
            }
        }
    }

    // As in Merge.kt: one or two pixels far brighter than everything around them are the sensor's fault
    void findStuck(const Numbers& raw, int from, int until, float noiseS, float noiseO, std::vector<uint16_t>& odd, std::vector<std::pair<size_t, uint16_t>>& found) const {
        const float range = white - (black[0] + black[1] + black[2] + black[3]) / 4, floor = 6 * std::sqrt(noiseO) * range;
        for (int y = max(from, 3); y < min(until, height - 3); y++) {
            const uint16_t* a = &raw[(size_t)y * width];
            // a quick test for the whole row first; almost nothing passes it
            uint16_t* __restrict o = odd.data();
            uint16_t any = 0;
            const float b0 = black[(y & 1) * 2], b1 = black[(y & 1) * 2 + 1];
            const int low = (int)min(b0, b1), extra = (int)floor;
            const int16_t start = (int16_t)min(low + extra, 32767), shift = (int16_t)clamp((float)(low - 2 * (int)std::ceil(max(b0, b1)) + extra), -32767, 32767);
            if (white < 8192) {
                // sixteen bits are enough for these numbers
                for (int x = 2; x < width - 2; x++) {
                    int16_t v = (int16_t)a[x], sides = (int16_t)max(a[x - 2], a[x + 2]);
                    o[x] = (uint16_t)(((int16_t)(v - 2 * sides) > shift) & (v > start));
                    any |= o[x];
                }
            } else for (int x = 2; x < width - 2; x++) {
                int v = a[x], sides = max(a[x - 2], a[x + 2]);
                o[x] = (v > 2 * sides + shift) & (v > start);
                any |= o[x];
            }
            if (!any) continue;
            for (int x = 3; x < width - 3; x++) {
                if (!o[x]) continue;
                auto at = [&](int i, int j) { return raw[(size_t)j * width + i] - black[(j & 1) * 2 + (i & 1)]; };
                const float v = at(x, y);
                if (v <= 2 * max(max(at(x - 2, y), at(x + 2, y)), 0.f) + floor) continue;
                const float top = around(x, y, at).second;
                if (v <= 2 * top + 6 * std::sqrt(noiseS * range * top + noiseO * range * range)) continue;
                found.emplace_back((size_t)y * width + x, (uint16_t)((a[x - 2] + a[x + 2] + a[x - 2 * width] + a[x + 2 * width] + 2) / 4));
            }
        }
    }

    /** How many bits to drop so that four pixels together stay below 4096. */
    int spare() const {
        int s = 0;
        while (4 * white / (1 << s) > 4095) s++;
        return s;
    }

    /** Brightness of 2x2 blocks for one row of blocks. */
    void grayRow(const Numbers& raw, int y, uint16_t* __restrict o, int from, int until) const {
        const uint16_t *a = &raw[(size_t)2 * y * width], *b = a + width;
        const int drop = spare();
        int x = from;
#ifdef __aarch64__
        if (white < 8192) for (; x + 8 <= until; x += 8) {
            const uint16x8x2_t pa = vld2q_u16(a + 2 * x), pb = vld2q_u16(b + 2 * x);
            uint16x8_t s = vaddq_u16(vaddq_u16(pa.val[0], pa.val[1]), vaddq_u16(pb.val[0], pb.val[1]));
            vst1q_u16(o + x, vminq_u16(vshlq_u16(s, vdupq_n_s16((int16_t)-drop)), vdupq_n_u16(4095)));
        }
#endif
        if (white < 8192) for (; x < until; x++) o[x] = min<uint16_t>((uint16_t)(a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1]) >> drop, 4095);
        else for (x = from; x < until; x++) o[x] = (uint16_t)min((a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1]) >> drop, 4095);
    }

    /** As takeFrom in SensorPattern.kt. */
    void takePattern(uint16_t* __restrict v, int y, const Frame& f) const {
        const int8_t* __restrict p = pattern + (size_t)y * patternStride;
        const int32_t much = f.amount, from = y * 2584 + f.index * 2531, high = (int)white - 16, n = width;
        for (int32_t x = 0; x < n; x++) {
            const int32_t now = v[x], less = max(0, now - ((p[x] * much + ((x * 1597 + from) & 4095)) >> 12));
            v[x] = (uint16_t)(now < high ? less : now);
        }
    }

    /**
     * Copies a frame out of the camera's memory, which is slow to read, and prepares it for lining up. Each band of rows goes
     * through all steps while it is still in the processor's cache.
     */
    void load(const Frame& f, Loaded& l, float brightest) const {
        const int w = width / 2, h = height / 2, band = 32;
        const float s = bracketed ? f.noiseS : noiseS, o = bracketed ? f.noiseO : noiseO;
        l.frame = f;
        l.raw.resize((size_t)width * height);
        l.blur.resize((size_t)w * h);
        if (l.gray.w != w || l.gray.h != h) l.gray = Gray(w, h);
        std::vector<std::pair<size_t, uint16_t>> found;
        std::mutex guard;
        parallel(height, band, [&](int from, int until) {
            for (int y = from; y < until; y++) {
                memcpy(&l.raw[(size_t)y * width], f.data + (size_t)y * f.stride, (size_t)width * 2);
                if (pattern && f.amount) takePattern(&l.raw[(size_t)y * width], y, f);
            }
            std::vector<uint16_t> odd(width);
            std::vector<std::pair<size_t, uint16_t>> mine;
            // the first and last three rows of a band need the next band's rows, so they wait
            findStuck(l.raw, from + 3, until - 3, s, o, odd, mine);
            for (int y = from / 2; y < until / 2; y++) grayRow(l.raw, y, &l.gray.d[(size_t)y * w], 0, w);
            if (mine.empty()) return;
            std::lock_guard<std::mutex> hold(guard);
            found.insert(found.end(), mine.begin(), mine.end());
        });
        parallel(height / band + 1, 8, [&](int from, int until) {
            std::vector<uint16_t> odd(width);
            std::vector<std::pair<size_t, uint16_t>> mine;
            for (int k = from; k < until; k++) findStuck(l.raw, k * band - 3, k * band + 3, s, o, odd, mine);
            // the last band may be cut short
            if (until == height / band + 1 && height % band) findStuck(l.raw, max(height - 3, height / band * band + 3), height, s, o, odd, mine);
            std::lock_guard<std::mutex> hold(guard);
            found.insert(found.end(), mine.begin(), mine.end());
        });
        // changed only now, so the threads above never read a pixel while it changes
        for (auto& p : found) l.raw[p.first] = p.second;
        for (auto& p : found) {
            const int y = (int)(p.first / width) / 2, x = (int)(p.first % width) / 2;
            grayRow(l.raw, y, &l.gray.d[(size_t)y * w], x, x + 1);
        }

        const float times = bracketed ? brightest / f.ratio : 1;
        const bool same = times == 1;
        if (!same && (l.shown.w != w || l.shown.h != h)) l.shown = Gray(w, h);
        l.pyramid.full = same ? &l.gray : &l.shown;
        l.pyramid.less.clear();
        const bool deeper = goesOn(1, *l.pyramid.full);
        Gray half(deeper ? w / 2 : 0, deeper ? h / 2 : 0);
        const float k = (float)(1 << spare()), mean = (black[0] + black[1] + black[2] + black[3]) / 4;
        parallel(h, band, [&](int from, int until) {
            Numbers t(w);
            for (int y = from; y < until; y++) {
                const uint16_t *a = &l.gray.d[(size_t)max(y - 1, 0) * w], *b = &l.gray.d[(size_t)y * w], *c = &l.gray.d[(size_t)min(y + 1, h - 1) * w];
                for (int x = 0; x < w; x++) t[x] = (uint16_t)(a[x] + b[x] + c[x]);
                uint16_t* out = &l.blur[(size_t)y * w];
                for (int x = 1; x < w - 1; x++) out[x] = (uint16_t)(t[x - 1] + t[x] + t[x + 1]);
                out[0] = (uint16_t)(2 * t[0] + t[1]);
                out[w - 1] = (uint16_t)(2 * t[w - 1] + t[w - 2]);
                if (same) continue;
                // as gray() in Merge.kt: shown as bright as the brightest frame, for comparing positions only
                uint16_t* __restrict show = &l.shown.d[(size_t)y * w];
                const uint16_t *p = &l.raw[(size_t)2 * y * width], *q = p + width;
                const float dark = mean - mean * times, one = 1 / k;
                for (int x = 0; x < w; x++) {
                    const float upper = min(p[2 * x] * times + dark, white) + min(p[2 * x + 1] * times + dark, white);
                    const float lower = min(q[2 * x] * times + dark, white) + min(q[2 * x + 1] * times + dark, white);
                    show[x] = (uint16_t)(int)(max((upper + lower) * one, 0.f) + 0.5f);
                }
            }
            if (deeper) halveRows(*l.pyramid.full, half, from / 2, min(until, h / 2 * 2) / 2);
        });
        if (deeper) l.pyramid.less.push_back(std::move(half));
        complete(l.pyramid);
    }

    /** What lies between four neighbors. */
    static inline float between(const uint16_t* p, int row, float fx, float fy) {
        const float upper = p[0] + ((float)p[1] - p[0]) * fx, lower = p[row] + ((float)p[row + 1] - p[row]) * fx;
        return upper + (lower - upper) * fy;
    }

    /** As measuredRatio() in Merge.kt. */
    float measuredRatio(const Gray& ref, const Gray& alt, const Loaded& l, float claimed) const {
        const float k = (float)(1 << spare()), black4 = (black[0] + black[1] + black[2] + black[3]) / k, one = 1 / (4 * white / k - black4);
        const Motion& m = l.motion;
        double a = 0, r = 0;
        for (int y = 2; y < ref.h - 2; y += 2) for (int x = 2; x < ref.w - 2; x += 4) {
            const int t = min(y / 16, m.rows - 1) * m.columns + min(x / 16, m.columns - 1);
            // a whole block may be off by a pixel, which on a slope looks like another brightness
            const float px = l.darkest ? l.placeX[t] : (float)m.x[t], py = l.darkest ? l.placeY[t] : (float)m.y[t];
            const int wx = (int)std::floor(px), wy = (int)std::floor(py), ax = x + wx, ay = y + wy;
            if (ax < 0 || ay < 0 || ax >= ref.w - 1 || ay >= ref.h - 1) continue;
            float v = (between(&alt.d[(size_t)ay * ref.w + ax], ref.w, px - wx, py - wy) - black4) * one;
            float u = (ref.d[(size_t)y * ref.w + x] - black4) * one;
            if (u < 0.02f || u > 0.48f) continue;
            const uint16_t* here = &ref.d[(size_t)y * ref.w + x];
            if ((std::abs(here[2] - here[-2]) + std::abs(here[2 * ref.w] - here[-2 * ref.w])) * one > 0.15f * u) continue;
            a += v;
            r += u;
        }
        float measured = r > 1 ? (float)(a / r) : claimed;
        return measured / claimed >= 0.8f && measured / claimed <= 1.25f ? measured : claimed;
    }

    /** Measures where the darkest frame lies to a fraction of a block, as in Merge.kt. */
    void placeExactly(const Gray& ref, const Gray& alt, Loaded& l, const std::vector<uint8_t>& lost) const {
        Motion& m = l.motion;
        const int w = ref.w, h = ref.h, n = m.columns * m.rows;
        auto left = [&](int t) { return min(t % m.columns * TILE, max(0, w - TILE)); };
        auto top = [&](int t) { return min(t / m.columns * TILE, max(0, h - TILE)); };
        auto around = [&](int t, int reach, auto use) {
            const int cx = t % m.columns, cy = t / m.columns;
            for (int ty = max(cy - reach, 0); ty <= min(cy + reach, m.rows - 1); ty++) for (int tx = max(cx - reach, 0); tx <= min(cx + reach, m.columns - 1); tx++)
                if (!lost[ty * m.columns + tx]) use(ty * m.columns + tx, tx - cx, ty - cy);
        };
        // a tile that sees one straight edge may slide along it unnoticed. If the way its neighbors went fits it about as well, it goes there
        const std::vector<int> foundX = m.x, foundY = m.y;
        parallel(n, m.columns, [&](int from, int until) {
            for (int t = from; t < until; t++) if (!lost[t]) {
                int xs[25], ys[25], count = 0;
                around(t, 2, [&](int i, int, int) {
                    xs[count] = foundX[i];
                    ys[count++] = foundY[i];
                });
                std::nth_element(xs, xs + count / 2, xs + count);
                std::nth_element(ys, ys + count / 2, ys + count);
                const int mx = xs[count / 2], my = ys[count / 2];
                if (std::abs(mx - foundX[t]) <= 1 && std::abs(my - foundY[t]) <= 1) continue;
                auto misfit = [&](int dx, int dy) { return difference(ref, alt, left(t), top(t), min(left(t) + TILE, w), min(top(t) + TILE, h), dx, dy, 1, NONE); };
                float least = NONE;
                int bx = mx, by = my;
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    const float d = misfit(mx + dx, my + dy);
                    if (d < least) least = d, bx = mx + dx, by = my + dy;
                }
                const float alone = misfit(foundX[t], foundY[t]);
                if (alone < NONE && least > 1.5f * alone + 0.002f / unit) continue;
                m.x[t] = bx;
                m.y[t] = by;
            }
        });
        Floats& px = l.placeX;
        Floats& py = l.placeY;
        px.assign(m.x.begin(), m.x.end());
        py.assign(m.y.begin(), m.y.end());
        const float stay = 0.002f / (unit * unit);
        Floats sums((size_t)5 * n);
        for (int pass = 0; pass < 2; pass++) {
            parallel(n, m.columns, [&](int from, int until) {
                for (int t = from; t < until; t++) {
                    float a = 0, b = 0, c = 0, p = 0, q = 0;
                    const int fx = (int)std::floor(px[t]), fy = (int)std::floor(py[t]), x0 = max(max(left(t), 1), 1 - fx), x1 = min(min(left(t) + TILE, w - 1), w - 2 - fx);
                    const float ax = px[t] - fx, ay = py[t] - fy, k0 = (1 - ax) * (1 - ay), k1 = ax * (1 - ay), k2 = (1 - ax) * ay, k3 = ax * ay;
                    if (!lost[t]) for (int y = max(max(top(t), 1), 1 - fy); y < min(min(top(t) + TILE, h - 1), h - 2 - fy); y += 2 - pass) {  // every second row is enough to start with
                        const uint16_t *r = &ref.d[(size_t)y * w], *u = r - w, *d = r + w, *v = &alt.d[(size_t)(y + fy) * w] + fx, *z = v + w;
                        for (int x = x0; x < x1; x++) {
                            const float gx = (float)((int)r[x + 1] - r[x - 1]) * 0.5f, gy = (float)((int)d[x] - u[x]) * 0.5f;
                            const float e = (float)v[x] * k0 + (float)v[x + 1] * k1 + (float)z[x] * k2 + (float)z[x + 1] * k3 - (float)r[x];
                            a += gx * gx;
                            b += gx * gy;
                            c += gy * gy;
                            p += gx * e;
                            q += gy * e;
                        }
                    }
                    float* o = &sums[(size_t)5 * t];
                    o[0] = a, o[1] = b, o[2] = c, o[3] = p, o[4] = q;
                }
            });
            const Floats x = px, y = py;
            for (int t = 0; t < n; t++) if (!lost[t]) {
                // without anything to go by it stays where it is
                float a = stay, b = 0, c = stay, p = stay * x[t], q = stay * y[t];
                around(t, 1, [&](int i, int dx, int dy) {
                    if (std::fabs(x[i] - x[t]) > 1.5f || std::fabs(y[i] - y[t]) > 1.5f) return;
                    const float k = (dx == 0 ? 1.f : 0.5f) * (dy == 0 ? 1.f : 0.5f), *o = &sums[(size_t)5 * i];
                    a += k * o[0];
                    b += k * o[1];
                    c += k * o[2];
                    p += k * (o[0] * x[i] + o[1] * y[i] - o[3]);
                    q += k * (o[1] * x[i] + o[2] * y[i] - o[4]);
                });
                const float det = a * c - b * b;
                px[t] = clamp((c * p - b * q) / det, m.x[t] - 1.5f, m.x[t] + 1.5f);
                py[t] = clamp((a * q - b * p) / det, m.y[t] - 1.5f, m.y[t] + 1.5f);
            }
        }
    }

    /**
     * Finds out exactly where the darkest frame lies. Tiles with next to nothing but blown out pixels in the reference
     * follow what is around them, as in Merge.kt.
     */
    void place(const Loaded& ref, Loaded& l) const {
        Motion& m = l.motion;
        const int w = width / 2, h = height / 2, n = m.columns * m.rows;
        std::vector<uint8_t> lost(n), known(n);
        const float limit = BLOWN / scale[0] + black[0];
        parallel(m.rows, 4, [&](int from, int until) {
            for (int t = from * m.columns; t < until * m.columns; t++) {
                const int x0 = min(t % m.columns * TILE, max(0, w - TILE)), y0 = min(t / m.columns * TILE, max(0, h - TILE));
                int blown = 0, all = 0;
                for (int y = y0; y < min(y0 + TILE, h); y += 2) {
                    const uint16_t *a = &ref.raw[(size_t)2 * y * width], *b = a + width;
                    for (int x = x0; x < min(x0 + TILE, w); x += 2) {
                        all++;
                        blown += max(max(a[2 * x], a[2 * x + 1]), max(b[2 * x], b[2 * x + 1])) >= limit;
                    }
                }
                lost[t] = 16 * blown > 15 * all;
            }
        });
        placeExactly(ref.pyramid[0], l.pyramid[0], l, lost);
        std::vector<int> all;
        Floats &x = l.placeX, &y = l.placeY;
        for (int i = 0; i < n; i++) {
            known[i] = !lost[i];
            if (lost[i]) all.push_back(i);
        }
        if (all.empty() || (int)all.size() == n) return;
        auto average = [&](int i) {
            int count = 0;
            float sx = 0, sy = 0;
            const int tx = i % m.columns, ty = i / m.columns;
            auto ask = [&](bool there, int j) {
                if (!there || !known[j]) return;
                count++;
                sx += x[j];
                sy += y[j];
            };
            ask(tx > 0, i - 1);
            ask(tx < m.columns - 1, i + 1);
            ask(ty > 0, i - m.columns);
            ask(ty < m.rows - 1, i + m.columns);
            if (!count) return false;
            x[i] = sx / count;
            y[i] = sy / count;
            return true;
        };
        for (std::vector<int> left = all, done, rest; !left.empty(); left.swap(rest)) {
            done.clear();
            rest.clear();
            for (int i : left) (average(i) ? done : rest).push_back(i);
            if (done.empty()) break;
            for (int i : done) known[i] = 1;
        }
        for (int k = 0; k < 20; k++) for (int i : all) average(i);
        for (int i : all) {
            m.x[i] = (int)std::floor(x[i] + 0.5f);
            m.y[i] = (int)std::floor(y[i] + 0.5f);
        }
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
                int line = 0;
                for (int x = 0; x < width / 2; x++) block[x] = a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1];
                for (int x = 1; x < width / 2; x++) line += std::abs(block[x] - block[x - 1]);
                sum += line;
            }
            total += sum;
        });
        return total;
    }

    static constexpr int TILE = 16, BAND = 16, TOGETHER = 4;
    float refInverse = 1, refS = 0, refO = 0, anchor = 1, fade[TILE], scale[4], blurScale = 0, blurZero = 0, mean4 = 0, unit = 0;
    Work noise, clear;

    float worthOf(const Frame& f) const { return bracketed ? 1e-6f / (f.noiseS * SHADE / f.ratio + f.noiseO / (f.ratio * f.ratio)) : 1; }

    /** Average brightness of 3x3 blocks of the reference in the light of the darkest frame, for one row. */
    void hereRow(const Loaded& ref, int y, float* __restrict o) const {
        const int w = width / 2;
        const uint16_t* b = &ref.blur[(size_t)y * w];
        const float k = blurScale * refInverse, zero = blurZero * refInverse;
        int x = 0;
#if defined(__aarch64__) || defined(__SSE2__)
        const f4 vk = splat4(k), vz = splat4(zero);
        for (; x + 4 <= w; x += 4) store4(o + x, sub4(mul4(u16_4(b + x), vk), vz));
#endif
        for (; x < w; x++) o[x] = (float)b[x] * k - zero;
    }

    /** Where the reference is open: lowest value within two blocks, then the average within two, for a band of rows. */
    void clearBand(const Loaded& ref, int from, int until) {
        const int w = width / 2, h = height / 2, top = max(0, from - 4), n = min(h, until + 4) - top;
        const float zero = black[0], one = scale[0];
        Work a((size_t)w * n), t((size_t)w * n), edge(w + 4);
        bool blown = false;
        for (int y = 0; y < n; y++) {
            const uint16_t *p = &ref.raw[(size_t)2 * (y + top) * width], *q = p + width;
            float* c = &a[(size_t)y * w];
            const uint16_t limit = (uint16_t)min((int)(0.85f / one + zero), 65535);  // up to here a pixel is fully open
            uint16_t seen = 0;
            for (int x = 0; x < 2 * w; x++) seen = max(seen, max(p[x], q[x]));
            if (seen <= limit) {
                std::fill(c, c + w, 1.f);
                continue;
            }
            blown = true;
            for (int x = 0; x < w; x++) {
                int most = max(max(p[2 * x], p[2 * x + 1]), max(q[2 * x], q[2 * x + 1]));
                c[x] = min(max((0.95f - (most - zero) * one) * 10, 0.f), 1.f);
            }
        }
        if (!blown) return std::fill(&clear[(size_t)from * w], &clear[(size_t)from * w] + (size_t)(until - from) * w, 1.f);
        auto pass = [&](const Work& in, Work& out, bool across, bool lowest) {
            for (int y = 0; y < n; y++) {
                const float* p[5];
                float* o = &out[(size_t)y * w];
                if (across) {
                    memcpy(&edge[2], &in[(size_t)y * w], w * sizeof(float));
                    edge[0] = edge[1] = edge[2];
                    edge[w + 2] = edge[w + 3] = edge[w + 1];
                    for (int k = 0; k < 5; k++) p[k] = &edge[k];
                } else for (int k = 0; k < 5; k++) p[k] = &in[(size_t)min(max(y + k - 2, 0), n - 1) * w];
                if (lowest) for (int x = 0; x < w; x++) o[x] = min(min(min(p[0][x], p[1][x]), min(p[2][x], p[3][x])), p[4][x]);
                else for (int x = 0; x < w; x++) o[x] = (p[0][x] + p[1][x] + p[2][x] + p[3][x] + p[4][x]) * 0.2f;
            }
        };
        pass(a, t, true, true);
        pass(t, a, false, true);
        pass(a, t, true, false);
        pass(t, a, false, false);
        memcpy(&clear[(size_t)from * w], &a[(size_t)(from - top) * w], (size_t)(until - from) * w * sizeof(float));
    }

    /** How well the colors of a frame moved by [mx], [my] fit in one square, 0 to 1. Only what is as bright as the reference counts. */
    float sameColor(const Loaded& ref, const Loaded& l, int left, int top, int mx, int my) const {
        const int w = width / 2, h = height / 2;
        const float light = refS + l.altS, still = refO + l.altO, half = light / 2, rest = still / 2;
        const uint16_t limit = (uint16_t)min((int)(0.85f / scale[0] + black[0]), 65535);
        const float k = blurScale * refInverse, zero = blurZero * refInverse, altK = blurScale * l.inverse, shift = blurZero * l.inverse - zero;
        const int x0 = max(max(left, 0), -mx), n = min(min(left + TILE, w), w - mx) - x0;
        if (n <= 0) return 1;
        uint32_t r[4] = {0, 0, 0, 0}, o[4] = {0, 0, 0, 0}, count = 0;
        for (int y = top < 0 ? top + 12 : top + 4; y < min(top + TILE, h); y += 8) {  // the same rows as in Merge.kt
            if (y + my < 0 || y + my >= h) continue;
            const uint16_t *rb = &ref.blur[(size_t)y * w] + x0, *ab = &l.blur[(size_t)(y + my) * w] + mx + x0;
            const uint16_t *a = &ref.raw[(size_t)2 * y * width] + 2 * x0, *b = a + width, *c = &l.raw[(size_t)2 * (y + my) * width] + 2 * (mx + x0), *d = c + width;
            int32_t near[TILE];
            uint16_t in[TILE];
            for (int x = 0; x < n; x++) {
                const float here = rb[x] * k - zero, off = ab[x] * altK - shift - rb[x] * k;
                near[x] = -(int32_t)(off * off <= half * max(here, 0.f) + rest);
            }
            for (int x = 0; x < n; x++) {
                const uint16_t most = max(max(max(a[2 * x], a[2 * x + 1]), max(b[2 * x], b[2 * x + 1])), max(max(c[2 * x], c[2 * x + 1]), max(d[2 * x], d[2 * x + 1])));
                in[x] = (uint16_t)near[x] & (uint16_t)-(most <= limit);
            }
            for (int x = 0; x < n; x++) count += in[x] & 1;
            auto add = [&](const uint16_t* p, uint32_t& even, uint32_t& odd) {
                uint32_t e = 0, u = 0;
                for (int x = 0; x < n; x++) e += (uint16_t)(p[2 * x] & in[x]), u += (uint16_t)(p[2 * x + 1] & in[x]);
                even += e, odd += u;
            };
            add(a, r[0], r[1]);
            add(b, r[2], r[3]);
            add(c, o[0], o[1]);
            add(d, o[2], o[3]);
        }
        if (count < 4) return 1;
        float refSum[4], altSum[4], refAll = 0, altAll = 0, worst = 1;
        for (int p = 0; p < 4; p++) {
            refAll += refSum[p] = (r[p] - count * black[p]) * scale[p] * refInverse;
            altAll += altSum[p] = (o[p] - count * black[p]) * scale[p] * l.inverse;
        }
        if (altAll <= 0 || refAll <= 0) return 1;
        for (int p = 0; p < 4; p++) {
            const float apart = altSum[p] * refAll / altAll - refSum[p], tint = TINT * refSum[p];
            worst = max(worst, apart * apart / (tint * tint + 6 * (light * max(refSum[p], 0.f) + count * still)));
        }
        return 2 - min(worst, 2.f);
    }

    /** Which tiles show the same color as the reference, as in Merge.kt. */
    void compareColors(const Loaded& ref, Loaded& l) const {
        const Motion& m = l.motion;
        // each square belongs to the four tiles around it, which mostly went the same way
        const int across = m.columns + 1;
        Floats fits((size_t)4 * across * (m.rows + 1), 1);
        std::atomic<bool> any{false};
        parallel(m.rows + 1, 4, [&](int from, int until) {
            for (int y = from; y < until; y++) for (int x = 0; x < across; x++) {
                float* fit = &fits[(size_t)4 * (y * across + x)];
                int mx[4], my[4];
                for (int i = 0; i < 4; i++) {
                    const int tx = x - 1 + i % 2, ty = y - 1 + i / 2;
                    mx[i] = 1 << 20;
                    my[i] = 0;
                    if (tx < 0 || ty < 0 || tx >= m.columns || ty >= m.rows) continue;
                    mx[i] = m.x[ty * m.columns + tx];
                    my[i] = m.y[ty * m.columns + tx];
                    int same = 0;
                    while (mx[same] != mx[i] || my[same] != my[i]) same++;
                    fit[i] = same < i ? fit[same] : sameColor(ref, l, x * TILE - TILE / 2, y * TILE - TILE / 2, mx[i], my[i]);
                    if (fit[i] < 1) any = true;
                }
            }
        });
        l.alike.clear();
        if (!any) return;
        l.alike.assign(m.x.size(), 1);
        for (int y = 0; y <= m.rows; y++) for (int x = 0; x < across; x++) for (int i = 0; i < 4; i++) {
            const int tx = x - 1 + i % 2, ty = y - 1 + i / 2;
            if (tx < 0 || ty < 0 || tx >= m.columns || ty >= m.rows) continue;
            float& own = l.alike[ty * m.columns + tx];
            own = min(own, fits[(size_t)4 * (y * across + x) + i]);
        }
    }

    /** The reference alone, for one row of blocks. */
    void startRow(const Loaded& ref, int y, const float* here) {
        const int w = width / 2;
        const float worth = ref.worth, z0 = black[0], z1 = black[1], z2 = black[2], z3 = black[3];
        float *k = weight + (size_t)y * w, *__restrict top = sum + (size_t)2 * y * width, *__restrict low = top + width;
        const uint16_t *a = &ref.raw[(size_t)2 * y * width], *b = a + width;
        if (bracketed) {
            float* n = &noise[(size_t)y * w];
            int i = 0;
#if defined(__aarch64__) || defined(__SSE2__)
            const f4 ww = splat4(worth * worth), vs = splat4(refS), vo = splat4(refO), z = splat4(0);
            for (; i + 4 <= w; i += 4) store4(n + i, mul4(ww, add4(mul4(vs, max4(load4(here + i), z)), vo)));
#endif
            for (; i < w; i++) n[i] = worth * worth * (refS * max(here[i], 0.f) + refO);
        }
        std::fill(k, k + w, worth);
        const float t = worth * refInverse;
        int x = 0;
#if defined(__aarch64__) || defined(__SSE2__)
        const f4 vt = splat4(t);
        for (; x + 4 <= w; x += 4) {
            f4 a0, a1, b0, b1;
            bayer4(a + 2 * x, a0, a1);
            bayer4(b + 2 * x, b0, b1);
            storeBayer8(top + 2 * x, mul4(mul4(sub4(a0, splat4(z0)), splat4(scale[0])), vt), mul4(mul4(sub4(a1, splat4(z1)), splat4(scale[1])), vt));
            storeBayer8(low + 2 * x, mul4(mul4(sub4(b0, splat4(z2)), splat4(scale[2])), vt), mul4(mul4(sub4(b1, splat4(z3)), splat4(scale[3])), vt));
        }
#endif
        for (; x < w; x++) {
            top[2 * x] = (a[2 * x] - z0) * scale[0] * t;
            top[2 * x + 1] = (a[2 * x + 1] - z1) * scale[1] * t;
            low[2 * x] = (b[2 * x] - z2) * scale[2] * t;
            low[2 * x + 1] = (b[2 * x + 1] - z3) * scale[3] * t;
        }
    }

    /** One more frame for one row of blocks. [allowed] and [alone] say how much it may differ. */
    void addRow(const Loaded& ref, const Loaded& l, int y, const float* here, const float* allowed, const float* alone) {
        const int w = width / 2, h = height / 2, tile = TILE;
        const Motion& motion = l.motion;
        const Numbers& raw = l.raw;
        float *top = sum + (size_t)2 * y * width, *low = top + width, *wy = weight + (size_t)y * w;
        const int yy = y + tile / 2, ty = yy / tile - 1;
        const float fy = fade[yy % tile];
        const int ty0 = min(max(ty, 0), motion.rows - 1), ty1 = min(ty + 1, motion.rows - 1);
        // between two tile centers the same four tiles apply
        for (int start = -tile / 2; start < w; start += tile) {
            const int tx = (start + tile / 2) / tile - 1, x0 = max(start, 0), tx0 = min(max(tx, 0), motion.columns - 1), tx1 = min(tx + 1, motion.columns - 1);
            const int at[4] = {ty0 * motion.columns + tx0, ty0 * motion.columns + tx1, ty1 * motion.columns + tx0, ty1 * motion.columns + tx1};
            auto alike = [&](int k) { return motion.x[k] == motion.x[at[0]] && motion.y[k] == motion.y[at[0]]; };
            const bool same = alike(at[1]) && alike(at[2]) && alike(at[3]);
            int x1 = min(start + tile, w);
            const float* own = l.alike.empty() ? nullptr : l.alike.data();
            const bool tinted = own && min(min(own[at[0]], own[at[1]]), min(own[at[2]], own[at[3]])) < 1;
            // hands usually move the whole picture alike, so go on for as long as the tiles agree
            if (same && !tinted) while (x1 < w) {
                const int next = min((x1 + tile / 2) / tile, motion.columns - 1);
                if (!alike(ty0 * motion.columns + next) || !alike(ty1 * motion.columns + next)) break;
                if (own && min(own[ty0 * motion.columns + next], own[ty1 * motion.columns + next]) < 1) break;
                start += tile;
                x1 = min(x1 + tile, w);
            }
            for (int k = 0; k < (same ? 1 : 4); k++) {
                const int mx = motion.x[at[k]], ay = y + motion.y[at[k]];
                if (ay < 0 || ay >= h) continue;
                float mixed[tile];
                const float across = k < 2 ? 1 - fy : fy;
                if (!same) for (int i = 0; i < tile; i++) mixed[i] = (k & 1 ? fade[i] : 1 - fade[i]) * across * (tinted ? own[at[k]] : 1);
                else if (tinted) for (int i = 0; i < tile; i++) mixed[i] = (own[at[0]] * (1 - fy) + own[at[2]] * fy) * (1 - fade[i]) + (own[at[1]] * (1 - fy) + own[at[3]] * fy) * fade[i];
                const int xa = max(x0, -mx), xb = min(x1, w - mx);
                if (xb <= xa) continue;
                // the average of 3x3 blocks shows what moved, one block alone shows fine texture that does not line up
                const uint16_t *ab = &l.blur[(size_t)ay * w] + mx, *ag = &l.gray.d[(size_t)ay * w] + mx, *rg = &ref.gray.d[(size_t)y * w];
                const uint16_t *a = &raw[(size_t)2 * ay * width] + 2 * mx, *b = a + width;
                if (same && !tinted) add<true>(l, xa, xb, 0, mixed, a, b, ab, ag, rg, here, allowed, alone, top, low, wy, y);
                else add<false>(l, xa, xb, start, mixed, a, b, ab, ag, rg, here, allowed, alone, top, low, wy, y);
            }
        }
    }

    /** Fades out before a pixel is blown out, as open() in Merge.kt. */
    static inline float open(float value) { return min(max((0.95f - value) * 10, 0.f), 1.f); }

    static float tolerance(float seen) { return 0.15f * seen + 0.01f; }

    /** The average of the block at [p], every color cut off where the reference is full. [times] is the light of the reference over this frame's. */
    float shown(const uint16_t* p, float times) const {
        return (min((p[0] - black[0]) * scale[0] * times, 1.f) + min((p[1] - black[1]) * scale[1] * times, 1.f) + min((p[width] - black[2]) * scale[2] * times, 1.f) +
                min((p[width + 1] - black[3]) * scale[3] * times, 1.f)) / 4;
    }

    /** How far [value] lies outside everything a frame shows up to [reach] blocks around a place, from shown() already worked out. */
    float beyondSeen(const Floats& seen, float value, float px, float py, int reach) const {
        const int w = width / 2, h = height / 2, mx = (int)(px + 0.5f), my = (int)(py + 0.5f);
        float low = 1e9f, high = 0;
        for (int y = max(my - reach, 0); y <= min(my + reach, h - 1); y++) for (int x = max(mx - reach, 0); x <= min(mx + reach, w - 1); x++) {
            const float v = seen[(size_t)y * w + x];
            low = min(low, v);
            high = max(high, v);
        }
        return max(max(low - value, value - high), 0.f);
    }

    /** shown() of every block, as in Merge.kt. [times] is 1 for the reference. */
    void fillSeen(const Numbers& raw, float times, Floats& out) const {
        const int w = width / 2, h = height / 2;
        out.resize((size_t)w * h);
        parallel(h, BAND, [&](int from, int until) {
            for (int y = from; y < until; y++) {
                const uint16_t* p = &raw[(size_t)2 * y * width];
                float* o = &out[(size_t)y * w];
                for (int x = 0; x < w; x++) o[x] = shown(p + 2 * x, times);
            }
        });
    }

    /** Finds out whether the hand shook differently in the reference and the darkest frame, and where something moved by itself. As in Merge.kt. */
    void compare(const Loaded& ref, Loaded& l) const {
        const int w = width / 2, h = height / 2, tile = TILE, columns = l.motion.columns, rows = l.motion.rows, n = columns * rows;
        const float *X = l.placeX.data(), *Y = l.placeY.data();
        // smearing an edge makes it less steep. Summed up per tile, upright edges first, then level ones
        std::vector<int> edges((size_t)2 * n), still(n);
        const int limit = (int)std::ceil(BLOWN / scale[0] + black[0]);
        Floats here((size_t)2 * n), there((size_t)2 * n);
        std::vector<uint8_t> found(n);
        // every row of tiles by itself, so no two threads count for the same tile. The last one may be longer
        parallel(rows, 1, [&](int from, int until) {
            for (int y = from * tile + 1; y < (until == rows ? h - 1 : until * tile); y += 2) {
                const float* c = &clear[(size_t)y * w];
                const int yy = y + tile / 2, ty = yy / tile - 1, ty0 = min(max(ty, 0), rows - 1), ty1 = min(ty + 1, rows - 1);
                const float fy = fade[yy % tile];
                for (int x = 1; x < w - 1; x += 2) {
                    if (c[x] >= 1) continue;
                    const int xx = x + tile / 2, tx = xx / tile - 1, tx0 = min(max(tx, 0), columns - 1), tx1 = min(tx + 1, columns - 1);
                    const float fx = fade[xx % tile];
                    const int k[4] = {ty0 * columns + tx0, ty0 * columns + tx1, ty1 * columns + tx0, ty1 * columns + tx1}, near = k[(fx > 0.5f ? 1 : 0) + (fy > 0.5f ? 2 : 0)];
                    auto range = [&](const float* p) { return max(max(p[k[0]], p[k[1]]), max(p[k[2]], p[k[3]])) - min(min(p[k[0]], p[k[1]]), min(p[k[2]], p[k[3]])); };
                    auto between = [&](const float* p) {
                        const float upper = p[k[0]] + (p[k[1]] - p[k[0]]) * fx, lower = p[k[2]] + (p[k[3]] - p[k[2]]) * fx;
                        return upper + (lower - upper) * fy;
                    };
                    const bool together = range(X) <= 1 && range(Y) <= 1;
                    const float px = clamp(x + (together ? between(X) : X[near]), 0, w - 1.f), py = clamp(y + (together ? between(Y) : Y[near]), 0, h - 1.f);
                    const int oy = min(max((int)(py + 0.5f), 1), h - 2), ox = min(max((int)(px + 0.5f), 1), w - 2);
                    const uint16_t* o = &l.raw[(size_t)2 * oy * width + 2 * ox];
                    const float seen = ref.seen[(size_t)y * w + x], own = l.seen[(size_t)oy * w + ox];
                    const int t = min(y / tile, rows - 1) * columns + min(x / tile, columns - 1);
                    still[t] += max(max(o[0], o[1]), max(o[width], o[width + 1])) >= limit;
                    if (std::fabs(own - seen) > tolerance(seen) && beyondSeen(l.seen, seen, px, py, REACH) > 0.3f * seen + 0.02f) found[t] = 1;
                    // between tiles that went different ways something moved, which says nothing about the hand
                    if (together) for (int way = 0; way < 2; way++) {
                        const int step = way ? w : 1;
                        const float p = ref.seen[(size_t)y * w + x + step] - ref.seen[(size_t)y * w + x - step];
                        const float q = l.seen[(size_t)oy * w + ox + step] - l.seen[(size_t)oy * w + ox - step];
                        if (max(std::fabs(p), std::fabs(q)) <= tolerance(seen)) continue;
                        edges[t + way * n]++;
                        here[t + way * n] += p * p;
                        there[t + way * n] += q * q;
                    }
                }
            }
        });
        l.moved.assign(n, 0);
        for (int t = 0; t < n; t++) if (found[t]) for (int y = max(t / columns - 1, 0); y <= min(t / columns + 1, rows - 1); y++) for (int x = max(t % columns - 1, 0); x <= min(t % columns + 1, columns - 1); x++)
            l.moved[y * columns + x] = 1;
        // a shake is everywhere and makes one frame the softer one, so the middle one of all tiles tells
        float middle = 0;
        for (int way = 0; way < 2; way++) {
            Floats steeper;
            for (int t = 0; t < n; t++) if (!l.moved[t] && edges[t + way * n] >= 4) steeper.push_back(std::log2((there[t + way * n] + 1e-3f) / (here[t + way * n] + 1e-3f)));
            if (steeper.empty()) continue;
            std::nth_element(steeper.begin(), steeper.begin() + steeper.size() / 2, steeper.end());
            middle = max(middle, std::fabs(steeper[steeper.size() / 2]));
        }
        l.shaken = clamp((middle - 0.22f) / 0.12f, 0, 1);
        int full = 0;
        for (int t : still) full += t;
        watch.note("edges differ", middle);
        watch.note("full in every frame", 4.f * full / (w * h));  // every second block of every second row was looked at
    }

    /** Mends the blown out pixels of the reference in one row of blocks from exactly where the darkest frame shows them, as in Merge.kt. */
    void mendRow(const Loaded& ref, const Loaded& l, int y, const float* here) {
        const int w = width / 2, h = height / 2, tile = TILE;
        const Motion& m = l.motion;
        const float *c = &clear[(size_t)y * w], times = l.ratio * refInverse;  // of this frame over the reference
        const uint16_t *ra = &ref.raw[(size_t)2 * y * width], *raw = l.raw.data();
        float *out = sum + (size_t)2 * y * width, *n = &noise[(size_t)y * w];
        const int at[4] = {0, 1, width, width + 1}, limit = (int)std::ceil(BLOWN / scale[0] + black[0]);
        auto linear = [&](const uint16_t* p, int k) { return (p[at[k]] - black[k]) * scale[k]; };
        auto most = [&](const uint16_t* p) { return max(max(p[0], p[1]), max(p[width], p[width + 1])); };
        const int yy = y + tile / 2, ty = yy / tile - 1, ty0 = max(ty, 0), ty1 = min(ty + 1, m.rows - 1), row = min(y / tile, m.rows - 1) * m.columns;
        const float fy = fade[yy % tile];
        // what holds between two tile centers: the four tiles there, already mixed from top to bottom
        int nearest[2] = {0, 0}, until = 0;
        float leftX = 0, leftY = 0, rightX = 0, rightY = 0;
        bool together = false;
        for (int x = 0; x < w; x++) {
            if (c[x] >= 1) continue;
            const uint16_t* r = ra + 2 * x;
            const float least = open((most(r) - black[0]) * scale[0]);
            if (least >= 1 && l.shaken <= 0) continue;
            const int xx = x + tile / 2;
            if (x >= until) {
                const int tx = xx / tile - 1, tx0 = max(tx, 0), tx1 = min(tx + 1, m.columns - 1);
                const int t[4] = {ty0 * m.columns + tx0, ty0 * m.columns + tx1, ty1 * m.columns + tx0, ty1 * m.columns + tx1};
                until = (tx + 2) * tile - tile / 2;
                auto range = [&](const Floats& p) { return max(max(p[t[0]], p[t[1]]), max(p[t[2]], p[t[3]])) - min(min(p[t[0]], p[t[1]]), min(p[t[2]], p[t[3]])); };
                // between tiles that go different ways nothing lies halfway, so there the nearest one decides
                together = range(l.placeX) <= 1 && range(l.placeY) <= 1;
                nearest[0] = t[fy > 0.5f ? 2 : 0];
                nearest[1] = t[fy > 0.5f ? 3 : 1];
                leftX = l.placeX[t[0]] * (1 - fy) + l.placeX[t[2]] * fy;
                leftY = l.placeY[t[0]] * (1 - fy) + l.placeY[t[2]] * fy;
                rightX = l.placeX[t[1]] * (1 - fy) + l.placeX[t[3]] * fy;
                rightY = l.placeY[t[1]] * (1 - fy) + l.placeY[t[3]] * fy;
            }
            const float fx = fade[xx % tile];
            const int near = nearest[fx > 0.5f];
            const float px = clamp(x + (together ? leftX + (rightX - leftX) * fx : l.placeX[near]), 0, w - 1.f), py = clamp(y + (together ? leftY + (rightY - leftY) * fx : l.placeY[near]), 0, h - 1.f);
            const int cx = min((int)px, w - 2), cy = min((int)py, h - 2);
            const uint16_t *p0 = raw + (size_t)2 * cy * width + 2 * cx, *p1 = p0 + 2, *p2 = p0 + 2 * width, *p3 = p2 + 2;
            float ax = px - cx, ay = py - cy;
            // halfway between full and not full lies a false color, so beside a full pixel the nearest one is taken as it is
            if (max(max(most(p0), most(p1)), max(most(p2), most(p3))) >= limit) {
                ax = std::floor(ax + 0.5f);
                ay = std::floor(ay + 0.5f);
            }
            const float w0 = (1 - ax) * (1 - ay), w1 = ax * (1 - ay), w2 = (1 - ax) * ay, w3 = ax * ay;
            float value[4], seen[4], full = 0;
            for (int k = 0; k < 4; k++) {
                value[k] = (p0[at[k]] * w0 + p1[at[k]] * w1 + p2[at[k]] * w2 + p3[at[k]] * w3 - black[k]) * scale[k];
                seen[k] = linear(r, k);
                full += seen[k] >= BLOWN ? 1 : 0;
            }
            // what blew out the reference was at least that bright. Where this frame is much darker, the edge of something may lie
            // beside it, and the brightest block around tells more. If that is dark too, something was in the way that has moved
            // since, and white light is closest to the truth. After a shake it is simply the edge that was smeared
            auto tooDark = [&] {
                float total = 0;
                for (int k = 0; k < 4; k++) if (seen[k] >= BLOWN) total += value[k];
                return full > 0 ? clamp((0.7f - total / full / times) * (1 / 0.15f), 0, 1) : 0;
            };
            const float beside = (full > 0 ? tooDark() : 0) * (l.moved[row + min(x / tile, m.columns - 1)] ? 1 : 1 - l.shaken);
            // the hand shakes differently in every frame, and then an edge never quite agrees. Mixing colors there would paint it, so
            // all four come from this frame, as long as the reference shows something that lies around here
            float share = (1 - c[x]) * l.shaken;
            if (share > 0) {
                float all = 0, own = 0;
                for (int k = 0; k < 4; k++) all += min(seen[k], 1.f), own += min(value[k] / times, 1.f);
                all /= 4;
                if (std::fabs(own / 4 - all) > tolerance(all)) share *= clamp(2 - beyondSeen(l.seen, all, px, py, REACH) / tolerance(all), 0, 1);
            }
            float guessed = 0;
            if (beside > 0) {
                const int mx = min(max((int)(px + 0.5f), 1), w - 2), my = min(max((int)(py + 0.5f), 1), h - 2);
                const uint16_t* best = nullptr;
                float brightest = -1e9f;
                for (int i = 0; i < 9; i++) {
                    const uint16_t* p = raw + (size_t)2 * (my + i / 3 - 1) * width + 2 * (mx + i % 3 - 1);
                    const float v = linear(p, 0) + linear(p, 1) + linear(p, 2) + linear(p, 3);
                    if (v > brightest) brightest = v, best = p;
                }
                for (int k = 0; k < 4; k++) value[k] += (linear(best, k) - value[k]) * beside;
                const float moved = tooDark() * beside;
                guessed = moved * (1 - l.shaken);
                for (int k = 0; k < 4; k++) value[k] += (min(whiteLight[k] * times, 1.f) - value[k]) * moved;
            }
            // beside an edge the two do not show quite the same. The colors the reference still sees then stay, and the blown out ones
            // come from this frame made as bright as those. Taken as they are they would paint a colored line around every lamp
            float apart[4], seenOpen = 0, ownOpen = 0, differs = 0, clash = 0, faintest = 1;
            for (int k = 0; k < 4; k++) {
                const float sees = open(seen[k]);
                seenOpen += sees * seen[k];
                ownOpen += sees * value[k] / times;
                const float off = std::fabs(value[k] / times - seen[k]) / max(seen[k], 0.02f);
                apart[k] = clamp((off - 0.1f) * 10, 0, 1);
                clash = max(clash, sees * clamp((off - 0.3f) * (1 / 0.3f), 0, 1));
                differs = max(differs, sees * apart[k]);
                faintest = min(faintest, seen[k] / whiteLight[k]);
            }
            // where one of them is far from full, the edge itself runs through these four, and the dark ones say nothing about the bright
            differs *= tints * clamp((faintest - 0.35f) * 10, 0, 1);
            const float alike = ownOpen <= 0 ? 1 : 1 + (clamp(seenOpen / ownOpen, 0.125f, 8) - 1) * differs;
            // after a swing of the camera both may show a whole area quite differently. Mixed, their colors would glow, so all four come from this
            // frame, but only where neither has an edge, where the mix really is a stronger color, and not on a guess, see Merge.kt
            if (clash > 0 && least < 1 && share < 1) {
                auto even = [&](const uint16_t* from, int bx, int by) {
                    auto light = [&](int dx, int dy) {
                        const uint16_t* p = from + (size_t)2 * min(max(by + dy, 0), h - 1) * width + 2 * min(max(bx + dx, 0), w - 1);
                        return linear(p, 0) + linear(p, 1) + linear(p, 2) + linear(p, 3);
                    };
                    const float a[] = {light(0, 0), light(-1, 0), light(1, 0), light(0, -1), light(0, 1)};
                    return clamp((*std::min_element(a, a + 5) / max(*std::max_element(a, a + 5), 1e-3f) - 0.6f) * 5, 0, 1);
                };
                float mix[4], own[4], fits = 1;
                for (int k = 0; k < 4; k++) {
                    const float sees = least + (open(seen[k]) - least) * apart[k], alone = (1 - sees) * (seen[k] < BLOWN ? open(value[k]) : 1);
                    own[k] = value[k] / times / whiteLight[k];
                    mix[k] = (alone * value[k] * (seen[k] < BLOWN ? 1 : alike) / times + (1 - alone) * seen[k]) / whiteLight[k];
                    if (seen[k] >= BLOWN) fits = min(fits, clamp((value[k] / times / seen[k] - 1) * 5, 0, 1));
                }
                auto pale = [](const float* a) { return max(*std::min_element(a, a + 4), 0.f) / max(*std::max_element(a, a + 4), 1e-6f); };
                const float glows = clamp((pale(own) - pale(mix)) * 5, 0, 1);
                share += (1 - share) * clash * (1 - least) * tints * glows * fits * (1 - guessed) * min(even(ref.raw.data(), x, y), even(raw, (int)(px + 0.5f), (int)(py + 0.5f)));
            }
            for (int k = 0; k < 4; k++) {
                // where both show the same, all four colors come from one frame, or a small difference in brightness would be a tint
                const float sees = least + (open(seen[k]) - least) * apart[k];
                // what is full here but not in the reference lies elsewhere
                const float alone = (1 - sees) * (seen[k] < BLOWN ? open(value[k]) : 1);
                out[2 * x + at[k]] += ref.worth * ((share * value[k] + (1 - share) * alone * (seen[k] < BLOWN ? value[k] : value[k] * alike)) * l.inverse - (share + (1 - share) * alone) * seen[k] * refInverse);
            }
            const float light = max(here[x], 0.f), kept = (1 - share) * least;
            n[x] += ref.worth * ref.worth * ((1 - kept) * (1 - kept) * (l.altS * light + l.altO) - (1 - kept * kept) * (refS * light + refO));
        }
    }

    template <bool WHOLE>
    void add(const Loaded& l, int xa, int xb, int start, const float* part, const uint16_t* a, const uint16_t* b, const uint16_t* ab, const uint16_t* ag, const uint16_t* rg,
             const float* here, const float* allowed, const float* alone, float* __restrict top, float* __restrict low, float* __restrict wy, int y) {
        const int w = width / 2;
        const float inverse = l.inverse, worth = l.worth, altS = l.altS, altO = l.altO;
        const float blurUnit = blurScale * inverse, blurBlack = blurZero * inverse, altUnit = unit * inverse, refUnit = unit * refInverse, offset = mean4 * (altUnit - refUnit);
        const float s0 = scale[0], s1 = scale[1], s2 = scale[2], s3 = scale[3], z0 = black[0], z1 = black[1], z2 = black[2], z3 = black[3];
        int x = xa;
        if (bracketed) {
            float* __restrict ny = &noise[(size_t)y * w];
            const float* cy = &clear[(size_t)y * w];
            const float always = l.darkest ? 1 : 0;
#if defined(__aarch64__) || defined(__SSE2__)
            const f4 vBlur = splat4(blurUnit), vBlack = splat4(blurBlack), vAlt = splat4(altUnit), vRef = splat4(refUnit), vOff = splat4(offset);
            const f4 vS0 = splat4(s0), vS1 = splat4(s1), vS2 = splat4(s2), vS3 = splat4(s3);
            const f4 vZ0 = splat4(z0), vZ1 = splat4(z1), vZ2 = splat4(z2), vZ3 = splat4(z3);
            const f4 vWorth = splat4(worth), vInv = splat4(inverse), vAltS = splat4(altS), vAltO = splat4(altO), vAlways = splat4(always);
            const f4 zero = splat4(0), oneFive = splat4(1.5f);
            for (; x + 4 <= xb; x += 4) {
                f4 a0, a1, b0, b1;
                bayer4(a + 2 * x, a0, a1);
                bayer4(b + 2 * x, b0, b1);
                const f4 d = sub4(sub4(mul4(u16_4(ab + x), vBlur), vBlack), load4(here + x));
                const f4 e = sub4(sub4(mul4(u16_4(ag + x), vAlt), mul4(u16_4(rg + x), vRef)), vOff);
                const f4 most = max4(max4(a0, a1), max4(b0, b1));
                const f4 opened = clamp4(mul4(sub4(splat4(0.95f), mul4(sub4(most, vZ0), vS0)), splat4(10)), 0, 1);
                f4 trust = clamp4(sub4(oneFive, max4(mul4(mul4(d, d), load4(allowed + x)), mul4(mul4(e, e), load4(alone + x)))), 0, 1);
                // a brighter frame has nothing to say where it is blown out, and none where the reference is and cannot check it
                trust = mul4(trust, min4(max4(opened, vAlways), load4(cy + x)));
                if (!WHOLE) {
                    const float p[4] = {part[x - start], part[x + 1 - start], part[x + 2 - start], part[x + 3 - start]};
                    trust = mul4(trust, load4(p));
                }
                trust = mul4(trust, vWorth);
                store4(wy + x, add4(load4(wy + x), trust));
                store4(ny + x, add4(load4(ny + x), mul4(mul4(trust, trust), add4(mul4(vAltS, max4(load4(here + x), zero)), vAltO))));
                trust = mul4(trust, vInv);
                f4 t0, t1, l0, l1;
                loadBayer8(top + 2 * x, t0, t1);
                loadBayer8(low + 2 * x, l0, l1);
                storeBayer8(top + 2 * x, madd4(t0, trust, mul4(sub4(a0, vZ0), vS0)), madd4(t1, trust, mul4(sub4(a1, vZ1), vS1)));
                storeBayer8(low + 2 * x, madd4(l0, trust, mul4(sub4(b0, vZ2), vS2)), madd4(l1, trust, mul4(sub4(b1, vZ3), vS3)));
            }
#endif
            for (; x < xb; x++) {
                const float d = (float)ab[x] * blurUnit - blurBlack - here[x], e = (float)ag[x] * altUnit - (float)rg[x] * refUnit - offset;
                const float p0 = a[2 * x], p1 = a[2 * x + 1], p2 = b[2 * x], p3 = b[2 * x + 1], most = max(max(p0, p1), max(p2, p3)), share = WHOLE ? 1 : part[x - start];
                const float open = min(max((0.95f - (most - z0) * s0) * 10, 0.f), 1.f);
                float trust = min(max(1.5f - max(d * d * allowed[x], e * e * alone[x]), 0.f), 1.f);
                // a brighter frame has nothing to say where it is blown out, and none where the reference is and cannot check it
                trust *= min(max(open, always), cy[x]);
                trust *= share * worth;
                wy[x] += trust;
                ny[x] += trust * trust * (altS * max(here[x], 0.f) + altO);
                trust *= inverse;
                float v0 = (p0 - z0) * s0, v1 = (p1 - z1) * s1, v2 = (p2 - z2) * s2, v3 = (p3 - z3) * s3;
                top[2 * x] += trust * v0;
                top[2 * x + 1] += trust * v1;
                low[2 * x] += trust * v2;
                low[2 * x + 1] += trust * v3;
            }
        } else {
#if defined(__aarch64__) || defined(__SSE2__)
            const f4 vBlur = splat4(blurUnit), vBlack = splat4(blurBlack), vUnit = splat4(unit);
            const f4 vS0 = splat4(s0), vS1 = splat4(s1), vS2 = splat4(s2), vS3 = splat4(s3);
            const f4 vZ0 = splat4(z0), vZ1 = splat4(z1), vZ2 = splat4(z2), vZ3 = splat4(z3);
            const f4 oneFive = splat4(1.5f);
            for (; x + 4 <= xb; x += 4) {
                f4 a0, a1, b0, b1;
                bayer4(a + 2 * x, a0, a1);
                bayer4(b + 2 * x, b0, b1);
                const f4 d = sub4(sub4(mul4(u16_4(ab + x), vBlur), vBlack), load4(here + x));
                const f4 e = mul4(sub4(u16_4(ag + x), u16_4(rg + x)), vUnit);
                f4 trust = clamp4(sub4(oneFive, max4(mul4(mul4(d, d), load4(allowed + x)), mul4(mul4(e, e), load4(alone + x)))), 0, 1);
                if (!WHOLE) {
                    const float p[4] = {part[x - start], part[x + 1 - start], part[x + 2 - start], part[x + 3 - start]};
                    trust = mul4(trust, load4(p));
                }
                store4(wy + x, add4(load4(wy + x), trust));
                f4 t0, t1, l0, l1;
                loadBayer8(top + 2 * x, t0, t1);
                loadBayer8(low + 2 * x, l0, l1);
                storeBayer8(top + 2 * x, madd4(t0, trust, mul4(sub4(a0, vZ0), vS0)), madd4(t1, trust, mul4(sub4(a1, vZ1), vS1)));
                storeBayer8(low + 2 * x, madd4(l0, trust, mul4(sub4(b0, vZ2), vS2)), madd4(l1, trust, mul4(sub4(b1, vZ3), vS3)));
            }
#endif
            for (; x < xb; x++) {
                const float d = (float)ab[x] * blurUnit - blurBlack - here[x], e = ((float)ag[x] - (float)rg[x]) * unit;
                const float trust = min(max(1.5f - max(d * d * allowed[x], e * e * alone[x]), 0.f), 1.f) * (WHOLE ? 1 : part[x - start]);
                wy[x] += trust;
                top[2 * x] += trust * (a[2 * x] - z0) * s0;
                top[2 * x + 1] += trust * (a[2 * x + 1] - z1) * s1;
                low[2 * x] += trust * (b[2 * x] - z2) * s2;
                low[2 * x + 1] += trust * (b[2 * x + 1] - z3) * s3;
            }
        }
    }

    /** Adds up to [TOGETHER] frames in one walk through the picture, so each part of the sum is fetched once and not once per frame. */
    void combine(const Loaded& ref, const std::vector<Loaded*>& others, bool begin, bool end) {
        const int w = width / 2, h = height / 2;
        parallel(h, BAND, [&](int from, int until) {
            Work rows((size_t)w * 3), allowed(w), alone(w);
            float *up = &rows[0], *here = &rows[w], *down = &rows[(size_t)2 * w];
            hereRow(ref, max(from - 1, 0), up);
            hereRow(ref, from, here);
            for (int y = from; y < until; y++) {
                hereRow(ref, min(y + 1, h - 1), down);
                if (begin) startRow(ref, y, here);
                float doneS = -1, doneO = -1;
                for (const Loaded* l : others) {
                    if (l->altS != doneS || l->altO != doneO) {
                        // frames with the same exposure may differ equally much, so this is worked out once for all of them
                        doneS = l->altS;
                        doneO = l->altO;
                        const float perLight = refS + doneS, still = refO + doneO, steep = SLACK * SLACK;
                        int x = 1;
#if defined(__aarch64__) || defined(__SSE2__)
                        const f4 vLight = splat4(perLight), vStill = splat4(still), vSteep = splat4(steep), vHalf = splat4(0.5f), vSixth = splat4(1 / 6.f), vThird = splat4(1 / 3.f), z = splat4(0);
                        for (; x + 4 <= w - 1; x += 4) {
                            const f4 slope = add4(abs4(sub4(load4(here + x + 1), load4(here + x - 1))), abs4(sub4(load4(down + x), load4(up + x))));
                            const f4 expected = add4(mul4(vLight, max4(load4(here + x), z)), vStill);
                            store4(&allowed[x], div4(vHalf, add4(mul4(expected, vSixth), mul4(vSteep, mul4(slope, slope)))));
                            store4(&alone[x], div4(vThird, expected));
                        }
#endif
                        for (; x < w - 1; x++) {
                            const float slope = std::fabs(here[x + 1] - here[x - 1]) + std::fabs(down[x] - up[x]), expected = perLight * max(here[x], 0.f) + still;
                            allowed[x] = 0.5f / (expected * (1 / 6.f) + steep * slope * slope);
                            alone[x] = (1 / 3.f) / expected;
                        }
                        for (int x : {0, w - 1}) {
                            const float slope = std::fabs(here[min(x + 1, w - 1)] - here[max(x - 1, 0)]) + std::fabs(down[x] - up[x]), expected = perLight * max(here[x], 0.f) + still;
                            allowed[x] = 0.5f / (expected * (1 / 6.f) + steep * slope * slope);
                            alone[x] = (1 / 3.f) / expected;
                        }
                    }
                    addRow(ref, *l, y, here, allowed.data(), alone.data());
                    if (l->darkest) mendRow(ref, *l, y, here);
                }
                if (end) {
                    float *k = weight + (size_t)y * w, *__restrict top = sum + (size_t)2 * y * width, *__restrict low = top + width;
                    int x = 0;
#if defined(__aarch64__) || defined(__SSE2__)
                    const f4 vAnchor = splat4(anchor);
                    for (; x + 4 <= w; x += 4) {
                        const f4 r = div4(vAnchor, load4(k + x));
                        f4 t0, t1, l0, l1;
                        loadBayer8(top + 2 * x, t0, t1);
                        loadBayer8(low + 2 * x, l0, l1);
                        storeBayer8(top + 2 * x, mul4(t0, r), mul4(t1, r));
                        storeBayer8(low + 2 * x, mul4(l0, r), mul4(l1, r));
                    }
#endif
                    for (; x < w; x++) {
                        const float r = anchor / k[x];
                        top[2 * x] *= r;
                        top[2 * x + 1] *= r;
                        low[2 * x] *= r;
                        low[2 * x + 1] *= r;
                    }
                    // from here on a weight means: as clean as this many of the darkest frame
                    if (bracketed) {
                        const float* n = &noise[(size_t)y * w];
                        int i = 0;
#if defined(__aarch64__) || defined(__SSE2__)
                        const f4 vS = splat4(noiseS), vO = splat4(noiseO), z = splat4(0);
                        for (; i + 4 <= w; i += 4) {
                            const f4 ww = load4(k + i);
                            store4(k + i, div4(mul4(mul4(ww, ww), add4(mul4(vS, max4(load4(here + i), z)), vO)), load4(n + i)));
                        }
#endif
                        for (; i < w; i++) k[i] = k[i] * k[i] * (noiseS * max(here[i], 0.f) + noiseO) / n[i];
                    }
                }
                std::swap(up, here);
                std::swap(here, down);
            }
        });
    }

    void run(const std::vector<Frame>& frames, int reference) {
        watch.start();
        const int w = width / 2, h = height / 2;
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
        watch.lap("choose");
        for (int i = 0; i < 4; i++) scale[i] = 1 / (white - black[i]);
        for (int i = 0; i < TILE; i++) fade[i] = 0.5f - 0.5f * std::cos((float)M_PI * (i + 0.5f) / TILE);
        const float mean = (black[0] + black[1] + black[2] + black[3]) / 4, size = (float)(1 << spare());
        blurScale = size / (white - mean) / 36;
        blurZero = mean / (white - mean);
        mean4 = 4 * mean / size;
        unit = 1 / (4 * white / size - mean4);
        // all sums are in the light of the darkest frame
        const Frame& r = frames[reference];
        refInverse = bracketed ? 1 / r.ratio : 1;
        refS = (bracketed ? r.noiseS : noiseS) * refInverse;
        refO = (bracketed ? r.noiseO : noiseO) * refInverse * refInverse;
        if (bracketed) {
            noise.resize((size_t)w * h);
            clear.resize(noise.size());
        }
        Loaded ref;
        load(r, ref, brightest);
        ref.worth = worthOf(r);
        if (bracketed) parallel(h, BAND, [&](int from, int until) { clearBand(ref, from, until); });
        if (bracketed) fillSeen(ref.raw, 1, ref.seen);
        watch.lap("load");

        std::vector<int> rest;
        for (int n = 0; n < (int)frames.size(); n++) if (n != reference) rest.push_back(n);
        std::vector<Loaded> held(min((int)rest.size(), TOGETHER));
        size_t at = 0;
        bool begin = true;
        do {
            std::vector<Loaded*> others;
            for (; at < rest.size() && (int)others.size() < TOGETHER; at++) {
                Loaded& l = held[others.size()];
                const Frame& own = frames[rest[at]];
                load(own, l, brightest);
                watch.lap("load");
                l.motion = align(ref.pyramid, l.pyramid);
                l.darkest = bracketed && own.ratio <= 1;
                if (l.darkest) place(ref, l);
                // the darkest frame keeps its own numbers, or its blown out places would no longer read as full
                l.ratio = bracketed ? measuredRatio(ref.gray, l.gray, l, own.ratio * refInverse) / refInverse : 1;
                l.inverse = 1 / l.ratio;
                if (l.darkest) {
                    anchor = l.ratio;
                    fillSeen(l.raw, l.inverse / refInverse, l.seen);
                    compare(ref, l);
                }
                l.altS = bracketed ? own.noiseS / own.ratio : noiseS;
                l.altO = bracketed ? own.noiseO / (own.ratio * own.ratio) : noiseO;
                l.worth = worthOf(own);
                compareColors(ref, l);
                others.push_back(&l);
                watch.lap("align");
            }
            combine(ref, others, begin, at == rest.size());
            watch.lap("add");
            begin = false;
        } while (at < rest.size());
        removeFaintStuck();
    }

    /** As removeFaintStuckPixels() in Merge.kt: in the finished picture there is less noise, so weaker ones stand out as well. */
    void removeFaintStuck() const {
        const int blocks = width / 2 * (height / 2);
        std::mutex guard;
        double all = 0;
        parallel(blocks, 1 << 16, [&](int from, int until) {
            double part = 0;
            for (int i = from; i < until; i += 4096) {
                float some = 0;
                for (int k = i; k < min(until, i + 4096); k++) some += weight[k];
                part += some;
            }
            std::lock_guard<std::mutex> hold(guard);
            all += part;
        });
        const float each = (float)(blocks / all), least = 4 * std::sqrt(noiseO * each);
        std::vector<std::pair<size_t, float>> found;
        parallel(height, 32, [&](int from, int until) {
            std::vector<std::pair<size_t, float>> mine;
            for (int y = max(from, 3); y < min(until, height - 3); y++) {
                const float* a = sum + (size_t)y * width;
                // a quick test for some pixels at once; almost nothing passes it
                for (int start = 3; start < width - 3; start += 64) {
                    const int end = min(start + 64, width - 3);
                    int any = 0;
                    for (int x = start; x < end; x++) any |= (a[x] > least) & (a[x] > 2 * a[x - 2]) & (a[x] > 2 * a[x + 2]);
                    if (any) for (int x = start; x < end; x++) {
                        if (!(a[x] > least && a[x] > 2 * a[x - 2] && a[x] > 2 * a[x + 2])) continue;
                        const auto near = around(x, y, [&](int i, int j) { return sum[(size_t)j * width + i]; });
                        const float same = near.first;
                        if (a[x] > 2 * near.second && a[x] > 2 * same + 4 * std::sqrt((noiseS * max(same, 0.f) + noiseO) * each)) mine.emplace_back((size_t)y * width + x, same);
                    }
                }
            }
            std::lock_guard<std::mutex> hold(guard);
            found.insert(found.end(), mine.begin(), mine.end());
        });
        auto at = [&](int i, int j) { return sum[(size_t)inside(j, height) * width + inside(i, width)]; };
        alongTheEdge([&](int x, int y) {
            const float v = at(x, y);
            if (v <= max(2 * max(at(x - 2, y), at(x + 2, y)), least)) return;
            const auto near = around(x, y, at);
            const float same = near.first;
            if (v > 2 * near.second && v > 2 * same + 4 * std::sqrt((noiseS * max(same, 0.f) + noiseO) * each)) found.emplace_back((size_t)y * width + x, same);
        });
        for (auto& p : found) sum[p.first] = p.second;
        watch.lap("mend");
    }
};
