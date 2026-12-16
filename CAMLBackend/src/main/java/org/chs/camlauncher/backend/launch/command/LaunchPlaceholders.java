package org.chs.camlauncher.backend.launch.command;

import org.chs.camlauncher.backend.launch.LaunchPlan;
import org.chs.camlauncher.backend.launch.classpath.Classpath;
import org.chs.camlauncher.backend.metadata.model.Argument;
import org.chs.camlauncher.backend.metadata.rule.RuleEvaluator;
import org.chs.camlauncher.backend.version.VersionInfo;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class LaunchPlaceholders {
    public static final String LAUNCHER_NAME = "CAML";
    public static final String JAVA_LIBRARY_PATH_PREFIX = "-Djava.library.path=";
    public static final String NATIVES_DIRECTORY_PLACEHOLDER = "${natives_directory}";

    private final Map<String, String> values;
    private final RuleEvaluator ruleEvaluator;

    private LaunchPlaceholders(Map<String, String> values, RuleEvaluator ruleEvaluator) {
        this.values = values;
        this.ruleEvaluator = ruleEvaluator;
    }

    public static LaunchPlaceholders of(LaunchPlan plan, List<Path> classpath) {
        Map<String, String> values = new LinkedHashMap<>();
        String classpathValue = Classpath.of(classpath).joined();
        String assetsIndex = plan.manifest().assetIndex() != null
                ? plan.manifest().assetIndex().id()
                : plan.manifest().assets();

        values.put("auth_player_name", plan.auth().username());
        values.put("version_name", plan.manifest().id());
        values.put("game_directory", plan.gameDirectory().toString());
        values.put("assets_root", plan.assetsDirectory().toString());
        values.put("assets_index_name", assetsIndex == null ? "" : assetsIndex);
        values.put("auth_uuid", plan.auth().uuid().toString().replace("-", ""));
        values.put("auth_access_token", plan.auth().accessToken());
        values.put("auth_session", plan.auth().accessToken());
        values.put("auth_xuid", "");
        values.put("clientid", "");
        values.put("user_type", plan.auth().userType());
        values.put("user_properties", plan.auth().userProperties());
        values.put("version_type", plan.manifest().type() == null ? "release" : plan.manifest().type());
        values.put("natives_directory", plan.nativesDirectory().toString());
        values.put("classpath", classpathValue);
        values.put("launcher_name", LAUNCHER_NAME);
        values.put("launcher_version", VersionInfo.version());
        values.put("library_directory", plan.instance().librariesDirectory().toString());
        values.put("classpath_separator", java.io.File.pathSeparator);
        values.put("primary_jar", plan.instance().clientJar().toString());
        values.put("primary_jar_name", plan.instance().clientJar().getFileName().toString());
        values.put("game_assets", plan.assetsDirectory().toString());
        values.put("resolution_width", plan.options().width() == null ? "" : plan.options().width().toString());
        values.put("resolution_height", plan.options().height() == null ? "" : plan.options().height().toString());
        RuleEvaluator ruleEvaluator = new RuleEvaluator(features(plan));
        return new LaunchPlaceholders(Map.copyOf(values), ruleEvaluator);
    }

    public static Map<String, String> create(LaunchPlan plan, List<Path> classpath) {
        return of(plan, classpath).values;
    }

    public static Map<String, Boolean> features(LaunchPlan plan) {
        return Map.of(
                "has_custom_resolution",
                plan.options().width() != null && plan.options().height() != null
        );
    }

    public Map<String, String> values() {
        return values;
    }

    public String resolve(String value) {
        return PlaceholderResolver.resolve(value, values);
    }

    public List<String> resolve(List<String> values) {
        return PlaceholderResolver.resolve(values, this.values);
    }

    public List<String> resolveArguments(List<Argument> arguments) {
        List<String> result = new ArrayList<>();
        for (Argument argument : arguments) {
            for (String value : argument.resolve(ruleEvaluator)) {
                result.add(resolve(value));
            }
        }
        return List.copyOf(result);
    }

    public List<String> resolveLegacyMinecraftArguments(String minecraftArguments) {
        return PlaceholderResolver.resolve(
                Arrays.asList(minecraftArguments.split("\\s+")),
                values
        );
    }
}
