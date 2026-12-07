plugins {
    `java-library`
    // 构建期版本资源：GenerateVersionPropertiesTask 写入 caml-version.properties
    id("caml.version")
    // 发布打包：camlPackaging 扩展 + Linux/Windows/AUR/冒烟任务
    id("caml.packaging")
}

/*
 * 本模块承载三件事：
 * 1. 运行时版本号（VersionInfo / Version / BuildProperties）与更新检查（version.update）；
 * 2. 构建期版本注入（caml.version）；
 * 3. 发布打包编排（caml.packaging，实现位于 build-logic）。
 *
 * 打包参数来自 Gradle 属性，默认值由 caml.packaging 里的 convention 设定：
 *   -PcamlVersion=<x.y.z>   发布版本号，缺省 dev（打包任务会拒绝 dev）
 *   -PcamlRelease=<n>       包修订号，缺省 1
 *   -PcamlJdkHome=<path>    打包用 Zulu 25（缺省按 PATH / JAVA_HOME / 工具链自动查找）
 * 需要改变被分发项目（默认 :CAMLFront）时，在本文件里配置 camlPackaging 扩展即可。
 */

/*
 * 打包上下文通过 CamlPackagingExtension 提供；此处只在需要改变默认值时配置它。
 * 需要换被分发的项目时，例如：
 *   configure<CamlPackagingExtension> { appProjectPath.set(":CAMLFront"); appName.set("CAML") }
 */

dependencies {
    // version.update 需要 Gson 读写缓存、Log4j API 记录降级原因；
    // 二者都在运行时才需要，CAMLBackend 通过 api(project(":CAMLVersion")) 传递出去。
    implementation(libs.gson)
    implementation(libs.log4j.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}