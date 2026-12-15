package org.chs.camlauncher.backend.download;

import java.net.URI;
import java.util.Objects;

/**
 * 下载地址解析与镜像前缀重写工具。
 */
public final class DownloadUrl {
    private DownloadUrl() {
    }

    /**
     * 提取路径末段文件名，忽略 query、fragment 与目录部分。
     */
    public static String fileName(String url) {
        if (url == null) {
            return null;
        }
        try {
            return fileName(URI.create(url));
        } catch (IllegalArgumentException ignored) {
            return fallbackFileName(url);
        }
    }

    public static String fileName(URI uri) {
        Objects.requireNonNull(uri, "uri");
        String path = uri.getRawPath();
        if (path == null) {
            return null;
        }
        int slash = path.lastIndexOf('/');
        return slash >= 0 && slash + 1 < path.length() ? path.substring(slash + 1) : null;
    }

    public static URI resolve(URI base, String relative) {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(relative, "relative");
        if (relative.isEmpty()) {
            return base;
        }
        String value = base.toString();
        URI normalizedBase = value.endsWith("/") ? base : URI.create(value + "/");
        return normalizedBase.resolve(relative);
    }

    /**
     * 按 scheme、host、port 和路径边界匹配前缀，并返回替换后的地址；不匹配返回 {@code null}。
     */
    public static URI rewritePrefix(URI original, URI prefix, String replacement) {
        Objects.requireNonNull(original, "original");
        Objects.requireNonNull(prefix, "prefix");
        Objects.requireNonNull(replacement, "replacement");
        if (!sameOrigin(original, prefix)) {
            return null;
        }
        String prefixPath = prefix.getRawPath() == null ? "" : prefix.getRawPath();
        String originalPath = original.getRawPath() == null ? "" : original.getRawPath();
        if (!prefixPath.isEmpty()
                && !originalPath.equals(prefixPath)
                && !originalPath.startsWith(prefixPath + "/")) {
            return null;
        }
        String suffix = originalPath.substring(prefixPath.length());
        String target = replacement.endsWith("/")
                ? replacement.substring(0, replacement.length() - 1)
                : replacement;
        if (!suffix.isEmpty()) {
            target += suffix.startsWith("/") ? suffix : "/" + suffix;
        }
        if (original.getRawQuery() != null) {
            target += "?" + original.getRawQuery();
        }
        if (original.getRawFragment() != null) {
            target += "#" + original.getRawFragment();
        }
        return URI.create(target);
    }

    private static boolean sameOrigin(URI left, URI right) {
        return left.getScheme() != null
                && left.getScheme().equalsIgnoreCase(right.getScheme())
                && left.getHost() != null
                && left.getHost().equalsIgnoreCase(right.getHost())
                && effectivePort(left) == effectivePort(right);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() >= 0) {
            return uri.getPort();
        }
        return switch (uri.getScheme().toLowerCase()) {
            case "http" -> 80;
            case "https" -> 443;
            default -> -1;
        };
    }

    private static String fallbackFileName(String url) {
        int query = url.indexOf('?');
        String path = query >= 0 ? url.substring(0, query) : url;
        int slash = path.lastIndexOf('/');
        return slash >= 0 && slash + 1 < path.length() ? path.substring(slash + 1) : null;
    }
}
