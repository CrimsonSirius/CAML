package org.chs.camlauncher.backend.system;

import java.util.Locale;

/**
 * 操作系统、CPU 架构与位数的统一平台信息。
 */
public record PlatformInfo(String osName, String architecture, int bits, String osVersion) {
    public static PlatformInfo current() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String osName = os.contains("win") ? "windows"
                : os.contains("mac") ? "osx"
                : os.contains("linux") ? "linux"
                : os;
        String architecture = normalizeArchitecture(System.getProperty("os.arch", ""));
        int bits = parseBits(System.getProperty("sun.arch.data.model"), architecture);
        return new PlatformInfo(osName, architecture, bits, System.getProperty("os.version", ""));
    }

    public static String normalizeArchitecture(String architecture) {
        if (architecture == null) {
            return "";
        }
        String normalized = architecture.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "amd64", "x86_64", "x64" -> "x86_64";
            case "x86", "i386", "i686" -> "x86";
            case "aarch64", "arm64" -> "arm64";
            default -> normalized;
        };
    }

    public static int parseBits(String dataModel, String architecture) {
        if (dataModel != null) {
            try {
                int bits = Integer.parseInt(dataModel.trim());
                if (bits == 32 || bits == 64) {
                    return bits;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return "x86".equals(normalizeArchitecture(architecture)) ? 32 : 64;
    }

    public boolean isWindows() {
        return "windows".equals(osName);
    }

    public boolean isMac() {
        return "osx".equals(osName);
    }

    public boolean isLinux() {
        return "linux".equals(osName);
    }

    public String foojayOperatingSystem() {
        if (isWindows()) {
            return "windows";
        }
        if (isMac()) {
            return "macos";
        }
        return "linux";
    }

    public String foojayArchitecture() {
        return switch (architecture) {
            case "x86_64" -> "x64";
            case "arm64" -> "aarch64";
            case "x86" -> "x86";
            default -> architecture;
        };
    }

    public String archiveType() {
        return isWindows() ? "zip" : "tar.gz";
    }
}
