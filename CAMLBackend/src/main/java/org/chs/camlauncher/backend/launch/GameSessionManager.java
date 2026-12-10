package org.chs.camlauncher.backend.launch;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 后端权威游戏会话注册表。
 *
 * <p>不同实例可以并行，同一实例最多存在一个活动会话。会话只能由正式启动操作认领一次；
 * 所有状态变更都校验会话标识，终态保留为只读投影，旧事件不能影响后来的会话。</p>
 */
public final class GameSessionManager {
    public enum State {
        STARTING,
        LAUNCHING,
        RUNNING,
        FAILED,
        CANCELLED,
        EXITED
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

        public boolean active() {
            return state == State.STARTING || state == State.LAUNCHING || state == State.RUNNING;
        }
    }

    private final Map<InstanceKey, Session> activeByInstance = new LinkedHashMap<>();
    private final Map<InstanceKey, Session> latestByInstance = new LinkedHashMap<>();
    private final Map<String, Session> sessionsById = new LinkedHashMap<>();

    public synchronized Optional<Session> begin(String instanceId, Path gameDirectory) {
        InstanceKey key = new InstanceKey(gameDirectory, instanceId);
        if (activeByInstance.containsKey(key)) {
            return Optional.empty();
        }
        String sessionId = UUID.randomUUID().toString();
        while (sessionsById.containsKey(sessionId)) {
            sessionId = UUID.randomUUID().toString();
        }
        return Optional.of(register(new Session(sessionId, key, State.STARTING)));
    }

    synchronized Optional<Session> claim(String sessionId, String instanceId, Path gameDirectory) {
        InstanceKey key = new InstanceKey(gameDirectory, instanceId);
        Session current = sessionsById.get(sessionId);
        if (current == null) {
            if (activeByInstance.containsKey(key)) {
                return Optional.empty();
            }
            current = register(new Session(sessionId, key, State.STARTING));
        }
        if (current.state() != State.STARTING || !current.instance().equals(key)) {
            return Optional.empty();
        }
        return Optional.of(transition(current, State.LAUNCHING));
    }

    synchronized boolean markRunning(String sessionId) {
        Session current = sessionsById.get(sessionId);
        if (current == null) {
            return false;
        }
        if (current.state() == State.RUNNING) {
            return true;
        }
        if (current.state() != State.LAUNCHING) {
            return false;
        }
        transition(current, State.RUNNING);
        return true;
    }

    synchronized Optional<Session> exit(String sessionId) {
        Session current = sessionsById.get(sessionId);
        if (current == null) {
            return Optional.empty();
        }
        if (current.state() == State.EXITED) {
            return Optional.of(current);
        }
        if (current.state() != State.LAUNCHING && current.state() != State.RUNNING) {
            return Optional.empty();
        }
        return Optional.of(transition(current, State.EXITED));
    }

    synchronized Optional<Session> failLaunch(String sessionId) {
        Session current = sessionsById.get(sessionId);
        if (current == null) {
            return Optional.empty();
        }
        if (current.state() == State.FAILED) {
            return Optional.of(current);
        }
        if (current.state() != State.LAUNCHING) {
            return Optional.empty();
        }
        return Optional.of(transition(current, State.FAILED));
    }

    public synchronized Optional<Session> fail(String sessionId) {
        Session current = sessionsById.get(sessionId);
        if (current == null) {
            return Optional.empty();
        }
        if (current.state() == State.FAILED) {
            return Optional.of(current);
        }
        if (current.state() != State.STARTING) {
            return Optional.empty();
        }
        return Optional.of(transition(current, State.FAILED));
    }

    public synchronized Optional<Session> cancel(String sessionId) {
        Session current = sessionsById.get(sessionId);
        if (current == null
                || current.state() != State.STARTING && current.state() != State.LAUNCHING) {
            return Optional.empty();
        }
        return Optional.of(transition(current, State.CANCELLED));
    }

    public synchronized Optional<Session> active(String sessionId) {
        return Optional.ofNullable(sessionsById.get(sessionId)).filter(Session::active);
    }

    public synchronized Optional<Session> session(String sessionId) {
        return Optional.ofNullable(sessionsById.get(sessionId));
    }

    public synchronized Optional<Session> current(String instanceId, Path gameDirectory) {
        return Optional.ofNullable(activeByInstance.get(
                new InstanceKey(gameDirectory, instanceId)));
    }

    public synchronized Optional<Session> latest(String instanceId, Path gameDirectory) {
        return Optional.ofNullable(latestByInstance.get(
                new InstanceKey(gameDirectory, instanceId)));
    }

    public synchronized List<Session> activeSessions() {
        List<Session> active = new ArrayList<>();
        for (Session session : sessionsById.values()) {
            if (session.active()) {
                active.add(session);
            }
        }
        return List.copyOf(active);
    }

    private Session register(Session session) {
        Session previous = latestByInstance.put(session.instance(), session);
        if (previous != null && !previous.active()) {
            sessionsById.remove(previous.sessionId());
        }
        sessionsById.put(session.sessionId(), session);
        activeByInstance.put(session.instance(), session);
        return session;
    }

    private Session transition(Session current, State state) {
        Session updated = new Session(current.sessionId(), current.instance(), state);
        sessionsById.put(updated.sessionId(), updated);
        latestByInstance.put(updated.instance(), updated);
        if (updated.active()) {
            activeByInstance.put(updated.instance(), updated);
        } else {
            activeByInstance.remove(updated.instance(), current);
        }
        return updated;
    }
}
