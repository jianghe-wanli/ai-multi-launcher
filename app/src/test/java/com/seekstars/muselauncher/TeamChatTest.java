package com.seekstars.muselauncher;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * AI 团队群聊（总管派工解析、四栏交接单、人工审批检测、评审退件、持久化）单元测试。
 */
public class TeamChatTest {

    private static final class MemoryKv implements KeyValueStore {
        private final Map<String, Object> map = new HashMap<>();

        @Override public String getString(String key, String def) {
            Object v = map.get(key);
            return v instanceof String ? (String) v : def;
        }
        @Override public long getLong(String key, long def) {
            Object v = map.get(key);
            return v instanceof Long ? (Long) v : def;
        }
        @Override public boolean getBoolean(String key, boolean def) {
            Object v = map.get(key);
            return v instanceof Boolean ? (Boolean) v : def;
        }
        @Override public void putString(String key, String value) { map.put(key, value); }
        @Override public void putLong(String key, long value) { map.put(key, value); }
        @Override public void putBoolean(String key, boolean value) { map.put(key, value); }
        @Override public void putAll(Map<String, Object> entries) { map.putAll(entries); }
    }

    private Account acc(long id, String name, String siteId) {
        Account a = new Account(id, name);
        a.siteId = siteId;
        return a;
    }

    @Test
    public void parseChiefDispatches_extractsRolesAndCombinesTasks() {
        Account a1 = acc(1, "Muse 1", "muse");
        Account a2 = acc(2, "Cue 1", "cue");
        Account a3 = acc(3, "ChatGPT 1", "chatgpt");
        Map<Long, Account> map = new HashMap<>();
        map.put(1L, a1);
        map.put(2L, a2);
        map.put(3L, a3);

        List<TeamChatModels.TeamMember> specialists = Arrays.asList(
                new TeamChatModels.TeamMember(2L, TeamChatModels.ROLE_RESEARCH, "调研员", "", true),
                new TeamChatModels.TeamMember(3L, TeamChatModels.ROLE_EXECUTION, "执行员", "", true)
        );

        String chiefReply = "好的，拆解如下：\n"
                + "1. **@调研员**：调研 3 个竞品的定价策略\n"
                + "2. @执行员: 根据定价策略输出对比表格";

        List<TeamOrchestrator.DispatchTask> tasks = TeamOrchestrator.parseChiefDispatches(
                chiefReply, specialists, map, "竞品分析");
        assertEquals(2, tasks.size());
        assertEquals(2L, tasks.get(0).account.id);
        assertTrue(tasks.get(0).subtask.contains("定价策略"));
        assertEquals(3L, tasks.get(1).account.id);
        assertTrue(tasks.get(1).subtask.contains("对比表格"));
    }

    @Test
    public void parseChiefDispatches_fallsBackWhenNoMentions() {
        Account a2 = acc(2, "Cue 1", "cue");
        Account a3 = acc(3, "DeepSeek 1", "deepseek");
        Map<Long, Account> map = new HashMap<>();
        map.put(2L, a2);
        map.put(3L, a3);

        List<TeamChatModels.TeamMember> specialists = Arrays.asList(
                new TeamChatModels.TeamMember(2L, TeamChatModels.ROLE_RESEARCH, "调研员", "", true),
                new TeamChatModels.TeamMember(3L, TeamChatModels.ROLE_REVIEWER, "评审员", "", true)
        );

        List<TeamOrchestrator.DispatchTask> tasks = TeamOrchestrator.parseChiefDispatches(
                "我建议直接开始调研。", specialists, map, "整理发布清单");
        assertEquals(1, tasks.size());
        assertEquals(2L, tasks.get(0).account.id);
        assertEquals("整理发布清单", tasks.get(0).subtask);
    }

    @Test
    public void checkHandoffContract_validatesFourFieldsAndApproval() {
        String okText = "产出：已完成 3 款产品的定价对比表。\n"
                + "还不确定：企业版是否有年付折扣。\n"
                + "需要批准：无\n"
                + "证据：来自各官网定价页 2026-12 截图。";
        TeamOrchestrator.HandoffCheck c1 = TeamOrchestrator.checkHandoffContract(okText);
        assertTrue(c1.complete);
        assertFalse(c1.needsApproval());

        String approvalText = "产出：草拟了对外公告文案。\n"
                + "还不确定：发布时间窗口。\n"
                + "需要批准：是否直接发布到官方社区\n"
                + "证据：基于内部 Release Notes。";
        TeamOrchestrator.HandoffCheck c2 = TeamOrchestrator.checkHandoffContract(approvalText);
        assertTrue(c2.complete);
        assertTrue(c2.needsApproval());
        assertEquals("是否直接发布到官方社区", c2.approvalNote);
    }

    @Test
    public void parseReviewResult_detectsPassAndReject() {
        assertTrue(TeamOrchestrator.parseReviewResult("[PASS] 逻辑完整，证据充分").passed);
        assertFalse(TeamOrchestrator.parseReviewResult("[REJECT] 缺少竞品 C 的数据来源").passed);
        assertFalse(TeamOrchestrator.parseReviewResult("建议退回补充测试数据").passed);
    }

    @Test
    public void teamChatStore_autoAssignsChiefAndSpecialistsAndPersists() {
        MemoryKv kv = new MemoryKv();
        TeamChatStore store = new TeamChatStore(kv);
        List<Account> accounts = Arrays.asList(
                acc(10, "Muse 1", "muse"),
                acc(11, "Cue 1", "cue"),
                acc(12, "ChatGPT 1", "chatgpt")
        );

        TeamChatModels.TeamConfig cfg = store.ensureConfigForAccounts(accounts);
        assertEquals(10L, cfg.chiefAccountId);
        assertEquals(2, cfg.activeSpecialists().size());

        store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "帮我调研方案");
        store.addMessage(TeamChatModels.SENDER_SPECIALIST, 11L, "Cue 1", "调研员", "cue",
                "产出：完成\n还不确定：无\n需要批准：需确认预算上限\n证据：官网");

        TeamChatStore reloaded = new TeamChatStore(kv);
        assertEquals(10L, reloaded.getConfig().chiefAccountId);
        assertEquals(2, reloaded.listMessages().size());
        assertTrue(reloaded.listMessages().get(1).handoffComplete);
        assertEquals("需确认预算上限", reloaded.listMessages().get(1).approvalNote);
    }
}
