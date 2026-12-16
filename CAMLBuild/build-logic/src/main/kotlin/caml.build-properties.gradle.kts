import org.chs.camlauncher.gradle.GenerateBuildPropertiesTask

plugins {
    java
}

val generatedResources = layout.buildDirectory.dir("generated/build-properties")

sourceSets {
    main {
        resources.srcDir(generatedResources)
    }
}

val generateBuildProperties = tasks.register<GenerateBuildPropertiesTask>(
    "generateBuildProperties"
) {
    group = "build"
    description = "生成内置构建属性 caml.properties。"
    curseForgeApiKey.set(providers.environmentVariable("CURSEFORGE_API_KEY").orElse(""))
    microsoftClientId.set(providers.environmentVariable("CAML_MICROSOFT_CLIENT_ID").orElse(""))
    bundledKeySalt.set("caml-launcher/curseforge/2026")
    outputFile.set(generatedResources.map { it.file("caml.properties") })
}

tasks.named("processResources") {
    dependsOn(generateBuildProperties)
}
