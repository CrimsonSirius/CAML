package org.chs.camlauncher.backend.download;

import java.net.URI;

/**
 * 将下载地址转换为日志和错误信息中可安全展示的形式。
 *
 * <p>只保留 scheme、host、port 和 path，移除 userinfo、查询参数与片段。
 * 实际网络请求仍使用原始 URI。</p>
 */
public final class DownloadUriLogFormatter {
    private DownloadUriLogFormatter() {
    }

    public static String format(URI uri) {
        if (uri == null) {
            return "";
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (host == null) {
            String path = uri.getRawPath();
            return path == null ? "" : path;
        }
        StringBuilder value = new StringBuilder();
        if (scheme != null) {
            value.append(scheme).append("://");
        } else {
            value.append("//");
        }
        value.append(host);
        if (uri.getPort() >= 0) {
            value.append(':').append(uri.getPort());
        }
        if (uri.getRawPath() != null) {
            value.append(uri.getRawPath());
        }
        return value.toString();
    }

    public static String format(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        try {
            return format(URI.create(trimmed));
        } catch (IllegalArgumentException ignored) {
            return stripQueryAndFragment(trimmed);
        }
    }

    private static String stripQueryAndFragment(String value) {
        int end = value.length();
        int query = value.indexOf('?');
        if (query >= 0) {
            end = query;
        }
        int fragment = value.indexOf('#');
        if (fragment >= 0 && fragment < end) {
            end = fragment;
        }
        String cleaned = value.substring(0, end);
        int authorityStart = authorityStart(cleaned);
        if (authorityStart >= 0) {
            int pathStart = cleaned.indexOf('/', authorityStart);
            int authorityEnd = pathStart >= 0 ? pathStart : cleaned.length();
            if (authorityEnd > authorityStart) {
                int userInfo = cleaned.lastIndexOf('@', authorityEnd - 1);
                if (userInfo >= authorityStart) {
                    cleaned = cleaned.substring(0, authorityStart)
                            + cleaned.substring(userInfo + 1);
                }
            }
        }
        return cleaned;
    }

    private static int authorityStart(String value) {
        int scheme = value.indexOf("://");
        if (scheme >= 0) {
            return scheme + 3;
        }
        return value.startsWith("//") ? 2 : -1;
    }
}
