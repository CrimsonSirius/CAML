package org.chs.camlauncher.backend.download;

import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.download.model.DownloadItem;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 内容下载的完整性描述：SHA-1 优先，MD5 作为兼容回退。
 *
 * <p>下载器本身只内置 SHA-1；MD5 回退通过 {@link DownloadValidator} 注入，
 * 保持“SHA-1 存在时不再额外校验 MD5”的既有语义。</p>
 */
public record DownloadIntegrity(String sha1, String md5) {
    public DownloadIntegrity {
        sha1 = normalize(sha1);
        md5 = normalize(md5);
    }

    public static DownloadIntegrity of(String sha1, String md5) {
        return new DownloadIntegrity(sha1, md5);
    }

    public boolean hasAny() {
        return hasSha1() || hasMd5();
    }

    public boolean hasSha1() {
        return !sha1.isEmpty();
    }

    public boolean hasMd5() {
        return !md5.isEmpty();
    }

    public DownloadItem downloadItem(String label, List<URI> candidates, Path destination,
                                     long size, Map<String, String> headers) {
        return new DownloadItem(label, candidates, destination, sha1, size, headers);
    }

    /**
     * SHA-1 由下载器直接校验；只有缺少 SHA-1 时才回退校验 MD5。
     */
    public DownloadValidator validator(String label) {
        if (hasSha1() || !hasMd5()) {
            return null;
        }
        Objects.requireNonNull(label, "label");
        return path -> {
            if (!HashVerifier.matchesMd5(path, md5)) {
                throw new IOException("MD5 mismatch for " + label);
            }
        };
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
