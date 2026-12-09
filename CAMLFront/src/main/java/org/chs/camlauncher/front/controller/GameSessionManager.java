package org.chs.camlauncher.front.controller;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 前端持有的一等多游戏会话注册表。
 *
 * <p>不同实例可以同时存在会话；同一实例默认只允许一个会话，第二次启动会被拒绝。
 * 状态更新必须携带会话标识，旧会话事件不能移除或覆盖后来的新会话。</p>
 */
public final class GameSessionManager {
    public enum State {
        STARTING,
        RUNNING
    }

    public record InstanceKey(Path gameDirectory, String instanceId) {
        public InstanceKey {
            gameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                    .toAbsolutePath()
                    .normalize();
            if (instanceId == null || instanceId.isBlank()) {
                throw new IllegalArgumentException("instanceId");
            }
        }
    }

    public record Session(String sessionId, InstanceKey instance, State state) {
        public Session {
            if (sessionId == null || sessionId.isBlank()) {
                throw new IllegalArgumentException("sessionId");
            }
            Objects.requireNonNull(instance, "instance");
            Objects.requireNonNull(state, "state");
        }
    }

    private final Map<InstanceKey, Session> sessionsByInstance = new LinkedHashMap<>();
    private final Map<String, Session> sessionsById = new LinkedHashMap<>();

    public synchronized Optional<Session> begin(String instanceId, Path gameDirectory) {
        InstanceKey key = new InstanceKey(gameDirectory, instanceId);
        if (sessionsByInstance.containsKey(key)) {
            return Optional.empty();
        }
        Session session = new Session(UUID.randomUUID().toString(), key, State.STARTING);
        sessionsByInstance.put(key, session);
        sessionsById.put(session.sessionId(), session);
        return Optional.of(session);
    }

    public synchronized boolean markRunning(String sessionId) {
        Session current = sessionsById.get(sessionId);
        if (current == null || current.state() == State.RUNNING) {
            return current != null;
        }
        Session running = new Session(current.sessionId(), current.instance(), State.RUNNING);
        sessionsById.put(sessionId, running);
        sessionsByInstance.put(running.instance(), running);
        return true;
    }

    public synchronized Optional<Session> finish(String sessionId) {
        Session current = sessionsById.remove(sessionId);
        if (current == null) {
            return Optional.empty();
        }
        sessionsByInstance.remove(current.instance(), current);
        return Optional.of(current);
    }

    public synchronized Optional<Session> active(String sessionId) {
        return Optional.ofNullable(sessionsById.get(sessionId));
    }

    public synchronized Optional<Session> current(String instanceId, Path gameDirectory) {
        return Optional.ofNullable(sessionsByInstance.get(
                new InstanceKey(gameDirectory, instanceId)));
    }

    public synchronized List<Session> activeSessions() {
        return List.copyOf(new ArrayList<>(sessionsById.values()));
    }
}
