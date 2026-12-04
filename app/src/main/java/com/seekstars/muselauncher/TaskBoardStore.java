package com.seekstars.muselauncher;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.net.URI;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 跨账号主任务面板状态存储：汇总各账号发起的聊天任务（进行中 / 待审核 / 已完成）。
 * 支持首页 "/" 到具体对话 "/chat/..." 的无缝 key 迁移、去重及上限裁剪。
 */
public final class TaskBoardStore {

    public static final int MAX_TASKS = 50;
    private static final long HOME_TO_CHAT_MIGRATION_WINDOW_MS = 15_000L;

    public enum State {
        RUNNING(0),
        NEEDS_REVIEW(1),
        COMPLETED(2);

        public final int rank;

        State(int rank) {
            this.rank = rank;
        }
    }

    public static final class TaskBrief {
        public final String key;
        public final long accountId;
        public final String chatUrl;
        public final String title;
        public final String summary;
        public final State state;
        public final long startedAtMs;
        public final long updatedAtMs;
        public final long completedAtMs;
        public final boolean evicted;

        public TaskBrief(
                String key,
                long accountId,
                String chatUrl,
                String title,
                String summary,
                State state,
                long startedAtMs,
                long updatedAtMs,
                long completedAtMs,
                boolean evicted) {
            this.key = key;
            this.accountId = accountId;
            this.chatUrl = chatUrl;
            this.title = title;
            this.summary = summary;
            this.state = state;
            this.startedAtMs = startedAtMs;
            this.updatedAtMs = updatedAtMs;
            this.completedAtMs = completedAtMs;
            this.evicted = evicted;
        }

        TaskBrief copyWith(
                String newKey,
                String newChatUrl,
                String newTitle,
                String newSummary,
                State newState,
                long newStartedAtMs,
                long newUpdatedAtMs,
                long newCompletedAtMs,
                boolean newEvicted) {
            return new TaskBrief(
                    newKey,
                    accountId,
                    newChatUrl,
                    newTitle,
                    newSummary,
                    newState,
                    newStartedAtMs,
                    newUpdatedAtMs,
                    newCompletedAtMs,
                    newEvicted);
        }
    }

    public static final class Snapshot {
        public final List<TaskBrief> tasks;
        public final int runningCount;
        public final int needsReviewCount;
        public final int completedCount;

        public Snapshot(List<TaskBrief> tasks, int runningCount, int needsReviewCount, int completedCount) {
            this.tasks = Collections.unmodifiableList(tasks);
            this.runningCount = runningCount;
            this.needsReviewCount = needsReviewCount;
            this.completedCount = completedCount;
        }

        public int activeCount() {
            return runningCount + needsReviewCount;
        }

        public int totalCount() {
            return tasks.size();
        }
    }

    public static final class ParsedTaskEvent {
        public final String type;
        public final String url;
        public final String title;
        public final String summary;

        public ParsedTaskEvent(String type, String url, String title, String summary) {
            this.type = type;
            this.url = url;
            this.title = title;
            this.summary = summary;
        }
    }

    private final Object gate = new Object();
    private final Map<String, TaskBrief> tasks = new HashMap<>();

    public static String normalizeChatUrl(String url) {
        if (url == null) return "";
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return "";
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null) return "";
            String ls = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(ls) && !"https".equals(ls)) return "";
            String host = uri.getHost();
            if (host == null || host.isEmpty()) return "";
            host = host.toLowerCase(Locale.ROOT);
            while (host.endsWith(".")) {
                host = host.substring(0, host.length() - 1);
            }
            if (host.isEmpty()) return "";
            String path = uri.getRawPath();
            if (path == null || path.isEmpty()) {
                path = "/";
            } else if (path.length() > 1) {
                while (path.length() > 1 && path.endsWith("/")) {
                    path = path.substring(0, path.length() - 1);
                }
            }
            int port = uri.getPort();
            boolean defaultPort = port < 0
                    || ("http".equals(ls) && port == 80)
                    || ("https".equals(ls) && port == 443);
            String portPart = defaultPort ? "" : ":" + port;
            return ls + "://" + host + portPart + path;
        } catch (Exception ignored) {
            return "";
        }
    }

    public static String buildKey(long accountId, String chatUrl) {
        String normalized = normalizeChatUrl(chatUrl);
        if (normalized.isEmpty()) return accountId + ":/";
        return accountId + ":" + normalized;
    }

    private static boolean isRootHomeUrl(String chatUrl) {
        String normalized = normalizeChatUrl(chatUrl);
        if (normalized.isEmpty()) return true;
        try {
            URI uri = URI.create(normalized);
            String path = uri.getRawPath();
            return path == null || path.isEmpty() || "/".equals(path);
        } catch (Exception ignored) {
            return true;
        }
    }

    public static ParsedTaskEvent parseEventJson(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            Object parsed = new JSONTokener(json.trim()).nextValue();
            if (parsed instanceof String inner) {
                String trimmedInner = inner.trim();
                if (trimmedInner.isEmpty()) return null;
                parsed = new JSONTokener(trimmedInner).nextValue();
            }
            if (!(parsed instanceof JSONObject obj)) return null;
            if (!Boolean.TRUE.equals(obj.opt("__museTask"))) return null;
            String type = optStringStrict(obj, "type").trim().toLowerCase(Locale.ROOT);
            if (!"started".equals(type)
                    && !"progress".equals(type)
                    && !"review".equals(type)
                    && !"completed".equals(type)) {
                return null;
            }
            return new ParsedTaskEvent(
                    type,
                    optStringStrict(obj, "url"),
                    optStringStrict(obj, "title"),
                    optStringStrict(obj, "summary"));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String optStringStrict(JSONObject obj, String key) {
        if (obj.isNull(key)) return "";
        Object val = obj.opt(key);
        return (val instanceof String s) ? s : "";
    }

    public boolean reportEvent(
            long accountId,
            String eventType,
            String chatUrl,
            String title,
            String summary,
            long nowMs) {
        if (accountId <= 0 || eventType == null || eventType.trim().isEmpty()) return false;
        String type = eventType.trim().toLowerCase(Locale.ROOT);
        String cleanUrl = normalizeChatUrl(chatUrl);
        boolean hasMuseUrl = MuseUrlHelper.isMusePage(cleanUrl);
        String cleanTitle = truncateText(title, 48);
        String cleanSummary = truncateText(summary, 80);

        synchronized (gate) {
            switch (type) {
                case "started": {
                    if (!hasMuseUrl) return false;
                    String key = buildKey(accountId, cleanUrl);
                    TaskBrief migrated = tryFindRecentHomeTask(accountId, cleanUrl, nowMs);
                    if (migrated != null && !migrated.key.equals(key)) {
                        tasks.remove(migrated.key);
                        String resolvedTitle = !cleanTitle.isEmpty() ? cleanTitle : migrated.title;
                        tasks.put(key, migrated.copyWith(
                                key,
                                cleanUrl,
                                resolvedTitle.isEmpty() ? "新对话任务" : resolvedTitle,
                                cleanSummary.isEmpty() ? "正在生成回复…" : cleanSummary,
                                State.RUNNING,
                                migrated.startedAtMs,
                                nowMs,
                                0L,
                                false));
                        return true;
                    }

                    TaskBrief existing = tasks.get(key);
                    String finalTitle = !cleanTitle.isEmpty()
                            ? cleanTitle
                            : (existing != null && !existing.title.isEmpty() ? existing.title : "新对话任务");
                    long startedAt = existing != null && existing.state != State.COMPLETED
                            ? existing.startedAtMs
                            : nowMs;
                    tasks.put(key, new TaskBrief(
                            key,
                            accountId,
                            cleanUrl,
                            finalTitle,
                            cleanSummary.isEmpty() ? "正在生成回复…" : cleanSummary,
                            State.RUNNING,
                            startedAt,
                            nowMs,
                            0L,
                            false));
                    trimIfNeeded();
                    return true;
                }

                case "progress": {
                    if (!hasMuseUrl) return false;
                    String key = buildKey(accountId, cleanUrl);
                    TaskBrief target = findActiveTask(accountId, key);
                    if (target == null) target = tryFindRecentHomeTask(accountId, cleanUrl, nowMs);
                    if (target == null) return false;
                    if (!target.key.equals(key)) tasks.remove(target.key);
                    tasks.put(key, target.copyWith(
                            key,
                            cleanUrl,
                            target.title,
                            !cleanSummary.isEmpty() ? cleanSummary : target.summary,
                            State.RUNNING,
                            target.startedAtMs,
                            nowMs,
                            target.completedAtMs,
                            false));
                    return true;
                }

                case "review": {
                    String key = hasMuseUrl ? buildKey(accountId, cleanUrl) : "";
                    TaskBrief target = !key.isEmpty() ? findActiveTask(accountId, key) : null;
                    if (target == null && hasMuseUrl) target = tryFindRecentHomeTask(accountId, cleanUrl, nowMs);
                    if (target == null) target = findLatestActiveTask(accountId);

                    if (target == null) {
                        if (!hasMuseUrl) return false;
                        tasks.put(key, new TaskBrief(
                                key,
                                accountId,
                                cleanUrl,
                                cleanTitle.isEmpty() ? "等待审批" : cleanTitle,
                                cleanSummary.isEmpty() ? "等待审核确认" : cleanSummary,
                                State.NEEDS_REVIEW,
                                nowMs,
                                nowMs,
                                0L,
                                false));
                        trimIfNeeded();
                        return true;
                    }

                    boolean migrateKey = !key.isEmpty()
                            && !target.key.equals(key)
                            && isRootHomeUrl(target.chatUrl)
                            && !isRootHomeUrl(cleanUrl);
                    String finalKey = migrateKey ? key : target.key;
                    if (!finalKey.equals(target.key)) tasks.remove(target.key);
                    tasks.put(finalKey, target.copyWith(
                            finalKey,
                            migrateKey ? cleanUrl : target.chatUrl,
                            target.title,
                            cleanSummary.isEmpty() ? "等待审核确认" : cleanSummary,
                            State.NEEDS_REVIEW,
                            target.startedAtMs,
                            nowMs,
                            target.completedAtMs,
                            false));
                    return true;
                }

                case "completed": {
                    String key = hasMuseUrl ? buildKey(accountId, cleanUrl) : "";
                    TaskBrief target = !key.isEmpty() ? findActiveTask(accountId, key) : null;
                    if (target == null && hasMuseUrl) target = tryFindRecentHomeTask(accountId, cleanUrl, nowMs);
                    if (target == null) target = findLatestActiveTask(accountId);
                    if (target == null) return false;

                    boolean migrateKey = !key.isEmpty()
                            && !target.key.equals(key)
                            && isRootHomeUrl(target.chatUrl)
                            && !isRootHomeUrl(cleanUrl);
                    String finalKey = migrateKey ? key : target.key;
                    if (!finalKey.equals(target.key)) tasks.remove(target.key);
                    tasks.put(finalKey, target.copyWith(
                            finalKey,
                            migrateKey ? cleanUrl : target.chatUrl,
                            target.title,
                            !cleanSummary.isEmpty() ? cleanSummary : "回复已完成",
                            State.COMPLETED,
                            target.startedAtMs,
                            nowMs,
                            nowMs,
                            false));
                    trimIfNeeded();
                    return true;
                }

                default:
                    return false;
            }
        }
    }

    public boolean remove(String key) {
        if (key == null || key.isEmpty()) return false;
        synchronized (gate) {
            return tasks.remove(key) != null;
        }
    }

    public int clearAll() {
        synchronized (gate) {
            int count = tasks.size();
            tasks.clear();
            return count;
        }
    }

    public int removeByAccount(long accountId) {
        synchronized (gate) {
            int removed = 0;
            Iterator<Map.Entry<String, TaskBrief>> it = tasks.entrySet().iterator();
            while (it.hasNext()) {
                if (it.next().getValue().accountId == accountId) {
                    it.remove();
                    removed++;
                }
            }
            return removed;
        }
    }

    public void markEvicted(long accountId) {
        synchronized (gate) {
            List<TaskBrief> toUpdate = new ArrayList<>();
            for (TaskBrief entry : tasks.values()) {
                if (entry.accountId == accountId && entry.state != State.COMPLETED) {
                    toUpdate.add(entry);
                }
            }
            for (TaskBrief entry : toUpdate) {
                tasks.put(entry.key, entry.copyWith(
                        entry.key,
                        entry.chatUrl,
                        entry.title,
                        "页面已休眠回收，点击查看最新状态",
                        entry.state,
                        entry.startedAtMs,
                        entry.updatedAtMs,
                        entry.completedAtMs,
                        true));
            }
        }
    }

    public boolean hasRunningTask(long accountId) {
        synchronized (gate) {
            for (TaskBrief t : tasks.values()) {
                if (t.accountId == accountId && !t.evicted && t.state != State.COMPLETED) {
                    return true;
                }
            }
            return false;
        }
    }

    public boolean hasAnyRunningTask() {
        synchronized (gate) {
            for (TaskBrief t : tasks.values()) {
                if (!t.evicted && t.state != State.COMPLETED) {
                    return true;
                }
            }
            return false;
        }
    }

    public Snapshot snapshot() {
        synchronized (gate) {
            List<TaskBrief> ordered = new ArrayList<>(tasks.values());
            ordered.sort(Comparator
                    .comparingInt((TaskBrief t) -> sortRank(t.state))
                    .thenComparing(Comparator.comparingLong((TaskBrief t) -> t.updatedAtMs).reversed()));
            int running = 0;
            int review = 0;
            int completed = 0;
            for (TaskBrief t : ordered) {
                if (t.state == State.NEEDS_REVIEW) review++;
                else if (t.state == State.RUNNING) running++;
                else completed++;
            }
            return new Snapshot(ordered, running, review, completed);
        }
    }

    private TaskBrief findActiveTask(long accountId, String key) {
        TaskBrief found = tasks.get(key);
        return (found != null && found.accountId == accountId && found.state != State.COMPLETED) ? found : null;
    }

    private TaskBrief tryFindRecentHomeTask(long accountId, String newUrl, long nowMs) {
        if (isRootHomeUrl(newUrl)) return null;
        TaskBrief best = null;
        for (TaskBrief t : tasks.values()) {
            if (t.accountId == accountId
                    && t.state != State.COMPLETED
                    && isRootHomeUrl(t.chatUrl)
                    && nowMs - t.updatedAtMs <= HOME_TO_CHAT_MIGRATION_WINDOW_MS) {
                if (best == null || t.updatedAtMs > best.updatedAtMs) best = t;
            }
        }
        return best;
    }

    private TaskBrief findLatestActiveTask(long accountId) {
        TaskBrief best = null;
        for (TaskBrief t : tasks.values()) {
            if (t.accountId == accountId && t.state != State.COMPLETED) {
                if (best == null || t.updatedAtMs > best.updatedAtMs) best = t;
            }
        }
        return best;
    }

    private void trimIfNeeded() {
        while (tasks.size() > MAX_TASKS) {
            TaskBrief oldestCompleted = null;
            TaskBrief oldestAny = null;
            for (TaskBrief t : tasks.values()) {
                if (t.state == State.COMPLETED) {
                    if (oldestCompleted == null || t.completedAtMs < oldestCompleted.completedAtMs) {
                        oldestCompleted = t;
                    }
                }
                if (oldestAny == null || t.updatedAtMs < oldestAny.updatedAtMs) {
                    oldestAny = t;
                }
            }
            if (oldestCompleted != null) {
                tasks.remove(oldestCompleted.key);
            } else if (oldestAny != null) {
                tasks.remove(oldestAny.key);
            } else {
                break;
            }
        }
    }

    private static int sortRank(State state) {
        if (state == State.NEEDS_REVIEW) return 0;
        if (state == State.RUNNING) return 1;
        return 2;
    }

    private static String truncateText(String raw, int maxElements) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String normalized = collapseWhitespace(raw);
        if (normalized.isEmpty()) return "";
        BreakIterator it = BreakIterator.getCharacterInstance(Locale.ROOT);
        it.setText(normalized);
        int start = it.first();
        int count = 0;
        for (int end = it.next(); end != BreakIterator.DONE; start = end, end = it.next()) {
            count++;
            if (count > maxElements) {
                return normalized.substring(0, start) + "…";
            }
        }
        return normalized;
    }

    private static String collapseWhitespace(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        boolean prevSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isWhitespace(ch)) {
                if (!prevSpace && sb.length() > 0) sb.append(' ');
                prevSpace = true;
            } else {
                sb.append(ch);
                prevSpace = false;
            }
        }
        int len = sb.length();
        while (len > 0 && sb.charAt(len - 1) == ' ') len--;
        return sb.substring(0, len);
    }
}
