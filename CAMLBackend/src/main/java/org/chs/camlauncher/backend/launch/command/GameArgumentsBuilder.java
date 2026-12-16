package org.chs.camlauncher.backend.launch.command;

import org.chs.camlauncher.backend.launch.LaunchPlan;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class GameArgumentsBuilder {
    public List<String> build(LaunchPlan plan, List<Path> classpath) {
        LaunchPlaceholders placeholders = LaunchPlaceholders.of(plan, classpath);
        List<String> result = new ArrayList<>();

        if (!plan.manifest().arguments().game().isEmpty()) {
            result.addAll(placeholders.resolveArguments(plan.manifest().arguments().game()));
        } else if (plan.manifest().minecraftArguments() != null) {
            result.addAll(placeholders.resolveLegacyMinecraftArguments(
                    plan.manifest().minecraftArguments()));
        }

        result.addAll(plan.options().gameArguments());
        if (plan.options().fullscreen()) {
            result.add("--fullscreen");
        }

        return List.copyOf(result);
    }
}
