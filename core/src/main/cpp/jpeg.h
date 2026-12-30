// The finished file.
#pragma once

#include "render.h"

/**
 * Writes the picture file while the look is applied, on all cores. Android's own writer takes a finished picture and one core.
 * Every 16 rows start afresh with a restart marker, an ordinary part of the format, so they can be written side by side.
 * The tables are the ones from the standard and color has half the size, as in Android's files.
 */
struct Jpeg {
    typedef float V8 __attribute__((vector_size(32)));
    typedef int32_t I8 __attribute__((vector_size(32)));
    typedef int16_t S8 __attribute__((vector_size(16)));

    struct Huffman {
        uint8_t counts[16], values[162];
        int many = 0;
        uint32_t code[256] = {};  // the code shifted left by 8, and its length
        void build() {
            many = 0;
            uint32_t next = 0;
            for (int length = 1; length <= 16; length++, next <<= 1)
                for (int i = 0; i < counts[length - 1]; i++) code[values[many++]] = next++ << 8 | length;
        }
    };

    uint8_t zigzag[64];
    uint8_t quant[2][64];                   // in rows
    alignas(32) float scale[2][64];         // for coefficients in columns, as transform() leaves them
    uint64_t places[8][256];                // which zigzag places the used numbers of one column stand for
    uint8_t transposed[64];
    Huffman dc[2], ac[2];

    explicit Jpeg(int quality) {
        for (int i = 0, x = 0, y = 0; i < 64; i++) {
            zigzag[i] = (uint8_t)(y * 8 + x);
            transposed[i] = (uint8_t)(x * 8 + y);
            if ((x + y) % 2 == 0) {
                if (x == 7) y++;
                else if (y == 0) x++;
                else x++, y--;
            } else {
                if (y == 7) x++;
                else if (x == 0) y++;
                else x--, y++;
            }
        }
        memset(places, 0, sizeof places);
        for (int i = 0; i < 64; i++) for (int bits = 0; bits < 256; bits++)
            if (bits >> transposed[i] % 8 & 1) places[transposed[i] / 8][bits] |= 1ull << i;
        static const uint8_t light[64] = {16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55, 14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
                                          18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92, 49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99};
        static const uint8_t color[16] = {17, 18, 24, 47, 18, 21, 26, 66, 24, 26, 56, 99, 47, 66, 99, 99};
        static const float aan[8] = {1, 1.387039845f, 1.306562965f, 1.175875602f, 1, 0.785694958f, 0.541196100f, 0.275899379f};
        quality = min(max(quality, 1), 100);
        const int percent = quality < 50 ? 5000 / quality : 200 - 2 * quality;
        for (int t = 0; t < 2; t++) for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) {
            const int base = t == 0 ? light[y * 8 + x] : x < 4 && y < 4 ? color[y * 4 + x] : 99;
            quant[t][y * 8 + x] = (uint8_t)min(max((base * percent + 50) / 100, 1), 255);
            scale[t][x * 8 + y] = 1 / (8 * aan[x] * aan[y] * quant[t][y * 8 + x]);
        }
        static const uint8_t counts[4][16] = {{0, 1, 5, 1, 1, 1, 1, 1, 1}, {0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1}, {0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d}, {0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77}};
        static const uint8_t first[2][162] = {
            {0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07, 0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xa1, 0x08, 0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0, 0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28, 0x29, 0x2a},
            {0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71, 0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xa1, 0xb1, 0xc1, 0x09, 0x23, 0x33, 0x52, 0xf0, 0x15, 0x62, 0x72, 0xd1, 0x0a, 0x16, 0x24, 0x34, 0xe1, 0x25, 0xf1, 0x17, 0x18, 0x19, 0x1a, 0x26, 0x27, 0x28, 0x29, 0x2a}};
        for (int t = 0; t < 2; t++) {
            memcpy(dc[t].counts, counts[t], 16);
            for (int i = 0; i < 12; i++) dc[t].values[i] = (uint8_t)i;
            memcpy(ac[t].counts, counts[2 + t], 16);
            // the rare ones simply follow in order, leaving out what was listed already
            int n = t == 0 ? 50 : 52;
            memcpy(ac[t].values, first[t], 162);
            for (int v = 0x30; v < 0x100; v++) {
                const int size = v & 15;
                bool listed = size == 0 || size > 10;
                for (int i = 0; i < (t == 0 ? 50 : 52); i++) listed |= first[t][i] == v;
                if (!listed) ac[t].values[n++] = (uint8_t)v;
            }
            dc[t].build();
            ac[t].build();
        }
    }

    std::vector<uint8_t> header(int width, int height) const {
        std::vector<uint8_t> o = {0xff, 0xd8, 0xff, 0xe0, 0, 16, 'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0, 1, 0, 0};
        auto two = [&](int v) {
            o.push_back((uint8_t)(v >> 8));
            o.push_back((uint8_t)v);
        };
        for (int t = 0; t < 2; t++) {
            two(0xffdb);
            two(67);
            o.push_back((uint8_t)t);
            for (int i = 0; i < 64; i++) o.push_back(quant[t][zigzag[i]]);
        }
        two(0xffc0);
        two(17);
        o.push_back(8);
        two(height);
        two(width);
        for (int v : {3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1}) o.push_back((uint8_t)v);
        for (int t = 0; t < 2; t++) for (int kind = 0; kind < 2; kind++) {
            const Huffman& h = kind ? ac[t] : dc[t];
            two(0xffc4);
            two(19 + h.many);
            o.push_back((uint8_t)(kind << 4 | t));
            o.insert(o.end(), h.counts, h.counts + 16);
            o.insert(o.end(), h.values, h.values + h.many);
        }
        two(0xffdd);
        two(4);
        two((width + 15) / 16);
        two(0xffda);
        two(12);
        for (int v : {3, 1, 0x00, 2, 0x11, 3, 0x11, 0, 63, 0}) o.push_back((uint8_t)v);
        return o;
    }

    /** Bits on their way to the file. */
    struct Writer {
        std::vector<uint8_t, Reuse<uint8_t>> data;
        size_t used = 0;
        uint64_t held = 0;
        int count = 0;

        void room(size_t n) { if (data.size() < used + n) data.resize(max(data.size() * 2, used + n)); }

        /** At most 32 bits at a time. */
        inline void put(uint32_t bits, int n) {
            held = held << n | bits;
            count += n;
            if (count < 32) return;
            count -= 32;
            const uint32_t w = (uint32_t)(held >> count);
            uint8_t* o = &data[used];
            // a byte of all ones must be followed by a zero, or it would look like a marker
            if ((w & 0x80808080u & ~(w + 0x01010101u)) == 0) {
                const uint32_t turned = __builtin_bswap32(w);
                memcpy(o, &turned, 4);
                used += 4;
            } else for (int k = 24; k >= 0; k -= 8) {
                const uint8_t b = (uint8_t)(w >> k);
                data[used++] = b;
                if (b == 0xff) data[used++] = 0;
            }
        }

        void finish() {
            // filled up with ones to a whole byte
            const int fill = (8 - count % 8) % 8;
            held = held << fill | ((1u << fill) - 1);
            count += fill;
            while (count > 0) {
                count -= 8;
                const uint8_t b = (uint8_t)(held >> count);
                data[used++] = b;
                if (b == 0xff) data[used++] = 0;
            }
        }
    };

    /** Eight cosine transforms side by side (Arai, Agui and Nakajima). */
    static inline __attribute__((always_inline)) void transform(V8* d) {
        const V8 a0 = d[0] + d[7], a7 = d[0] - d[7], a1 = d[1] + d[6], a6 = d[1] - d[6], a2 = d[2] + d[5], a5 = d[2] - d[5], a3 = d[3] + d[4], a4 = d[3] - d[4];
        const V8 b0 = a0 + a3, b3 = a0 - a3, b1 = a1 + a2, b2 = a1 - a2, z1 = (b2 + b3) * 0.707106781f;
        d[0] = b0 + b1;
        d[4] = b0 - b1;
        d[2] = b3 + z1;
        d[6] = b3 - z1;
        const V8 c0 = a4 + a5, c1 = a5 + a6, c2 = a6 + a7, z5 = (c0 - c2) * 0.382683433f, z2 = c0 * 0.541196100f + z5, z4 = c2 * 1.306562965f + z5, z3 = c1 * 0.707106781f;
        const V8 e0 = a7 + z3, e1 = a7 - z3;
        d[5] = e1 + z2;
        d[3] = e1 - z2;
        d[1] = e0 + z4;
        d[7] = e0 - z4;
    }

    static inline __attribute__((always_inline)) void transpose(V8* r) {
        V8 a[8], b[8];
        for (int i = 0; i < 4; i++) {
            a[2 * i] = __builtin_shufflevector(r[2 * i], r[2 * i + 1], 0, 8, 2, 10, 4, 12, 6, 14);
            a[2 * i + 1] = __builtin_shufflevector(r[2 * i], r[2 * i + 1], 1, 9, 3, 11, 5, 13, 7, 15);
        }
        for (int i = 0; i < 8; i += 4) for (int k = 0; k < 2; k++) {
            b[i + k] = __builtin_shufflevector(a[i + k], a[i + k + 2], 0, 1, 8, 9, 4, 5, 12, 13);
            b[i + k + 2] = __builtin_shufflevector(a[i + k], a[i + k + 2], 2, 3, 10, 11, 6, 7, 14, 15);
        }
        for (int i = 0; i < 4; i++) {
            r[i] = __builtin_shufflevector(b[i], b[i + 4], 0, 1, 2, 3, 8, 9, 10, 11);
            r[i + 4] = __builtin_shufflevector(b[i], b[i + 4], 4, 5, 6, 7, 12, 13, 14, 15);
        }
    }

    /** One block of 8x8 pixels around zero. */
    void block(const float* p, int stride, int table, int& before, Writer& out) const {
        V8 d[8];
        for (int y = 0; y < 8; y++) memcpy(&d[y], p + (size_t)y * stride, sizeof(V8));
        transform(d);
        transpose(d);
        transform(d);
        alignas(16) int16_t c[64];
        uint64_t used = 0;
        for (int i = 0; i < 8; i++) {
            V8 s;
            memcpy(&s, &scale[table][i * 8], sizeof s);
            // adding this much leaves the nearest whole number in the lowest bits
            const V8 moved = d[i] * s + 12582912.f;
            I8 bits;
            memcpy(&bits, &moved, sizeof bits);
            const S8 v = __builtin_convertvector(bits - 0x4b400000, S8);
            memcpy(&c[i * 8], &v, sizeof v);
#ifdef __aarch64__
            static const uint16_t WEIGHTS[8] = {1, 2, 4, 8, 16, 32, 64, 128};
            const int16x8_t n = vld1q_s16(&c[i * 8]);
            const int set = vaddvq_u16(vandq_u16(vtstq_s16(n, n), vld1q_u16(WEIGHTS)));
#else
            int set = 0;
            for (int k = 0; k < 8; k++) set |= (c[i * 8 + k] != 0) << k;
#endif
            used |= places[i][set];
        }
        const int value = c[0], change = value - before;
        before = value;
        number(dc[table].code, 0, change, out);
        const uint32_t* codes = ac[table].code;
        int last = 0;
        for (used &= ~1ull; used; used &= used - 1) {
            const int k = __builtin_ctzll(used);
            int run = k - last - 1;
            for (last = k; run > 15; run -= 16) out.put(codes[0xf0] >> 8, codes[0xf0] & 255);
            number(codes, run << 4, c[transposed[k]], out);
        }
        if (last < 63) out.put(codes[0] >> 8, codes[0] & 255);
    }

    static inline void number(const uint32_t* codes, int run, int v, Writer& out) {
        const int size = v ? 32 - __builtin_clz((uint32_t)std::abs(v)) : 0;
        const uint32_t code = codes[run | size];
        out.put(code >> 8 << size | ((uint32_t)(v + (v >> 31)) & ((1u << size) - 1)), (int)(code & 255) + size);
    }

    /** The whole file. */
    static std::vector<Writer> encode(const Render& r, int quality, std::vector<uint8_t>& header) {
        const Jpeg jpeg(quality);
        header = jpeg.header(r.outW(), r.outH());
        const int across = (r.outW() + 15) / 16, down = (r.outH() + 15) / 16, wide = across * 16, half = wide / 2;
        std::vector<Writer> parts(down);
        parallel(down, 2, [&](int from, int until) {
            Render::Lines lines(r);
            Work rows((size_t)3 * wide), Y((size_t)wide * 16), Cb((size_t)half * 8), Cr((size_t)half * 8), sums((size_t)3 * wide);
            for (int part = from; part < until; part++) {
                for (int y = 0; y < 16; y++) {
                    const int row = part * 16 + y;
                    float *R = &rows[0], *G = &rows[wide], *B = &rows[(size_t)2 * wide], *__restrict o = &Y[(size_t)y * wide];
                    // beyond the last row and column the last one goes on
                    if (row < r.outH()) {
                        r.framed(row, lines, R, G, B);
                        for (float* c : {R, G, B}) {
                            for (int x = 0; x < r.outW(); x++) c[x] = clamp(c[x], 0, 255);
                            for (int x = r.outW(); x < wide; x++) c[x] = c[r.outW() - 1];
                        }
                    }
                    for (int x = 0; x < wide; x++) o[x] = 0.299f * R[x] + 0.587f * G[x] + 0.114f * B[x] - 128;
                    if (y % 2 == 0) {
                        memcpy(sums.data(), rows.data(), rows.size() * sizeof(float));
                        continue;
                    }
                    const float *r0 = &sums[0], *g0 = &sums[wide], *b0 = &sums[(size_t)2 * wide];
                    float *__restrict cb = &Cb[(size_t)(y / 2) * half], *__restrict cr = &Cr[(size_t)(y / 2) * half];
                    for (int x = 0; x < half; x++) {
                        const float red = r0[2 * x] + r0[2 * x + 1] + R[2 * x] + R[2 * x + 1], green = g0[2 * x] + g0[2 * x + 1] + G[2 * x] + G[2 * x + 1];
                        const float blue = b0[2 * x] + b0[2 * x + 1] + B[2 * x] + B[2 * x + 1];
                        cb[x] = (-0.168735892f * red - 0.331264108f * green + 0.5f * blue) * 0.25f;
                        cr[x] = (0.5f * red - 0.418687589f * green - 0.081312411f * blue) * 0.25f;
                    }
                }
                Writer& out = parts[part];
                out.data.resize((size_t)wide * 16);
                int light = 0, blue = 0, red = 0;
                for (int x = 0; x < across; x++) {
                    out.room(6 * 64 * 8);
                    for (int k = 0; k < 4; k++) jpeg.block(&Y[(size_t)(k / 2) * 8 * wide + x * 16 + k % 2 * 8], wide, 0, light, out);
                    jpeg.block(&Cb[x * 8], half, 1, blue, out);
                    jpeg.block(&Cr[x * 8], half, 1, red, out);
                }
                out.room(16);
                out.finish();
                out.data[out.used++] = 0xff;
                out.data[out.used++] = part == down - 1 ? 0xd9 : (uint8_t)(0xd0 + part % 8);
            }
        });
        return parts;
    }
};
