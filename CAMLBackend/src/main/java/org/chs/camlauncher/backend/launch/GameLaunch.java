package org.chs.camlauncher.backend.launch;

import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.launch.process.GameProcess;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * 一次成功启动的后端结果。认证会话和完整启动计划不通过公开访问器暴露，
 * 前端只能读取实例、Java、classpath 和进程句柄。
 */
public final class GameLaunch {
    private final String sessionId;
    private final InstalledVersion installed;
    private final LaunchPlan plan;
    private final JavaRuntime java;
    private final List<Path> classpath;
    private final GameProcess process;

    public GameLaunch(
            String sessionId,
            InstalledVersion installed,
            LaunchPlan plan,
            JavaRuntime java,
            List<Path> classpath,
            GameProcess process
    ) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.installed = Objects.requireNonNull(installed, "installed");
        this.plan = Objects.requireNonNull(plan, "plan");
        this.java = Objects.requireNonNull(java, "java");
        this.classpath = List.copyOf(classpath);
        this.process = Objects.requireNonNull(process, "process");
    }

    public String sessionId() {
        return sessionId;
    }

    public InstalledVersion installed() {
        return installed;
    }

    LaunchPlan plan() {
        return plan;
    }

    public JavaRuntime java() {
        return java;
    }

    public List<Path> classpath() {
        return classpath;
    }

    public GameProcess process() {
        return process;
    }

    @Override
    public String toString() {
        return "GameLaunch[session=" + sessionId
                + ", instance=" + installed.id()
                + ", java=" + java.majorVersion()
                + ", classpathEntries=" + classpath.size() + "]";
    }
}
