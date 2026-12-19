package org.chs.camlauncher.backend.download.plan;

import org.chs.camlauncher.backend.download.model.DownloadItem;
import org.chs.camlauncher.backend.download.model.DownloadPlan;
import org.chs.camlauncher.backend.download.DownloadUrl;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.metadata.model.*;
import org.chs.camlauncher.backend.metadata.rule.RuleEvaluator;
import org.chs.camlauncher.backend.runtime.model.JavaRuntimeParser;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class DownloadPlanner {
    private final RuleEvaluator ruleEvaluator;
    private final String osKey;
    private final int bits;
    private final DownloadSourceProvider sourceProvider;

    public DownloadPlanner() {
        this(DownloadSourceProvider.defaults());
    }

    public DownloadPlanner(DownloadSourceProvider sourceProvider) {
        this(
                sourceProvider,
                new RuleEvaluator(),
                RuleEvaluator.currentOsName(),
                JavaRuntimeParser.parseBits(
                        System.getProperty("sun.arch.data.model"),
                        RuleEvaluator.currentOsArch()
                )
        );
    }

    public DownloadPlanner(List<DownloadSource> sources, RuleEvaluator ruleEvaluator, String osKey, int bits) {
        this(DownloadSourceProvider.ofSources(sources), ruleEvaluator, osKey, bits);
    }

    public DownloadPlanner(DownloadSourceProvider sourceProvider,
                           RuleEvaluator ruleEvaluator, String osKey, int bits) {
        this.sourceProvider = Objects.requireNonNull(sourceProvider, "sourceProvider");
        this.ruleEvaluator = Objects.requireNonNull(ruleEvaluator, "ruleEvaluator");
        this.osKey = Objects.requireNonNull(osKey, "osKey");
        if (bits <= 0) {
            throw new IllegalArgumentException("bits must be positive");
        }
        this.bits = bits;
    }

    private static Path libraryPath(Path gameDirectory, DownloadInfo info) {
        if (info.path() == null || info.path().isBlank()) {
            return null;
        }
        return SafePaths.resolveUnder(gameDirectory.resolve("libraries"), info.path(), "library");
    }

    public void setSources(List<DownloadSource> sources) {
        sourceProvider.replaceSources(sources);
    }

    public DownloadSourceProvider sourceProvider() {
        return sourceProvider;
    }

    public DownloadPlan plan(VersionInfo version, Path gameDirectory) {
        return plan(version, gameDirectory, version.clientJarId());
    }

    public DownloadPlan plan(VersionInfo version, Path gameDirectory, String clientJarId) {
        return plan(version, gameDirectory, clientJarId, sourceProvider.snapshot());
    }

    public DownloadPlan plan(VersionInfo version, Path gameDirectory, String clientJarId,
                             DownloadSourceSnapshot sources) {
        Objects.requireNonNull(sources, "sources");
        Map<Path, DownloadItem> items = new LinkedHashMap<>();
        Path versionsDirectory = gameDirectory.resolve("versions");
        Path clientJarDirectory = SafePaths.resolveChild(versionsDirectory, clientJarId, "client jar id");

        DownloadInfo client = version.downloads().get("client");
        if (client != null) {
            add(items, "client " + clientJarId, client,
                    SafePaths.resolveChild(clientJarDirectory, clientJarId + ".jar", "client jar"),
                    sources);
        }

        for (Library library : version.libraries()) {
            if (!ruleEvaluator.isAllowed(library.rules()) || !library.isClientRequired()) {
                continue;
            }

            Library.Downloads downloads = library.downloads();
            if (downloads == null) {
                addLegacyLibrary(items, gameDirectory, library, sources);
                continue;
            }

            if (downloads.artifact() != null) {
                add(items, library.name(), downloads.artifact(),
                        libraryPath(gameDirectory, downloads.artifact()), sources);
            }

            String classifier = library.natives().get(osKey);
            if (classifier != null) {
                classifier = classifier.replace("${arch}", Integer.toString(bits));
                DownloadInfo nativeArtifact = downloads.classifiers().get(classifier);
                if (nativeArtifact != null) {
                    add(items, library.name() + ":" + classifier, nativeArtifact,
                            libraryPath(gameDirectory, nativeArtifact), sources);
                }
            }
        }

        AssetIndex assetIndex = version.assetIndex();
        if (assetIndex != null) {
            add(items, "asset-index " + assetIndex.id(),
                    new DownloadInfo(null, assetIndex.sha1(), assetIndex.size(), assetIndex.url()),
                    SafePaths.resolveChild(
                            gameDirectory.resolve("assets").resolve("indexes"),
                            assetIndex.id() + ".json",
                            "asset index"),
                    sources);
        }

        LoggingInfo logging = version.logging().get("client");
        if (logging != null && logging.file() != null) {
            DownloadInfo file = logging.file();
            String fileName = file.id();
            if ((fileName == null || fileName.isBlank()) && file.url() != null) {
                fileName = DownloadUrl.fileName(file.url());
            }
            if (fileName != null && !fileName.isBlank()) {
                add(items, "log-config " + fileName, file,
                        SafePaths.resolveChild(
                                gameDirectory.resolve("assets").resolve("log_configs"),
                                fileName,
                                "log config"),
                        sources);
            }
        }

        return new DownloadPlan(items.values().stream().toList());
    }

    private void addLegacyLibrary(Map<Path, DownloadItem> items, Path gameDirectory,
                                  Library library, DownloadSourceSnapshot sources) {
        String path = LibraryArtifact.relativePath(library);
        String url = LibraryArtifact.downloadUrl(library);
        if (path == null || url == null) {
            return;
        }
        add(items, library.name(), new DownloadInfo(
                path,
                LibraryArtifact.sha1(library),
                LibraryArtifact.size(library),
                url
        ), SafePaths.resolveUnder(gameDirectory.resolve("libraries"), path, "legacy library"), sources);
    }

    private void add(Map<Path, DownloadItem> items, String label, DownloadInfo info,
                     Path destination, DownloadSourceSnapshot sources) {
        if (info == null || info.url() == null || info.url().isBlank() || destination == null) {
            return;
        }
        items.putIfAbsent(destination.toAbsolutePath().normalize(), new DownloadItem(
                label,
                sources.candidates(info.url()),
                destination,
                info.sha1(),
                info.size() == null ? -1 : info.size()
        ));
    }
}
