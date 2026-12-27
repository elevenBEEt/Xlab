// Checks the ARM-only shortcuts against plain loops, as tools/arm/check.sh runs it. Prints nothing and exits 0 when all agree.
#include <cstdio>
#include <random>
int main() {
    std::minstd_rand g(7);
    int wrong = 0;
    for (int round = 0; round < 3000; round++) {
        const int n = 1 + (int)(g() % 300), step = round % 3 == 0 ? 1 : round % 3 == 1 ? 2 : 4;
        std::vector<uint16_t> a(n), b(n);
        for (int i = 0; i < n; i++) {
            a[i] = (uint16_t)(g() % 4096);
            b[i] = (uint16_t)(round % 5 == 0 ? a[i] : g() % 4096);
        }
        const int left = (int)(g() % n), right = left + (int)(g() % (n - left + 1));
        uint32_t plain = 0;
        for (int x = left; x < right; x += step) plain += (uint32_t)std::abs(a[x] - b[x]);
        const uint32_t fast = step == 1 ? sadRow(a.data() + left, b.data() + left, right - left) : sadEvery(a.data(), b.data(), left, right, step);
        if (fast != plain && wrong++ < 5) printf("sum of differences: %u instead of %u, step %d, %d to %d\n", fast, plain, step, left, right);
    }
    return wrong ? 1 : 0;
}
