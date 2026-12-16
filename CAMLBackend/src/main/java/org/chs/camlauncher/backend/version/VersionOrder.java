package org.chs.camlauncher.backend.version;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 跨模块统一的版本号排序策略。
 *
 * <p>{@link #NUMERIC_DOTTED} 面向纯数字点版本：忽略前导 {@code v}，提取数字段逐段比较，
 * 缺失段补 0，数字段使用 {@link BigInteger} 防溢出。</p>
 *
 * <p>{@link #SEMVER} 面向带预发布后缀、字母段或构建号的版本：核心段按数字/字母 token 比较，
 * 缺失数字段补 0；同一核心版本下正式版高于预发布版，预发布标识中数字低于字母、短前缀低于长前缀。
 * 比较不区分大小写且保证全序；{@code +} 后的构建号也参与比较，用于区分 JDK 发行版构建。</p>
 */
public final class VersionOrder {
    public static final Comparator<String> NUMERIC_DOTTED = VersionOrder::compareNumericDotted;
    public static final Comparator<String> SEMVER = VersionOrder::compareSemVer;

    private VersionOrder() {
    }

    private static int compareNumericDotted(String leftRaw, String rightRaw) {
        String left = normalize(leftRaw);
        String right = normalize(rightRaw);
        if (left == null || right == null) {
            return compareNulls(left, right);
        }
        List<BigInteger> leftParts = numericParts(left);
        List<BigInteger> rightParts = numericParts(right);
        if (leftParts.isEmpty() && rightParts.isEmpty()) {
            return left.compareToIgnoreCase(right);
        }
        return compareSegments(leftParts, rightParts);
    }

    private static int compareSemVer(String leftRaw, String rightRaw) {
        String left = normalize(leftRaw);
        String right = normalize(rightRaw);
        if (left == null || right == null) {
            return compareNulls(left, right);
        }
        int leftHyphen = left.indexOf('-');
        int rightHyphen = right.indexOf('-');
        List<Token> leftCore = tokenize(leftHyphen < 0 ? left : left.substring(0, leftHyphen));
        List<Token> rightCore = tokenize(rightHyphen < 0 ? right : right.substring(0, rightHyphen));
        int core = compareCore(leftCore, rightCore);
        if (core != 0) {
            return core;
        }
        List<Token> leftPrerelease = leftHyphen < 0
                ? List.of()
                : tokenize(left.substring(leftHyphen + 1));
        List<Token> rightPrerelease = rightHyphen < 0
                ? List.of()
                : tokenize(right.substring(rightHyphen + 1));
        return comparePrerelease(leftPrerelease, rightPrerelease);
    }

    static int compareSegments(List<BigInteger> left, List<BigInteger> right) {
        int length = Math.max(left.size(), right.size());
        for (int index = 0; index < length; index++) {
            BigInteger leftPart = index < left.size() ? left.get(index) : BigInteger.ZERO;
            BigInteger rightPart = index < right.size() ? right.get(index) : BigInteger.ZERO;
            int comparison = leftPart.compareTo(rightPart);
            if (comparison != 0) {
                return comparison;
            }
        }
        return 0;
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.charAt(0) == 'v' || value.charAt(0) == 'V') {
            String withoutPrefix = value.substring(1).trim();
            if (!withoutPrefix.isEmpty() && isDigit(withoutPrefix.charAt(0))) {
                value = withoutPrefix;
            }
        }
        return value.isEmpty() ? null : value;
    }

    private static int compareNulls(String left, String right) {
        if (left == null && right == null) {
            return 0;
        }
        return left == null ? -1 : 1;
    }

    private static List<BigInteger> numericParts(String value) {
        List<BigInteger> parts = new ArrayList<>();
        int index = 0;
        while (index < value.length()) {
            if (!isDigit(value.charAt(index))) {
                index++;
                continue;
            }
            int start = index;
            while (index < value.length() && isDigit(value.charAt(index))) {
                index++;
            }
            parts.add(new BigInteger(value.substring(start, index)));
        }
        return parts;
    }

    private static List<Token> tokenize(String value) {
        List<Token> tokens = new ArrayList<>();
        int index = 0;
        while (index < value.length()) {
            char current = value.charAt(index);
            if (!Character.isLetterOrDigit(current)) {
                index++;
                continue;
            }
            if (isDigit(current)) {
                int start = index;
                while (index < value.length() && isDigit(value.charAt(index))) {
                    index++;
                }
                tokens.add(Token.numeric(new BigInteger(value.substring(start, index))));
                continue;
            }
            int start = index;
            while (index < value.length()) {
                char character = value.charAt(index);
                if (!Character.isLetterOrDigit(character) || isDigit(character)) {
                    break;
                }
                index++;
            }
            tokens.add(Token.text(value.substring(start, index).toLowerCase(Locale.ROOT)));
        }
        return tokens;
    }

    private static int compareCore(List<Token> left, List<Token> right) {
        int length = Math.max(left.size(), right.size());
        for (int index = 0; index < length; index++) {
            Token leftToken = index < left.size() ? left.get(index) : null;
            Token rightToken = index < right.size() ? right.get(index) : null;
            if (leftToken == null && rightToken == null) {
                return 0;
            }
            if (leftToken == null) {
                if (!rightToken.numeric()) {
                    return -1;
                }
                int comparison = BigInteger.ZERO.compareTo(rightToken.number());
                if (comparison != 0) {
                    return comparison;
                }
                continue;
            }
            if (rightToken == null) {
                if (!leftToken.numeric()) {
                    return 1;
                }
                int comparison = leftToken.number().compareTo(BigInteger.ZERO);
                if (comparison != 0) {
                    return comparison;
                }
                continue;
            }
            int comparison = compareTokens(leftToken, rightToken);
            if (comparison != 0) {
                return comparison;
            }
        }
        return 0;
    }

    private static int comparePrerelease(List<Token> left, List<Token> right) {
        if (left.isEmpty() && right.isEmpty()) {
            return 0;
        }
        if (left.isEmpty()) {
            return 1;
        }
        if (right.isEmpty()) {
            return -1;
        }
        int length = Math.max(left.size(), right.size());
        for (int index = 0; index < length; index++) {
            if (index >= left.size()) {
                return -1;
            }
            if (index >= right.size()) {
                return 1;
            }
            int comparison = compareTokens(left.get(index), right.get(index));
            if (comparison != 0) {
                return comparison;
            }
        }
        return 0;
    }

    private static int compareTokens(Token left, Token right) {
        if (left.numeric() && right.numeric()) {
            return left.number().compareTo(right.number());
        }
        if (!left.numeric() && !right.numeric()) {
            return left.text().compareTo(right.text());
        }
        return left.numeric() ? -1 : 1;
    }

    private static boolean isDigit(char character) {
        return character >= '0' && character <= '9';
    }

    private record Token(boolean numeric, BigInteger number, String text) {
        private static Token numeric(BigInteger value) {
            return new Token(true, Objects.requireNonNull(value, "value"), "");
        }

        private static Token text(String value) {
            return new Token(false, BigInteger.ZERO, Objects.requireNonNull(value, "value"));
        }
    }
}
