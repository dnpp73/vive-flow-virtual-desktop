#pragma once

#include <cmath>
#include <cstdio>
#include <cstdlib>

namespace vfd_test {

inline int gFailures = 0;
inline int gChecks = 0;

inline void reportFailure(const char* file, int line, const char* expr) {
    std::fprintf(stderr, "FAIL [%s:%d]: %s\n", file, line, expr);
    ++gFailures;
}

}  // namespace vfd_test

#define EXPECT_TRUE(cond)                                       \
    do {                                                        \
        ++vfd_test::gChecks;                                    \
        if (!(cond)) {                                          \
            vfd_test::reportFailure(__FILE__, __LINE__, #cond); \
        }                                                       \
    } while (0)

#define EXPECT_FALSE(cond) EXPECT_TRUE(!(cond))

#define EXPECT_EQ(a, b)                                                \
    do {                                                               \
        ++vfd_test::gChecks;                                           \
        if (!((a) == (b))) {                                           \
            vfd_test::reportFailure(__FILE__, __LINE__, #a " == " #b); \
        }                                                              \
    } while (0)

#define EXPECT_NEAR(a, b, eps)                                                               \
    do {                                                                                     \
        ++vfd_test::gChecks;                                                                 \
        if (std::fabs(static_cast<double>(a) - static_cast<double>(b)) > (eps)) {            \
            std::fprintf(stderr, "FAIL [%s:%d]: |%s (%.6f) - %s (%.6f)| > %.6f\n", __FILE__, \
                         __LINE__, #a, static_cast<double>(a), #b, static_cast<double>(b),   \
                         static_cast<double>(eps));                                          \
            ++vfd_test::gFailures;                                                           \
        }                                                                                    \
    } while (0)

#define VFD_TEST_MAIN(suite_name, run_fn)                                             \
    int main() {                                                                      \
        run_fn();                                                                     \
        if (vfd_test::gFailures > 0) {                                                \
            std::fprintf(stderr, "[%s] %d failure(s) out of %d checks\n", suite_name, \
                         vfd_test::gFailures, vfd_test::gChecks);                     \
            return EXIT_FAILURE;                                                      \
        }                                                                             \
        std::printf("[%s] PASS (%d checks)\n", suite_name, vfd_test::gChecks);        \
        return EXIT_SUCCESS;                                                          \
    }
