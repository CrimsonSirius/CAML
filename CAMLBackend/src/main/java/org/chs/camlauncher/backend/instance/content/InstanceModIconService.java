package org.chs.camlauncher.backend.instance.content;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 从本地 mod jar 读取图标，不把 jar 解压到磁盘。
 */
public final class InstanceModIconService {
    private static final Logger LOGGER = LogManager.getLogger(InstanceModIconService.class);
    private static final int MAX_ICON_BYTES = 2 * 1024 * 1024;
    private static final String[] COMMON_ICON_NAMES = {
            "icon.png", "logo.png", "pack.png", "icon.jpg", "logo.jpg"
    };

    private InstanceModIconService() {
    }

    public static byte[] load(Path gameDirectory, String instanceId, String fileName,
                              VersionIsolationMode isolationMode) {
        try {
            Path modFile = InstanceInspector.modFile(gameDirectory, instanceId, fileName, isolationMode);
            if (!Files.isRegularFile(modFile)) {
                return new byte[0];
            }
            try (ZipFile zip = new ZipFile(modFile.toFile())) {
                String iconPath = ModMetadataReader.read(zip).iconPath();
                if (iconPath == null) {
                    iconPath = findCommonIcon(zip);
                }
                if (iconPath == null) {
                    return new byte[0];
                }
                ZipEntry entry = zip.getEntry(iconPath);
                if (entry == null) {
                    return new byte[0];
                }
                try (InputStream input = zip.getInputStream(entry)) {
                    byte[] bytes = input.readNBytes(MAX_ICON_BYTES + 1);
                    if (bytes.length == 0 || bytes.length > MAX_ICON_BYTES) {
                        return new byte[0];
                    }
                    return bytes;
                }
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("读取本地 Mod 图标失败: {}", fileName, e);
            return new byte[0];
        }
    }

    private static String findCommonIcon(ZipFile zip) {
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (entry.isDirectory()) {
                continue;
            }
            String path = entry.getName().toLowerCase(Locale.ROOT);
            for (String name : COMMON_ICON_NAMES) {
                if (path.equals(name) || path.endsWith("/" + name)) {
                    return entry.getName();
                }
            }
        }
        return null;
    }
}
