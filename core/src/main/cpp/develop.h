// The merged frame into a picture, as Develop.kt.
#pragma once

#include "denoise.h"
#include "tone.h"

struct Develop {
    int w, h;
    const float *image, *weights;  // weights may be null
    float frames;
    int cfa[4], plane[4];
    float wb[4], matrix[9], noiseS, noiseO;
    int mapColumns = 0, mapRows = 0;
    const float* map = nullptr;
    float gain, localTone, denoise, contrast, automatic, asked, spotX = -1, spotY = -1;
    float face[4] = {0, 0, 0, 0};  // left, top, right and bottom, 0 to 1. Empty when there is none
    float counted = 1;  // what part of the brightest light counts for the room, see DevelopParams
    float dim = 0;  // how dim the place is as far as the camera can tell, see dimFor() in Develop.kt
    float measured = 0;  // the exposure the camera measured, in seconds times ISO
    int rotation = 0;    // degrees clockwise until the picture stands upright
    bool fixed = false;  // the exposure was set by hand and stays as it is
    float forShade = 0;  // how many of the asked stops are not for a face that is light enough, see DevelopParams
    float warm = 1;      // how much of a lamp's warmth was kept, see DevelopParams
    int32_t* out;

    static constexpr int MARGIN = 12, TONES = 8192, AROUND = 6;
    // A photo is developed in columns, a few rows at a time, so everything it works on stays in the processor's cache. Fetching
    // from main memory takes many times longer than the math does, and costs more power. The side margin covers every filter,
    // so the seams do not show.
#ifndef TILE_WIDTH
#define TILE_WIDTH 192
#endif
    static constexpr int SIDE = 16, WIDTH = TILE_WIDTH, HEIGHT = 512, SLAB = 2;
    float noiseGain, white, blackPoint = 0;

    float lift = 0, squeeze = 0, boost = 1, crisp = 0, whiteStops = 0;

    float shade = 4;  // how many stops below middle grey the shade of this scene ends

    float extra = 0;  // how much more than a normal photo HDR lifts the shade

    /** By how many stops local tone changes light that measures [base] stops, see pull() in Develop.kt. */
    float pulled(float base) const { return pulled(base, lift, extra); }

    float pulled(float base, float lift, float extra) const {
        const float away = MIDDLE - base;
        return away > 0 ? helped(away, shade) * lift + max(0.f, min(away, shade * (1 - (away - shade)))) * extra : away * squeeze;
    }

    /** As in Develop.kt: what is darker than the shade of the scene gets less and less help. */
    static inline float helped(float away, float shade) { return max(0.f, min(away, shade + 0.45f * (shade - away))); }

    /** The light the lens spreads over the picture, times [gain]: one number per node of the tone grid. See Haze in Develop.kt. */
    std::vector<float> haze;
    int hazeColumns = 0, hazeCell = 1;
    std::vector<float> nearLamp;      // how much every node belongs to the surroundings of a lamp, see Haze in Develop.kt. Empty when none does
    float hazeLamp = 0;               // 1 where the haze comes from a small lamp, 0 from a window
    float hazeRed = 0, hazeBlue = 0;  // how much more of these than green it has, as a share of its light

    float towardRed = 0, towardBlue = 0, daylight = 0, usualLean = 0, strongestHaze = 1;  // which way daylight leans right beside a window, see Haze in Develop.kt. [daylight] is how sure that is, 0 without one

    std::vector<float> skinNear;  // how much skin of a known person is around every node, see Cooler in Develop.kt. Empty when none is to be cooled
    float skinWarmth = 1, skinRed = 0, skinBlue = 0, coolRed = 0, coolBlue = 0;

    /** Whether any skin to be cooled lies in this row between [left] and [right]. Most of a picture has none. */
    bool skinIn(int row, int left, int right) const {
        const float* a = &skinNear[(size_t)(row / hazeCell) * hazeColumns];
        for (int c = left / hazeCell; c <= (right - 1) / hazeCell + 1; c++) if (a[c] > 0.01f || a[c + hazeColumns] > 0.01f) return true;
        return false;
    }

    std::vector<float> close;  // how close every node is to the lamps, 1 at most
    float glare = 0;           // by how many stops what is right beside them comes down at most
    float usual = 0;           // how light the pale places a bit further out are, in stops

    /** As Haze.glareAt in Develop.kt. */
    float glareAt(size_t node, float light) const { return min(glare * close[node], max(0.f, light - usual)); }

    /** 0 around a known face, 1 away from it, for one node. As Haze.awayFrom in Develop.kt. */
    float awayFromFace(size_t node) const {
        if (face[2] <= face[0]) return 1;
        const float x = node % hazeColumns * hazeCell / (float)w, y = node / hazeColumns * hazeCell / (float)h;
        return smoothStep(0.5f, 1.5f, max(max(face[0] - x, x - face[2]) / (face[2] - face[0]), max(face[1] - y, y - face[3]) / (face[3] - face[1])));
    }

    /** One row of [nodes] for the pixels from [left] on, [every] apart. */
    void hazeRow(const std::vector<float>& nodes, int y, int left, int n, int every, float* __restrict o) const {
        const int g = y / hazeCell;
        const float ay = (float)y / hazeCell - g, *a = &nodes[(size_t)g * hazeColumns], *b = a + hazeColumns;
        for (int x = 0; x < n;) {
            const int c = (left + x * every) / hazeCell, end = min(n, ((c + 1) * hazeCell - left + every - 1) / every);
            const float from = a[c] + (b[c] - a[c]) * ay, to = a[c + 1] + (b[c + 1] - a[c + 1]) * ay, slope = (to - from) / hazeCell, start = from + slope * (float)(left - c * hazeCell), step = slope * every;
            for (int i = x; i < end; i++) o[i] = start + step * (float)i;
            x = end;
        }
    }

    /** Finds the haze in the [light] of every fourth pixel and takes it out there. As Haze in Develop.kt. */
    void findHaze(const Work& light, const Work& reds, const Work& blues, int rows, int columns, int cell) {
        const int wide = w / cell + 3, high = h / cell + 3;
        const size_t all = (size_t)wide * high;
        hazeColumns = wide;
        hazeCell = cell;
        double sum = 0;
        for (int row = 0; row < rows; row++) {
            const float* p = &light[(size_t)row * columns];
            float line = 0;
            for (int c = 0; c < columns; c++) line += p[c];
            sum += line;
        }
        const float average = (float)(sum / ((double)rows * columns)), lamp = max(1.5f, 6 * average);
        std::vector<float> near(all), count(all), old(all);
        for (int row = 0; row < rows; row++) {
            const size_t line = (size_t)((4 * row + cell / 2) / cell) * wide;
            const float* p = &light[(size_t)row * columns];
            for (int c = 0; c < columns;) {
                const int node = (4 * c + cell / 2) / cell, end = min(columns, ((node + 1) * cell - cell / 2 + 3) / 4);
                float over = 0;
                for (int i = c; i < end; i++) over += max(p[i] - lamp, 0.f);
                near[line + node] += over;
                count[line + node] += (float)(end - c);
                c = end;
            }
        }
        double above = 0;
        for (float v : near) above += v;
        for (int y = 0; y < high; y++) for (int x = 0; x < wide; x++) {
            const size_t i = (size_t)y * wide + x;
            near[i] = count[i] > 0 ? near[i] / count[i] : count[(size_t)y * wide] > 0 ? near[i - 1] : near[i - wide];
        }
        auto soften = [&](std::vector<float>& a, int times) {
            while (times--) {
                old = a;
                for (int y = 0; y < high; y++) {
                    const float* p = &old[(size_t)y * wide];
                    float* __restrict o = &a[(size_t)y * wide];
                    o[0] = p[0] * 0.75f + p[1] * 0.25f;
                    for (int x = 1; x < wide - 1; x++) o[x] = p[x] * 0.5f + (p[x - 1] + p[x + 1]) * 0.25f;
                    o[wide - 1] = p[wide - 1] * 0.75f + p[wide - 2] * 0.25f;
                }
                old = a;
                for (int y = 0; y < high; y++) {
                    const float *p = &old[(size_t)y * wide], *up = y > 0 ? p - wide : p, *down = y < high - 1 ? p + wide : p;
                    float* __restrict o = &a[(size_t)y * wide];
                    for (int x = 0; x < wide; x++) o[x] = p[x] * 0.5f + (up[x] + down[x]) * 0.25f;
                }
            }
        };
        const float size = min(1.f, (float)(above / ((double)rows * columns)) / (0.01f * average)) * average;
        if (size > 0) {
            soften(near, 5);
            close = near;
            soften(near, 13);
            std::vector<float> far = near;
            soften(far, 50);
            const float closest = *std::max_element(close.begin(), close.end()), nearest = *std::max_element(near.begin(), near.end()), farthest = *std::max_element(far.begin(), far.end());
            for (float& v : close) v /= closest;
            for (size_t i = 0; i < all; i++) near[i] = size * (0.5f * close[i] + 0.3f * near[i] / nearest + 0.2f * far[i] / farthest);
        }
        // every ninth of them is enough to tell how much there is
        const int few = (columns + 2) / 3, lines = (rows + 2) / 3;
        Work seen((size_t)few * lines), veil(few);
        for (int row = 0; row < lines; row++) for (int c = 0; c < few; c++) seen[(size_t)row * few + c] = max(light[(size_t)3 * row * columns + 3 * c], 1e-6f);
        const int steps = size > 0 ? 7 : 1;
        std::vector<std::vector<float>> tries(steps, std::vector<float>(all));
        std::vector<float> explained(steps), counted(steps);
        for (int strength = 0; strength < steps; strength++) {
            std::vector<float>& tried = tries[strength];
            const float more = (float)(1 << strength >> 1) * 2;
            for (size_t i = 0; i < all; i++) tried[i] = average + more * near[i];
            int shares[128] = {}, left = few * lines / 100, bin = 0;
            for (int row = 0; row < lines; row++) {
                const float* p = &seen[(size_t)row * few];
                hazeRow(tried, 12 * row, 0, few, 12, veil.data());
                for (int c = 0; c < few; c++) veil[c] = clamp((fastLog2(p[c] / veil[c]) + 12) * 8, 0, 127);
                for (int c = 0; c < few; c++) shares[(int)veil[c]]++;
            }
            while (bin < 127 && left >= shares[bin]) left -= shares[bin++];
            const float share = std::exp2((bin + left / max(1.f, (float)shares[bin])) / 8 - 12), k = 0.85f * max(0.f, min(share, 0.16f - share));
            for (float& v : tried) v *= k;
            for (int row = 0; row < lines; row++) {
                const float* p = &seen[(size_t)row * few];
                hazeRow(tried, 12 * row, 0, few, 12, veil.data());
                float line = 0;
                for (int c = 0; c < few; c++) line += min(1.f, veil[c] / p[c]);
                explained[strength] += line;
            }
        }
        // How far the places beside the lamps and further out count, as in beyond() in Develop.kt. It is the same for every strength
        Work beside(size > 0 ? seen.size() : 0), further(beside.size());
        if (size > 0) for (int row = 0; row < lines; row++) {
            const float* p = &seen[(size_t)row * few];
            float *__restrict a = &beside[(size_t)row * few], *__restrict b = &further[(size_t)row * few];
            hazeRow(close, 12 * row, 0, few, 12, veil.data());
            for (int c = 0; c < few; c++) {
                const float counts = 1 - smoothStep(0.7f, 2, p[c]);
                a[c] = counts * smoothStep(0.2f, 0.5f, veil[c]);
                b[c] = counts * smoothStep(0.002f, 0.01f, veil[c]) * (1 - smoothStep(0.05f, 0.15f, veil[c]));
            }
        }
        auto beyond = [&](const std::vector<float>& taken) {
            float near[128] = {}, far[128] = {};
            for (int row = 0; row < lines; row++) {
                const float *p = &seen[(size_t)row * few], *a = &beside[(size_t)row * few], *b = &further[(size_t)row * few];
                hazeRow(taken, 12 * row, 0, few, 12, veil.data());
                for (int c = 0; c < few; c++) veil[c] = clamp((fastLog2(max(p[c] - veil[c], 2.5e-4f)) + 12) * 8, 0, 127);
                for (int c = 0; c < few; c++) {
                    near[(int)veil[c]] += a[c];
                    far[(int)veil[c]] += b[c];
                }
            }
            auto pale = [](const float* of, float share) {
                float left = 0;
                for (int i = 0; i < 128; i++) left += of[i];
                left *= share;
                if (left <= 0) return 0.f;
                int bin = 0;
                while (bin < 127 && left >= of[bin]) left -= of[bin++];
                return (bin + left / max(of[bin], 1e-6f)) / 8 - 12;
            };
            usual = pale(far, 0.6f);
            return pale(near, 0.2f) - usual;
        };
        float best = 0, summed = 0, held = 0, hoped = 0;
        const float before = size > 0 ? beyond(tries[0]) : 0;
        for (int i = 0; i < steps; i++) {
            const float after = i == 0 ? before : beyond(tries[i]);
            counted[i] = i == 0 ? 1 : smoothStep(0.1f, 0.5f, after + max(0.f, 1 - 2 * (before - after)));
            if (counted[i] > 0) held = max(held, explained[i]);
            hoped = max(hoped, explained[i]);
        }
        // Dark things in the glow tell how much a lamp spreads. A pale ceiling with dark only far away does not.
        std::vector<float> glowNear;
        float nearMost = 1e-6f;
        for (float v : near) nearMost = max(nearMost, v);
        for (int y = 0; y < rows; y += 3) for (int x = 0; x < columns; x += 3) {
            const int node = (y * 4 + cell / 2) / cell * wide + (x * 4 + cell / 2) / cell;
            if (near[node] > 0.05f * nearMost) glowNear.push_back(light[(size_t)y * columns + x]);
        }
        auto pct = [](std::vector<float>& a, float p) {
            if (a.empty()) return 0.f;
            const size_t i = (size_t)((a.size() - 1) * p);
            std::nth_element(a.begin(), a.begin() + i, a.end());
            return a[i];
        };
        const bool proven = glowNear.size() > 8 && pct(glowNear, 0.02f) < 0.35f * pct(glowNear, 0.5f);
        if (proven && hoped > held * 1.2f) for (int i = 0; i < steps; i++) if (explained[i] >= hoped * 0.95f) counted[i] = max(counted[i], 1.f);
        for (int i = 0; i < steps; i++) if (counted[i] > 0) best = max(best, explained[i]);
        for (int i = 0; i < steps; i++) {
            const float t = max(0.f, 1 - (best - explained[i]) / max(0.05f * best, 1e-6f));
            summed += counted[i] *= t * t;
        }
        haze = tries[0];
        if (summed > 0) for (size_t i = 0; i < all; i++) {
            float v = 0;
            for (int k = 0; k < steps; k++) v += counted[k] * tries[k][i];
            haze[i] = v / summed;
        }
        if (size <= 0) return;
        // less of it is taken out when little of the picture tells how strong it is, as Haze.trust in Develop.kt
        float mostly = 0;
        for (int row = 0; row < lines; row++) {
            const float* p = &seen[(size_t)row * few];
            hazeRow(haze, 12 * row, 0, few, 12, veil.data());
            float line = 0;
            for (int c = 0; c < few; c++) line += smoothStep(0.3f, 0.7f, veil[c] / p[c]);
            mostly += line;
        }
        const float plain = summed > 0 ? counted[0] / summed : 1;
        hazeLamp = (1 - plain) * (1 - smoothStep(0.06f, 0.13f, mostly / (few * lines)));
        for (size_t i = 0; i < all; i++) haze[i] *= 1 - 0.5f * hazeLamp * smoothStep(0.02f, 0.1f, close[i]) * awayFromFace(i);
        // its color, seen where there is little else, as Haze.color in Develop.kt
        const float lit = size / average, TINT = 0.6f;
        if (plain < 1) {
            nearLamp.resize(all);
            const float strongest = max(*std::max_element(haze.begin(), haze.end()), 1e-6f);
            for (size_t i = 0; i < all; i++) nearLamp[i] = (1 - plain) * lit * clamp(12 * haze[i] / strongest - 0.6f, 0, 1) * awayFromFace(i);
        }
        const int side = max(1, cell / 8), down = rows / side, over = columns / side;
        float hazy = 0, r = 0, b = 0, nearHaze = 0, nearRed = 0, nearBlue = 0, around[4] = {};
        strongestHaze = max(*std::max_element(haze.begin(), haze.end()), 1e-6f);
        Work middle(over);
        for (int y = 0; y < down; y++) {
            hazeRow(haze, (2 * (y * side) + side - 1) * 2, (side - 1) * 2, over, 4 * side, middle.data());
            float sumV = 0, sumR = 0, sumB = 0, nearV = 0, nearR = 0, nearB = 0, some[4] = {};
            for (int x = 0; x < over; x++) {
                float whole = 1e-6f, red = 0, blue = 0;
                for (int j = 0; j < side; j++) {
                    const size_t line = (size_t)(y * side + j) * columns + x * side;
                    for (int i = 0; i < side; i++) {
                        whole += light[line + i];
                        red += reds[line + i];
                        blue += blues[line + i];
                    }
                }
                const float v = middle[x] * side * side, sure = smoothStep(0.4f, 0.8f, v / whole);
                sumV += sure * v;
                sumR += sure * red;
                sumB += sure * blue;
                const float beside = smoothStep(0.4f, 0.8f, 1.5f * v / whole) * smoothStep(0.1f, 0.3f, v / (side * side * strongestHaze));
                nearV += beside * whole;
                nearR += beside * red;
                nearB += beside * blue;
                const float place = v / (side * side * strongestHaze), further = smoothStep(0.02f, 0.04f, place) * (1 - smoothStep(0.06f, 0.1f, place)) * (1 - smoothStep(0.7f, 2, whole / (side * side)));
                some[0] += further * max(0.f, whole - v);
                some[1] += further * red;
                some[2] += further * blue;
                some[3] += further * v;
            }
            for (int k = 0; k < 4; k++) around[k] += some[k];
            nearHaze += nearV;
            nearRed += nearR;
            nearBlue += nearB;
            hazy += sumV;
            r += sumR;
            b += sumB;
        }
        if (nearHaze > 0) {
            const float size = std::hypot(nearRed, nearBlue) / nearHaze;
            daylight = (1 - hazeLamp) * min(1.f, lit) * smoothStep(0.05f, 0.12f, size) * smoothStep(0, 0.1f, (nearBlue - nearRed) / nearHaze);
            towardRed = nearRed / nearHaze / max(size, 1e-6f);
            towardBlue = nearBlue / nearHaze / max(size, 1e-6f);
        }
        // how much of the light around the lamps is haze, as Haze.glare in Develop.kt
        Work closeness(few);
        float lost = 0, left = 0;
        for (int row = 0; row < lines; row++) {
            const float* p = &light[(size_t)3 * row * columns];
            hazeRow(haze, 12 * row, 0, few, 12, veil.data());
            hazeRow(close, 12 * row, 0, few, 12, closeness.data());
            float sumV = 0, sumL = 0;
            for (int c = 0; c < few; c++) {
                const float counts = closeness[c] * (1 - smoothStep(0.7f, 2, p[3 * c]));
                sumV += counts * veil[c];
                sumL += counts * max(0.f, p[3 * c] - veil[c]);
            }
            lost += sumV;
            left += sumL;
        }
        glare = left <= 0 ? 0 : min(2.4f, 4 * lost / left);
        beyond(haze);
        if (hazy <= 0) return;
        const float known = lit * min(1.f, hazy / (0.001f * *std::max_element(haze.begin(), haze.end()) * down * side * over * side));
        hazeRed = known * clamp(r / hazy, -TINT, TINT);
        hazeBlue = known * clamp(b / hazy, -TINT, TINT);
        usualLean = max(0.f, (around[1] - hazeRed * around[3]) * towardRed + (around[2] - hazeBlue * around[3]) * towardBlue) / max(around[0], 1e-6f);
    }

    /** The night sky, as Sky.kt. */
    struct Sky {
        static constexpr int CELL = 16, EACH = CELL / 4, REACH = 3;
        int columns, rows, wide, high;
        float share = 0, level = 0, rough = 0;
        std::vector<char> found;
        std::vector<float> much, clear;     // as in Sky.kt
        std::vector<float> inside, maps[3];  // one more cell around the picture

        static int centre(int cell) { return cell * CELL + CELL / 2; }
        static float smoothly(float from, float to, float x) {
            const float t = clamp((x - from) / (to - from), 0, 1);
            return t * t * (3 - 2 * t);
        }

        template <class F> void near(int cx, int cy, F use) const {
            for (int y = max(0, cy - REACH); y <= min(rows - 1, cy + REACH); y++) for (int x = max(0, cx - REACH); x <= min(columns - 1, cx + REACH); x++) use((size_t)y * columns + x);
        }

        template <class N, class V>
        Sky(const Work& light, const Work& red, const Work& blue, int across, int down, float unit, int rotation, N noise, V veil)
            : columns(max(1, across / EACH)), rows(max(1, down / EACH)), wide(across * 4 / CELL + 4), high(down * 4 / CELL + 4), found((size_t)columns * rows) {
            const Work* from[] = {&light, &red, &blue};
            std::vector<float> cells[3];
            auto sample = [&](int cx, int cy, int i, int j) { return (size_t)min(cy * EACH + j, down - 1) * across + min(cx * EACH + i, across - 1); };
            for (int m = 0; m < 3; m++) {
                cells[m].resize(found.size());
                for (int y = 0; y < rows; y++) for (int x = 0; x < columns; x++) {
                    float sum = 0;
                    for (int j = 0; j < EACH; j++) for (int i = 0; i < EACH; i++) sum += (*from[m])[sample(x, y, i, j)];
                    cells[m][(size_t)y * columns + x] = sum / (EACH * EACH);
                }
            }
            std::vector<char> even(found.size());
            for (int y = 0; y < rows; y++) for (int x = 0; x < columns; x++) {
                float sum = 0, squares = 0;
                int n = 0;
                near(x, y, [&](size_t k) {
                    sum += cells[0][k];
                    squares += cells[0][k] * cells[0][k];
                    n++;
                });
                const float middle = sum / n;
                even[(size_t)y * columns + x] = middle < 150e-6f * unit && squares / n - middle * middle < 0.12f * 0.12f * middle * middle + 2 * noise(centre(x), centre(y), middle);
            }
            std::vector<int> open;
            auto reach = [&](int x, int y) {
                if (x < 0 || x >= columns || y < 0 || y >= rows) return;
                const int c = y * columns + x;
                if (!even[c] || found[c]) return;
                found[c] = 1;
                open.push_back(c);
            };
            if (rotation == 90 || rotation == 270) for (int y = 0; y < rows; y++) reach(rotation == 90 ? 0 : columns - 1, y);
            else for (int x = 0; x < columns; x++) reach(x, rotation == 180 ? rows - 1 : 0);
            const std::vector<int> upper = open;
            while (!open.empty()) {
                const int x = open.back() % columns, y = open.back() / columns;
                open.pop_back();
                reach(x - 1, y);
                reach(x + 1, y);
                reach(x, y - 1);
                reach(x, y + 1);
            }
            std::vector<float> apart;
            auto middle = [&] {
                std::nth_element(apart.begin(), apart.begin() + apart.size() / 2, apart.end());
                const float v = apart[apart.size() / 2];
                apart.clear();
                return v;
            };
            for (size_t c = 0; c < found.size(); c++) if (found[c]) apart.push_back(cells[0][c]);
            if (apart.empty()) return;
            // what is darker stands before the sky, and what looks like it beside it belongs to it
            float usual = middle();
            for (int c : upper) apart.push_back(cells[0][c]);
            usual = min(usual, middle());
            for (size_t c = 0; c < found.size(); c++) if (cells[0][c] < 0.6f * usual) found[c] = 0;
            const std::vector<char> sure = found;
            for (int y = 0; y < rows; y++) for (int x = 0; x < columns; x++) {
                const size_t c = (size_t)y * columns + x;
                if (sure[c]) continue;
                float sum = 0;
                int n = 0;
                near(x, y, [&](size_t k) {
                    if (!sure[k]) return;
                    sum += cells[0][k];
                    n++;
                });
                found[c] = n > 0 && std::fabs(cells[0][c] - sum / n) < 0.12f * sum / n;
            }
            much.resize(found.size());
            clear.resize(found.size());
            size_t many = 0;
            for (int y = 0; y < rows; y++) for (int x = 0; x < columns; x++) {
                const size_t c = (size_t)y * columns + x;
                if (!found[c]) continue;
                many++;
                clear[c] = max(0.f, cells[0][c] - veil(centre(x), centre(y)));
                much[c] = 1 - smoothly(-4.06f, -2.74f, stops(cells[0][c] / unit * 1e3f));
                float squares = 0;
                for (int j = 0; j < EACH; j++) for (int i = 0; i < EACH; i++) {
                    const float v = light[sample(x, y, i, j)] - cells[0][c];
                    squares += v * v;
                }
                apart.push_back(squares / (EACH * EACH));
            }
            share = (float)many / found.size();
            if (many == 0) return;
            rough = middle();
            for (size_t c = 0; c < found.size(); c++) if (found[c]) apart.push_back(clear[c]);
            level = stops(middle());
            inside.resize((size_t)wide * high);
            for (auto& m : maps) m.resize(inside.size());
            for (int y = 0; y < high; y++) for (int x = 0; x < wide; x++) {
                const int cx = min(max(x - 1, 0), columns - 1), cy = min(max(y - 1, 0), rows - 1);
                const size_t i = (size_t)y * wide + x;
                bool well = true;
                for (int j = max(0, cy - 1); j <= min(rows - 1, cy + 1); j++) for (int k = max(0, cx - 1); k <= min(columns - 1, cx + 1); k++) well = well && found[(size_t)j * columns + k];
                inside[i] = well ? much[(size_t)cy * columns + cx] : 0;
                int n = 0;
                near(cx, cy, [&](size_t k) {
                    if (!found[k]) return;
                    for (int m = 0; m < 3; m++) maps[m][i] += cells[m][k];
                    n++;
                });
                for (auto& m : maps) m[i] /= max(n, 1);
            }
        }

        std::vector<float> smooth;  // as [inside], in blocks of 8x8 and without what stands before the sky
        int narrow = 0;

        /** As leaveOut() in Sky.kt. */
        void leaveOut(const Floats& blocks, int across, int down, float gain) {
            std::vector<float> here(blocks.size()), stands(blocks.size()), look(across), all;
            for (int y = 0; y < down; y++) {
                float *o = &here[(size_t)y * across], *t = &stands[(size_t)y * across];
                spots(inside, wide, CELL, y * 8 + 4, across, o);
                spots(maps[0], wide, CELL, y * 8 + 4, across, look.data());
                for (int x = 0; x < across; x++) {
                    const float d = blocks[(size_t)y * across + x] * gain - look[x];
                    t[x] = o[x] == 0 ? 0 : d * d;
                    if (o[x] > 0.99f) all.push_back(t[x]);
                }
            }
            if (!all.empty()) std::nth_element(all.begin(), all.begin() + all.size() / 2, all.end());
            const float noise = (all.empty() ? 0 : all[all.size() / 2] / 0.455f) + 1e-12f;
            for (float& t : stands) t = smoothly(9, 22.5f, t / noise);
            narrow = across + 3;
            smooth.resize((size_t)narrow * (down + 3));
            for (int row = 0; row < down + 3; row++) for (int c = 0; c < narrow; c++) {
                const int x = min(max(c - 1, 0), across - 1), y = min(max(row - 1, 0), down - 1);
                float most = 0;
                for (int j = max(0, y - 1); j <= min(down - 1, y + 1); j++) for (int k = max(0, x - 1); k <= min(across - 1, x + 1); k++) most = max(most, stands[(size_t)j * across + k]);
                smooth[(size_t)row * narrow + c] = here[(size_t)y * across + x] * (1 - most);
            }
        }

        /** A map at the middle of [n] blocks of 8x8 pixels. */
        static void spots(const std::vector<float>& map, int wide, int cell, int y, int n, float* __restrict o) {
            const int g = (y + cell / 2) / cell;
            const float ay = (y + cell / 2) / (float)cell - g, *a = &map[(size_t)g * wide], *b = a + wide;
            for (int i = 0; i < n; i++) {
                const int x = i * 8 + 4 + cell / 2, c = x / cell;
                const float from = a[c] + (b[c] - a[c]) * ay, to = a[c + 1] + (b[c + 1] - a[c + 1]) * ay;
                o[i] = from + (to - from) * (x / (float)cell - c);
            }
        }

        /** One row of a map for [n] pixels from [left] on. */
        template <int CELL> static void row(const std::vector<float>& map, int wide, int y, int left, int n, float* __restrict o) {
            const int g = (y + CELL / 2) / CELL;
            const float ay = (y + CELL / 2) / (float)CELL - g, *a = &map[(size_t)g * wide], *b = a + wide;
            for (int x = 0; x < n;) {
                const int c = (left + x + CELL / 2) / CELL, end = min(n, (c + 1) * CELL - CELL / 2 - left);
                const float from = a[c] + (b[c] - a[c]) * ay, to = a[c + 1] + (b[c + 1] - a[c + 1]) * ay, step = (to - from) / CELL;
                for (int i = x; i < end; i++) o[i] = from + step * (float)(left + i + CELL / 2 - c * CELL);
                x = end;
            }
        }

        /** Whether any of [n] pixels from [left] on lies in the sky. */
        bool touches(int y, int left, int n) const {
            const float *a = &smooth[(size_t)((y + 4) / 8) * narrow], *b = a + narrow;
            for (int c = (left + 4) / 8; c <= (left + n - 1 + 4) / 8 + 1; c++) if (a[c] > 0 || b[c] > 0) return true;
            return false;
        }

        float darker(float shown, float black, float asked) const { return clamp(shown - std::log2(0.0146f * std::exp2(asked) + black), 0, 1.3f) * smoothly(0.03f, 0.1f, share); }
        static float concerns(float s, float level) { return 1 - smoothly(level + 0.7f, level + 2.7f, s); }
    };
    std::unique_ptr<Sky> sky;

    int first;  // the color that reaches the sensor's limit first, usually green
    int firstPlanes[2], otherPlanes[3], others;

    void findFirst() {
        first = min(wb[1], wb[2]) <= min(wb[0], wb[3]) ? 1 : wb[0] <= wb[3] ? 0 : 2;
        firstPlanes[0] = first == 1 ? 1 : first == 0 ? 0 : 3;
        firstPlanes[1] = first == 1 ? 2 : firstPlanes[0];
        others = 0;
        for (int p = 0; p < 4; p++) if (p != firstPlanes[0] && p != firstPlanes[1]) otherPlanes[others++] = p;
    }

    /** The lowest limit among some planes, from the shading of [n] pixels of all four planes. */
    void limitRow(const float* shade, int n, const int* planes, int count, float* __restrict o) const {
        for (int i = 0; i < count; i++) {
            const float *s = shade + (size_t)planes[i] * n, k = wb[planes[i]];
            if (i == 0) for (int x = 0; x < n; x++) o[x] = k * s[x];
            else for (int x = 0; x < n; x++) o[x] = min(o[x], k * s[x]);
        }
    }

    /** The brightest value the other two colors can still show, for one row of lens shading. */
    void fullRow(const float* shade, int n, float* o) const { limitRow(shade, n, otherPlanes, others, o); }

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

    Floats tone;
    std::vector<uint16_t> ready;  // [tone] as finished levels
    // see displayColor in Develop.kt, in 64ths of a level. Small numbers, as every core reads them all over the place
    std::vector<uint16_t> rolled, own, plain;
    int rolledBits = 16;

    /** Where [n] pixels of a row, starting at [left] and [every] apart, lie between the points of the lens shading map. */
    struct Ramp {
        const int n;
        std::vector<int> ends, points;
        Work part;
        Ramp(const Develop& d, int left, int n, int every) : n(n), part(n) {
            const float step = (d.mapColumns - 1) / (d.w - 1.f);
            for (int i = 0; i < n; i++) {
                const float u = (float)(left + i * every) * step;
                const int c = min((int)u, max(d.mapColumns - 2, 0));
                part[i] = u - c;
                if (points.empty() || points.back() != c) {
                    if (i) ends.push_back(i);
                    points.push_back(c);
                }
            }
            ends.push_back(n);
        }
    };

    /** Lens shading of one plane for a part of row [y]. */
    void shadePlane(int y, int p, const Ramp& ramp, float* __restrict o) const {
        if (!map) {
            std::fill(o, o + ramp.n, 1.f);
            return;
        }
        const float v = y / (h - 1.f) * (mapRows - 1);
        const int y0 = min((int)v, max(mapRows - 2, 0)), y1 = min(y0 + 1, mapRows - 1);
        const float ay = v - y0;
        auto value = [&](int i) {
            i = min(i, mapColumns - 1);
            float t = map[(y0 * mapColumns + i) * 4 + p], u = map[(y1 * mapColumns + i) * 4 + p];
            return t + (u - t) * ay;
        };
        const float* part = ramp.part.data();
        for (int k = 0, i = 0; k < (int)ramp.ends.size(); k++) {
            const float a = value(ramp.points[k]), slope = value(ramp.points[k] + 1) - a;
            for (const int end = ramp.ends[k]; i < end; i++) o[i] = a + slope * part[i];
        }
    }

    /** All four planes, one after another. */
    void shadeRow(int y, const Ramp& ramp, float* o) const {
        for (int p = 0; p < 4; p++) shadePlane(y, p, ramp, o + (size_t)p * ramp.n);
    }

    void run() {
        watch.start();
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
        ToneGrid grid(w, h, max(16, max(w, h) / 48));
        if (localTone > 0) {
            // measured in rows by all cores, counted by one
            const int rows = (h + 2) / 4, columns = (w + 2) / 4;
            Work levels((size_t)rows * columns);
            const bool lit = face[2] > face[0] && spotX < 0 && !fixed;
            const bool night = measured > 150 && !fixed, colors = !fixed;
            // the room is judged by this, the view through a window is made from [levels]
            Work judged(counted < 1 ? levels.size() : 0);
            Work redder(colors ? levels.size() : 0), bluer(colors ? levels.size() : 0), veils(lit ? levels.size() : 0), whole;
            parallel(rows, 16, [&](int from, int until) {
                const Ramp ramp(*this, 0, columns, 4);
                Work shade((size_t)4 * columns), full(columns);
                for (int row = from; row < until; row++) {
                    const int y = 4 * row;
                    shadeRow(y, ramp, shade.data());
                    fullRow(shade.data(), columns, full.data());
                    float* o = &levels[(size_t)row * columns];
                    for (int c = 0; c < columns; c++) {
                        const int x = 4 * c;
                        float v[4];
                        for (int k = 0; k < 4; k++) {
                            int p = plane[k];
                            v[p] = min(full[c], image[(size_t)(y + k / 2) * w + x + k % 2] * wb[p] * shade[(size_t)p * columns + c]) * gain;
                        }
                        o[c] = (v[0] + v[1] + v[2] + v[3]) * 0.25f;
                        if (!judged.empty()) judged[(size_t)row * columns + c] = min(o[c], full[c] * gain * counted);
                        if (!colors) continue;
                        redder[(size_t)row * columns + c] = v[0] - (v[1] + v[2]) / 2;
                        bluer[(size_t)row * columns + c] = v[3] - (v[1] + v[2]) / 2;
                    }
                }
            });
            if (night) whole = levels;
            if (!fixed) findHaze(judged.empty() ? levels : judged, redder, bluer, rows, columns, grid.cell);
            if (night) {
                const Ramp ramp(*this, Sky::centre(0), max(1, columns / Sky::EACH), Sky::CELL);
                Work green(ramp.n);
                int greens = -1;
                sky.reset(new Sky(whole, redder, bluer, columns, rows, measured, rotation, [&](int x, int y, float v) {
                    if (greens != y) shadePlane(min(greens = y, h - 1), 1, ramp, green.data());
                    const float k = noiseGain * gain * green[x / Sky::CELL];
                    return (noiseS * v * k + noiseO * k * k) / frames / (Sky::CELL * Sky::CELL / 4);
                }, [&](int x, int y) {
                    float v;
                    hazeRow(haze, y, x, 1, 1, &v);
                    return v;
                }));
                if (sky->share == 0) sky.reset();
                else for (int y = 0; y < sky->rows; y++) for (int x = 0; x < sky->columns; x++) grid.mark(Sky::centre(x), Sky::centre(y), sky->found[(size_t)y * sky->columns + x], sky->much[(size_t)y * sky->columns + x], sky->clear[(size_t)y * sky->columns + x]);
            }
            parallel(rows, 16, [&](int from, int until) {
                float* __restrict o = levels.data();
                Work veil(columns, 0.f);
                for (int row = from; row < until; row++) {
                    float* __restrict p = o + (size_t)row * columns;
                    if (!haze.empty()) hazeRow(haze, 4 * row, 0, columns, 4, veil.data());
                    for (int c = 0; c < columns; c++) p[c] = stops(p[c] - veil[c]);
                    if (!judged.empty()) for (int c = 0; c < columns; c++) judged[(size_t)row * columns + c] = stops(judged[(size_t)row * columns + c] - veil[c]);
                    if (lit) std::copy(veil.begin(), veil.end(), veils.begin() + (size_t)row * columns);
                }
            });
            // whose light the face shows, as Person in Develop.kt
            float person = 0, hazy = 0;
            if (lit) {
                double light = 0, sum = 0, r = 0, b = 0, veil = 0;
                int n = 0;
                for (int row = 0; row < rows; row++) for (int c = 0; c < columns; c++) {
                    if (4 * c < face[0] * w || 4 * c >= face[2] * w || 4 * row < face[1] * h || 4 * row >= face[3] * h) continue;
                    const size_t i = (size_t)row * columns + c;
                    light += levels[i];
                    sum += std::exp2(levels[i]);
                    r += redder[i];
                    b += bluer[i];
                    veil += veils[i];
                    n++;
                }
                person = (float)(light / max(n, 1));
                hazy = (float)(veil / std::max(veil + n * std::exp2((double)person), 1e-9));
                const float red = (float)(r / std::max(sum, 1e-9)), blue = (float)(b / std::max(sum, 1e-9)), size = red * red + blue * blue, sure = clamp((std::sqrt(size) - 0.1f) * 10, 0, 1);
                skinWarmth = red - blue;
                skinRed = red;
                skinBlue = blue;
                const float middleX = (face[0] + face[2]) / 2 * w, middleY = (face[1] + face[3]) / 2 * h, wide = 1 / max(1.f, (face[2] - face[0]) * w), high = 1 / max(1.f, (face[3] - face[1]) * h);
                grid.skin.resize(grid.sum.size());
                parallel(rows, 16, [&](int from, int until) {
                    for (int row = from; row < until; row++) {
                        const size_t line = (size_t)row * columns;
                        const float *s = &levels[line], *u = &redder[line], *v = &bluer[line], dy = (4 * row - middleY) * high;
                        float* __restrict o = &veils[line];
                        for (int c = 0; c < columns; c++) {
                            const float dx = (4 * c - middleX) * wide, away = std::sqrt(dx * dx + dy * dy);
                            const float place = (1 - smoothStep(0.6f, 0.9f, away)) * (1 - smoothStep(1.5f, 2.5f, std::fabs(s[c] - person)));
                            const float scale = 1 / max(size * fastExp2(s[c]), 1e-9f), along = (u[c] * red + v[c] * blue) * scale, beside = std::fabs(u[c] * blue - v[c] * red) * scale;
                            const float color = sure * smoothStep(0.4f, 0.8f, along) * (1 - smoothStep(2, 3, along)) * (1 - smoothStep(0.5f, 1, beside));
                            const float veiled = o[c] / (o[c] + fastExp2(s[c]));
                            const float other = (sure - color) * smoothStep(0.45f, 0.6f, away) * (1 - smoothStep(0.2f, 0.5f, veiled));
                            o[c] = max(place * (1 - other), color) * smoothStep(person - 3.5f, person - 2, s[c]);
                        }
                    }
                });
            }
            int dark[68] = {}, tops[68] = {}, all = rows * columns;
            for (int row = 0; row < rows; row++) for (int c = 0; c < columns; c++) {
                const float s = levels[(size_t)row * columns + c];
                const size_t node = grid.add(4 * c, 4 * row, s);
                if (lit) grid.skin[node] += veils[(size_t)row * columns + c];
                tops[min(max((int)((s + 12) * 4), 0), 67)]++;
                dark[min(max((int)(((judged.empty() ? s : judged[(size_t)row * columns + c]) + 12) * 4), 0), 67)]++;
            }
            auto level = [&](float share, const int* of) {
                int left = (int)(all * share), bin = 0;
                while (bin < 67 && left >= of[bin]) left -= of[bin++];
                return bin / 4.f - 12;
            };
            const float bright = level(0.95f, dark);
            squeeze = min(0.8f, 2 * localTone * clamp(1 - (BRIGHT - MIDDLE) / max(bright - MIDDLE, 1e-3f), 0.15f, 0.55f));
            // as Exposure in Develop.kt
            auto average = [&](auto of) {
                double sum = 0;
                for (int i = 0; i < 68; i++) sum += (double)of(clamp((i + 0.5f) / 4 - 12 - asked, -8, 0)) * dark[i];
                return (float)(sum / max(all, 1));
            };
            const float seen = average([](float v) { return v; });
            shade = clamp(MIDDLE - seen + 1.5f, 2.4f, 4.5f);
            int beyond = 0;
            for (int i = 51; i < 68; i++) beyond += dark[i];
            const float lamps = spotX < 0 ? clamp(std::log2((float)beyond / max(all, 1) + 1e-6f) / 4.9f + 2.5f, 0, 1) : 0;
            // the light of what was tapped
            double tapped = 0;
            int count = 0;
            if (spotX >= 0) for (int row = 0; row < rows; row++) for (int c = 0; c < columns; c++) {
                if (std::fabs(4 * c - spotX * w) > 0.05f * w || std::fabs(4 * row - spotY * h) > 0.05f * w) continue;
                tapped += levels[(size_t)row * columns + c];
                count++;
            }
            const float spot = count ? (float)(tapped / count) : 0;
            float dim = 0, moved = 0, more = 0;
            auto usual = [&](float s) { return pulled(s) + moved; };
            auto change = [&](float s) { return usual(s) - 0.2f * dim * max(0.f, MIDDLE - 1 - s); };
            auto choose = [&](float lamps) {
                // as indoors() in Develop.kt
                const float indoors = 0.5f * automatic * smoothStep(-2, -1.3f, this->dim) * (1 - smoothStep(-1.1f, -0.3f, this->dim));
                dim = fixed ? 0 : clamp(this->dim + lamps * clamp(-3.2f - seen, 0, 1.3f), 0, 1);
                // as lit in Develop.kt
                const float t = lit ? clamp((person - asked - seen - 0.5f) / 1.5f, 0, 1) : 0, window = t * t * (3 - 2 * t);
                auto liftBy = [&](float tone) { return fixed ? 0 : (1 - 0.7f * dim) * min(0.6f, tone * (0.45f + 1.3f * automatic * clamp((-2.4f - seen) / 1.5f, 0, 1))) * (1 - 0.65f * window); };
                lift = liftBy(min(localTone, 0.35f));
                extra = liftBy(localTone) - lift;
                const float aim = seen + automatic * (-1.9f + (seen + 2.3f) / 3 - seen) + asked - 1.6f * dim;
                const float wish = aim - average([&](float v) { return v + asked + pulled(v + asked); });
                // as lightestOf() in Develop.kt: a window is white anyway and must not turn the whole room dark
                float lightest = bright;
                if (beyond < all) {
                    // as surelyWindow() in Develop.kt
                    double far = 0;
                    for (int i = 0; i < 68; i++) far += (double)((float)dark[i] * smoothStep(1.25f, 1.75f, i / 4.f - 12));
                    const float sure = smoothStep(0.015f, 0.03f, (float)(far / max(all, 1)));
                    // as lightestPart() in Develop.kt
                    auto part = [&](bool room) {
                        float counts[68];
                        double wanted = 0, got = 0, sum = 0;
                        for (int i = 0; i < 68; i++) wanted += counts[i] = room && i >= 51 ? 0.f : (float)dark[i];
                        wanted *= 0.15f;
                        for (int i = 67; i >= 0; i--) {
                            const double more = std::min((double)counts[i], wanted - got);
                            sum += more * (i / 4.f - 12);
                            got += more;
                        }
                        return got > 0 ? (float)(sum / got) : -12.f;
                    };
                    const float whole = part(false), room = part(true), without = room + (max(whole, room) - room) * smoothStep(0.2f, 0.9f, (float)beyond / all);
                    lightest += (without + (whole - without) * hazeLamp * (1 - sure) - bright) * smoothStep(-2, -1.3f, this->dim) * (1 - smoothStep(-0.6f, 0, this->dim));
                }
                const float now = std::exp2(lightest - asked) * fastExp2(pulled(lightest));
                auto boostBy = [&](float wish) {
                    if (fixed) return 1.f;
                    const float scene = max(min(std::exp2(clamp(wish, -0.75f - dim, count ? 3.f : 1.15f)), max(1.f, 1.7f / now)), min((0.41f - 0.05f * dim) / now, 1.5f));
                    if (!count) return scene;
                    const float shown = spot - asked + pulled(spot) + std::log2(scene);
                    return scene * std::exp2(clamp(clamp(shown, -2.8f, -0.9f) - shown, -0.7f, 0.35f));   // as LITTLE in Develop.kt
                };
                boost = boostBy(wish - indoors);
                // as WALL in Develop.kt: a large white wall in a room with its lamps on must not glare
                if (!fixed && !count) {
                    int left = 0, bin = 0;
                    for (int i = 0; i < 51; i++) left += dark[i];
                    left = (int)((int64_t)left * 3 / 4);
                    while (bin < 50 && left >= dark[bin]) left -= dark[bin++];
                    const float pale = (bin + (float)left / (float)max(1, dark[bin])) / 4 - 12, shown = pale - asked + pulled(pale) + std::log2(boost);
                    boost *= std::exp2(clamp(std::log2(0.31f) - shown, -0.4f, 0) * smoothStep(-1.3f, -0.9f, this->dim) * lamps * (1 - dim));
                }
                const float kept = std::log2(boostBy(wish) / boost);
                // only skin changes for the sake of a face, see Exposure in Develop.kt
                moved = std::log2(boost);
                const float shown = person - asked + kept + usual(person), least = -2.4f + 0.1f * dim;
                auto wanted = [&](float most) { return lit ? clamp(clamp(shown, least, max(least, most - 0.4f * dim)) - shown, -0.9f - window, 1.2f - 0.6f * hazy + 1.4f * dim) + kept : 0; };
                // what Night adds is for the room
                const float down = min(0.f, wanted(-1.7f)) * window;
                more = wanted(-1.7f - max(0.f, forShade)) - down;
                moved += down;
                boost *= std::exp2(down);
            };
            // whoever is in the picture is shown as without the lamps, see alone in Develop.kt
            choose(lit ? 0 : lamps);
            const float aloneLift = lift, aloneExtra = extra, aloneMoved = moved, aloneDim = dim, aloneMore = more;
            if (lit && lamps > 0) choose(lamps);
            // by how many stops skin changes
            auto skinned = [&](float s) {
                const float beyond = clamp(aloneMore > 0 ? s - person : person - s, 0, 2);
                return pulled(s, aloneLift, aloneExtra) + aloneMoved - 0.2f * aloneDim * max(0.f, MIDDLE - 1 - s) + aloneMore * (1 - 0.25f * beyond);
            };
            float s = level(0.005f, dark);
            blackPoint = min(0.025f, fastExp2(s + change(s)));
            // room for the brightest light that is really there, see Develop.kt
            float top = min(peak, fastExp2(level(0.998f, tops) + 1));
            white = top * fastExp2(change(stops(top)));
            grid.smooth();
            if (lit && warm > 1 && !haze.empty()) {
                // as Cooler in Develop.kt
                const float sure = smoothStep(0.3f, 0.5f, skinWarmth);
                coolRed = 0.75f * (1 - 1 / warm);
                coolBlue = 0.75f * (warm - 1);
                skinNear.resize(grid.sum.size() / ToneGrid::BINS);
                for (size_t node = 0; node < skinNear.size(); node++) {
                    float own = 0, every = 1e-4f;
                    for (size_t i = node * ToneGrid::BINS; i < (node + 1) * ToneGrid::BINS; i++) {
                        own += grid.skin[i];
                        every += grid.count[i];
                    }
                    skinNear[node] = min(1.f, 3 * own / every) * sure;
                }
            }
            // whoever taps the sky wants to see it
            const float below = sky && count ? Sky::smoothly(sky->level + 0.5f, sky->level + 1.5f, spot) : 1;
            grid.decide([&](size_t node, float light, float s, float skin, float above, float level) {
                const float all = change(s);
                return all + (skin > 0 ? (skinned(s) - all) * skin : 0) - (glare == 0 ? 0 : glareAt(node, light) * grid.besideLamp(s) * max(0.f, 1 - skin)) - (above == 0 ? 0 : sky->darker(level + change(level), blackPoint, asked) * below * above * Sky::concerns(s, level) * max(0.f, 1 - skin));
            }, this->usual);
        }
        white = max(1.f, white);
        const float bend = bendFor(white);
        if (bend != 0) {
            // as crispFor() in Develop.kt
            const float a = 1 + bend * (white - KNEE), slope = white * (1 - KNEE) * bend / (a * std::log(a));
            crisp = clamp(0.6f * (1 / slope - 1), 0, 1.5f);
        }
        whiteStops = std::log2(white);
        tone.resize(TONES);
        for (auto* t : {&ready, &rolled, &own, &plain}) t->resize(TONES);
        // the largest of [rolled] is the square root of [white], which has to fit as well
        rolledBits = 16;
        while (std::sqrt(white) * (1 << rolledBits) > 65535) rolledBits--;
        for (int i = 0; i < TONES; i++) {
            float q = i / (TONES - 1.f), v = q * q * white;
            tone[i] = displayTone(v, white, contrast, bend);
            ready[i] = (uint16_t)(tone[i] * 1023 + 0.5f);
            own[i] = (uint16_t)((tone[i] * (1 - KEEP) * 1023 + 0.5f) * 64);
            plain[i] = (uint16_t)(displayTone(q * q, 1, contrast, 0) * KEEP * 1023 * 64 + 0.5f);
            // how far a color moves along the square-root scale of [plain] when its brightest part is at i
            rolled[i] = bend == 0 || v <= KNEE ? 0 : (uint16_t)((1 << rolledBits) * std::sqrt((KNEE + (1 - KNEE) * std::log(1 + bend * (v - KNEE)) / std::log(1 + bend * (white - KNEE))) / (q * q)));
        }
        watch.lap("measure");
        if (denoise > 0) findBlotches();
        if (denoise > 0 && sky) sky->leaveOut(cells->light, cells->columns, cells->rows, gain);
        watch.lap("blotches");
        const int down = max(1, (h + HEIGHT / 2) / HEIGHT), across = max(1, (w + WIDTH / 2) / WIDTH);
        parallel(down * across, 1, [&](int job, int) {
            // even edges, so that every part starts with the same color of the sensor's pattern
            auto edge = [](int size, int k, int parts) { return k == parts ? size : (int)((int64_t)size * k / parts) & ~1; };
            const int r = job / across, k = job % across;
            Tile(*this, edge(h, r, down), edge(h, r + 1, down), edge(w, k, across), edge(w, k + 1, across), localTone > 0 ? &grid : nullptr).run();
        });
        watch.lap("develop");
    }

    static constexpr int CELL = 4;  // blocks of 2x2 pixels along each side of a cell, and cells along each side of a larger one
    static constexpr float LESS = 0.5916f;  // color differences count for less than brightness: the square root of 0.35

    /** A small picture, as Level in Blotches.kt: brightness, red and blue against green, and how much of their differences is noise. */
    struct Level {
        const int columns, rows;
        Floats light, red, blue, alike, own;
        Level(int columns, int rows) : columns(columns), rows(rows) {
            for (Floats* a : {&light, &red, &blue, &alike, &own}) a->resize((size_t)columns * rows);
        }

        /** The color at [n] places of a finer picture, [CELL] to a cell, from place [x] in row [y] on. [t] has room for columns + 2, [o] for n + 8. */
        const float* between(const Floats& a, int x, int y, int n, float* t, float* __restrict o) const {
            const float fy = clamp((y - (CELL - 1) / 2.f) / CELL, 0, rows - 1.f);
            const int y0 = (int)fy, first = (x + 2) / CELL - 1, groups = (n + 2 * CELL - 2) / CELL;
            const float ay = fy - y0, *p = &a[(size_t)y0 * columns], *q = &a[(size_t)min(y0 + 1, rows - 1) * columns];
            for (int c = first; c <= first + groups; c++) {
                const int k = min(max(c, 0), columns - 1);
                t[c - first] = p[k] + (q[k] - p[k]) * ay;
            }
            static const float part[CELL] = {0.125f, 0.375f, 0.625f, 0.875f};
            for (int c = 0; c < groups; c++) for (int i = 0; i < CELL; i++) o[c * CELL + i] = t[c] + (t[c + 1] - t[c]) * part[i];
            return o + x - (first * CELL + 2);
        }
    };

    std::unique_ptr<Level> cells;

    /** Finds the colors of cells of 8x8 and of 32x32 pixels, for taking blotches out. As Blotches.kt. */
    void findBlotches() {
        const int hw = w / 2, hh = h / 2;
        cells.reset(new Level((hw + CELL - 1) / CELL, (hh + CELL - 1) / CELL));
        parallel(cells->rows, 4, [&](int from, int until) {
            const int n = cells->columns, whole = hw / CELL;
            const Ramp ramp(*this, CELL, n, 2 * CELL);
            Work shade((size_t)4 * n), full(n), most((size_t)16 * n), sums((size_t)16 * n), count(4 * n);
            for (int cy = from; cy < until; cy++) {
                shadeRow(2 * CELL * cy + CELL, ramp, shade.data());
                fullRow(shade.data(), n, full.data());
                for (int k = 0; k < 4; k++) {
                    const float *s = &shade[(size_t)plane[k] * n], own = wb[plane[k]];
                    float* o = &most[(size_t)(k / 2) * 4 * n + k % 2];
                    for (int c = 0; c < n; c++) o[4 * c] = o[4 * c + 2] = full[c] / (own * s[c]);
                }
                std::fill(sums.begin(), sums.begin() + 8 * n, 0.f);
                std::fill(count.begin(), count.end(), 0.f);
                const int top = cy * CELL, bottom = min(hh, top + CELL);
                for (int y = 2 * top; y < 2 * bottom; y++) {
                    const float *__restrict in = image + (size_t)y * w, *__restrict limit = &most[(size_t)(y & 1) * 4 * n];
                    float* __restrict o = &sums[(size_t)(y & 1) * 4 * n];
                    for (int c = 0; c < whole; c++) for (int i = 0; i < 4; i++) o[4 * c + i] += min(in[8 * c + i], limit[4 * c + i]) + min(in[8 * c + 4 + i], limit[4 * c + i]);
                    for (int x = 8 * whole; x < 2 * hw; x++) o[4 * whole + x % 4] += min(in[x], limit[4 * whole + x % 4]);
                }
                if (weights) for (int y = top; y < bottom; y++) {
                    const float* __restrict in = weights + (size_t)y * hw;
                    float* __restrict o = count.data();
                    for (int x = 0; x < hw; x++) o[x] += in[x];
                }
                const size_t line = (size_t)cy * n;
                for (int c = 0; c < n; c++) {
                    const int blocks = (min(hw, (c + 1) * CELL) - c * CELL) * (bottom - top);
                    const float each = 1.f / blocks, clean = 1 / (weights ? count[4 * c] + count[4 * c + 1] + count[4 * c + 2] + count[4 * c + 3] : frames * blocks);
                    float mean[4], noise[4];
                    for (int k = 0; k < 4; k++) {
                        const int p = plane[k];
                        const float *s = &sums[(size_t)(k / 2) * 4 * n + 4 * c + k % 2], own = wb[p] * shade[(size_t)p * n + c], v = (s[0] + s[2]) * each;
                        mean[p] = v * own;
                        noise[p] = (noiseS * max(v, 0.f) + noiseO) * own * own * clean;
                    }
                    const float green = (mean[1] + mean[2]) / 2, noiseGreen = (noise[1] + noise[2]) / 4, r = mean[0] - green, b = mean[3] - green;
                    const float colors = noise[0] + 2 * noiseGreen + noise[3];
                    cells->red[line + c] = r;
                    cells->blue[line + c] = b;
                    cells->light[line + c] = green + (r + b) / 4;
                    cells->alike[line + c] = 16 * denoise * ((noise[0] + 4 * noiseGreen + noise[3]) / 16 + LESS * LESS * colors);
                    cells->own[line + c] = 0.3f * denoise * colors;
                }
            }
        });
        Level large((cells->columns + CELL - 1) / CELL, (cells->rows + CELL - 1) / CELL);
        for (int y = 0; y < large.rows; y++) for (int x = 0; x < large.columns; x++) {
            const int right = min(cells->columns, (x + 1) * CELL), bottom = min(cells->rows, (y + 1) * CELL);
            const float each = 1.f / ((right - x * CELL) * (bottom - y * CELL));
            float l = 0, r = 0, b = 0, alike = 0;
            for (int j = y * CELL; j < bottom; j++) for (int i = x * CELL; i < right; i++) {
                const size_t k = (size_t)j * cells->columns + i;
                l += cells->light[k];
                r += cells->red[k];
                b += cells->blue[k];
                alike += cells->alike[k];
            }
            const size_t k = (size_t)y * large.columns + x;
            large.light[k] = l * each;
            large.red[k] = r * each;
            large.blue[k] = b * each;
            large.alike[k] = alike * each * each;
        }
        average(large, nullptr);
        average(*cells, &large);
    }

    /** Gives each cell the color of those around it that look the same, and then that of the [coarser] ones where it hardly differs. */
    static void average(Level& a, const Level* coarser) {
        const int n = a.columns, reach = 4;
        Floats red(a.red.size()), blue(a.red.size());
        parallel(a.rows, 12, [&](int from, int until) {
            const int top = max(0, from - reach), end = min(a.rows, until + reach);
            Averager like(n, end - top, 3, a.rows - 1, true);
            Work limit(n), r(n), b(n), line(n + 2), wide(n + 8), wide2(n + 8);
            for (int y = top; y < end; y++) {
                const size_t at = (size_t)y * n;
                for (int x = 0; x < n; x++) {
                    r[x] = a.red[at + x] * LESS;
                    b[x] = a.blue[at + x] * LESS;
                }
                like.fill(0, y, &a.light[at]);
                like.fill(1, y, r.data());
                like.fill(2, y, b.data());
            }
            float* to[] = {r.data(), b.data()};
            for (int y = from; y < until; y++) {
                const size_t at = (size_t)y * n;
                for (int x = 0; x < n; x++) limit[x] = 1 / (a.alike[at + x] + 1e-14f);
                like.color(y, limit.data(), to);
                for (int x = 0; x < n; x++) {
                    r[x] = a.red[at + x] + r[x] * (1 / LESS);
                    b[x] = a.blue[at + x] + b[x] * (1 / LESS);
                }
                if (coarser) settle(coarser->between(coarser->red, 0, y, n, line.data(), wide.data()), coarser->between(coarser->blue, 0, y, n, line.data(), wide2.data()), n, &a.own[at], r.data(), b.data());
                memcpy(&red[at], r.data(), n * sizeof(float));
                memcpy(&blue[at], b.data(), n * sizeof(float));
            }
        });
        a.red.swap(red);
        a.blue.swap(blue);
    }

    /** Moves colors to those of a coarser picture, the less the more they differ. [noise] is the variance of a color before it was averaged. */
    static void settle(const float* __restrict coarseR, const float* __restrict coarseB, int n, const float* __restrict noise, float* __restrict r, float* __restrict b) {
        for (int x = 0; x < n; x++) {
            const float dr = r[x] - coarseR[x], db = b[x] - coarseB[x], apart = dr * dr + db * db, stays = apart / (apart + noise[x] + 1e-14f);
            r[x] = coarseR[x] + dr * stays;
            b[x] = coarseB[x] + db * stays;
        }
    }

    /**
     * The rows of a plane that were made last. A new one takes the place of the oldest, so nothing ever moves, and as few are
     * kept as the next steps need: what fits in the cache does not have to be fetched from main memory again.
     */
    struct Rows {
        int w, count, end;  // the next row to make
        Work d;
        Rows(int w, int count, int first) : w(w), count(count), end(first), d((size_t)w * count) {}
        float* operator[](int y) { return d.data() + (size_t)(y % count) * w; }
    };

    /** One part of the picture, with enough beside it for every filter. */
    struct Tile {
        const Develop& d;
        const ToneGrid* grid;
        const int from, until, left, right;  // what it has to deliver
        const int x0, w, hw, pw, first;      // what it works on; a few mirrored pixels on every side keep filling colors simple
        const bool clean, texture;
        const Ramp ramp;
        Rows bayer, limits, greens, luma, red, blue, smooth, around, halfL, halfR, halfB, cleanR, cleanB, fulls, greenshade;
        Averager likeLuma, likeColor;
        Work shade, full, noise, expected, likely, limit, change, change2, faint, coarseR, coarseB, detail, lift, veil, beside, own, line, cr, cb, slice, sum, count, column, share;
        std::vector<uint16_t, Reuse<uint16_t>> index;
        int shared = 0;  // how many rows are in the sums of [surroundings], 0 before the first

        static constexpr int PAD = 4;

        Tile(const Develop& d, int from, int until, int left, int right, const ToneGrid* grid)
            : d(d), grid(grid), from(from), until(until), left(left), right(right), x0(max(0, left - SIDE)), w(min(d.w, right + SIDE) - x0), hw(w / 2), pw(w + 2 * PAD),
              first(max(0, from - MARGIN)), clean(d.denoise > 0), texture(grid && d.crisp > 0), ramp(d, x0, w, 1), bayer(pw, SLAB + 6, max(0, first - 3)), limits(w, SLAB + 3, bayer.end), greens(pw, SLAB + 2, max(0, first - 1)),
              luma(w, SLAB + MARGIN + 1, first), red(w, clean ? SLAB : SLAB + MARGIN, first), blue(w, red.count, first), smooth(w, clean ? SLAB + 3 : 0, max(0, from - 3)), around(w, texture ? SLAB + 2 * AROUND : 0, max(0, from - AROUND)),
              halfL(hw, clean ? SLAB / 2 + 7 : 0, first / 2), halfR(hw, halfL.count, first / 2), halfB(hw, halfL.count, first / 2),
              cleanR(hw, clean ? SLAB / 2 + 2 : 0, max(0, from / 2 - 1)), cleanB(hw, cleanR.count, cleanR.end),
              fulls(w, MARGIN + SLAB + 4, first), greenshade(w, fulls.count, first),
              likeLuma(w, clean ? SLAB + 6 : 0, 2, d.h - 1), likeColor(hw, clean ? SLAB / 2 + 9 : 0, 3, d.h / 2 - 1),
              shade((size_t)4 * w), full(w), noise(w), expected(w), likely(w + 4), limit(w), change(w), change2(w), faint(hw), coarseR(w + 8), coarseB(w + 8), detail(w, 0.f), lift(w, d.gain), veil(w, 0.f), beside(w, 0.f), own(w), line(w), cr(w), cb(w), sum(w), count(w),
              column((size_t)2 * (w + 2 * AROUND + 4)), share(w), index((size_t)3 * w) {}

        void run() {
            // the first rows need some above them, which are made a few at a time as well
            for (int row = max(0, from - MARGIN); row < until; row += SLAB) slab(row, min(row + SLAB, until));
        }

        /** Every step makes just the rows that the next steps need for the rows up to [until]. */
        void slab(int row, int until) {
            const int bottom = min(d.h, until + MARGIN);
            while (luma.end < bottom) {
                const int next = min(bottom, luma.end + SLAB);
                readBayer(min(d.h, next + 3));
                while (greens.end < min(d.h, next + 1)) greenRow(greens.end);
                while (luma.end < next) fillRow(luma.end);
                if (clean) shrinkRows(next / 2);
            }
            if (clean) {
                smoothRows(min(d.h, until + 3));
                cleanColor(min(d.h / 2, until / 2 + 1));
            }
            if (texture) surroundings(min(d.h, until + AROUND));
            for (int y = max(row, from); y < until; y++) deliver(y);
        }

        // noise[] holds k/frames; the variance of a signal s is (S*s + O*k) * k/frames
        float variance(float signal, float perFrame, float k) const { return (d.noiseS * max(signal, 0.f) + d.noiseO * k) * perFrame; }

        /** How much noise the lens correction and the number of frames leave in a row; [green] is the shading of the green pixels. */
        void noiseRow(int y, const float* __restrict green, float* __restrict o) const {
            if (!d.weights) {
                const float k = d.noiseGain / d.frames;
                for (int x = 0; x < w; x++) o[x] = green[x] * k;
                return;
            }
            const float *k = d.weights + (size_t)min(y / 2, d.h / 2 - 1) * (d.w / 2) + x0 / 2, gain = d.noiseGain;
            const int pairs = min(w, d.w / 2 * 2 - x0) / 2;
            for (int i = 0; i < pairs; i++) {
                const float each = gain / k[i];
                o[2 * i] = green[2 * i] * each;
                o[2 * i + 1] = green[2 * i + 1] * each;
            }
            for (int x = 2 * pairs; x < w; x++) o[x] = green[x] * gain / k[pairs - 1];
        }

        /** Light corrected for the lens and the white balance, and nowhere brighter than all colors can show. */
        void readBayer(int end) {
            for (int y = bayer.end; y < end; y++) {
                d.shadeRow(y, ramp, shade.data());
                d.fullRow(shade.data(), w, full.data());
                memcpy(fulls[y], full.data(), (size_t)w * sizeof(float));
                memcpy(greenshade[y], &shade[w], (size_t)w * sizeof(float));
                d.limitRow(shade.data(), w, d.firstPlanes, d.first == 1 ? 2 : 1, limits[y]);
                const float *__restrict in = d.image + (size_t)y * d.w + x0, *fu = full.data();
                float* __restrict o = bayer[y] + PAD;
                const int p0 = d.plane[(y & 1) * 2], p1 = d.plane[(y & 1) * 2 + 1];
                const float *s0 = &shade[(size_t)p0 * w], *s1 = &shade[(size_t)p1 * w], k0 = d.wb[p0], k1 = d.wb[p1];
                for (int x = 0; x + 1 < w; x += 2) {
                    o[x] = min(fu[x], in[x] * k0 * s0[x]);
                    o[x + 1] = min(fu[x + 1], in[x + 1] * k1 * s1[x + 1]);
                }
                if (w & 1) o[w - 1] = min(fu[w - 1], in[w - 1] * k0 * s0[w - 1]);
                for (int k = 1; k < PAD; k++) {
                    o[-k] = o[k];
                    o[w - 1 + k] = o[w - 1 - k];
                }
            }
            bayer.end = limits.end = fulls.end = greenshade.end = max(bayer.end, end);
        }

        int mirrored(int y) const { return y < 0 ? -y : y >= d.h ? 2 * d.h - 2 - y : y; }

        /** Green everywhere, along edges instead of across them, as greenAt() in Demosaic.kt. */
        void greenRow(int y) {
            auto line = [&](int y) { return bayer[mirrored(y)] + PAD; };
            const float *up2 = line(y - 2), *up = line(y - 1), *here = line(y), *down = line(y + 1), *down2 = line(y + 2);
            float* __restrict o = greens[y] + PAD;
            // the green pixels are there already. The first and last column beyond the border are needed too
            memcpy(o - 1, here - 1, (w + 2) * sizeof(float));
            const int other = d.cfa[(y & 1) * 2] == 1 ? 1 : 0;
            for (int x = other == 1 ? -1 : 0; x <= w; x += 2) {
                const float c = here[x], a = here[x - 1], b = here[x + 1], e = up[x], f = down[x];
                const float bendAcross = 2 * c - here[x - 2] - here[x + 2], bendAlong = 2 * c - up2[x] - down2[x];
                const float across = within((a + b) * 0.5f + bendAcross * 0.25f, a, b), along = within((e + f) * 0.5f + bendAlong * 0.25f, e, f);
                const float changeAcross = std::fabs(a - b) + std::fabs(bendAcross) + 1e-6f, changeAlong = std::fabs(e - f) + std::fabs(bendAlong) + 1e-6f;
                o[x] = (across * changeAlong + along * changeAcross) / (changeAcross + changeAlong);
            }
            greens.end = y + 1;
        }

        static inline float within(float v, float a, float b) {
            const float low = min(a, b), high = max(a, b);
            return min(max(v, low - 0.2f * std::fabs(low)), high + 0.25f * std::fabs(high));
        }

        /** How a color differs from green between two pixels, the one that is as bright as [g] counting most. */
        static inline float between(float c1, float g1, float c2, float g2, float g, float least) {
            const float apart1 = std::fabs(g1 - g) + least, apart2 = std::fabs(g2 - g) + least;
            return ((c1 - g1) * apart2 + (c2 - g2) * apart1) / (apart1 + apart2);
        }

        /** Fills in the two colors each pixel did not see, as demosaicPixel() in Demosaic.kt, and splits brightness from color. */
        void fillRow(int y) {
            const int above = mirrored(y - 1), below = mirrored(y + 1);
            const float *up = bayer[above] + PAD, *here = bayer[y] + PAD, *down = bayer[below] + PAD;
            const float *gu = greens[above] + PAD, *gh = greens[y] + PAD, *gd = greens[below] + PAD;
            float *__restrict L = luma[y], *__restrict R = red[y], *__restrict B = blue[y];
            for (int phase = 0; phase < 2; phase++) {
                const int own = d.cfa[(y & 1) * 2 + phase], side = d.cfa[(y & 1) * 2 + (phase ^ 1)];
                if (own == 1) {
                    float *__restrict across = side == 0 ? R : B, *__restrict along = side == 0 ? B : R;
                    for (int x = phase; x < w; x += 2) {
                        const float g = here[x], least = 0.05f * std::fabs(g) + 1e-3f;
                        const float a = between(here[x - 1], gh[x - 1], here[x + 1], gh[x + 1], g, least), b = between(up[x], gu[x], down[x], gd[x], g, least);
                        across[x] = a;
                        along[x] = b;
                        L[x] = g + (a + b) * 0.25f;
                    }
                } else {
                    float *__restrict seen = own == 0 ? R : B, *__restrict missing = own == 0 ? B : R;
                    for (int x = phase; x < w; x += 2) {
                        const float g = gh[x], least = 0.05f * std::fabs(g) + 1e-3f, a = here[x] - g;
                        const float b = (between(up[x - 1], gu[x - 1], down[x + 1], gd[x + 1], g, least) + between(up[x + 1], gu[x + 1], down[x - 1], gd[x - 1], g, least)) * 0.5f;
                        seen[x] = a;
                        missing[x] = b;
                        L[x] = g + (a + b) * 0.25f;
                    }
                }
            }
            auto rebuild = d.first == 0 ? rebuildRow<0> : d.first == 1 ? rebuildRow<1> : rebuildRow<2>;
            rebuild(w, limits[y], L, R, B);
            luma.end = red.end = blue.end = y + 1;
        }

        /** Averages of 3x3 pixels, which decide what looks alike. */
        void smoothRows(int end) {
            float* s = line.data();
            for (int y = smooth.end; y < end; y++) {
                const bool edge = y == 0 || y == d.h - 1;
                const float *p = luma[max(0, y - 1)], *q = luma[y], *r = luma[min(d.h - 1, y + 1)], rows = edge ? 2 : 3, third = 1 / (3 * rows);
                if (!edge) for (int x = 0; x < w; x++) s[x] = p[x] + q[x] + r[x];
                else for (int x = 0; x < w; x++) s[x] = p[x] + r[x];
                float* o = smooth[y];
                for (int x = 1; x < w - 1; x++) o[x] = (s[x - 1] + s[x] + s[x + 1]) * third;
                o[0] = (s[0] + s[1]) / (2 * rows);
                o[w - 1] = (s[w - 1] + s[w - 2]) / (2 * rows);
                likeLuma.fill(0, y, o);
                likeLuma.fill(1, y, q);
            }
            smooth.end = max(smooth.end, end);
        }

        /** Colors at half size, where averaging them reaches further for less work. */
        void shrinkRows(int end) {
            const float scales[] = {0.25f, 0.25f * LESS, 0.25f * LESS};
            Rows *in[] = {&luma, &red, &blue}, *out[] = {&halfL, &halfR, &halfB};
            for (int y = halfL.end; y < end; y++) for (int k = 0; k < 3; k++) {
                const float *p = (*in[k])[2 * y], *q = (*in[k])[2 * y + 1], scale = scales[k];
                float* __restrict t = (*out[k])[y];
                for (int x = 0; x < hw; x++) t[x] = (p[2 * x] + p[2 * x + 1] + q[2 * x] + q[2 * x + 1]) * scale;
                likeColor.fill(k, y, t);
            }
            for (Rows* r : out) r->end = max(r->end, end);
        }

        void cleanColor(int end) {
            for (int y = cleanR.end; y < end; y++) {
                const float *l = halfL[y], *r = halfR[y], *b = halfB[y], *green = greenshade[min(2 * y, d.h - 1)], denoise = d.denoise, gain = d.noiseGain;
                float *few = limit.data(), *to[] = {change.data(), change2.data()};
                noiseRow(2 * y, green, noise.data());
                float* __restrict faint = this->faint.data();
                for (int x = 0; x < hw; x++) faint[x] = denoise * variance(l[x], noise[2 * x], gain * green[2 * x]);
                for (int x = 0; x < hw; x++) few[x] = 1 / (12 * faint[x] + 1e-12f);
                likeColor.color(y, few, to);
                float *__restrict cr = cleanR[y], *__restrict cb = cleanB[y];
                for (int x = 0; x < hw; x++) {
                    cr[x] = (r[x] + to[0][x]) * (1 / LESS);
                    cb[x] = (b[x] + to[1][x]) * (1 / LESS);
                    faint[x] *= 1.4f;
                }
                settle(d.cells->between(d.cells->red, x0 / 2, y, hw, line.data(), coarseR.data()), d.cells->between(d.cells->blue, x0 / 2, y, hw, line.data(), coarseB.data()), hw, faint, cr, cb);
                borrow(y, green, cr, cb);
            }
            cleanR.end = cleanB.end = max(cleanR.end, end);
        }

        /** As borrow() in Develop.kt: at an edge beside something nearly white, color comes from all the light around. */
        void borrow(int y, const float* green, float* __restrict cr, float* __restrict cb) {
            const float *l[5], *r[5], *b[5];
            for (int k = 0; k < 5; k++) {
                const int j = clamp(y + k - 2, 0, d.h / 2 - 1);
                l[k] = halfL[j];
                r[k] = halfR[j];
                b[k] = halfB[j];
            }
            // first five above each other, with two places more on both sides
            float *top = full.data() + 2, *low = expected.data() + 2, *all = likely.data() + 2, *allR = change.data() + 2, *allB = change2.data() + 2;
            for (int x = 0; x < hw; x++) {
                top[x] = max(max(l[1][x], l[2][x]), l[3][x]);
                low[x] = min(min(l[1][x], l[2][x]), l[3][x]);
                all[x] = l[0][x] + l[1][x] + l[2][x] + l[3][x] + l[4][x];
                allR[x] = r[0][x] + r[1][x] + r[2][x] + r[3][x] + r[4][x];
                allB[x] = b[0][x] + b[1][x] + b[2][x] + b[3][x] + b[4][x];
            }
            for (float* t : {top, low, all, allR, allB}) {
                t[-1] = t[-2] = t[0];
                t[hw] = t[hw + 1] = t[hw - 1];
            }
            const float light = d.gain, *own = l[2];
            for (int x = 0; x < hw; x++) {
                const float high = max(max(top[x - 1], top[x]), top[x + 1]), dark = min(min(low[x - 1], low[x]), low[x + 1]);
                const float c = clamp(((high - dark) / (high + dark + 1e-6f) - 0.3f) * (1 / 0.3f), 0, 1), w = clamp((high * light - 0.5f) * (1 / 0.7f), 0, 1);
                // what comes close to the sensor's limit has lost its color, green first
                const float f = clamp((high / (d.wb[1] * green[2 * x]) - 0.4f) * (1 / 0.4f), 0, 1), known = 1 - f * f * (3 - 2 * f);
                const float edge = c * c * (3 - 2 * c) * w * w * (3 - 2 * w), share = known * own[x] / ((all[x - 2] + all[x - 1] + all[x] + all[x + 1] + all[x + 2]) * LESS + 1e-6f);
                // which may take color away but never add any
                const float red = cr[x], blue = cb[x], mostR = std::fabs(red), mostB = std::fabs(blue);
                cr[x] = red + (clamp((allR[x - 2] + allR[x - 1] + allR[x] + allR[x + 1] + allR[x + 2]) * share, -mostR, mostR) - red) * edge;
                cb[x] = blue + (clamp((allB[x - 2] + allB[x - 1] + allB[x] + allB[x + 1] + allB[x + 2]) * share, -mostB, mostB) - blue) * edge;
            }
        }

        /** Colors back at full size: every pixel lies a quarter of the way from its own block to the next. */
        void widen(Rows& from, int y, float* __restrict o) {
            const float fy = clamp((y - 0.5f) / 2, 0, d.h / 2 - 1.f);
            const int a = (int)fy;
            const float ay = fy - a, *p = from[a], *q = from[min(a + 1, d.h / 2 - 1)];
            float* t = line.data() + 1;  // hw + 2 numbers fit, as w is at least 4
            for (int x = 0; x < hw; x++) t[x] = p[x] + (q[x] - p[x]) * ay;
            t[-1] = t[0];
            t[hw] = t[hw - 1];
            for (int x = 0; x < hw; x++) {
                o[2 * x] = 0.75f * t[x] + 0.25f * t[x - 1];
                o[2 * x + 1] = 0.75f * t[x] + 0.25f * t[x + 1];
            }
            if (w & 1) o[w - 1] = t[hw - 1];
        }

        /** As surroundings() in Develop.kt. */
        void surroundings(int end) {
            const int n = w + 2 * AROUND;
            float *sums = column.data(), *four = sums + n + 4, *inner = sums + AROUND;
            for (int y = around.end; y < end; y++) {
                const int j0 = max(0, y - AROUND), j1 = min(d.h - 1, y + AROUND);
                // the sums move down with the rows and start afresh now and then, before rounding adds up
                if (shared == 0 || (y > from + AROUND && (y - from - AROUND) % 32 == 0)) {
                    std::fill(sums, sums + n + 4, 0.f);
                    for (int j = j0; j <= j1; j++) {
                        const float* p = luma[j];
                        for (int x = 0; x < w; x++) inner[x] += p[x];
                    }
                } else {
                    static const Work none(1 << 16, 0.f);
                    const float *in = y + AROUND < d.h ? luma[y + AROUND] : none.data(), *gone = y - AROUND > 0 ? luma[y - AROUND - 1] : none.data();
                    for (int x = 0; x < w; x++) inner[x] += in[x] - gone[x];
                }
                if (shared != j1 - j0 + 1) {
                    shared = j1 - j0 + 1;
                    for (int x = 0; x < w; x++) share[x] = d.gain / (float)(shared * (min(w - 1, x + AROUND) - max(0, x - AROUND) + 1));
                }
                // thirteen columns are three times four and one more
                for (int x = 0; x < n; x++) four[x] = sums[x] + sums[x + 1] + sums[x + 2] + sums[x + 3];
                float* __restrict o = around[y];
                for (int x = 0; x < w; x++) o[x] = stops((four[x] + four[x + 4] + four[x + 8] + sums[x + 12]) * share[x]);
            }
            around.end = max(around.end, end);
        }

        /** One row without its noise. The shading of this row must be in [shade]. */
        void cleanLuma(int row, float* __restrict o) {
            const float *luma = this->luma[row], *here = smooth[row], *green = greenshade[row], denoise = d.denoise, gain = d.noiseGain, mix = 0.3f + 0.35f * denoise;
            float* __restrict lost = change2.data();
            noiseRow(row, green, noise.data());
            for (int x = 0; x < w; x++) expected[x] = variance(here[x], noise[x], gain * green[x]);
            // where it is dark enough to be mostly noise, nothing of the untouched pixel stays: see MOSTLY_NOISE and GENTLE in Develop.kt
            for (int x = 0; x < w; x++) lost[x] = min(1.f, 16 * expected[x] / (here[x] * here[x] + 1e-12f));
            for (int x = 0; x < w; x++) limit[x] = 1 / (1.5f * (1 + lost[x] * lost[x] * lost[x] * lost[x]) * denoise * expected[x] + 1e-12f);
            float* to[] = {change.data()};
            likeLuma.luma(row, limit.data(), to);
            for (int x = 0; x < w; x++) o[x] = luma[x] + change[x] * (mix + (1 - mix) * lost[x]);
        }

        /** Takes the noise out of the night sky, as calm() in Develop.kt. */
        void calm(int row, int a, int z) {
            const Sky& s = *d.sky;
            const int n = z - a;
            Sky::row<8>(s.smooth, s.narrow, row, left, n, &expected[a]);
            Sky::row<Sky::CELL>(s.maps[0], s.wide, row, left, n, &own[a]);
            Sky::row<Sky::CELL>(s.maps[1], s.wide, row, left, n, &change[a]);
            Sky::row<Sky::CELL>(s.maps[2], s.wide, row, left, n, &change2[a]);
            const float least = 1 / d.gain, same = d.gain * d.gain / (s.rough + 1e-12f);
            const float *__restrict here = expected.data(), *__restrict light = own.data(), *__restrict red = change.data(), *__restrict blue = change2.data();
            float *__restrict L = line.data(), *__restrict Cr = cr.data(), *__restrict Cb = cb.data();
            for (int x = a; x < z; x++) {
                const float apart = light[x] * least - L[x], most = min(apart, 0.f), k = 0.85f * here[x] * (1 - smoothStep(9, 16, most * most * same));
                L[x] += apart * k;
                Cr[x] += (red[x] * least - Cr[x]) * k;
                Cb[x] += (blue[x] * least - Cb[x]) * k;
            }
        }

        /** Local tone: how much to brighten every pixel of a row. */
        void tone(int row, const float* L, int a, int z) {
            const float gain = d.gain;
            float* __restrict level = own.data();
            for (int x = a; x < z; x++) level[x] = stops(L[x] * gain);
            const int cell = grid->cell, first = (x0 + a) / cell;
            grid->row(row, first, (x0 + z - 1) / cell + 2, slice);
            float* along = change2.data();
            if (texture) {
                // as texture() in Develop.kt
                const float *up = around[max(0, row - AROUND)], *down = around[min(d.h - 1, row + AROUND)];
                auto stand = [&](int x, int left, int right) {
                    float low = min(min(up[left], up[right]), min(down[left], down[right])), high = max(max(up[left], up[right]), max(down[left], down[right]));
                    detail[x] = clamp(max(0.f, own[x] - high) + min(0.f, own[x] - low), -1.5f, 1);
                };
                int x = a;
                for (; x < min(AROUND, z); x++) stand(x, 0, min(w - 1, x + AROUND));
                for (const int end = min(z, w - AROUND); x < end; x++) stand(x, x - AROUND, x + AROUND);
                for (; x < z; x++) stand(x, x - AROUND, w - 1);
            }
            if (!d.haze.empty()) {
                const float* v = veil.data();
                d.hazeRow(d.haze, row, x0 + a, z - a, 1, &veil[a]);
                if (!d.nearLamp.empty()) d.hazeRow(d.nearLamp, row, x0 + a, z - a, 1, &beside[a]);
                for (int x = a; x < z; x++) level[x] = stops(L[x] * gain - v[x]);
            }
            for (int x = a; x < z;) {
                const int g = (x0 + x) / cell, end = min(z, (g + 1) * cell - x0);
                for (int i = x; i < end; i++) along[i] = (float)(x0 + i - g * cell) * (1.f / cell);
                ToneGrid::change(slice.data() + (size_t)2 * (g - first) * ToneGrid::BINS, end - x, &own[x], &along[x], &sum[x], &count[x]);
                x = end;
            }
            const float *__restrict own = this->own.data(), *__restrict sum = this->sum.data(), *__restrict count = this->count.data(), *__restrict apart = detail.data();
            float* __restrict o = lift.data();
            const float most = d.crisp, range = 1 / (d.whiteStops + 1);
#pragma clang loop vectorize(enable)
            for (int x = a; x < z; x++) {
                const float change = sum[x] / count[x];
                float t = clamp((own[x] + change + 1) * range, 0, 1);
                o[x] = gain * fastExp2(change + most * t * t * (3 - 2 * t) * apart[x]);
            }
        }

        void deliver(int row) {
            // only the inner part is delivered
            const int a = left - x0, z = right - x0;
            const float *Cr = cr.data(), *Cb = cb.data(), *L = line.data();
            memcpy(full.data(), fulls[row], (size_t)w * sizeof(float));
            if (clean) {
                widen(cleanR, row, cr.data());
                widen(cleanB, row, cb.data());
                cleanLuma(row, line.data());
                if (d.sky && d.sky->touches(row, left, right - left)) calm(row, a, z);
            } else {
                Cr = red[row];
                Cb = blue[row];
                L = luma[row];
            }
            if (grid) tone(row, L, a, z);
            if (d.daylight > 0 && max(veil[a], *std::max_element(veil.begin() + a, veil.begin() + z)) > 0.1f * d.strongestHaze) {
                // as Haze.daylightIn in Develop.kt: what the lens spreads beside a window and cannot be proven leaves with its color
                const float *__restrict v = veil.data(), *__restrict l = L, *__restrict inR = Cr, *__restrict inB = Cb;
                float *__restrict oR = likely.data(), *__restrict oB = limit.data();
                const float least = 1 / d.gain, gain = d.gain, hr = d.hazeRed * least, hb = d.hazeBlue * least, tr = d.towardRed, tb = d.towardBlue, most = 1 / d.strongestHaze, known = d.daylight, usual = d.usualLean;
                for (int x = a; x < z; x++) {
                    const float dr = inR[x] - hr * v[x], db = inB[x] - hb * v[x], lean = max(0.f, dr * tr + db * tb), own = max(l[x] - v[x] * least, 1e-6f), share = lean / own, hazy = v[x] / (l[x] * gain), limit = 0.75f + 0.25f * smoothStep(0.25f, 0.5f, hazy);
                    const float gone = known * smoothStep(0, 0.08f, share - usual) * smoothStep(0.2f, 0.55f, lean * lean / max(dr * dr + db * db, 1e-12f)) * smoothStep(0.1f, 0.3f, v[x] * most) * smoothStep(0.08f, 0.2f, hazy) * (1 - smoothStep(0, 0.3f, share - limit));
                    oR[x] = inR[x] + gone * (own * usual * tr - dr);
                    oB[x] = inB[x] + gone * (own * usual * tb - db);
                }
                Cr = oR;
                Cb = oB;
            }
            if (!d.skinNear.empty() && d.skinIn(row, left, right)) {
                // as in Develop.kt: skin loses most of a lamp's warmth again
                d.hazeRow(d.skinNear, row, left, z - a, 1, &sum[a]);
                const float *__restrict near = sum.data(), *__restrict v = veil.data(), *__restrict l = L, *__restrict inR = Cr, *__restrict inB = Cb;
                float *__restrict oR = change.data(), *__restrict oB = change2.data();
                const float least = 1 / d.gain, hr = d.hazeRed * least, hb = d.hazeBlue * least, reds = d.coolRed, blues = d.coolBlue, warmth = 1 / max(d.skinWarmth, 1e-3f), sr = d.skinRed, sb = d.skinBlue, size = 1 / max(sr * sr + sb * sb, 1e-6f);
                for (int x = a; x < z; x++) {
                    const float own = l[x] - v[x] * least, dr = inR[x] - hr * v[x], db = inB[x] - hb * v[x], base = own - (dr + db) * 0.25f;
                    const float yellower = max(0.f, dr * sb - db * sr), skin = 1 - smoothStep(0.02f, 0.11f, yellower * yellower * size / max(dr * dr + db * db, 1e-12f));
                    const float much = near[x] * skin * smoothStep(0.5f, 0.75f, (dr - db) / max(own, 1e-6f) * warmth);
                    oR[x] = inR[x] - (base + dr) * reds * much;
                    oB[x] = inB[x] + (base + db) * blues * much;
                }
                Cr = oR;
                Cb = oB;
            }
            uint16_t *__restrict R = &index[0], *__restrict G = &index[w], *__restrict B = &index[(size_t)2 * w];
            // copies, so the compiler knows they stay the same and can do several pixels at once
            const float *c = d.matrix, scale = 1 / d.white, brightest = d.white, darkest = d.blackPoint, least = 1 / d.gain, *fu = full.data(), *li = lift.data(), *ve = veil.data(), *be = beside.data();
            const float c0 = c[0], c1 = c[1], c2 = c[2], c3 = c[3], c4 = c[4], c5 = c[5], c6 = c[6], c7 = c[7], c8 = c[8];
            const float hr = d.hazeRed * least, hb = d.hazeBlue * least, whitens = 0.35f * d.hazeLamp;
            auto pixels = [&](auto lampTag) {
            constexpr bool lamp = decltype(lampTag)::value;
            for (int x = a; x < z; x++) {
                const float dr = Cr[x] - hr * ve[x], db = Cb[x] - hb * ve[x];
                float sum = (dr + db) * 0.25f, top = L[x] - sum + max(max(dr, db), 0.f), rec = 1 / fu[x];
                // as FADES in Develop.kt: pale warm light goes over into white earlier
                const float share = top * rec, warmth = (dr - db) * rec;
                // as in Develop.kt: a cream wall is low on both counts. Pale skin is kept by the cast, golden and olive skin by red minus blue
                float pale = clamp(min(min(4 * L[x] * li[x] - 1.8f, be[x]), min(10 * warmth, 4 * share - 5 * warmth)), 0, 1);
                float color;
                if constexpr (lamp) {
                    const float light = L[x] * li[x], own = max(L[x], 1e-6f);
                    const float skin = max(smoothStep(0.40f, 0.48f, (dr - db) / own), smoothStep(0.00f, 0.06f, (dr + db) / own));
                    pale *= 1 - skin;
                    color = clamp(min((1 - share) * (1 / 0.15f - (1 / 0.15f - 2) * pale), 1 - whitens * pale * (light - 1)), 0, 1);
                } else color = clamp((1 - share) * (1 / 0.15f - (1 / 0.15f - 2) * pale), 0, 1);
                color *= color * (3 - 2 * color);
                float g = L[x] - sum * color, r = dr * color + g, b = db * color + g;
                float lr = c0 * r + c1 * g + c2 * b, lg = c3 * r + c4 * g + c5 * b, lb = c6 * r + c7 * g + c8 * b;
                // pull out-of-range colors toward grey instead of clipping them to a wrong hue
                float y = max(0.f, 0.2126f * lr + 0.7152f * lg + 0.0722f * lb), low = min(lr, min(lg, lb));
                float q = low < 0 ? y / (y - low + 1e-20f) : 1.f;
                float k = li[x];
                const float Y = y;
                const float blown = smoothStep(0.9f, 1, L[x] * rec);
                k += max(0.f, brightest * rec - k) * blown;
                // as in Develop.kt: the color of the haze is gone already, so what is left has more than it seemed
                const float rest = max(0.f, 1 - (darkest / k + ve[x] * least) * (1 - blown) / max(y, 1e-6f));
                q *= min(1.f, 1.5f * rest);
                y *= rest;
                k *= scale;
                // the table has so many steps that the nearest one is exact to a third of a level
                R[x] = (uint16_t)(int)(std::sqrt(clamp((y + (lr - Y) * q) * k, 0, 1)) * (TONES - 1) + 0.5f);
                G[x] = (uint16_t)(int)(std::sqrt(clamp((y + (lg - Y) * q) * k, 0, 1)) * (TONES - 1) + 0.5f);
                B[x] = (uint16_t)(int)(std::sqrt(clamp((y + (lb - Y) * q) * k, 0, 1)) * (TONES - 1) + 0.5f);
            }
            };
            if (whitens > 0) pixels(std::true_type{});
            else pixels(std::false_type{});
            const int knee = (int)std::ceil(std::sqrt(KNEE / d.white) * (TONES - 1)), bits = d.rolledBits, half = 1 << (bits - 1);
            int32_t* o = d.out + (size_t)row * d.w + x0;
            const uint16_t *ready = d.ready.data(), *rolled = d.rolled.data(), *own = d.own.data(), *plain = d.plain.data();
            // what is bright mostly lies together, so the short way is open to every piece without anything bright
            for (int start = a; start < z; start += 64) {
                const int end = min(start + 64, z);
                uint16_t bright = 0;
                for (int x = start; x < end; x++) bright = max(bright, max(R[x], max(G[x], B[x])));
                if (bright <= knee) {
                    for (int x = start; x < end; x++) o[x] = ready[R[x]] << 20 | ready[G[x]] << 10 | ready[B[x]];
                    continue;
                }
                for (int x = start; x < end; x++) {
                    const uint32_t r = R[x], g = G[x], b = B[x], most = max(r, max(g, b)), k = rolled[most];
                    if (k == 0) {
                        o[x] = ready[r] << 20 | ready[g] << 10 | ready[b];
                        continue;
                    }
                    // bright colors keep most of their hue, see displayColor in Develop.kt
                    auto level = [&](uint32_t i) { return ((uint32_t)own[i] + plain[(i * k + half) >> bits]) >> 6; };
                    o[x] = (int32_t)(level(r) << 20 | level(g) << 10 | level(b));
                }
            }
        }
    };
};
