import org.chs.camlauncher.gradle.GenerateVersionPropertiesTask

plugins {
    java
}

val generatedResources = layout.buildDirectory.dir("generated/version-resources")

sourceSets {
    main {
        resources.srcDir(generatedResources)
    }
}

val generateVersionProperties = tasks.register<GenerateVersionPropertiesTask>(
    "generateVersionProperties"
) {
    group = "build"
    description = "生成内置版本资源 caml-version.properties。"
    version.set(providers.gradleProperty("camlVersion"))
    outputFile.set(generatedResources.map { it.file("caml-version.properties") })
}

tasks.named("processResources") {
    dependsOn(generateVersionProperties)
}
