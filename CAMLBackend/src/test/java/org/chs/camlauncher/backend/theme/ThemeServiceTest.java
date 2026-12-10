package org.chs.camlauncher.backend.theme;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThemeServiceTest {
    @TempDir
    Path dataDirectory;

    @Test
    void copiesBundledThemesOnFirstUse() throws Exception {
        ThemeService service = new ThemeService(dataDirectory);

        service.ensureBundledThemes();

        for (String id : List.of("coffee", "night")) {
            Path theme = dataDirectory.resolve("themes").resolve(id + ".css");
            assertTrue(Files.isRegularFile(theme), "缺少内置主题 " + id);
            String content = Files.readString(theme);
            assertTrue(content.contains("-caml-accent:"), id);
            assertTrue(content.contains("-caml-background:"), id);
            assertTrue(content.contains("-caml-on-surface:"), id);
            assertTrue(content.contains("-caml-on-surface-muted:"), id);
        }
    }

    @Test
    void listsCssThemesSortedAndIgnoresOtherFiles() throws Exception {
        ThemeService service = new ThemeService(dataDirectory);
        service.ensureBundledThemes();
        Path themes = dataDirectory.resolve("themes");
        Files.writeString(themes.resolve("z.css"), ".caml-root {}");
        Files.writeString(themes.resolve("a.css"), ".caml-root {}");
        Files.writeString(themes.resolve("notes.txt"), "ignored");

        List<String> ids = service.listThemes().stream().map(ThemeInfo::id).toList();

        assertEquals(List.of("a", "coffee", "night", "z"), ids);
    }

    @Test
    void activeThemeFallsBackToDefaultWhenNotConfigured() throws Exception {
        ThemeService service = new ThemeService(dataDirectory);

        assertEquals("night", ThemeService.DEFAULT_THEME_ID);
        assertEquals("night", service.activeTheme().id());
    }

    @Test
    void activeThemeFallsBackWhenConfiguredThemeIsMissing() throws Exception {
        Files.writeString(dataDirectory.resolve("theme.txt"), "missing\n");

        assertEquals("night", new ThemeService(dataDirectory).activeTheme().id());
    }

    @Test
    void interruptedThemeCopyDoesNotLeaveTargetOrPartialFile() throws Exception {
        Path target = dataDirectory.resolve("themes").resolve("night.css");
        InputStream interrupted = new InputStream() {
            private int reads;

            @Override
            public int read() throws IOException {
                if (reads++ == 0) {
                    return 'x';
                }
                throw new IOException("simulated interruption");
            }
        };

        assertThrows(IOException.class, () -> ThemeService.copyAtomically(interrupted, target));
        assertFalse(Files.exists(target));
        try (var files = Files.list(target.getParent())) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().endsWith(".part")));
        }
    }

    @Test
    void themeCopyAtomicallyKeepsExistingTargetInsteadOfOverwritingIt() throws Exception {
        Path target = dataDirectory.resolve("themes").resolve("night.css");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "old");

        // 只创建、不覆盖：目标已存在时返回 false 且不得改动其内容。
        assertFalse(ThemeService.copyAtomically(utf8("new"), target));

        assertEquals("old", Files.readString(target));
    }

    @Test
    void themeCopyAtomicallyCreatesTargetOnlyOnce() throws Exception {
        Path target = dataDirectory.resolve("themes").resolve("night.css");

        assertTrue(ThemeService.copyAtomically(utf8("first"), target));
        assertFalse(ThemeService.copyAtomically(utf8("second"), target));

        assertEquals("first", Files.readString(target));
        try (var files = Files.list(target.getParent())) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().endsWith(".part")),
                    "未取用的临时文件必须被清理");
        }
    }

    @Test
    void selectedThemeIsPersistedForNextStartup() throws Exception {
        ThemeService service = new ThemeService(dataDirectory);
        service.ensureBundledThemes();
        Files.writeString(dataDirectory.resolve("themes").resolve("custom.css"), ".caml-root {}");

        service.selectTheme("custom");

        assertEquals("custom", new ThemeService(dataDirectory).activeTheme().id());
    }

    @Test
    void nightThemeCanBeSelectedAndContainsDarkPalette() throws Exception {
        ThemeService service = new ThemeService(dataDirectory);
        service.ensureBundledThemes();

        service.selectTheme("night");

        ThemeInfo active = new ThemeService(dataDirectory).activeTheme();
        assertEquals("night", active.id());
        String content = Files.readString(active.file());
        assertTrue(content.contains("-caml-background: #111214"));
        assertTrue(content.contains("-caml-on-surface: #d7d9dd"));
    }

    @Test
    void nightSurfaceHierarchyKeepsInputsLightest() throws Exception {
        ThemeService service = new ThemeService(dataDirectory);
        service.ensureBundledThemes();
        Path night = dataDirectory.resolve("themes").resolve("night.css");

        double background = luminance(token(night, "-caml-background"));
        double group = luminance(token(night, "-caml-surface-container"));
        double input = luminance(token(night, "-caml-surface-lowest"));

        assertTrue(background < group, "页面背景必须比分组更暗");
        assertTrue(group < input, "分组必须比输入框/选择框更暗");
        assertTrue(input < 0.05, "输入框/选择框不能重新变得过亮");
    }

    @Test
    void existingBundledThemesAreNotOverwritten() throws Exception {
        ThemeService service = new ThemeService(dataDirectory);
        service.ensureBundledThemes();
        Path themes = dataDirectory.resolve("themes");
        Path coffee = themes.resolve("coffee.css");
        Path night = themes.resolve("night.css");
        Files.writeString(coffee, "my custom coffee");
        Files.writeString(night, "my custom night");

        service.ensureBundledThemes();

        assertEquals("my custom coffee", Files.readString(coffee));
        assertEquals("my custom night", Files.readString(night));
    }

    @Test
    void addsMissingBundledThemeForExistingInstallations() throws Exception {
        Path themes = dataDirectory.resolve("themes");
        Files.createDirectories(themes);
        Path coffee = themes.resolve("coffee.css");
        Files.writeString(coffee, "my custom coffee");

        new ThemeService(dataDirectory).ensureBundledThemes();

        assertEquals("my custom coffee", Files.readString(coffee));
        assertTrue(Files.isRegularFile(themes.resolve("night.css")));
    }

    @Test
    void migratesLegacyMangoThemeAndConfigToCoffee() throws Exception {
        Path themes = dataDirectory.resolve("themes");
        Files.createDirectories(themes);
        Path mango = themes.resolve("mango.css");
        Files.writeString(mango, "my custom mango");
        Files.writeString(dataDirectory.resolve("theme.txt"), "mango\n");

        new ThemeService(dataDirectory).ensureBundledThemes();

        Path coffee = themes.resolve("coffee.css");
        assertTrue(Files.notExists(mango));
        assertEquals("my custom mango", Files.readString(coffee));
        assertEquals("coffee", new ThemeService(dataDirectory).activeTheme().id());
    }

    @Test
    void migratesLegacyMangoConfigWhenCoffeeAlreadyExists() throws Exception {
        Path themes = dataDirectory.resolve("themes");
        Files.createDirectories(themes);
        Path coffee = themes.resolve("coffee.css");
        Files.writeString(coffee, "my custom coffee");
        Files.writeString(dataDirectory.resolve("theme.txt"), "mango\n");

        new ThemeService(dataDirectory).ensureBundledThemes();

        assertEquals("my custom coffee", Files.readString(coffee));
        assertEquals("coffee", new ThemeService(dataDirectory).activeTheme().id());
    }

    @Test
    void bundledThemesDefineTheSameColorTokens() throws Exception {
        ThemeService service = new ThemeService(dataDirectory);
        service.ensureBundledThemes();
        Path themes = dataDirectory.resolve("themes");

        assertEquals(
                colorTokens(themes.resolve("coffee.css")),
                colorTokens(themes.resolve("night.css"))
        );
    }

    @Test
    void rejectsThemeIdsThatEscapeTheThemeDirectory() {
        ThemeService service = new ThemeService(dataDirectory);

        assertThrows(IllegalArgumentException.class, () -> service.selectTheme("../outside"));
        assertThrows(IllegalArgumentException.class, () -> service.selectTheme(".."));
        assertThrows(IllegalArgumentException.class, () -> service.selectTheme(""));
    }

    @Test
    void concurrentFirstStartLeavesOneCompleteBundledTheme() throws Exception {
        // 模拟多个启动器实例同时首启：并发 ensureBundledThemes 不得留下半截文件或 .part 残留。
        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> tasks = new ArrayList<>();
            for (int index = 0; index < threads; index++) {
                ThemeService service = new ThemeService(dataDirectory);
                tasks.add(executor.submit(() -> {
                    start.await();
                    service.ensureBundledThemes();
                    return null;
                }));
            }

            start.countDown();
            for (Future<?> task : tasks) {
                task.get(30, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        Path themes = dataDirectory.resolve("themes");
        for (String id : List.of("coffee", "night")) {
            String content = Files.readString(themes.resolve(id + ".css"));
            assertTrue(content.contains("-caml-accent:"), id + " 内容不完整");
        }
        try (var files = Files.list(themes)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().endsWith(".part")),
                    "并发首启不得残留 .part 临时文件");
        }
    }

    private static InputStream utf8(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    private static Set<String> colorTokens(Path theme) throws Exception {
        return Files.readAllLines(theme).stream()
                .map(String::trim)
                .filter(line -> line.startsWith("-caml-") && line.contains(":"))
                .map(line -> line.substring(0, line.indexOf(':')))
                .collect(Collectors.toSet());
    }

    private static String token(Path theme, String name) throws Exception {
        String prefix = name + ":";
        return Files.readAllLines(theme).stream()
                .map(String::trim)
                .filter(line -> line.startsWith(prefix))
                .map(line -> line.substring(prefix.length()).trim())
                .map(value -> value.endsWith(";")
                        ? value.substring(0, value.length() - 1).trim()
                        : value)
                .findFirst()
                .orElseThrow(() -> new AssertionError("缺少颜色令牌 " + name));
    }

    private static double luminance(String hex) {
        int rgb = Integer.parseInt(hex.substring(1), 16);
        return 0.2126 * channel((rgb >> 16) & 0xff)
                + 0.7152 * channel((rgb >> 8) & 0xff)
                + 0.0722 * channel(rgb & 0xff);
    }

    private static double channel(int value) {
        double channel = value / 255.0;
        return channel <= 0.04045
                ? channel / 12.92
                : Math.pow((channel + 0.055) / 1.055, 2.4);
    }
}