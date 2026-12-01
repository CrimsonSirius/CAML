package org.chs.camlauncher.backend.loader.optifine;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** OptiFine 安装桥由游戏 Java 启动，必须保持 Java 17 可加载。 */
class OptiFineInstallerBridgeVersionTest {

    @Test
    void bridgeIsCompiledForJava17() throws IOException {
        try (InputStream input = getClass().getResourceAsStream(
                "/optifine-bridge/org/chs/camlauncher/backend/loader/optifine/"
                        + "OptiFineInstallerBridge.class")) {
            assertNotNull(input, "安装桥类必须作为资源随后端打包");
            byte[] header = input.readNBytes(8);
            int majorVersion = (Byte.toUnsignedInt(header[6]) << 8)
                    | Byte.toUnsignedInt(header[7]);
            assertEquals(61, majorVersion, "安装桥必须编译为 Java 17 class 文件");
        }
    }
}
