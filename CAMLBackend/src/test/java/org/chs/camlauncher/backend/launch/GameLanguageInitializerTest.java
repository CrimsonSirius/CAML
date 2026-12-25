package org.chs.camlauncher.backend.launch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameLanguageInitializerTest {
    @TempDir
    Path gameDataDirectory;

    @Test
    void mapsCustomChineseLocaleToSimplifiedChinese() {
        assertEquals("zh_cn", GameLanguageInitializer.minecraftLanguage("fn_cn"));
        assertEquals("zh_cn", GameLanguageInitializer.minecraftLanguage("ZH-CN"));
        assertEquals("en_us", GameLanguageInitializer.minecraftLanguage("en_us"));
        assertEquals("en_us", GameLanguageInitializer.minecraftLanguage("invalid locale"));
    }

    @Test
    void mapsLauncherOnlyLocalesToDefaultGameLanguage() {
        assertEquals("en_us", GameLanguageInitializer.minecraftLanguage("la_la"));
        assertEquals("en_us", GameLanguageInitializer.minecraftLanguage("bo_cn"));
        assertEquals("ja_jp", GameLanguageInitializer.minecraftLanguage("ja_jp"));
        assertEquals("ko_kr", GameLanguageInitializer.minecraftLanguage("ko_kr"));
        assertEquals("fr_fr", GameLanguageInitializer.minecraftLanguage("FR-FR"));
        assertEquals("de_de", GameLanguageInitializer.minecraftLanguage("de_de"));
        assertEquals("ru_ru", GameLanguageInitializer.minecraftLanguage("ru_ru"));
    }

    @Test
    void createsOptionsForFirstLaunch() throws Exception {
        GameLanguageInitializer.apply(gameDataDirectory, "fn_cn");

        Path options = gameDataDirectory.resolve("options.txt");
        assertEquals("lang:zh_cn", Files.readString(options, StandardCharsets.UTF_8).trim());
    }

    @Test
    void appendsLanguageWithoutOverwritingOtherOptions() throws Exception {
        Path options = gameDataDirectory.resolve("options.txt");
        Files.writeString(options, "fov:0.5\nrenderDistance:12\n", StandardCharsets.UTF_8);

        GameLanguageInitializer.apply(gameDataDirectory, "zh_cn");

        String content = Files.readString(options, StandardCharsets.UTF_8);
        assertTrue(content.contains("fov:0.5"));
        assertTrue(content.contains("renderDistance:12"));
        assertTrue(content.stripTrailing().endsWith("lang:zh_cn"));
    }

    @Test
    void doesNotOverrideExistingLanguage() throws Exception {
        Path options = gameDataDirectory.resolve("options.txt");
        Files.writeString(options, "lang:en_us\nfov:0.5\n", StandardCharsets.UTF_8);

        GameLanguageInitializer.apply(gameDataDirectory, "fn_cn");

        assertEquals("lang:en_us\nfov:0.5\n",
                Files.readString(options, StandardCharsets.UTF_8));
    }

    @Test
    void usesLegacyUppercaseLanguageForLegacyClientJar() throws Exception {
        Path clientJar = createClientJar("lang/en_US.lang", "lang/zh_CN.lang");

        assertEquals("en_US", GameLanguageInitializer.minecraftLanguage("en_us", clientJar));
        assertEquals("zh_CN", GameLanguageInitializer.minecraftLanguage("fn_cn", clientJar));

        GameLanguageInitializer.apply(gameDataDirectory, "en_us", clientJar);

        Path options = gameDataDirectory.resolve("options.txt");
        assertEquals("lang:en_US", Files.readString(options, StandardCharsets.UTF_8).trim());
    }

    @Test
    void usesLegacyUppercaseLanguageForLegacyAssetLayout() throws Exception {
        Path clientJar = createClientJar("assets/minecraft/lang/zh_CN.lang");

        assertEquals("zh_CN", GameLanguageInitializer.minecraftLanguage("zh_cn", clientJar));
    }

    @Test
    void keepsLowercaseLanguageForModernClientJar() throws Exception {
        Path clientJar = createClientJar("assets/minecraft/lang/en_us.lang");

        assertEquals("en_us", GameLanguageInitializer.minecraftLanguage("en_us", clientJar));

        GameLanguageInitializer.apply(gameDataDirectory, "en_us", clientJar);

        Path options = gameDataDirectory.resolve("options.txt");
        assertEquals("lang:en_us", Files.readString(options, StandardCharsets.UTF_8).trim());
    }

    private Path createClientJar(String... entries) throws Exception {
        Path jar = gameDataDirectory.resolve("client.jar");
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (String entry : entries) {
                output.putNextEntry(new ZipEntry(entry));
                output.closeEntry();
            }
        }
        return jar;
    }
}
