package org.chs.camlauncher.backend.api;

import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.config.SingleInstanceLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackendSingleInstanceTest {
    @TempDir
    Path root;

    @Test
    void rejectsSecondBackendForSameDataDirectory() {
        BackendConfig config = new BackendConfig(root.resolve("data"), root.resolve("game"));
        try (CAMLBackend first = new CAMLBackend(config)) {
            first.start();
            try (CAMLBackend second = new CAMLBackend(config)) {
                assertThrows(UncheckedIOException.class, second::start);
            }
        }
    }

    @Test
    void releasesLockAndStaysUnstartedWhenInitializationFails() throws Exception {
        Path data = root.resolve("data");
        BackendConfig config = new BackendConfig(data, root.resolve("game"));
        // data/lang 位置先放一个普通文件：BackendPaths.ensure() 不碰它，
        // 失败发生在拿到单实例锁之后（语言初始化阶段）。
        Files.createDirectories(data);
        Files.writeString(data.resolve("lang"), "not a directory");

        try (CAMLBackend backend = new CAMLBackend(config)) {
            assertThrows(UncheckedIOException.class, backend::start);
            assertFalse(backend.status().started());

            // 锁必须已归还：否则这里会得到"CAML 已在运行"的失败。
            assertDoesNotThrow(() -> SingleInstanceLock.tryAcquire(data).orElseThrow().close());
        }
    }

    @Test
    void canRetryStartAfterInitializationFailure() throws Exception {
        Path data = root.resolve("data");
        BackendConfig config = new BackendConfig(data, root.resolve("game"));
        Path lang = data.resolve("lang");
        Files.createDirectories(data);
        Files.writeString(lang, "not a directory");

        try (CAMLBackend backend = new CAMLBackend(config)) {
            assertThrows(UncheckedIOException.class, backend::start);

            // 修好环境后同一个实例应能重新启动，而不是误报"CAML 已在运行"。
            Files.delete(lang);
            backend.start();

            assertTrue(backend.status().started());
        }
    }
}
