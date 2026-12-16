package org.chs.camlauncher.backend.auth;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 账号与角色 UUID/profile id 的统一规范化入口。
 *
 * <p>Yggdrasil 使用 32 位无横线十六进制字符串，微软接口可能返回带横线的 UUID，
 * 账号存储使用 32 位小写形式。所有比较、解析和存储都通过本类完成，避免同一规则
 * 在多处各写一份后出现“带横线就不相等”之类的漂移。</p>
 */
public final class UuidCodec {
    private static final Pattern CANONICAL = Pattern.compile("[0-9a-f]{32}");

    private UuidCodec() {
    }

    /**
     * 尽量规范化为 32 位小写无横线形式；{@code null} 返回空串。
     * 用于账号 id、存储字段以及已经由调用方保证格式的值。
     */
    public static String canonical(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().replace("-", "").toLowerCase(Locale.ROOT);
    }

    /**
     * 严格规范化为 32 位小写十六进制；格式非法时返回 {@code null}。
     */
    public static String canonicalOrNull(String value) {
        if (value == null) {
            return null;
        }
        String candidate = canonical(value);
        return CANONICAL.matcher(candidate).matches() ? candidate : null;
    }

    /**
     * 把 32 位无横线字符串或标准 UUID 转换为 {@link UUID}。
     */
    public static UUID toUuid(String value) {
        String raw = value == null ? "" : value.trim();
        if (raw.length() == 32) {
            raw = raw.substring(0, 8) + "-" + raw.substring(8, 12) + "-"
                    + raw.substring(12, 16) + "-" + raw.substring(16, 20)
                    + "-" + raw.substring(20);
        }
        return UUID.fromString(raw);
    }

    /**
     * 比较两个 profile id：忽略大小写与横线差异，空值不算相等。
     */
    public static boolean sameId(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        String canonicalLeft = canonical(left);
        return !canonicalLeft.isEmpty() && canonicalLeft.equals(canonical(right));
    }
}
