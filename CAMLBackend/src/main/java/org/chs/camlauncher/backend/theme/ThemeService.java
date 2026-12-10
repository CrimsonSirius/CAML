package org.chs.camlauncher.backend.theme;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * 管理启动器数据目录中的外部主题。
 *
 * <p>主题是 {@code <data>/themes/*.css} 文件。启动器本体不携带固定配色；
 * 默认主题作为 classpath 资源打包，首次启动时复制到主题目录，之后由用户自由
 * 添加、删除或修改主题文件。</p>
 */
public final class ThemeService {
    public static final String DEFAULT_THEME_ID = "night";

    private static final String LIGHT_THEME_ID = "coffee";
    private static final String LEGACY_LIGHT_THEME_ID = "mango";
    private static final List<String> BUNDLED_THEME_IDS =
            List.of(LIGHT_THEME_ID, DEFAULT_THEME_ID);
    private static final String THEMES_DIRECTORY = "themes";
    private static final String THEME_EXTENSION = ".css";
    private static final String THEME_RESOURCE_PATTERN = "/themes/%s.css";
    private static final String CONFIG_FILE = "theme.txt";

    private final Path themesDirectory;
    private final Path configFile;

    public ThemeService(Path dataDirectory) {
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        this.themesDirectory = dataDirectory.resolve(THEMES_DIRECTORY);
        this.configFile = dataDirectory.resolve(CONFIG_FILE);
    }

    /**
     * 把 {@code input} 写入 {@code target}：先写同目录临时文件，再以“仅创建”方式移动。
     *
     * <p>移动时不带 {@link StandardCopyOption#REPLACE_EXISTING}，因此目标已存在就直接放走，
     * 绝不覆盖。这既避免了“先 {@code exists} 再写”的 TOCTOU（两个实例同时首启时互相覆盖），
     * 也保证用户改过的主题不会在检查与写入之间被内置版本冲掉，
     * 与 {@link #ensureBundledThemes()} 声明的“已有主题文件不会被覆盖”一致。</p>
     *
     * <p>不能用 {@code ATOMIC_MOVE}：它隐含替换语义，反而会覆盖已有目标。</p>
     *
     * @return 本次调用是否真正创建了目标文件
     */
    static boolean copyAtomically(InputStream input, Path target) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, "caml-theme-", ".part");
        try {
            Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temporary, target);
                return true;
            } catch (FileAlreadyExistsException alreadyCreated) {
                // 并发实例或并发调用已经建好了同一个文件：保留它，本次视为未创建。
                return false;
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean isCssFile(Path file) {
        return file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(THEME_EXTENSION);
    }

    private static boolean isValidId(String id) {
        return id != null
                && !id.isBlank()
                && !id.contains("/")
                && !id.contains("\\")
                && !id.contains(":")
                && !id.equals(".")
                && !id.equals("..")
                && id.chars().noneMatch(Character::isISOControl);
    }

    /**
     * 创建主题目录，迁移旧版 {@code mango.css}，并复制所有缺失的内置主题。
     * 已有主题文件不会被覆盖。
     */
    public void ensureBundledThemes() throws IOException {
        Files.createDirectories(themesDirectory);
        migrateLegacyLightTheme();
        for (String id : BUNDLED_THEME_IDS) {
            copyBundledTheme(id);
        }
        migrateLegacyLightThemeConfig();
    }

    private void migrateLegacyLightTheme() throws IOException {
        Path legacy = themesDirectory.resolve(LEGACY_LIGHT_THEME_ID + THEME_EXTENSION);
        Path renamed = themesDirectory.resolve(LIGHT_THEME_ID + THEME_EXTENSION);
        if (!Files.isRegularFile(legacy)) {
            return;
        }
        try {
            // 仅当 coffee.css 不存在时才迁移；不带 REPLACE_EXISTING，避免并发实例互相覆盖。
            Files.move(legacy, renamed);
        } catch (FileAlreadyExistsException conflict) {
            // 目标已被另一个实例迁移或由用户创建：保留两份，交给用户决定，不删也不覆盖。
            return;
        }
    }

    private void migrateLegacyLightThemeConfig() throws IOException {
        Path legacy = themesDirectory.resolve(LEGACY_LIGHT_THEME_ID + THEME_EXTENSION);
        Path renamed = themesDirectory.resolve(LIGHT_THEME_ID + THEME_EXTENSION);
        Optional<String> configured = readConfiguredIdValue();
        if (configured.isPresent()
                && configured.get().equals(LEGACY_LIGHT_THEME_ID)
                && Files.isRegularFile(renamed)
                && !Files.exists(legacy)) {
            writeConfiguredId(LIGHT_THEME_ID);
        }
    }

    private void copyBundledTheme(String id) throws IOException {
        Path target = themesDirectory.resolve(id + THEME_EXTENSION);
        // 不再先判断 Files.exists：那是 TOCTOU。copyAtomically 只创建、不覆盖，
        // 目标已存在时会自行放走，因此这里无需预检，复制失败也仍会向上抛出。
        String resource = THEME_RESOURCE_PATTERN.formatted(id);
        try (InputStream input = ThemeService.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException("缺少内置主题: " + resource);
            }
            copyAtomically(input, target);
        }
    }

    /**
     * @return 按文件名排序的主题列表
     */
    public List<ThemeInfo> listThemes() throws IOException {
        ensureBundledThemes();
        try (Stream<Path> files = Files.list(themesDirectory)) {
            return files
                    .filter(Files::isRegularFile)
                    .filter(ThemeService::isCssFile)
                    .filter(file -> file.getFileName().toString().length() > THEME_EXTENSION.length())
                    .map(this::toThemeInfo)
                    .sorted(Comparator.comparing(ThemeInfo::id, String.CASE_INSENSITIVE_ORDER))
                    .toList();
        }
    }

    /**
     * @return 配置文件记录的主题；不存在或无效时回退到默认主题
     */
    public ThemeInfo activeTheme() throws IOException {
        List<ThemeInfo> themes = listThemes();
        String configured = readConfiguredId();
        Optional<ThemeInfo> selected = themes.stream()
                .filter(theme -> theme.id().equals(configured))
                .findFirst();
        if (selected.isPresent()) {
            return selected.get();
        }

        return themes.stream()
                .filter(theme -> theme.id().equals(DEFAULT_THEME_ID))
                .findFirst()
                .orElseThrow(() -> new IOException("主题目录中没有默认主题"));
    }

    /**
     * 记录当前主题。只允许主题目录下的普通 CSS 文件名。
     */
    public void selectTheme(String id) throws IOException {
        if (!isValidId(id)) {
            throw new IllegalArgumentException("非法主题 ID: " + id);
        }

        Path file = themesDirectory.resolve(id + THEME_EXTENSION);
        if (!Files.isRegularFile(file)) {
            throw new IOException("主题不存在: " + id);
        }
        writeConfiguredId(id);
    }

    public Path themesDirectory() {
        return themesDirectory;
    }

    private String readConfiguredId() throws IOException {
        return readConfiguredIdValue().orElse(DEFAULT_THEME_ID);
    }

    private Optional<String> readConfiguredIdValue() throws IOException {
        if (!Files.isRegularFile(configFile)) {
            return Optional.empty();
        }
        String id = Files.readString(configFile).trim();
        return id.isEmpty() ? Optional.empty() : Optional.of(id);
    }

    private void writeConfiguredId(String id) throws IOException {
        Path parent = configFile.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, "caml-theme-", ".tmp");
        try {
            Files.writeString(temporary, id + System.lineSeparator(),
                    StandardOpenOption.TRUNCATE_EXISTING);
            moveAtomically(temporary, configFile);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private ThemeInfo toThemeInfo(Path file) {
        String name = file.getFileName().toString();
        String id = name.substring(0, name.length() - THEME_EXTENSION.length());
        return new ThemeInfo(id, file.toAbsolutePath().normalize());
    }
}
