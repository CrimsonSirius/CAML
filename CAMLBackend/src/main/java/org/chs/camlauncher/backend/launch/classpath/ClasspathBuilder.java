package org.chs.camlauncher.backend.launch.classpath;

import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.launch.LibraryClassifier;
import org.chs.camlauncher.backend.launch.LaunchPlan;
import org.chs.camlauncher.backend.metadata.model.Library;
import org.chs.camlauncher.backend.metadata.model.LibraryArtifact;
import org.chs.camlauncher.backend.metadata.rule.RuleEvaluator;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class ClasspathBuilder {
    private record ResolvedLibrary(Library library, Path artifact) {
    }

    private final RuleEvaluator ruleEvaluator;

    public ClasspathBuilder() {
        this(new RuleEvaluator());
    }

    public ClasspathBuilder(RuleEvaluator ruleEvaluator) {
        this.ruleEvaluator = Objects.requireNonNull(ruleEvaluator, "ruleEvaluator");
    }

    private static boolean usesBootstrapLauncher(String mainClass) {
        return mainClass != null
                && mainClass.startsWith("cpw.mods.bootstraplauncher.BootstrapLauncher");
    }

    private static boolean isOptiFinePatch(Library library) {
        String[] parts = library.name().split(":");
        return parts.length >= 2
                && "optifine".equals(parts[0])
                && "OptiFine".equals(parts[1]);
    }

    private static boolean hasForge(List<ResolvedLibrary> libraries) {
        for (ResolvedLibrary resolved : libraries) {
            String[] parts = resolved.library().name().split(":");
            if (parts.length >= 2
                    && "net.minecraftforge".equals(parts[0])
                    && "forge".equals(parts[1])) {
                return true;
            }
        }
        return false;
    }

    private List<ResolvedLibrary> resolveLibraries(LaunchPlan plan, Path librariesDirectory) {
        Set<String> coordinates = new LinkedHashSet<>();
        Set<Path> paths = new LinkedHashSet<>();
        List<ResolvedLibrary> resolvedLibraries = new ArrayList<>();
        for (Library library : plan.manifest().libraries()) {
            if (!ruleEvaluator.isAllowed(library.rules())
                    || !library.isClientRequired()
                    || LibraryClassifier.isNativeOnly(library)) {
                continue;
            }

            if (!coordinates.add(LibraryArtifact.coordinateKey(library.name()))) {
                continue;
            }

            String relativePath = LibraryArtifact.relativePath(library);
            if (relativePath == null || relativePath.isBlank()) {
                continue;
            }
            Path artifact = SafePaths.resolveUnder(librariesDirectory, relativePath, "library");
            if (paths.add(artifact)) {
                resolvedLibraries.add(new ResolvedLibrary(library, artifact));
            }
        }
        return resolvedLibraries;
    }

    public List<Path> build(LaunchPlan plan) {
        Objects.requireNonNull(plan, "plan");

        Path librariesDirectory = plan.instance().librariesDirectory();
        List<ResolvedLibrary> effectiveLibraries = resolveLibraries(plan, librariesDirectory);
        Set<Path> classpath = new LinkedHashSet<>();
        List<Path> deferredOptiFine = new ArrayList<>();
        boolean legacyLaunchWrapper = "net.minecraft.launchwrapper.Launch"
                .equals(plan.manifest().mainClass());
        boolean deferOptiFineForForge = legacyLaunchWrapper && hasForge(effectiveLibraries);

        for (ResolvedLibrary resolved : effectiveLibraries) {
            if (deferOptiFineForForge && isOptiFinePatch(resolved.library())) {
                deferredOptiFine.add(resolved.artifact());
            } else {
                classpath.add(resolved.artifact());
            }
        }

        if (!usesBootstrapLauncher(plan.manifest().mainClass())) {
            classpath.add(plan.instance().clientJar().toAbsolutePath().normalize());
        }
        // OptiFine 补丁 jar 自带一个 anb.class。LaunchWrapper 会先按 classpath
        // 找到它，Forge 再拿这个类去比对原版 binpatch 时就会因 Adler-32 不同而退出。
        // 仅在 Forge 组合中把补丁 jar 放到原版 jar 之后，FML 才能读到干净的输入类；
        // 独立 OptiFine 仍须让补丁 jar 位于原版 jar 之前。
        classpath.addAll(deferredOptiFine);
        return List.copyOf(classpath);
    }

    public String join(List<Path> classpath) {
        return Classpath.of(classpath).joined();
    }
}
