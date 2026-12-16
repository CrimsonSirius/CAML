package org.chs.camlauncher.backend.runtime.model;

import org.chs.camlauncher.backend.system.PlatformInfo;

import java.util.LinkedHashMap;
import java.util.Map;

public final class JavaRuntimeParser {
    private JavaRuntimeParser() {
    }

    public static Map<String, String> parseProperties(String output) {
        Map<String, String> properties = new LinkedHashMap<>();
        for (String line : output.lines().toList()) {
            int separator = line.indexOf('=');
            if (separator <= 0) {
                continue;
            }

            String key = line.substring(0, separator).trim();
            String value = line.substring(separator + 1).trim();
            if (!key.isEmpty()) {
                properties.put(key, value);
            }
        }
        return Map.copyOf(properties);
    }

    public static int parseMajorVersion(String version) {
        if (version == null || version.isBlank()) {
            return -1;
        }

        String[] parts = version.split("[._+\\-]");
        try {
            if (parts.length > 1 && "1".equals(parts[0])) {
                return Integer.parseInt(parts[1]);
            }
            return Integer.parseInt(parts[0]);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static String normalizeArchitecture(String architecture) {
        return PlatformInfo.normalizeArchitecture(architecture);
    }

    public static int parseBits(String dataModel, String architecture) {
        return PlatformInfo.parseBits(dataModel, architecture);
    }
}
