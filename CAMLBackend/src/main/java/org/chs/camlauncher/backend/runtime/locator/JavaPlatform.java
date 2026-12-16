package org.chs.camlauncher.backend.runtime.locator;

import org.chs.camlauncher.backend.system.PlatformInfo;

/**
 * 当前 Java 平台及 Foojay 参数。
 */
public record JavaPlatform(String operatingSystem, String architecture,
                           String foojayArchitecture, String archiveType) {

    public static JavaPlatform current() {
        PlatformInfo platform = PlatformInfo.current();
        return new JavaPlatform(
                platform.foojayOperatingSystem(),
                platform.architecture(),
                platform.foojayArchitecture(),
                platform.archiveType()
        );
    }

    public String key() {
        return operatingSystem + "-" + architecture;
    }
}
