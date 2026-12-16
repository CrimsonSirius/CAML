package org.chs.camlauncher.backend.auth.yggdrasil;

import org.chs.camlauncher.backend.auth.UuidCodec;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 合并已知角色与服务器返回的角色列表。
 *
 * <p>refresh 响应经常省略 {@code availableProfiles}，直接采用响应会收缩多角色账号的
 * 可切换列表。这里保留已知角色，再用响应中的同 id 角色覆盖姓名等最新信息。</p>
 */
final class YggdrasilProfiles {
    private YggdrasilProfiles() {
    }

    static List<YggdrasilProfile> merge(List<YggdrasilProfile> known,
                                        List<YggdrasilProfile> incoming,
                                        YggdrasilProfile selected) {
        Map<String, YggdrasilProfile> merged = new LinkedHashMap<>();
        addAll(merged, known);
        addAll(merged, incoming);
        if (selected != null) {
            put(merged, selected);
        }
        return List.copyOf(merged.values());
    }

    private static void addAll(Map<String, YggdrasilProfile> target,
                               List<YggdrasilProfile> profiles) {
        if (profiles == null) {
            return;
        }
        for (YggdrasilProfile profile : profiles) {
            if (profile != null) {
                put(target, profile);
            }
        }
    }

    private static void put(Map<String, YggdrasilProfile> target, YggdrasilProfile profile) {
        String key = UuidCodec.canonical(profile.id());
        if (key.isEmpty()) {
            key = profile.id();
        }
        target.put(key, profile);
    }
}
