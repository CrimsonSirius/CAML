package org.chs.camlauncher.backend.download.plan;

import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.rule.RuleEvaluator;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.download.model.DownloadItem;
import org.chs.camlauncher.backend.download.model.DownloadPlan;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.download.source.OfficialDownloadSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadPlannerTest {
    @TempDir
    Path gameDirectory;

    @Test
    void plansClientLibrariesNativesAndAssetIndex() throws Exception {
        VersionInfo version = new MetadataService().parseVersionInfo("""
                {
                  "id": "1.20.1",
                  "downloads": {
                    "client": {
                      "sha1": "client-sha1",
                      "size": 10,
                      "url": "https://example.com/client.jar"
                    }
                  },
                  "assetIndex": {
                    "id": "5",
                    "sha1": "asset-index-sha1",
                    "size": 11,
                    "totalSize": 20,
                    "url": "https://example.com/assets.json"
                  },
                  "logging": {
                    "client": {
                      "argument": "-Dlog4j.configurationFile=${path}",
                      "file": {
                        "id": "client-1.12.xml",
                        "sha1": "log-sha1",
                        "size": 14,
                        "url": "https://example.com/log.xml"
                      },
                      "type": "log4j2-xml"
                    }
                  },
                  "libraries": [
                    {
                      "name": "com.example:lib:1.0",
                      "downloads": {
                        "artifact": {
                          "path": "com/example/lib/1.0/lib-1.0.jar",
                          "sha1": "lib-sha1",
                          "size": 12,
                          "url": "https://example.com/lib.jar"
                        }
                      }
                    },
                    {
                      "name": "com.example:native:1.0",
                      "natives": {"linux": "natives-linux"},
                      "downloads": {
                        "classifiers": {
                          "natives-linux": {
                            "path": "com/example/native/1.0/native-1.0-natives-linux.jar",
                            "sha1": "native-sha1",
                            "size": 13,
                            "url": "https://example.com/native.jar"
                          }
                        }
                      }
                    }
                  ]
                }
                """);

        DownloadPlanner planner = new DownloadPlanner(
                List.of(OfficialDownloadSource.INSTANCE),
                new RuleEvaluator("linux", "x86_64", "6.0", Map.of()),
                "linux",
                64
        );

        DownloadPlan plan = planner.plan(version, gameDirectory);

        assertEquals(5, plan.items().size());
        assertTrue(plan.items().stream().anyMatch(item ->
                item.destination().endsWith(Path.of("versions", "1.20.1", "1.20.1.jar"))));
        assertTrue(plan.items().stream().anyMatch(item ->
                item.destination().endsWith(Path.of("libraries", "com", "example", "lib", "1.0", "lib-1.0.jar"))));
        assertTrue(plan.items().stream().anyMatch(item ->
                item.destination().endsWith(Path.of("libraries", "com", "example", "native", "1.0",
                        "native-1.0-natives-linux.jar"))));
        assertTrue(plan.items().stream().anyMatch(item ->
                item.destination().endsWith(Path.of("assets", "indexes", "5.json"))));
        assertTrue(plan.items().stream().anyMatch(item ->
                item.destination().endsWith(Path.of("assets", "log_configs", "client-1.12.xml"))));
        assertEquals(5, plan.missing().size());
    }

    @Test
    void downloadsClientJarToInheritedJarId() throws Exception {
        VersionInfo version = new MetadataService().parseVersionInfo("""
                {
                  "id": "forge-instance",
                  "jar": "1.20.1",
                  "downloads": {
                    "client": {
                      "sha1": "client-sha1",
                      "size": 10,
                      "url": "https://example.com/client.jar"
                    }
                  }
                }
                """);

        DownloadPlan plan = new DownloadPlanner(
                List.of(OfficialDownloadSource.INSTANCE),
                new RuleEvaluator("linux", "x86_64", "6.0", Map.of()),
                "linux",
                64
        ).plan(version, gameDirectory);

        assertEquals(1, plan.items().size());
        assertEquals(
                gameDirectory.resolve("versions/1.20.1/1.20.1.jar").toAbsolutePath().normalize(),
                plan.items().getFirst().destination()
        );
        assertEquals("1.20.1", version.clientJarId());
    }

    @Test
    void plansLegacyForgeLibrariesWithoutDownloads() throws Exception {
        VersionInfo version = new MetadataService().parseVersionInfo("""
                {
                  "id": "old-forge",
                  "libraries": [
                    {
                      "name": "jline:jline:2.13",
                      "url": "https://maven.example/repo/",
                      "checksums": ["jline-sha1"]
                    },
                    {
                      "name": "org.ow2.asm:asm-all:5.0.3"
                    },
                    {
                      "name": "server.only:library:1.0",
                      "url": "https://maven.example/repo/",
                      "clientreq": false
                    }
                  ]
                }
                """);

        DownloadPlan plan = new DownloadPlanner(
                List.of(OfficialDownloadSource.INSTANCE),
                new RuleEvaluator("linux", "x86_64", "6.0", Map.of()),
                "linux",
                64
        ).plan(version, gameDirectory);

        assertEquals(2, plan.items().size());
        DownloadItem jline = plan.items().stream()
                .filter(item -> item.label().equals("jline:jline:2.13"))
                .findFirst()
                .orElseThrow();
        assertEquals(
                gameDirectory.resolve("libraries/jline/jline/2.13/jline-2.13.jar").toAbsolutePath().normalize(),
                jline.destination()
        );
        assertEquals("https://maven.example/repo/jline/jline/2.13/jline-2.13.jar",
                jline.candidates().getFirst().toString());
        assertEquals("jline-sha1", jline.sha1());

        DownloadItem asm = plan.items().stream()
                .filter(item -> item.label().equals("org.ow2.asm:asm-all:5.0.3"))
                .findFirst()
                .orElseThrow();
        assertEquals(
                "https://libraries.minecraft.net/org/ow2/asm/asm-all/5.0.3/asm-all-5.0.3.jar",
                asm.candidates().getFirst().toString()
        );
    }

    @Test
    void rejectsLibraryPathThatEscapesLibrariesDirectory() throws Exception {
        VersionInfo version = new MetadataService().parseVersionInfo("""
                {
                  "id": "malicious",
                  "libraries": [{
                    "name": "evil:lib:1.0",
                    "downloads": {
                      "artifact": {
                        "path": "../../outside.jar",
                        "url": "https://example.com/outside.jar"
                      }
                    }
                  }]
                }
                """);

        DownloadPlanner planner = new DownloadPlanner(
                List.of(OfficialDownloadSource.INSTANCE),
                new RuleEvaluator("linux", "x86_64", "6.0", Map.of()),
                "linux",
                64
        );

        assertThrows(IllegalArgumentException.class, () -> planner.plan(version, gameDirectory));
    }

    @Test
    void freezesSourceSnapshotForEveryItemAndSkipsLocalOnlyArtifact() throws Exception {
        VersionInfo version = new MetadataService().parseVersionInfo("""
                {
                  "id": "1.20.1",
                  "downloads": {
                    "client": {
                      "sha1": "client-sha1",
                      "size": 10,
                      "url": "https://example.com/client.jar"
                    }
                  },
                  "assetIndex": {
                    "id": "5",
                    "sha1": "asset-index-sha1",
                    "size": 11,
                    "url": "https://example.com/assets.json"
                  },
                  "logging": {
                    "client": {
                      "argument": "-Dlog4j.configurationFile=${path}",
                      "file": {
                        "id": "client-1.12.xml",
                        "sha1": "log-sha1",
                        "size": 14,
                        "url": "https://example.com/log.xml"
                      },
                      "type": "log4j2-xml"
                    }
                  },
                  "libraries": [
                    {
                      "name": "com.example:lib:1.0",
                      "downloads": {
                        "artifact": {
                          "path": "com/example/lib/1.0/lib-1.0.jar",
                          "sha1": "lib-sha1",
                          "size": 12,
                          "url": "https://example.com/lib.jar"
                        }
                      }
                    },
                    {
                      "name": "com.example:native:1.0",
                      "natives": {"linux": "natives-linux"},
                      "downloads": {
                        "classifiers": {
                          "natives-linux": {
                            "path": "com/example/native/1.0/native-1.0-natives-linux.jar",
                            "sha1": "native-sha1",
                            "size": 13,
                            "url": "https://example.com/native.jar"
                          }
                        }
                      }
                    },
                    {
                      "name": "jline:jline:2.13",
                      "url": "https://maven.example/repo/",
                      "checksums": ["jline-sha1"]
                    },
                    {
                      "name": "optifine:OptiFine:1.20.1_HD_U_I6",
                      "downloads": {
                        "artifact": {
                          "path": "optifine/OptiFine/1.20.1_HD_U_I6/OptiFine-1.20.1_HD_U_I6.jar"
                        }
                      }
                    }
                  ]
                }
                """);

        CountingSource sourceB = new CountingSource("B", "https://b.example/", null);
        AtomicReference<DownloadSourceProvider> providerRef = new AtomicReference<>();
        CountingSource sourceA = new CountingSource(
                "A",
                "https://a.example/",
                () -> providerRef.get().replaceSources(List.of(sourceB))
        );
        DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(sourceA));
        providerRef.set(provider);
        DownloadSourceSnapshot frozen = provider.snapshot();

        DownloadPlanner planner = new DownloadPlanner(
                provider,
                new RuleEvaluator("linux", "x86_64", "6.0", Map.of()),
                "linux",
                64
        );

        DownloadPlan first = planner.plan(version, gameDirectory);

        assertEquals(6, first.items().size());
        assertTrue(first.items().stream().allMatch(item ->
                "a.example".equals(item.candidates().getFirst().getHost())));
        assertEquals(6, sourceA.calls());
        assertEquals(0, sourceB.calls());
        assertTrue(first.items().stream().noneMatch(item ->
                item.destination().toString().contains("optifine")));

        DownloadPlan second = planner.plan(version, gameDirectory);

        assertEquals(6, second.items().size());
        assertTrue(second.items().stream().allMatch(item ->
                "b.example".equals(item.candidates().getFirst().getHost())));
        assertEquals(6, sourceB.calls());

        DownloadPlan explicit = planner.plan(version, gameDirectory, version.clientJarId(), frozen);

        assertEquals(6, explicit.items().size());
        assertTrue(explicit.items().stream().allMatch(item ->
                "a.example".equals(item.candidates().getFirst().getHost())));
    }

    private static final class CountingSource implements DownloadSource {
        private final String name;
        private final String prefix;
        private final Runnable onFirstCall;
        private final AtomicInteger calls = new AtomicInteger();

        private CountingSource(String name, String prefix, Runnable onFirstCall) {
            this.name = name;
            this.prefix = prefix;
            this.onFirstCall = onFirstCall;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public List<URI> candidates(URI original) {
            if (calls.incrementAndGet() == 1 && onFirstCall != null) {
                onFirstCall.run();
            }
            return List.of(URI.create(prefix + original.getHost() + original.getRawPath()));
        }

        private int calls() {
            return calls.get();
        }
    }
}
