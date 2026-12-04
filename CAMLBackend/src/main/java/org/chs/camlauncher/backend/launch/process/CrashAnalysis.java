package org.chs.camlauncher.backend.launch.process;

import java.util.List;

/**
 * 游戏退出时的崩溃分析结果。
 */
public record CrashAnalysis(List<CrashFinding> findings) {
    public static final CrashAnalysis NONE = new CrashAnalysis(List.of());

    public CrashAnalysis {
        findings = findings == null ? List.of() : List.copyOf(findings);
    }

    public boolean hasFindings() {
        return !findings.isEmpty();
    }

    public boolean contains(String code) {
        return findings.stream().anyMatch(finding -> finding.code().equals(code));
    }
}
