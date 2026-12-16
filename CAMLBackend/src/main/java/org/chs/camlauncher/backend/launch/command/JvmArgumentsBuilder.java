package org.chs.camlauncher.backend.launch.command;

import org.chs.camlauncher.backend.launch.LaunchPlan;
import org.chs.camlauncher.backend.metadata.model.LoggingInfo;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class JvmArgumentsBuilder {
    public List<String> build(LaunchPlan plan, List<Path> classpath) {
        LaunchPlaceholders placeholders = LaunchPlaceholders.of(plan, classpath);
        List<String> result = new ArrayList<>();

        if (plan.options().maxMemoryMb() != null) {
            result.add("-Xmx" + plan.options().maxMemoryMb() + "m");
        }
        if (plan.options().minMemoryMb() != null) {
            result.add("-Xms" + plan.options().minMemoryMb() + "m");
        }

        // 第三方（Yggdrasil）登录：把 authlib-injector 作为 javaagent 注入。
        // 只影响 JVM 参数，不修改版本 JSON、libraries 或 classpath。
        // 不添加 -Dauthlibinjector.disableHttpd：内置 HTTP 服务是皮肤域名代理的一部分，
        // 关掉它属于无明确收益的行为变更，保持与上游默认一致。
        plan.injector().ifPresent(injector -> {
            result.add("-javaagent:" + injector.javaAgentValue());
            if (injector.hasPrefetched()) {
                result.add("-Dauthlibinjector.yggdrasil.prefetched="
                        + injector.prefetchedBase64());
            }
        });

        result.addAll(placeholders.resolveArguments(plan.manifest().arguments().jvm()));
        LoggingInfo logging = plan.manifest().logging().get("client");
        if (logging != null && logging.argument() != null && logging.file() != null && logging.file().id() != null) {
            String logConfig = plan.instance().assetsDirectory()
                    .resolve("log_configs")
                    .resolve(logging.file().id())
                    .toString();
            result.add(PlaceholderResolver.resolve(
                    logging.argument(),
                    Map.of("path", logConfig)
            ));
        }
        result.addAll(placeholders.resolve(plan.options().jvmArguments()));

        if (result.stream().noneMatch(argument -> argument.startsWith(LaunchPlaceholders.JAVA_LIBRARY_PATH_PREFIX))) {
            result.add(LaunchPlaceholders.JAVA_LIBRARY_PATH_PREFIX + plan.nativesDirectory());
        }
        if (result.stream().noneMatch(ClasspathOptions::isClasspathOption)) {
            result.add("-cp");
            result.add(placeholders.values().get("classpath"));
        }

        return result.stream().filter(argument -> !argument.isBlank()).toList();
    }
}
