package com.seekstars.muselauncher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class TaskBoardStoreTest {

    @Test
    public void lifecycleMigrationOrderingAndCleanupWork() {
        TaskBoardStore board = new TaskBoardStore();
        assertFalse(board.hasRunningTask(1));
        assertFalse(board.hasAnyRunningTask());

        // 1. 账号 1 从首页 "/" 发起任务，随后迁移到 "/chat/c100"
        assertTrue(board.reportEvent(1, "started", "https://muse.ai/", "帮我分析一下财报", "", 1_000L));
        assertTrue(board.hasRunningTask(1));
        assertTrue(board.hasAnyRunningTask());
        assertTrue(board.reportEvent(1, "progress", "https://muse.ai/chat/c100?ref=1#top", "", "正在检索…", 2_500L));

        TaskBoardStore.Snapshot snap = board.snapshot();
        assertEquals(1, snap.totalCount());
        assertEquals("1:https://muse.ai/chat/c100", snap.tasks.get(0).key);
        assertEquals("帮我分析一下财报", snap.tasks.get(0).title);
        assertEquals(TaskBoardStore.State.RUNNING, snap.tasks.get(0).state);

        // 2. 账号 2 触发审核（NEEDS_REVIEW 排最前）
        assertTrue(board.reportEvent(2, "started", "https://muse.ai/chat/c200", "跑一下构建脚本", "", 3_000L));
        assertTrue(board.reportEvent(2, "review", "https://muse.ai/chat/c200", "", "等待审核确认", 3_500L));

        // 3. 账号 1 完成（COMPLETED 排最后）
        assertTrue(board.reportEvent(1, "completed", "https://muse.ai/chat/c100", "", "已完成财务摘要", 4_000L));
        assertFalse(board.hasRunningTask(1));
        assertTrue(board.hasRunningTask(2));
        assertTrue(board.hasAnyRunningTask());

        snap = board.snapshot();
        assertEquals(2, snap.totalCount());
        assertEquals(0, snap.runningCount);
        assertEquals(1, snap.needsReviewCount);
        assertEquals(1, snap.completedCount);
        assertEquals(2, snap.tasks.get(0).accountId);
        assertEquals(TaskBoardStore.State.NEEDS_REVIEW, snap.tasks.get(0).state);
        assertEquals(1, snap.tasks.get(1).accountId);
        assertEquals(TaskBoardStore.State.COMPLETED, snap.tasks.get(1).state);

        // 4. markEvicted 使 hasRunningTask 返回 false（避免一直标为未休眠）
        board.markEvicted(2);
        assertFalse(board.hasRunningTask(2));
        assertFalse(board.hasAnyRunningTask());
        assertTrue(board.snapshot().tasks.get(0).evicted);

        // 5. 单独移除与全部清除
        assertTrue(board.remove(snap.tasks.get(1).key));
        assertEquals(1, board.snapshot().totalCount());
        assertEquals(1, board.clearAll());
        assertEquals(0, board.snapshot().totalCount());

        // 6. 按账号清理 + MAX_TASKS 上限裁剪
        for (int i = 0; i < TaskBoardStore.MAX_TASKS + 6; i++) {
            board.reportEvent(10 + (i % 3), "started", "https://muse.ai/chat/t" + i, "任务 " + i, "", 10_000L + i);
            board.reportEvent(10 + (i % 3), "completed", "https://muse.ai/chat/t" + i, "", "完成", 10_500L + i);
        }
        assertEquals(TaskBoardStore.MAX_TASKS, board.snapshot().totalCount());
        assertTrue(board.removeByAccount(10) > 0);
        for (TaskBoardStore.TaskBrief t : board.snapshot().tasks) {
            assertTrue(t.accountId != 10);
        }
    }

    @Test
    public void parseEventJson_validatesEnvelopeAndDoubleEncodedAndNullsSafely() {
        assertNull(TaskBoardStore.parseEventJson(null));
        assertNull(TaskBoardStore.parseEventJson("not json"));
        assertNull(TaskBoardStore.parseEventJson("{\"type\":\"started\"}"));
        assertNull(TaskBoardStore.parseEventJson("{\"__museTask\":true,\"type\":\"unknown\"}"));

        TaskBoardStore.ParsedTaskEvent direct = TaskBoardStore.parseEventJson(
                "{\"__museTask\":true,\"type\":\"review\",\"url\":\"https://muse.ai/chat/abc\",\"title\":null,\"summary\":\"需要点击始终允许\"}");
        assertNotNull(direct);
        assertEquals("review", direct.type);
        assertEquals("https://muse.ai/chat/abc", direct.url);
        assertEquals("", direct.title);
        assertEquals("需要点击始终允许", direct.summary);

        TaskBoardStore.ParsedTaskEvent nested = TaskBoardStore.parseEventJson(
                "\"{\\\"__museTask\\\":true,\\\"type\\\":\\\"started\\\",\\\"url\\\":\\\"https://muse.ai/\\\",\\\"title\\\":\\\"你好\\\"}\"");
        assertNotNull(nested);
        assertEquals("started", nested.type);
        assertEquals("https://muse.ai/", nested.url);
        assertEquals("你好", nested.title);
        assertEquals("", nested.summary);
    }

    @Test
    public void taskProbeHelper_generatesSafeIdempotentScriptWithoutWorkerOrReflow() {
        String start = TaskProbeHelper.buildSyncScript(true);
        String stop = TaskProbeHelper.buildSyncScript(false);

        assertTrue(start.contains("window.__museTaskProbe"));
        assertTrue(start.contains("window.__museTaskProbe.start()"));
        assertTrue(start.contains("getReader"));
        assertTrue(start.contains("STREAM_STALE_MS"));
        assertTrue(start.contains("更多允许选项"));
        assertFalse(start.contains("resp.clone"));
        assertFalse(start.contains("measureDomTextLen"));
        assertFalse(start.contains("new Worker"));
        assertFalse(start.contains("innerText"));

        assertTrue(stop.contains("window.__museTaskProbe.stop()"));
        assertFalse(stop.contains("window.__museTaskProbe.start()"));
    }

    @Test
    public void accountsStore_taskBoardToggle_defaultsFalseAndPersists() {
        Map<String, Object> backing = new HashMap<>();
        KeyValueStore kv = new KeyValueStore() {
            @Override public String getString(String k, String d) { Object v = backing.get(k); return v instanceof String ? (String) v : d; }
            @Override public long getLong(String k, long d) { Object v = backing.get(k); return v instanceof Long ? (Long) v : d; }
            @Override public boolean getBoolean(String k, boolean d) { Object v = backing.get(k); return v instanceof Boolean ? (Boolean) v : d; }
            @Override public void putAll(Map<String, Object> vals) { backing.putAll(vals); }
            @Override public void putString(String k, String v) { backing.put(k, v); }
            @Override public void putLong(String k, long v) { backing.put(k, v); }
            @Override public void putBoolean(String k, boolean v) { backing.put(k, v); }
        };

        AccountsStore s1 = new AccountsStore(kv);
        assertFalse(s1.isTaskBoardEnabled());
        s1.setTaskBoardEnabled(true);
        assertTrue(s1.isTaskBoardEnabled());

        AccountsStore s2 = new AccountsStore(kv);
        assertTrue(s2.isTaskBoardEnabled());
        s2.setTaskBoardEnabled(false);
        assertFalse(s2.isTaskBoardEnabled());
    }
}
