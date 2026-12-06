package org.chs.camlauncher.version;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 数字点版本号：解析与数值比较。
 *
 * <p>比较规则固定为“按点分段、逐段数值比较、长度不足补 0”，与 design/version.md §4 一致：
 * {@code 1.10.0 > 1.9.0}，{@code 1.0} 与 {@code 1.0.0} 相等。段用 {@link BigInteger} 表示，
 * 超长数字不会溢出。</p>
 *
 * <p>解析时去掉首尾空白与前导 {@code v}；{@code dev}、含非数字段或带后缀
 * （{@code 1.0.0-SNAPSHOT}）一律视为不可比较，返回空值由调用方决定如何降级。</p>
 *
 * <p>{@code equals} 与 {@link #compareTo(Version)} 保持一致：{@code 1.02} 与 {@code 1.2}
 * 相等，但 {@link #toString()} 保留各自的原始写法。</p>
 */
public final class Version implements Comparable<Version> {
    private static final Pattern PATTERN = Pattern.compile("[0-9]+(\\.[0-9]+)*");

    private final String text;
    private final List<BigInteger> segments;

    private Version(String text, List<BigInteger> segments) {
        this.text = text;
        this.segments = segments;
    }

    /**
     * 解析版本号。
     *
     * @param raw 原始文本，可为 {@code null}
     * @return 合法时返回版本对象；空白、{@code dev}、含非数字段或带后缀时返回
     *         {@link Optional#empty()}
     */
    public static Optional<Version> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String value = raw.trim();
        if (value.startsWith("v") || value.startsWith("V")) {
            value = value.substring(1).trim();
        }
        if (value.isEmpty() || !PATTERN.matcher(value).matches()) {
            return Optional.empty();
        }
        String[] parts = value.split("\\.");
        List<BigInteger> parsed = new ArrayList<>(parts.length);
        for (String part : parts) {
            parsed.add(new BigInteger(part));
        }
        return Optional.of(new Version(value, List.copyOf(parsed)));
    }

    /** 规范化后的文本，例如 {@code " v1.2.3 "} → {@code "1.2.3"}。 */
    @Override
    public String toString() {
        return text;
    }

    @Override
    public int compareTo(Version other) {
        Objects.requireNonNull(other, "other");
        int length = Math.max(segments.size(), other.segments.size());
        for (int index = 0; index < length; index++) {
            BigInteger left = segmentAt(segments, index);
            BigInteger right = segmentAt(other.segments, index);
            int comparison = left.compareTo(right);
            if (comparison != 0) {
                return comparison;
            }
        }
        return 0;
    }

    @Override
    public boolean equals(Object candidate) {
        return candidate instanceof Version other && compareTo(other) == 0;
    }

    @Override
    public int hashCode() {
        // compareTo 相等即 equals，因此要忽略尾部多余的 0 段。
        int size = segments.size();
        while (size > 0 && segments.get(size - 1).signum() == 0) {
            size--;
        }
        return segments.subList(0, size).hashCode();
    }

    private static BigInteger segmentAt(List<BigInteger> segments, int index) {
        return index < segments.size() ? segments.get(index) : BigInteger.ZERO;
    }
}

