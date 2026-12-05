package com.zeqi.application.scoring.service;

import com.zeqi.application.service.BossService;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

public final class PlatformSalaryFilters {
    private PlatformSalaryFilters() {}

    public static boolean hasBounds(Integer minK, Integer maxK) {
        return isPositive(minK) || isPositive(maxK);
    }

    public static String liepinCode(Integer minK, Integer maxK) {
        return hasClosedRange(minK, maxK) ? minK + "$" + maxK : "";
    }

    public static String zhilianRange(Integer minK, Integer maxK) {
        return hasClosedRange(minK, maxK) ? (minK * 1000L) + "," + (maxK * 1000L) : "";
    }

    public static <T> List<T> matchingBuckets(Integer minK, Integer maxK, List<T> options, Function<T, String> label) {
        if (!hasBounds(minK, maxK) || options == null) return List.of();

        double lower = isPositive(minK) ? minK : 0;
        double upper = isPositive(maxK) ? Math.max(lower, maxK) : Double.POSITIVE_INFINITY;
        return options.stream()
                .filter(Objects::nonNull)
                .filter(option -> {
                    SalaryBucket bucket = parseBucket(label.apply(option));
                    return bucket != null && bucket.overlaps(lower, upper);
                })
                .toList();
    }

    static SalaryBucket parseBucket(String label) {
        BossService.MonthlySalaryRange range = BossService.parseMonthlySalaryRange(label);
        if (range == null) return null;

        double lower = label.contains("以下") ? 0 : range.minK();
        double upper = label.contains("以上") || label.stripTrailing().endsWith("+")
                ? Double.POSITIVE_INFINITY : range.maxK();
        return new SalaryBucket(lower, upper);
    }

    record SalaryBucket(double lower, double upper) {
        boolean overlaps(double minK, double maxK) {
            if (minK == maxK) return lower <= minK && minK <= upper;
            return upper > minK && lower < maxK;
        }
    }

    private static boolean hasClosedRange(Integer minK, Integer maxK) {
        return isPositive(minK) && isPositive(maxK) && maxK >= minK;
    }

    private static boolean isPositive(Integer bound) {
        return bound != null && bound > 0;
    }
}
