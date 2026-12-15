package org.chs.camlauncher.backend.language.install;

import org.chs.camlauncher.backend.language.catalog.BundledLanguageResources;
import org.chs.camlauncher.backend.language.catalog.LanguageCatalogParser;
import org.chs.camlauncher.backend.language.contract.LanguageConstants;
import org.chs.camlauncher.backend.io.AtomicFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 将内置语言资源同步到数据目录。
 */
public final class BuiltinLanguageInstaller {
    private final Path languageDirectory;

    public BuiltinLanguageInstaller(Path languageDirectory) {
        this.languageDirectory = languageDirectory;
    }

    public List<Repair> install() throws IOException {
        List<Repair> repairs = new ArrayList<>();
        for (String locale : LanguageConstants.BUNDLED_LOCALES) {
            byte[] bundled = BundledLanguageResources.read(locale);
            Map<String, String> bundledCatalog = LanguageCatalogParser.parse(
                    bundled, locale + ".json");
            Path installed = languageDirectory.resolve(locale + ".json");
            Repair repair = repairReason(locale, installed, bundledCatalog);
            if (repair == null) {
                continue;
            }
            AtomicFiles.writeBytes(installed, bundled);
            repairs.add(repair);
        }
        return List.copyOf(repairs);
    }

    private Repair repairReason(String locale, Path installed, Map<String, String> bundledCatalog) {
        if (!Files.isRegularFile(installed)) {
            return new Repair(locale, installed.getFileName().toString(), "missing", null);
        }
        try {
            Map<String, String> installedCatalog = LanguageCatalogParser.parse(
                    Files.readAllBytes(installed), installed.getFileName().toString());
            return installedCatalog.equals(bundledCatalog)
                    ? null
                    : new Repair(locale, installed.getFileName().toString(), "content-differs", null);
        } catch (IOException | RuntimeException e) {
            return new Repair(locale, installed.getFileName().toString(), "invalid-json", e);
        }
    }

    public record Repair(String locale, String fileName, String reason, Throwable cause) {
    }
}
