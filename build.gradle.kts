import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.gradle.jvm.toolchain.JavaLanguageVersion

plugins {
    base
}

allprojects {
    group = "org.chs.camlauncher"
    version = "1.0-SNAPSHOT"

    repositories {
        // 阿里云镜像（推荐，速度极快）
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        // 保留原有的官方源作为备用
        mavenCentral()
        google()
    }
}

subprojects {
    pluginManager.withPlugin("java") {
        apply(plugin = "jacoco")
        extensions.configure<JavaPluginExtension> {
            toolchain {
                languageVersion = JavaLanguageVersion.of(25)
            }
        }

        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
            options.release.set(25)
        }

        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            finalizedBy("jacocoTestReport")
        }

        tasks.withType<JacocoReport>().configureEach {
            dependsOn(tasks.named("test"))
            reports {
                xml.required.set(true)
                html.required.set(true)
            }
        }
    }
}

// 打包任务定义在 CAMLVersion；根项目提供同名别名，保持 README 与 CI 命令不变。
listOf(
    "cleanLinuxPackages",
    "cleanWindowsPackages",
    "generateWindowsIcon",
    "packageLinuxAppImage",
    "packageLinuxArchive",
    "packageLinux",
    "packageWindowsAppImage",
    "packageWindowsPortable",
    "packageWindowsExe",
    "packageWindows",
    "collectPackages",
    "printPackagingJdk",
    "smokeTestPackagedApp"
).forEach { name ->
    tasks.register(name) {
        group = "caml"
        description = "别名：:CAMLVersion:$name"
        dependsOn(":CAMLVersion:$name")
    }
}
