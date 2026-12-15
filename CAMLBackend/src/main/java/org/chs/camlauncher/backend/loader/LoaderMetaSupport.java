package org.chs.camlauncher.backend.loader;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.annotations.SerializedName;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Fabric/Quilt 元数据客户端共用的 URI、编码、profile 校验与 Modrinth 解析。
 */
public final class LoaderMetaSupport {
    private LoaderMetaSupport() {
    }

    public static URI ensureTrailingSlash(URI uri) {
        String value = Objects.requireNonNull(uri, "uri").toString();
        return URI.create(value.endsWith("/") ? value : value + "/");
    }

    public static String encodePath(String value) {
        return URLEncoder.encode(Objects.requireNonNull(value, "value"), StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    public static HttpClient defaultClient() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    public static Optional<String> parseLoaderProfile(String text) {
        try {
            JsonObject profile = JsonParser.parseString(text).getAsJsonObject();
            if (profile.has("id") && !profile.get("id").isJsonNull()
                    && !profile.get("id").getAsString().isBlank()) {
                return Optional.of(text);
            }
        } catch (RuntimeException ignored) {
            // 无效 JSON 由 SourceAwareHttpClient 视为当前候选源不可用。
        }
        return Optional.empty();
    }

    public static Optional<List<ModrinthRelease>> parseModrinthApiVersions(
            String text,
            Gson gson,
            boolean requireVersionNumber
    ) {
        ModrinthVersion[] versions = gson.fromJson(text, ModrinthVersion[].class);
        if (versions == null) {
            return Optional.empty();
        }

        List<ModrinthRelease> result = new ArrayList<>();
        for (ModrinthVersion version : versions) {
            if (version == null || version.files() == null || version.files().isEmpty()) {
                continue;
            }
            if (version.status() != null && !"listed".equals(version.status())) {
                continue;
            }
            if (requireVersionNumber
                    && (version.versionNumber() == null || version.versionNumber().isBlank())) {
                continue;
            }
            ModrinthFile file = version.files().stream()
                    .filter(candidate -> candidate != null && Boolean.TRUE.equals(candidate.primary()))
                    .findFirst()
                    .orElseGet(() -> version.files().stream()
                            .filter(Objects::nonNull)
                            .findFirst()
                            .orElse(null));
            if (file == null || file.url() == null || file.filename() == null
                    || file.hashes() == null || file.hashes().get("sha1") == null
                    || file.size() == null) {
                continue;
            }
            result.add(new ModrinthRelease(
                    version.versionNumber(),
                    version.name() == null ? version.versionNumber() : version.name(),
                    file.filename(),
                    URI.create(file.url()),
                    file.hashes().get("sha1"),
                    file.size(),
                    version.datePublished()
            ));
        }

        result.sort(Comparator.comparing(
                ModrinthRelease::releaseTime,
                Comparator.nullsLast(Comparator.reverseOrder())
        ));
        return result.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(result));
    }

    public record ModrinthRelease(
            String versionNumber,
            String name,
            String filename,
            URI downloadUri,
            String sha1,
            long size,
            String releaseTime
    ) {
    }

    private record ModrinthVersion(
            @SerializedName("name") String name,
            @SerializedName("version_number") String versionNumber,
            @SerializedName("version_type") String versionType,
            @SerializedName("date_published") String datePublished,
            @SerializedName("status") String status,
            @SerializedName("files") List<ModrinthFile> files
    ) {
    }

    private record ModrinthFile(
            @SerializedName("url") String url,
            @SerializedName("filename") String filename,
            @SerializedName("hashes") java.util.Map<String, String> hashes,
            @SerializedName("size") Long size,
            @SerializedName("primary") Boolean primary
    ) {
    }
}
