package org.chs.camlauncher.backend.runtime.install;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.chs.camlauncher.backend.runtime.model.JavaCandidate;
import org.chs.camlauncher.backend.runtime.model.JavaDownloadOption;
import org.chs.camlauncher.backend.runtime.model.JavaPackageType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagedJavaRepositoryTest {
    @TempDir
    Path root;

    @Test
    void installsWithAtomicNameReservationAndCleansMarkers() throws Exception {
        Path dataDirectory = root.resolve("data");
        Path archive = root.resolve("jdk.zip");
        String executableName = System.getProperty("os.name", "")
                .toLowerCase().contains("win") ? "java.exe" : "java";
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(archive))) {
            output.putNextEntry(new ZipEntry("jdk/bin/" + executableName));
            output.write("not-a-real-java".getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
            output.putNextEntry(new ZipEntry("jdk/release"));
            output.write("""
                    JAVA_VERSION="17.0.1"
                    OS_ARCH="x86_64"
                    """.getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        JavaLocator locator = new JavaLocator(dataDirectory.resolve("java"));
        ManagedJavaRepository repository = new ManagedJavaRepository(dataDirectory, locator);
        JavaDownloadOption option = new JavaDownloadOption(
                "pkg", "temurin", "Eclipse Temurin", JavaPackageType.JDK, 17,
                "17.0.1", "17.0.1", "zip", "jdk.zip", "https://example.com/pkg", 1L);

        JavaCandidate installed = repository.install(option, archive, "demo", "checksum");

        assertTrue(installed.available());
        assertTrue(Files.isRegularFile(repository.platformRoot().resolve("demo/bin/" + executableName)));
        assertTrue(Files.isRegularFile(repository.platformRoot().resolve("demo.json")));
        assertFalse(Files.exists(repository.platformRoot().resolve(".demo.installing")));
        assertTrue(repository.listCandidates().stream()
                .anyMatch(candidate -> candidate.executable().equals(installed.executable())));
    }

    @Test
    void canceledInstallDoesNotLeaveTargetOrMarker() throws Exception {
        Path dataDirectory = root.resolve("data");
        Path archive = root.resolve("jdk.zip");
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(archive))) {
            output.putNextEntry(new ZipEntry("jdk/release"));
            output.write("JAVA_VERSION=\"17.0.1\"\nOS_ARCH=\"x86_64\"\n"
                    .getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        JavaLocator locator = new JavaLocator(dataDirectory.resolve("java"));
        ManagedJavaRepository repository = new ManagedJavaRepository(dataDirectory, locator);
        JavaDownloadOption option = new JavaDownloadOption(
                "pkg", "temurin", "Eclipse Temurin", JavaPackageType.JDK, 17,
                "17.0.1", "17.0.1", "zip", "jdk.zip", "https://example.com/pkg", 1L);
        DownloadCancellationToken token = new DownloadCancellationToken();
        token.cancel();

        assertThrows(InterruptedException.class,
                () -> repository.install(option, archive, "demo", "checksum", token));

        assertFalse(Files.exists(repository.platformRoot().resolve("demo")));
        assertFalse(Files.exists(repository.platformRoot().resolve(".demo.installing")));
    }
}
