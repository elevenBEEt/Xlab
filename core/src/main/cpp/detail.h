// Detail and local light of the editor, as DetailWork.kt and LocalLight.kt.
#pragma once

#include "simd.h"
#include "java.h"

struct Field {
    int w, h;
    Floats v;
    Field(int w, int h) : w(w), h(h), v((size_t)w * h) {}
};

static void smoothed(const Field& from, Field& to, Field& tmp, int step) {
    const int w = from.w, h = from.h;
    for (int y = 0; y < h; y++) {
        const float* p = &from.v[(size_t)y * w];
        float* o = &tmp.v[(size_t)y * w];
        auto edge = [&](int x) {
            o[x] = 0.375f * p[x] + 0.25f * (p[max(x - step, 0)] + p[min(x + step, w - 1)]) + 0.0625f * (p[max(x - 2 * step, 0)] + p[min(x + 2 * step, w - 1)]);
        };
        const int a = min(2 * step, w), b = max(a, w - 2 * step);
        for (int x = 0; x < a; x++) edge(x);
        for (int x = a; x < b; x++) o[x] = 0.375f * p[x] + 0.25f * (p[x - step] + p[x + step]) + 0.0625f * (p[x - 2 * step] + p[x + 2 * step]);
        for (int x = b; x < w; x++) edge(x);
    }
    for (int y = 0; y < h; y++) {
        auto row = [&](int j) { return &tmp.v[(size_t)min(max(j, 0), h - 1) * w]; };
        const float *c = row(y), *a1 = row(y - step), *b1 = row(y + step), *a2 = row(y - 2 * step), *b2 = row(y + 2 * step);
        float* o = &to.v[(size_t)y * w];
        for (int x = 0; x < w; x++) o[x] = 0.375f * c[x] + 0.25f * (a1[x] + b1[x]) + 0.0625f * (a2[x] + b2[x]);
    }
}

static void blurred(const Field& from, Field& to, Field& tmp, float size) {
    const int reach = (int)std::ceil(2.5f * size), w = from.w, h = from.h;
    std::vector<float> k(reach + 1);
    float sum = 0;
    for (int i = 0; i <= reach; i++) { k[i] = std::exp(-0.5f * i * i / (size * size)); sum += i ? 2 * k[i] : k[i]; }
    for (float& f : k) f /= sum;
    for (int y = 0; y < h; y++) {
        const float* p = &from.v[(size_t)y * w];
        float* o = &tmp.v[(size_t)y * w];
        const int a = min(reach, w), b = max(a, w - reach);
        for (int x = 0; x < w; x++) o[x] = k[0] * p[x];
        for (int i = 1; i <= reach; i++) {
            const float f = k[i];
            for (int x = 0; x < a; x++) o[x] += f * (p[max(x - i, 0)] + p[min(x + i, w - 1)]);
            for (int x = a; x < b; x++) o[x] += f * (p[x - i] + p[x + i]);
            for (int x = b; x < w; x++) o[x] += f * (p[max(x - i, 0)] + p[min(x + i, w - 1)]);
        }
    }
    for (int y = 0; y < h; y++) {
        float* o = &to.v[(size_t)y * w];
        const float* c = &tmp.v[(size_t)y * w];
        for (int x = 0; x < w; x++) o[x] = k[0] * c[x];
        for (int i = 1; i <= reach; i++) {
            const float f = k[i], *a = &tmp.v[(size_t)max(y - i, 0) * w], *b = &tmp.v[(size_t)min(y + i, h - 1) * w];
            for (int x = 0; x < w; x++) o[x] += f * (a[x] + b[x]);
        }
    }
}

template <class Limit>
static void calmed(Field& c, int levels, float size, Limit limit) {
    Field kept(c.w, c.h), next(c.w, c.h), tmp(c.w, c.h);
    std::fill(kept.v.begin(), kept.v.end(), 0.f);
    const float first = max(0.f, -std::log2(size));
    const size_t n = (size_t)c.w * c.h;
    for (int j = 0; j < levels; j++) {
        smoothed(c, next, tmp, 1 << j);
        const float t = limit(first + j, j), tt = t * t * t * t + 1e-20f;
        float *a = c.v.data(), *b = next.v.data(), *k = kept.v.data();
        for (size_t i = 0; i < n; i++) {
            const float d = a[i] - b[i];
            const float dd = d * d * d * d;
            k[i] += d * (dd / (dd + tt));
        }
        std::swap(c.v, next.v);
    }
    for (size_t i = 0; i < n; i++) c.v[i] += kept.v[i];
}

/** A map of LocalLight.kt between its points, for one row. */
struct MapRow {
    const float *slope, *level;
    int w, h, cell;
    Floats a, b;
    MapRow(const float* slope, const float* level, int w, int h, int cell) : slope(slope), level(level), w(w), h(h), cell(cell), a(w + 1), b(w + 1) {}
    void row(int y) {
        const float fy = clamp((y + 0.5f) / cell - 0.5f, 0, h - 1);
        const int y0 = (int)fy, y1 = min(y0 + 1, h - 1);
        for (int i = 0; i <= w; i++) {
            const int c = min(i, w - 1);
            a[i] = slope[y0 * w + c] + (slope[y1 * w + c] - slope[y0 * w + c]) * (fy - y0);
            b[i] = level[y0 * w + c] + (level[y1 * w + c] - level[y0 * w + c]) * (fy - y0);
        }
    }
    float at(int x, float high) const {
        const float fx = clamp((x + 0.5f) / cell - 0.5f, 0, w - 1);
        const int i = (int)fx;
        const float t = fx - i;
        return clamp((a[i] + (a[i + 1] - a[i]) * t) * high + b[i] + (b[i + 1] - b[i]) * t, 0, 1);
    }
};

/** Noise, sharpness, texture, clarity and haze. source and target have to be two arrays. */
extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_detail(
    JNIEnv* env, jclass, jintArray source, jint width, jint height, jint left, jint top, jint right, jint bottom, jfloatArray numbers,
    jfloatArray slope, jfloatArray level, jfloatArray veilSlope, jfloatArray veilLevel, jint mapW, jint mapH, jint cell, jintArray target) {
    try {
        PoolUser user;
        FloatArg n(env, numbers), sl(env, slope), le(env, level), vs(env, veilSlope), vl(env, veilLevel);
        IntArg in(env, source), out(env, target, true);
        const float noise = n.p[0], noiseDetail = n.p[1], colorNoise = n.p[2], colorSmooth = n.p[3], sharpen = n.p[4], radius = max(0.3f, n.p[5]), fineness = n.p[6],
                    masking = n.p[7], texture = n.p[8], size = n.p[9], clarity = n.p[10], haze = n.p[11], noiseContrast = n.p[13], colorDetail = n.p[14];
        const bool show = n.p[12] > 0, sharp = sharpen > 0 || show;
        const float fineSize = max(0.3f, size), coarseSize = max(0.6f, 4 * size);
        int reach = 0;
        if (sharp) reach = (int)std::ceil(2.5f * radius) + 1;
        if (texture != 0) reach = max(reach, (int)std::ceil(2.5f * coarseSize));
        if (noise > 0) reach += 14;
        if (colorNoise > 0) reach = max(reach, 30);
        parallel(bottom - top, 64, [&](int first, int last) {
            const int y0 = top + first, rows = last - first, w = right - left + 2 * reach, h = rows + 2 * reach;
            Field y(w, h), u(w, h), b(w, h);
            for (int j = 0; j < h; j++) {
                const jint* line = in.p + (size_t)min(max(y0 - reach + j, 0), height - 1) * width;
                for (int i = 0; i < w; i++) {
                    const int32_t c = line[min(max(left - reach + i, 0), width - 1)];
                    const float R = (c >> 20 & 1023) / 1023.f, B = (c & 1023) / 1023.f, L = 0.25f * R + 0.5f * ((c >> 10 & 1023) / 1023.f) + 0.25f * B;
                    const size_t k = (size_t)j * w + i;
                    y.v[k] = L, u.v[k] = R - L, b.v[k] = B - L;
                }
            }
            if (noise > 0) calmed(y, 3, size, [&](float octave, int l) { return 0.028f * noise * std::pow(0.6f, octave) * (l == 0 ? 1.3f - 0.8f * noiseDetail : 1.05f - 0.5f * noiseContrast); });
            if (colorNoise > 0) for (Field* c : {&u, &b}) calmed(*c, 4, size, [&](float octave, int l) { return 0.07f * colorNoise * std::pow(0.5f + 0.4f * colorSmooth, octave) * (l == 0 ? 1.3f - 0.6f * colorDetail : 1.f); });
            Field tmp(w, h), near(sharp ? w : 1, sharp ? h : 1), fine(texture != 0 ? w : 1, texture != 0 ? h : 1), coarse(fine.w, fine.h);
            if (sharp) blurred(y, near, tmp, radius);
            if (texture != 0) blurred(y, fine, tmp, fineSize), blurred(y, coarse, tmp, coarseSize);
            MapRow around(sl.p, le.p, clarity != 0 ? mapW : 1, mapH, cell), veil(vs.p, vl.p, haze != 0 ? mapW : 1, mapH, cell);
            const float most = 0.03f + 0.12f * fineness;
            auto soft = [](float v, float m) { return v / (1 + std::fabs(v) / m); };
            auto put = [](float v) { return (int32_t)(clamp(v, 0, 1) * 1023 + 0.5f); };
            for (int j = 0; j < rows; j++) {
                if (clarity != 0) around.row(y0 + j);
                if (haze != 0) veil.row(y0 + j);
                const jint* line = in.p + (size_t)(y0 + j) * width;
                jint* to = out.p + (size_t)(y0 + j) * width;
                for (int x = left; x < right; x++) {
                    const size_t k = (size_t)(j + reach) * w + x - left + reach;
                    const int32_t c = line[x];
                    const float high = max(c >> 20 & 1023, max(c >> 10 & 1023, c & 1023)) / 1023.f, L = y.v[k];
                    float add = 0;
                    if (sharp) {
                        float edge = 1;
                        if (masking > 0) {
                            const float dx = near.v[k + 1] - near.v[k - 1], dy = near.v[k + w] - near.v[k - w];
                            const float t = clamp(std::sqrt(dx * dx + dy * dy) / (0.05f * masking) - 0.5f, 0, 1);
                            edge = t * t * (3 - 2 * t);
                        }
                        if (show) {
                            to[x] = put(edge) << 20 | put(edge) << 10 | put(edge);
                            continue;
                        }
                        add += 1.6f * sharpen * edge * soft(L - near.v[k], most);
                    }
                    if (texture != 0) add += (texture > 0 ? 1.3f : 0.9f) * texture * soft(fine.v[k] - coarse.v[k], 0.15f);
                    if (clarity != 0) add += (clarity > 0 ? 1.1f : 0.8f) * clarity * (high - around.at(x, high)) * 4 * L * (1 - L);
                    float r = L + add + u.v[k], g = L + add - 0.5f * (u.v[k] + b.v[k]), bl = L + add + b.v[k];
                    if (haze != 0) {
                        const float v = veil.at(x, high);
                        if (haze > 0) {
                            const float q = 0.45f * haze * v;
                            r = (r - q) / (1 - q), g = (g - q) / (1 - q), bl = (bl - q) / (1 - q);
                        } else {
                            const float q = -0.5f * haze * (0.6f + 0.4f * v);
                            r += (0.88f - r) * q, g += (0.88f - g) * q, bl += (0.88f - bl) * q;
                        }
                    }
                    to[x] = put(r) << 20 | put(g) << 10 | put(bl);
                }
            }
        });
    } catch (...) {
        raise(env);
    }
}

/** Highlights and Shadows of the editor, as locallyLit() in LocalLight.kt. source and target may be the same array. */
extern "C" JNIEXPORT void JNICALL Java_com_xlab_core_NativeImage_localLight(
    JNIEnv* env, jclass, jintArray source, jint width, jint height, jfloatArray slope, jfloatArray level, jint mapW, jint mapH, jint cell, jfloatArray gains, jintArray target) {
    try {
        PoolUser user;
        FloatArg sl(env, slope), le(env, level), k(env, gains);
        const int steps = env->GetArrayLength(gains) - 2;
        IntArg in(env, source), out(env, target, true);
        // where each column lies between the points of the map
        std::vector<int> left(width);
        Floats part(width);
        for (int x = 0; x < width; x++) {
            const float fx = clamp((x + 0.5f) / cell - 0.5f, 0, mapW - 1);
            left[x] = (int)fx;
            part[x] = fx - left[x];
        }
        parallel(height, 32, [&](int from, int until) {
            // the two maps between their rows, with one more point so that the last one has a neighbour
            Floats a(mapW + 1), b(mapW + 1);
            for (int y = from; y < until; y++) {
                const float fy = clamp((y + 0.5f) / cell - 0.5f, 0, mapH - 1);
                const int y0 = (int)fy, y1 = min(y0 + 1, mapH - 1);
                for (int i = 0; i <= mapW; i++) {
                    const int c = min(i, mapW - 1);
                    const float a0 = sl.p[y0 * mapW + c], b0 = le.p[y0 * mapW + c];
                    a[i] = a0 + (sl.p[y1 * mapW + c] - a0) * (fy - y0);
                    b[i] = b0 + (le.p[y1 * mapW + c] - b0) * (fy - y0);
                }
                const jint* line = in.p + (size_t)y * width;
                jint* to = out.p + (size_t)y * width;
                for (int x = 0; x < width; x++) {
                    const int32_t v = line[x];
                    const float R = (v >> 20 & 1023) / 1023.f, G = (v >> 10 & 1023) / 1023.f, B = (v & 1023) / 1023.f;
                    const float high = max(R, max(G, B)), low = min(R, min(G, B));
                    const int i = left[x];
                    const float t = part[x];
                    const float at = clamp((a[i] + (a[i + 1] - a[i]) * t) * high + b[i] + (b[i + 1] - b[i]) * t, 0, 1) * steps;
                    const int s = (int)at;
                    const float more = k.p[s] + (k.p[s + 1] - k.p[s]) * (at - s) - 1;
                    const float share = (1 + more) / (1 + high * more), dark = low * (1 + more) / (1 + low * more);
                    const float bend = high - low < 1e-5f ? share : (high * share - dark) / (high - low);
                    const float times = (bend + share) / 2, plus = (dark - bend * low) / 2;
                    auto put = [&](float c) { return (int32_t)(clamp(c * times + plus, 0, 1) * 1023 + 0.5f); };
                    to[x] = put(R) << 20 | put(G) << 10 | put(B);
                }
            }
        });
    } catch (...) {
        raise(env);
    }
}
