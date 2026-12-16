package org.chs.camlauncher.backend.instance;

import org.chs.camlauncher.backend.instance.name.InstancePaths;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.metadata.resolve.ManifestResolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 读取本地 {@code versions/} 目录中的 inheritsFrom 父版本链。
 */
public final class VersionInheritanceResolver {
    private final MetadataService metadata;
    private final ManifestResolver manifestResolver;

    public VersionInheritanceResolver(MetadataService metadata) {
        this(metadata, new ManifestResolver());
    }

    public VersionInheritanceResolver(MetadataService metadata, ManifestResolver manifestResolver) {
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.manifestResolver = Objects.requireNonNull(manifestResolver, "manifestResolver");
    }

    /**
     * 严格解析并合并父版本链：缺父抛出 IOException，循环抛出 IllegalArgumentException。
     */
    public VersionInfo resolve(VersionInfo version, Path gameDirectory) throws IOException {
        if (version.inheritsFrom() == null) {
            return version;
        }
        Map<String, VersionInfo> parents = new LinkedHashMap<>();
        VersionInfo current = version;
        while (current.inheritsFrom() != null) {
            String parentId = current.inheritsFrom();
            if (parents.containsKey(parentId)) {
                throw new IllegalArgumentException("Circular inheritance: " + parentId);
            }

            Path parentFile = InstancePaths.of(gameDirectory, parentId).versionJson();
            if (!Files.isRegularFile(parentFile)) {
                throw new IOException("Parent version is not installed: " + parentId);
            }

            VersionInfo parent = metadata.readVersionInfo(parentFile);
            parents.put(parentId, parent);
            current = parent;
        }
        return manifestResolver.resolve(version, parents);
    }

    /**
     * 宽容读取父版本链；缺父时保留缺失的父 ID，循环时停止继续读取。
     */
    public VersionChain readChain(VersionInfo version, Path gameDirectory) throws IOException {
        List<VersionInfo> versions = new ArrayList<>();
        versions.add(version);
        Set<String> visited = new HashSet<>();
        VersionInfo current = version;
        while (current.inheritsFrom() != null) {
            String parentId = current.inheritsFrom();
            if (!visited.add(parentId)) {
                break;
            }
            Path parentFile = InstancePaths.of(gameDirectory, parentId).versionJson();
            if (!Files.isRegularFile(parentFile)) {
                return new VersionChain(List.copyOf(versions), parentId);
            }
            current = metadata.readVersionInfo(parentFile);
            versions.add(current);
        }
        return new VersionChain(List.copyOf(versions), null);
    }

    public record VersionChain(List<VersionInfo> versions, String missingParentId) {
        public VersionChain {
            versions = List.copyOf(versions);
        }
    }
}
