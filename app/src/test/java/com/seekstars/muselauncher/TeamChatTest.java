package com.seekstars.muselauncher;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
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

    // ───────── v1.7.0：多群 + 三层上下文 ─────────

    private List<Account> threeAccounts() {
        return Arrays.asList(acc(10, "Muse 1", "muse"), acc(11, "Cue 1", "cue"), acc(12, "ChatGPT 1", "chatgpt"));
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }

    @Test
    public void migration_movesLegacyConfigAndMessagesIntoRoomOne() {
        MemoryKv kv = new MemoryKv();
        TeamChatModels.TeamConfig cfg = new TeamChatModels.TeamConfig();
        cfg.chiefAccountId = 10L;
        cfg.enableReviewerRound = true;
        cfg.members.add(new TeamChatModels.TeamMember(11L, TeamChatModels.ROLE_RESEARCH, "情报员", "只查官网", true));
        kv.putString("team_config_json", cfg.toJson().toString());
        org.json.JSONArray msgs = new org.json.JSONArray();
        msgs.put(new TeamChatModels.TeamMessage(7L, TeamChatModels.SENDER_USER, -1L, "我", "", "", "旧目标", 1000L).toJson());
        msgs.put(new TeamChatModels.TeamMessage(8L, TeamChatModels.SENDER_CHIEF, 10L, "Muse 1", "总管", "muse", "旧结论", 2000L).toJson());
        kv.putString("team_messages_json", msgs.toString());

        TeamChatStore store = new TeamChatStore(kv);
        assertEquals(1, store.listRooms().size());
        TeamChatModels.TeamRoom room = store.listRooms().get(0);
        assertEquals(1L, room.id);
        assertEquals("默认 AI 团队", room.name);
        assertEquals(1L, store.getCurrentRoomId());
        assertEquals(10L, store.getConfig().chiefAccountId);
        assertTrue(store.getConfig().enableReviewerRound);
        assertEquals("情报员", store.getConfig().members.get(0).roleLabel);
        assertEquals("只查官网", store.getConfig().members.get(0).instruction);
        assertEquals(2, store.listMessages().size());
        assertEquals("旧结论", store.listMessages().get(1).content);
        assertEquals(1000L, room.createdAtMs);

        // 新消息的 id 接在旧消息之后；旧键保留作备份；重启后不会重复迁移
        assertEquals(9L, store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "新目标").id);
        assertNotNull(kv.getString("team_messages_json", null));
        TeamChatStore reloaded = new TeamChatStore(kv);
        assertEquals(1, reloaded.listRooms().size());
        assertEquals(3, reloaded.listMessages().size());
    }

    @Test
    public void freshInstall_startsWithOneEmptyDefaultRoom() {
        TeamChatStore store = new TeamChatStore(new MemoryKv());
        assertEquals(1, store.listRooms().size());
        assertEquals("默认 AI 团队", store.listRooms().get(0).name);
        assertTrue(store.listMessages().isEmpty());
        assertEquals(TeamChatModels.CONTEXT_DELTA, store.listRooms().get(0).contextBudgetMode);
        assertEquals(TeamChatModels.THREAD_PER_ROOM, store.listRooms().get(0).threadIsolationMode);
    }

    @Test
    public void rooms_createSwitchRenameDuplicateDelete() {
        MemoryKv kv = new MemoryKv();
        TeamChatStore store = new TeamChatStore(kv);
        List<Account> accounts = threeAccounts();
        store.ensureConfigForAccounts(accounts);
        store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "一号群的消息");

        TeamChatModels.TeamRoom dev = store.createRoom("攻坚小组", TeamChatModels.TEMPLATE_DEV, "", accounts);
        assertEquals("攻坚小组", dev.name);
        assertFalse(dev.brief.isEmpty());
        assertEquals(2, store.listRooms().size());
        assertEquals(1L, store.getCurrentRoomId());

        // 消息按群隔离
        store.setCurrentRoomId(dev.id);
        assertSame(dev, store.getCurrentRoom(accounts));
        assertTrue(store.listMessages().isEmpty());
        store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "攻坚群的消息");
        store.addMessageToRoom(1L, TeamChatModels.SENDER_SYSTEM, -1L, "", "", "", "切群后仍落在一号群");
        assertEquals(1, store.listMessages().size());
        assertEquals(2, store.listMessages(1L).size());
        store.setCurrentRoomId(999L);
        assertEquals(dev.id, store.getCurrentRoomId());

        store.renameRoom(dev.id, "  研发一组  ");
        assertEquals("研发一组", store.getRoom(dev.id).name);
        store.renameRoom(dev.id, "   ");
        assertEquals("研发一组", store.getRoom(dev.id).name);

        store.updateRoomBriefAndMemory(dev.id, "只用 Kotlin", "已确认：用 Room 存储");
        store.pinMessageToMemory(dev.id, "最低支持 Android 8");
        store.setAccountThreadUrl(dev.id, 11L, "https://example.com/c/abc");
        TeamChatModels.TeamRoom copy = store.duplicateRoom(dev.id, "");
        assertEquals("研发一组 副本", copy.name);
        assertNotEquals(dev.id, copy.id);
        assertEquals("只用 Kotlin", copy.brief);
        assertEquals("已确认：用 Room 存储", copy.sharedMemory);
        assertEquals(1, copy.pinnedFacts.size());
        assertEquals(dev.config.members.size(), copy.config.members.size());
        assertTrue(copy.messages.isEmpty());
        assertTrue(copy.accountThreadUrls.isEmpty());
        // 副本的配置与原群互不影响
        copy.config.members.clear();
        assertFalse(dev.config.members.isEmpty());
        assertNull(store.duplicateRoom(999L, "x"));

        TeamChatStore reloaded = new TeamChatStore(kv);
        assertEquals(3, reloaded.listRooms().size());
        assertEquals(dev.id, reloaded.getCurrentRoomId());
        assertEquals("只用 Kotlin", reloaded.getRoom(dev.id).brief);
        assertEquals(1, reloaded.listMessages().size());

        // 删除当前群后切到剩下的第一个群
        assertFalse(store.deleteRoom(999L));
        assertTrue(store.deleteRoom(dev.id));
        assertEquals(1L, store.getCurrentRoomId());
        assertTrue(store.deleteRoom(copy.id));
        // 删除最后一个群：换成一个全新的空默认群
        assertTrue(store.deleteRoom(1L));
        assertEquals(1, store.listRooms().size());
        TeamChatModels.TeamRoom fresh = store.listRooms().get(0);
        assertEquals("默认 AI 团队", fresh.name);
        assertTrue(fresh.messages.isEmpty());
        assertEquals(fresh.id, store.getCurrentRoomId());
        assertEquals(fresh.id, new TeamChatStore(kv).getCurrentRoomId());
    }

    @Test
    public void templates_assignRolesAndDefaults() {
        List<Account> accounts = threeAccounts();
        TeamChatModels.TeamRoom dev = TeamChatModels.buildTemplateRoom(5L, TeamChatModels.TEMPLATE_DEV, null, accounts);
        assertEquals("研发攻坚群", dev.name);
        assertEquals(10L, dev.config.chiefAccountId);
        assertEquals(2, dev.config.activeSpecialists().size());
        assertTrue(dev.config.enableReviewerRound);
        assertFalse(dev.config.members.get(0).instruction.isEmpty());

        TeamChatModels.TeamRoom rw = TeamChatModels.buildTemplateRoom(
                6L, TeamChatModels.TEMPLATE_RESEARCH_WRITE, null, accounts);
        assertEquals("调研写作群", rw.name);
        assertEquals(TeamChatModels.ROLE_RESEARCH, rw.config.members.get(0).role);

        TeamChatModels.TeamRoom cmp = TeamChatModels.buildTemplateRoom(7L, TeamChatModels.TEMPLATE_COMPARE, null, accounts);
        assertEquals("多模型对比群", cmp.name);
        assertEquals(TeamChatModels.THREAD_FRESH_EACH_TASK, cmp.threadIsolationMode);
        assertTrue(cmp.usesFreshThreads());
        assertFalse(cmp.config.enforceHandoffContract);
        assertEquals("Cue1", cmp.config.members.get(0).roleLabel);
        assertEquals("ChatGPT1", cmp.config.members.get(1).roleLabel);

        TeamChatModels.TeamRoom blank = TeamChatModels.buildTemplateRoom(8L, TeamChatModels.TEMPLATE_BLANK, "我的群", accounts);
        assertEquals("我的群", blank.name);
        assertEquals("", blank.brief);
        assertTrue(blank.config.activeSpecialists().isEmpty());
        assertEquals(2, blank.config.members.size());

        // 空白群不会被自动补成默认团队；自定义群背景覆盖模板默认值
        TeamChatStore store = new TeamChatStore(new MemoryKv());
        TeamChatModels.TeamRoom b2 = store.createRoom("空群", TeamChatModels.TEMPLATE_BLANK, "", accounts);
        store.setCurrentRoomId(b2.id);
        assertTrue(store.ensureConfigForAccounts(accounts).activeSpecialists().isEmpty());
        assertEquals("自定义背景", store.createRoom("x", TeamChatModels.TEMPLATE_DEV, "自定义背景", accounts).brief);

        // 没有账号也能建群
        assertEquals(-1L, TeamChatModels.buildTemplateRoom(9L, TeamChatModels.TEMPLATE_DEV, null, null).config.chiefAccountId);
    }

    @Test
    public void room_jsonRoundTrip() throws Exception {
        TeamChatModels.TeamRoom r = TeamChatModels.buildTemplateRoom(3L, TeamChatModels.TEMPLATE_DEV, "A", threeAccounts());
        r.sharedMemory = "已确认：X";
        r.addPinnedFact("事实一");
        r.contextBudgetMode = TeamChatModels.CONTEXT_TURN_ONLY;
        r.threadIsolationMode = TeamChatModels.THREAD_FRESH_EACH_TASK;
        r.accountThreadUrls.put(11L, "https://a.example/t/1");
        r.messages.add(new TeamChatModels.TeamMessage(1L, TeamChatModels.SENDER_USER, -1L, "我", "", "", "hi", 5L));
        r.createdAtMs = 111L;
        r.updatedAtMs = 222L;

        TeamChatModels.TeamRoom back = TeamChatModels.TeamRoom.fromJson(
                new org.json.JSONObject(r.toJson().toString()));
        assertEquals(3L, back.id);
        assertEquals("A", back.name);
        assertEquals(r.brief, back.brief);
        assertEquals("已确认：X", back.sharedMemory);
        assertEquals(Arrays.asList("事实一"), back.pinnedFacts);
        assertEquals(TeamChatModels.CONTEXT_TURN_ONLY, back.contextBudgetMode);
        assertEquals(TeamChatModels.THREAD_FRESH_EACH_TASK, back.threadIsolationMode);
        assertEquals("https://a.example/t/1", back.accountThreadUrls.get(11L));
        assertEquals(r.config.members.size(), back.config.members.size());
        assertEquals("hi", back.messages.get(0).content);
        assertEquals(111L, back.createdAtMs);
        assertEquals(222L, back.updatedAtMs);
        assertNull(TeamChatModels.TeamRoom.fromJson(new org.json.JSONObject()));
    }

    @Test
    public void accountThreadUrls_arePerRoomAndPersist() {
        MemoryKv kv = new MemoryKv();
        TeamChatStore store = new TeamChatStore(kv);
        List<Account> accounts = threeAccounts();
        TeamChatModels.TeamRoom b = store.createRoom("B", TeamChatModels.TEMPLATE_BLANK, "", accounts);

        store.setAccountThreadUrl(1L, 11L, " https://chat.example/c/room1 ");
        store.setAccountThreadUrl(b.id, 11L, "https://chat.example/c/roomB");
        store.setAccountThreadUrl(b.id, 12L, "https://chat.example/c/roomB-12");
        store.setAccountThreadUrl(b.id, 10L, "javascript:alert(1)");
        assertEquals("https://chat.example/c/room1", store.getAccountThreadUrl(1L, 11L));
        assertEquals("https://chat.example/c/roomB", store.getAccountThreadUrl(b.id, 11L));
        assertEquals("", store.getAccountThreadUrl(b.id, 10L));
        assertEquals("", store.getAccountThreadUrl(1L, 12L));
        assertEquals("", store.getAccountThreadUrl(999L, 11L));

        TeamChatStore reloaded = new TeamChatStore(kv);
        assertEquals("https://chat.example/c/roomB-12", reloaded.getAccountThreadUrl(b.id, 12L));

        // 空串解绑；清空只影响本群；账号被删后绑定一并清理
        reloaded.setAccountThreadUrl(b.id, 12L, "");
        assertEquals("", reloaded.getAccountThreadUrl(b.id, 12L));
        reloaded.clearAccountThreadUrls(b.id);
        assertEquals("", reloaded.getAccountThreadUrl(b.id, 11L));
        assertEquals("https://chat.example/c/room1", reloaded.getAccountThreadUrl(1L, 11L));
        reloaded.getCurrentRoom(Arrays.asList(acc(10, "Muse 1", "muse"), acc(12, "ChatGPT 1", "chatgpt")));
        assertEquals("", reloaded.getAccountThreadUrl(1L, 11L));
    }

    @Test
    public void pinMessageToMemory_dedupesCapsAndClears() {
        MemoryKv kv = new MemoryKv();
        TeamChatStore store = new TeamChatStore(kv);
        store.pinMessageToMemory(1L, "  预算上限\n 5 万  ");
        store.pinMessageToMemory(1L, "预算上限 5 万");
        store.pinMessageToMemory(1L, "   ");
        store.pinMessageToMemory(1L, null);
        assertEquals(Arrays.asList("预算上限 5 万"), store.getRoom(1L).pinnedFacts);

        store.pinMessageToMemory(1L, repeat("长", 500));
        assertEquals(TeamChatModels.MAX_PINNED_FACT_CHARS, store.getRoom(1L).pinnedFacts.get(1).length());
        for (int i = 0; i < 20; i++) store.pinMessageToMemory(1L, "事实" + i);
        List<String> pins = new TeamChatStore(kv).getRoom(1L).pinnedFacts;
        assertEquals(TeamChatModels.MAX_PINNED_FACTS, pins.size());
        assertEquals("事实19", pins.get(pins.size() - 1));
        assertFalse(pins.contains("预算上限 5 万"));

        store.clearPinnedFacts(1L);
        assertTrue(new TeamChatStore(kv).getRoom(1L).pinnedFacts.isEmpty());
    }

    @Test
    public void updateRoomSettings_nullKeepsValueAndInvalidFallsBack() {
        TeamChatStore store = new TeamChatStore(new MemoryKv());
        store.updateRoomBriefAndMemory(1L, "背景", "记忆");
        store.updateRoomBriefAndMemory(1L, null, "新记忆");
        assertEquals("背景", store.getRoom(1L).brief);
        assertEquals("新记忆", store.getRoom(1L).sharedMemory);
        store.updateRoomBriefAndMemory(1L, repeat("背", 5000), null);
        assertEquals(TeamChatModels.MAX_BRIEF_CHARS, store.getRoom(1L).brief.length());

        store.updateRoomContextSettings(1L, TeamChatModels.CONTEXT_COMPACT, TeamChatModels.THREAD_FRESH_EACH_TASK);
        store.updateRoomContextSettings(1L, null, null);
        assertEquals(TeamChatModels.CONTEXT_COMPACT, store.getRoom(1L).contextBudgetMode);
        assertEquals(TeamChatModels.THREAD_FRESH_EACH_TASK, store.getRoom(1L).threadIsolationMode);
        store.updateRoomContextSettings(1L, "bogus", "bogus");
        assertEquals(TeamChatModels.CONTEXT_DELTA, store.getRoom(1L).contextBudgetMode);
        assertEquals(TeamChatModels.THREAD_PER_ROOM, store.getRoom(1L).threadIsolationMode);
    }

    @Test
    public void compressHistoryToMemory_condensesRoundsDeterministically() {
        MemoryKv kv = new MemoryKv();
        TeamChatStore store = new TeamChatStore(kv);
        store.updateRoomBriefAndMemory(1L, null, "已确认：面向个人用户");
        store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "定价怎么定");
        store.addMessage(TeamChatModels.SENDER_CHIEF, 10L, "Muse 1", "总管", "muse", "@调研员：查竞品定价");
        store.addMessage(TeamChatModels.SENDER_SPECIALIST, 11L, "Cue 1", "调研员", "cue", "产出：竞品均价 30 元");
        store.addMessage(TeamChatModels.SENDER_CHIEF, 10L, "Muse 1", "总管", "muse",
                "最终结论：月付 25 元\n\n[MEMORY_UPDATE]\n- 已确认：月付 25 元\n[/MEMORY_UPDATE]");
        store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "起个名字");
        store.addMessage(TeamChatModels.SENDER_SPECIALIST, 12L, "ChatGPT 1", "创意润色", "chatgpt", "建议叫「星寻」");
        store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "还没人回答的问题");

        String memory = store.compressHistoryToMemory(1L);
        assertEquals("已确认：面向个人用户\n"
                + "· 定价怎么定 → 最终结论：月付 25 元\n"
                + "· 起个名字 → 建议叫「星寻」", memory);
        // 重复压缩不会产生重复行；消息不受影响；结果已持久化
        assertEquals(memory, store.compressHistoryToMemory(1L));
        assertEquals(7, store.listMessages().size());
        assertEquals(memory, new TeamChatStore(kv).getRoom(1L).sharedMemory);
        assertEquals("", store.compressHistoryToMemory(999L));

        // 超出预算时丢弃最旧的行
        for (int i = 0; i < 40; i++) {
            store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "问题" + i);
            store.addMessage(TeamChatModels.SENDER_CHIEF, 10L, "Muse 1", "总管", "muse", "结论" + i + repeat("。", 150));
            store.compressHistoryToMemory(1L);
        }
        String full = store.getRoom(1L).sharedMemory;
        assertTrue(full.length() <= TeamChatModels.MAX_SHARED_MEMORY_CHARS);
        assertTrue(full.contains("问题39"));
        assertFalse(full.contains("面向个人用户"));
    }

    private TeamChatModels.TeamRoom roomWithHistory(String mode) {
        TeamChatModels.TeamRoom room = new TeamChatModels.TeamRoom(1L, "测试群");
        room.contextBudgetMode = mode;
        room.brief = "群规：所有结论必须给出处";
        room.sharedMemory = "已确认：目标用户是学生\n待定：是否做 iOS 版";
        room.addPinnedFact("预算上限 5 万");
        long id = 1;
        for (int i = 1; i <= 6; i++) {
            room.messages.add(new TeamChatModels.TeamMessage(id++, TeamChatModels.SENDER_USER, -1L, "我", "", "", "第" + i + "个目标", i));
            room.messages.add(new TeamChatModels.TeamMessage(id++, TeamChatModels.SENDER_CHIEF, 10L, "Muse 1", "总管", "muse", "第" + i + "轮结论", i));
        }
        return room;
    }

    @Test
    public void buildContextBlock_standardIncludesAllLayers() {
        TeamChatModels.TeamRoom room = roomWithHistory(TeamChatModels.CONTEXT_STANDARD);
        String ctx = TeamOrchestrator.buildContextBlock(room);
        assertTrue(ctx.contains("【群背景】\n群规：所有结论必须给出处"));
        assertTrue(ctx.contains("待定：是否做 iOS 版"));
        assertTrue(ctx.contains("【钉选结论】\n- 预算上限 5 万"));
        // 标准模式带最近 4 轮
        assertFalse(ctx.contains("第2个目标"));
        assertTrue(ctx.contains("用户：第3个目标\n结论：第3轮结论"));
        assertTrue(ctx.contains("第6轮结论"));
        assertTrue(ctx.length() <= 2800);
    }

    @Test
    public void buildContextBlock_compactKeepsFewerRounds() {
        TeamChatModels.TeamRoom room = roomWithHistory(TeamChatModels.CONTEXT_COMPACT);
        String ctx = TeamOrchestrator.buildContextBlock(room);
        assertTrue(ctx.contains("群规：所有结论必须给出处"));
        assertFalse(ctx.contains("第4个目标"));
        assertTrue(ctx.contains("第5个目标"));
        assertTrue(ctx.contains("第6轮结论"));
        assertTrue(ctx.length() <= 1200);
    }

    @Test
    public void buildContextBlock_respectsBudgetWithOversizedContent() {
        for (String mode : new String[]{TeamChatModels.CONTEXT_COMPACT, TeamChatModels.CONTEXT_STANDARD}) {
            TeamChatModels.TeamRoom room = new TeamChatModels.TeamRoom(1L, "大群");
            room.contextBudgetMode = mode;
            room.brief = repeat("背", 2000);
            room.sharedMemory = repeat("旧", 1900) + "最新一条记忆";
            for (int i = 0; i < 12; i++) room.addPinnedFact("钉选" + i + repeat("钉", 190));
            long id = 1;
            for (int i = 1; i <= 6; i++) {
                room.messages.add(new TeamChatModels.TeamMessage(id++, TeamChatModels.SENDER_USER, -1L, "我", "", "", "目标" + i + repeat("问", 400), i));
                room.messages.add(new TeamChatModels.TeamMessage(id++, TeamChatModels.SENDER_CHIEF, 10L, "M", "总管", "muse", "结论" + i + repeat("答", 900), i));
            }
            String ctx = TeamOrchestrator.buildContextBlock(room);
            int budget = TeamChatModels.contextBudgetChars(mode);
            assertTrue(mode + " 超出预算: " + ctx.length(), ctx.length() <= budget);
            assertTrue(ctx.length() > budget * 7 / 10);
            // 每一层都还在：群背景保留开头，群记忆板保留最新的结尾，钉选保留最新一条
            assertTrue(ctx.contains("【群背景】"));
            assertTrue(ctx.contains("最新一条记忆"));
            assertTrue(ctx.contains("钉选11"));
            assertTrue(ctx.contains("目标6"));
        }
    }

    @Test
    public void buildContextBlock_turnOnlyReturnsOnlyBrief() {
        TeamChatModels.TeamRoom room = roomWithHistory(TeamChatModels.CONTEXT_TURN_ONLY);
        assertEquals("【群背景】\n群规：所有结论必须给出处", TeamOrchestrator.buildContextBlock(room));
        room.brief = "  ";
        assertEquals("", TeamOrchestrator.buildContextBlock(room));

        assertEquals("", TeamOrchestrator.buildContextBlock(null));
        assertEquals("", TeamOrchestrator.buildContextBlock(new TeamChatModels.TeamRoom(2L, "空群")));
        assertEquals(1200, TeamChatModels.contextBudgetChars(TeamChatModels.CONTEXT_COMPACT));
        assertEquals(2800, TeamChatModels.contextBudgetChars(TeamChatModels.CONTEXT_STANDARD));
        assertEquals(0, TeamChatModels.contextBudgetChars(TeamChatModels.CONTEXT_TURN_ONLY));
    }

    @Test
    public void roomPrompts_injectContextAndSkipTheRoundInProgress() {
        TeamChatModels.TeamRoom room = roomWithHistory(TeamChatModels.CONTEXT_STANDARD);
        room.messages.add(new TeamChatModels.TeamMessage(99L, TeamChatModels.SENDER_USER, -1L, "我", "", "", "本轮目标", 9L));
        room.messages.add(new TeamChatModels.TeamMessage(100L, TeamChatModels.SENDER_CHIEF, 10L, "Muse 1", "总管", "muse", "@执行员：本轮派工", 9L));
        TeamChatModels.TeamMember exec = new TeamChatModels.TeamMember(12L, TeamChatModels.ROLE_EXECUTION, "执行员", "", true);
        Map<Long, Account> map = new HashMap<>();
        map.put(12L, acc(12, "ChatGPT 1", "chatgpt"));
        List<TeamChatModels.TeamMessage> handoffs = new ArrayList<>();
        handoffs.add(new TeamChatModels.TeamMessage(101L, TeamChatModels.SENDER_SPECIALIST, 12L, "ChatGPT 1", "执行员", "chatgpt", "产出：表格", 9L));

        String dispatch = TeamOrchestrator.buildChiefDispatchPrompt(room, "本轮目标", Arrays.asList(exec), map);
        String legacyDispatch = TeamOrchestrator.buildChiefDispatchPrompt("本轮目标", Arrays.asList(exec), map);
        assertTrue(dispatch.startsWith("===== 群聊上下文"));
        assertTrue(dispatch.endsWith(legacyDispatch));
        assertTrue(dispatch.contains("第6轮结论"));
        assertFalse(dispatch.contains("本轮派工"));
        assertFalse(legacyDispatch.contains("群聊上下文"));

        String specialist = TeamOrchestrator.buildSpecialistPrompt(room, exec, "本轮目标", "做表格", true);
        assertTrue(specialist.contains("待定：是否做 iOS 版"));
        assertTrue(specialist.contains("总管派给你的子任务：做表格"));
        assertTrue(specialist.contains("证据：..."));

        String reviewer = TeamOrchestrator.buildReviewerPrompt(room, "本轮目标", handoffs);
        assertTrue(reviewer.contains("预算上限 5 万"));
        assertTrue(reviewer.contains("[REJECT]"));
        assertTrue(reviewer.contains("@角色名"));

        String synth = TeamOrchestrator.buildChiefSynthesisPrompt(room, "本轮目标", handoffs, "[PASS] 可以");
        assertTrue(synth.contains("群规：所有结论必须给出处"));
        assertTrue(synth.contains("[MEMORY_UPDATE]"));
        assertTrue(synth.contains("[/MEMORY_UPDATE]"));
        // 旧接口不要求记忆块（旧界面不会剥离它）
        assertFalse(TeamOrchestrator.buildChiefSynthesisPrompt("本轮目标", handoffs, "").contains("MEMORY_UPDATE"));

        // turn_only：只带群背景，不带历史
        room.contextBudgetMode = TeamChatModels.CONTEXT_TURN_ONLY;
        String turnOnly = TeamOrchestrator.buildSpecialistPrompt(room, exec, "本轮目标", "做表格", false);
        assertTrue(turnOnly.startsWith("【群背景】\n群规：所有结论必须给出处\n\n你是团队中的【执行员】"));
        assertFalse(turnOnly.contains("第6轮结论"));
        assertFalse(turnOnly.contains("是否做 iOS 版"));
    }

    @Test
    public void memoryUpdate_extractAndStrip() {
        String reply = "最终方案：先做 Android。\n\n需要你拍板：是否收费。\n\n"
                + "[MEMORY_UPDATE]\n- 已确认：先做 Android\n- 待定：是否收费\n[/MEMORY_UPDATE]";
        assertEquals("- 已确认：先做 Android\n- 待定：是否收费", TeamOrchestrator.extractMemoryUpdate(reply));
        assertEquals("最终方案：先做 Android。\n\n需要你拍板：是否收费。", TeamOrchestrator.stripMemoryUpdateBlock(reply));

        // 没有记忆块：原样返回
        assertEquals("", TeamOrchestrator.extractMemoryUpdate("普通回复"));
        assertEquals("普通回复", TeamOrchestrator.stripMemoryUpdateBlock(" 普通回复 "));
        assertEquals("", TeamOrchestrator.extractMemoryUpdate(null));
        assertEquals("", TeamOrchestrator.stripMemoryUpdateBlock(null));

        // 大小写、块在中间、写「无」、漏写结束标记
        assertEquals("- 结论 A", TeamOrchestrator.extractMemoryUpdate("前文\n[memory_update]- 结论 A[/memory_update]\n后文"));
        assertEquals("前文\n\n后文", TeamOrchestrator.stripMemoryUpdateBlock("前文\n[memory_update]- 结论 A[/memory_update]\n\n\n后文"));
        assertEquals("", TeamOrchestrator.extractMemoryUpdate("正文\n[MEMORY_UPDATE]\n无\n[/MEMORY_UPDATE]"));
        assertEquals("- 没写结束标记", TeamOrchestrator.extractMemoryUpdate("正文\n[MEMORY_UPDATE]\n- 没写结束标记"));
        assertEquals("正文", TeamOrchestrator.stripMemoryUpdateBlock("正文\n[MEMORY_UPDATE]\n- 没写结束标记"));
    }

    @Test
    public void appendSharedMemory_mergesChiefUpdateIntoRoom() {
        MemoryKv kv = new MemoryKv();
        TeamChatStore store = new TeamChatStore(kv);
        store.updateRoomBriefAndMemory(1L, null, "- 已确认：先做 Android");
        String reply = "汇总……\n[MEMORY_UPDATE]\n- 已确认：先做 Android\n- 待定：是否收费\n[/MEMORY_UPDATE]";
        String merged = store.appendSharedMemory(1L, TeamOrchestrator.extractMemoryUpdate(reply));
        assertEquals("- 已确认：先做 Android\n- 待定：是否收费", merged);
        assertEquals(merged, store.appendSharedMemory(1L, ""));
        assertEquals(merged, new TeamChatStore(kv).getRoom(1L).sharedMemory);

        assertEquals("b\nc", TeamOrchestrator.mergeMemory("a\nb", "c", 3));
        assertEquals("", TeamOrchestrator.mergeMemory(null, null, 100));
    }

    @Test
    public void reviewReject_extractsTargetRoleAndBuildsRevisionPrompt() {
        TeamChatModels.TeamMember research = new TeamChatModels.TeamMember(11L, TeamChatModels.ROLE_RESEARCH, "调研员", "", true);
        TeamChatModels.TeamMember exec = new TeamChatModels.TeamMember(12L, TeamChatModels.ROLE_EXECUTION, "执行员", "", true);
        TeamChatModels.TeamMember reviewer = new TeamChatModels.TeamMember(13L, TeamChatModels.ROLE_REVIEWER, "评审员", "", true);
        List<TeamChatModels.TeamMember> specialists = Arrays.asList(research, exec, reviewer);
        Map<Long, Account> map = new HashMap<>();
        map.put(11L, acc(11, "Cue 1", "cue"));
        map.put(12L, acc(12, "ChatGPT 1", "chatgpt"));

        TeamOrchestrator.ReviewResult r = TeamOrchestrator.parseReviewResult("[REJECT] @执行员 对比表缺少竞品 C 的价格");
        assertFalse(r.passed);
        assertEquals("执行员", r.targetRoleTag);
        assertSame(exec, TeamOrchestrator.resolveReviewTarget(r, specialists, map));

        // Markdown 加粗、冒号、角色名后紧跟正文、[REJECT] 之前的 @ 不算
        assertEquals("调研员", TeamOrchestrator.parseReviewResult("@评审员 意见如下\n[reject]\n**@调研员**：来源不可靠").targetRoleTag);
        TeamOrchestrator.ReviewResult glued = TeamOrchestrator.parseReviewResult("[REJECT] @执行员补充数据");
        assertSame(exec, TeamOrchestrator.resolveReviewTarget(glued, specialists, map));
        TeamOrchestrator.ReviewResult byName = TeamOrchestrator.parseReviewResult("[REJECT] 请 @Cue1 重新核对");
        assertSame(research, TeamOrchestrator.resolveReviewTarget(byName, specialists, map));

        // 没点名、点了不存在的角色、点了评审员自己、已通过：都没有返工对象
        TeamOrchestrator.ReviewResult noTarget = TeamOrchestrator.parseReviewResult("[REJECT] 整体论证不足");
        assertEquals("", noTarget.targetRoleTag);
        assertNull(TeamOrchestrator.resolveReviewTarget(noTarget, specialists, map));
        assertNull(TeamOrchestrator.resolveReviewTarget(
                TeamOrchestrator.parseReviewResult("[REJECT] @设计师 重画"), specialists, map));
        assertNull(TeamOrchestrator.resolveReviewTarget(
                TeamOrchestrator.parseReviewResult("[REJECT] @评审员 重审"), specialists, map));
        TeamOrchestrator.ReviewResult pass = TeamOrchestrator.parseReviewResult("[PASS] @执行员 做得好，无需退回");
        assertTrue(pass.passed);
        assertEquals("", pass.targetRoleTag);
        assertNull(TeamOrchestrator.resolveReviewTarget(pass, specialists, map));
        assertEquals("", new TeamOrchestrator.ReviewResult(false, "x").targetRoleTag);

        TeamChatModels.TeamRoom room = roomWithHistory(TeamChatModels.CONTEXT_COMPACT);
        String prompt = TeamOrchestrator.buildRevisionPrompt(room, exec, "竞品分析", "输出对比表",
                "产出：A、B 两家的对比表", r.reason, true);
        assertTrue(prompt.startsWith("===== 群聊上下文"));
        assertTrue(prompt.contains("【执行员】"));
        assertTrue(prompt.contains("总体目标：竞品分析"));
        assertTrue(prompt.contains("原子任务：输出对比表"));
        assertTrue(prompt.contains("产出：A、B 两家的对比表"));
        assertTrue(prompt.contains("对比表缺少竞品 C 的价格"));
        assertTrue(prompt.contains("需要批准：无"));
        String noHandoff = TeamOrchestrator.buildRevisionPrompt(null, exec, "竞品分析", "输出对比表", "旧稿", "意见", false);
        assertFalse(noHandoff.contains("四栏交接单"));
        assertFalse(noHandoff.contains("群聊上下文"));
    }

    // ───────── v1.8：大上下文与增量同步 ─────────

    private static Map<Long, Account> mapOf(List<Account> accounts) {
        Map<Long, Account> map = new HashMap<>();
        for (Account a : accounts) map.put(a.id, a);
        return map;
    }

    /** 10 总管、11 调研员、12 执行员，外加一个空闲账号 13「Claude 1」 */
    private List<Account> fourAccounts() {
        List<Account> accounts = new ArrayList<>(threeAccounts());
        accounts.add(acc(13, "Claude 1", "claude"));
        return accounts;
    }

    private TeamChatStore storeWithTeam() {
        TeamChatStore store = new TeamChatStore(new MemoryKv());
        store.ensureConfigForAccounts(threeAccounts());
        return store;
    }

    @Test
    public void contextModes_newDefaultsBudgetsAndLegacyCompatibility() {
        assertEquals(32000, TeamChatModels.contextBudgetChars(TeamChatModels.CONTEXT_DELTA));
        assertEquals(48000, TeamChatModels.contextBudgetChars(TeamChatModels.CONTEXT_FULL));
        assertEquals(0, TeamChatModels.contextBudgetChars(TeamChatModels.CONTEXT_TURN_ONLY));
        assertEquals(32000, TeamChatModels.contextBudgetChars(null));
        for (String mode : new String[]{TeamChatModels.CONTEXT_COMPACT, TeamChatModels.CONTEXT_STANDARD,
                TeamChatModels.CONTEXT_TURN_ONLY, TeamChatModels.CONTEXT_DELTA, TeamChatModels.CONTEXT_FULL}) {
            assertEquals(mode, TeamChatModels.normalizeContextMode(mode));
        }
        assertEquals(TeamChatModels.CONTEXT_DELTA, TeamChatModels.normalizeContextMode("bogus"));
        assertEquals(TeamChatModels.CONTEXT_DELTA, TeamChatModels.normalizeContextMode(null));
        assertTrue(TeamChatModels.isLargeContextMode(TeamChatModels.CONTEXT_FULL));
        assertFalse(TeamChatModels.isLargeContextMode(TeamChatModels.CONTEXT_STANDARD));

        assertEquals(TeamChatModels.CONTEXT_DELTA, new TeamChatModels.TeamRoom(1L, "x").contextBudgetMode);
        assertEquals(TeamChatModels.CONTEXT_DELTA, TeamChatModels.buildTemplateRoom(
                2L, TeamChatModels.TEMPLATE_DEV, null, threeAccounts()).contextBudgetMode);

        // v1.7 存下来的群：没有新字段，旧模式原样保留，新字段取默认值
        TeamChatModels.TeamRoom old = roomWithHistory(TeamChatModels.CONTEXT_STANDARD);
        org.json.JSONObject json = old.toJson();
        for (String k : new String[]{"accountLastSeenMsgId", "autonomousChief", "maxAutonomousSteps",
                "allowDynamicRoleAssign", "taskBoard"}) {
            json.remove(k);
        }
        TeamChatModels.TeamRoom back = TeamChatModels.TeamRoom.fromJson(json);
        assertEquals(TeamChatModels.CONTEXT_STANDARD, back.contextBudgetMode);
        assertEquals(12, back.messages.size());
        assertTrue(back.autonomousChief);
        assertEquals(6, back.maxAutonomousSteps);
        assertTrue(back.allowDynamicRoleAssign);
        assertTrue(back.taskBoard.isEmpty());
        assertTrue(back.accountLastSeenMsgId.isEmpty());
        // 旧模式下按账号取上下文仍是摘要块
        String ctx = TeamOrchestrator.buildContextBlockForAccount(back, 11L);
        assertEquals(TeamOrchestrator.buildContextBlock(back), ctx);
        assertTrue(ctx.contains("【最近对话摘要】"));
        assertTrue(ctx.length() <= 2800);
    }

    @Test
    public void deltaContext_onlyUnseenMessagesFromOthers() {
        TeamChatStore store = storeWithTeam();
        store.updateRoomBriefAndMemory(1L, "群规：结论要有出处", "已确认：目标用户是学生");
        store.pinMessageToMemory(1L, "预算上限 5 万");
        store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "做竞品分析");
        store.addMessage(TeamChatModels.SENDER_CHIEF, 10L, "Muse 1", "总管", "muse", "总管的派工说明");
        TeamChatModels.TeamMessage own = store.addMessage(
                TeamChatModels.SENDER_SPECIALIST, 11L, "Cue 1", "调研员", "cue", "调研员自己的交接");
        store.addMessage(TeamChatModels.SENDER_SYSTEM, -1L, "系统", "", "", "系统噪音");
        store.addMessage(TeamChatModels.SENDER_ACTION, 10L, "Muse 1", "总管", "muse", "动作卡片");

        // 游标为 0：同步最近的全部对话，但不带自己的消息和系统/动作消息
        assertEquals(0L, store.getAccountLastSeenMsgId(1L, 11L));
        String first = TeamOrchestrator.buildContextBlockForAccount(store.getRoom(1L), 11L);
        assertTrue(first.startsWith("===== 群聊上下文"));
        assertTrue(first.contains("群规：结论要有出处"));
        assertTrue(first.contains("已确认：目标用户是学生"));
        assertTrue(first.contains("预算上限 5 万"));
        assertTrue(first.contains("【群对话记录】"));
        assertTrue(first.contains("做竞品分析"));
        assertTrue(first.contains("〔总管 · Muse 1〕\n总管的派工说明"));
        assertFalse(first.contains("调研员自己的交接"));
        assertFalse(first.contains("系统噪音"));
        assertFalse(first.contains("动作卡片"));

        // 推进游标后只带之后的新消息；游标只进不退
        store.markAccountSeenUpTo(1L, 11L, own.id);
        assertEquals(own.id, store.getAccountLastSeenMsgId(1L, 11L));
        store.markAccountSeenUpTo(1L, 11L, 1L);
        assertEquals(own.id, store.getAccountLastSeenMsgId(1L, 11L));
        String none = TeamOrchestrator.buildContextBlockForAccount(store.getRoom(1L), 11L);
        assertFalse(none.contains("总管的派工说明"));
        assertFalse(none.contains("【新增群消息】"));
        assertTrue(none.contains("群规：结论要有出处"));

        store.addMessage(TeamChatModels.SENDER_SPECIALIST, 12L, "ChatGPT 1", "执行员", "chatgpt", "执行员的新产出");
        store.addMessage(TeamChatModels.SENDER_SPECIALIST, 11L, "Cue 1", "调研员", "cue", "调研员第二次发言");
        String delta = TeamOrchestrator.buildContextBlockForAccount(store.getRoom(1L), 11L);
        assertTrue(delta.contains("【新增群消息】"));
        assertTrue(delta.contains("〔执行员 · ChatGPT 1〕\n执行员的新产出"));
        assertFalse(delta.contains("调研员第二次发言"));
        assertFalse(delta.contains("总管的派工说明"));
        assertFalse(delta.contains("做竞品分析"));
        // 别的账号有自己的游标
        assertTrue(TeamOrchestrator.buildContextBlockForAccount(store.getRoom(1L), 12L).contains("总管的派工说明"));

        // 游标随群持久化；重置后回到全量
        TeamChatModels.TeamRoom back = TeamChatModels.TeamRoom.fromJson(store.getRoom(1L).toJson());
        assertEquals(Long.valueOf(own.id), back.accountLastSeenMsgId.get(11L));
        store.resetAccountSeenCursors(1L);
        assertEquals(0L, store.getAccountLastSeenMsgId(1L, 11L));
        assertTrue(TeamOrchestrator.buildContextBlockForAccount(store.getRoom(1L), 11L).contains("总管的派工说明"));

        // 每次新开网页会话的群不认游标
        store.markAccountSeenUpTo(1L, 11L, store.getRoom(1L).latestMessageId());
        store.updateRoomContextSettings(1L, null, TeamChatModels.THREAD_FRESH_EACH_TASK);
        String fresh = TeamOrchestrator.buildContextBlockForAccount(store.getRoom(1L), 11L);
        assertTrue(fresh.contains("总管的派工说明"));
        assertTrue(fresh.contains("调研员自己的交接"));
    }

    @Test
    public void deltaContext_keepsFullContentUpToBudget() {
        TeamChatModels.TeamRoom room = new TeamChatModels.TeamRoom(1L, "大上下文");
        String longReply = "开头" + repeat("长", 9000) + "结尾";
        room.messages.add(new TeamChatModels.TeamMessage(1, TeamChatModels.SENDER_USER, -1L, "我", "", "", "最早的目标", 1));
        for (int i = 2; i <= 6; i++) {
            room.messages.add(new TeamChatModels.TeamMessage(i, TeamChatModels.SENDER_SPECIALIST, 12L,
                    "ChatGPT 1", "执行员", "chatgpt", "第" + i + "条" + longReply, i));
        }
        String ctx = TeamOrchestrator.buildContextBlockForAccount(room, 11L);
        assertTrue(ctx.length() <= 32000);
        assertTrue(ctx.length() > 27000);
        // 最新的消息原文完整保留，放不下的更早消息整条省略并注明
        assertTrue(ctx.contains("第6条" + longReply));
        assertTrue(ctx.contains("第4条" + longReply));
        assertFalse(ctx.contains("第3条"));
        assertFalse(ctx.contains("最早的目标"));
        assertTrue(ctx.contains("（更早的 3 条消息因长度省略）"));

        // 单条就超预算时截短保留
        room.messages.clear();
        room.messages.add(new TeamChatModels.TeamMessage(1, TeamChatModels.SENDER_SPECIALIST, 12L,
                "ChatGPT 1", "执行员", "chatgpt", "巨型" + repeat("长", 60000), 1));
        String clipped = TeamOrchestrator.buildContextBlockForAccount(room, 11L);
        assertTrue(clipped.contains("巨型"));
        assertTrue(clipped.length() <= 32000);
        assertTrue(clipped.length() > 31000);
    }

    @Test
    public void fullContext_carriesWholeConversationWithoutSummaryTruncation() {
        TeamChatModels.TeamRoom room = roomWithHistory(TeamChatModels.CONTEXT_FULL);
        String longReply = "详细交接" + repeat("字", 5000) + "收尾";
        room.messages.add(new TeamChatModels.TeamMessage(13, TeamChatModels.SENDER_SPECIALIST, 11L,
                "Cue 1", "调研员", "cue", longReply, 13));
        room.accountLastSeenMsgId.put(11L, 13L);

        // full 不看游标，也带目标账号自己的消息
        String ctx = TeamOrchestrator.buildContextBlockForAccount(room, 11L);
        assertTrue(ctx.length() > 2800);
        assertTrue(ctx.length() <= 48000);
        assertTrue(ctx.contains(longReply));
        for (int i = 1; i <= 6; i++) {
            assertTrue(ctx.contains("第" + i + "个目标"));
            assertTrue(ctx.contains("第" + i + "轮结论"));
        }
        assertTrue(ctx.contains("群规：所有结论必须给出处"));
        assertTrue(ctx.contains("预算上限 5 万"));
        // 旧接口在大上下文模式下同样带原文
        assertEquals(ctx, TeamOrchestrator.buildContextBlock(room));

        for (int i = 0; i < 20; i++) {
            room.messages.add(new TeamChatModels.TeamMessage(20 + i, TeamChatModels.SENDER_CHIEF, 10L,
                    "Muse 1", "总管", "muse", "长结论" + i + repeat("字", 4000), 20 + i));
        }
        String big = TeamOrchestrator.buildContextBlockForAccount(room, 11L);
        assertTrue(big.length() <= 48000);
        assertTrue(big.length() > 40000);
        assertTrue(big.contains("长结论19"));
        assertFalse(big.contains("第1个目标"));

        // turn_only 只有群背景
        room.contextBudgetMode = TeamChatModels.CONTEXT_TURN_ONLY;
        assertEquals("【群背景】\n群规：所有结论必须给出处", TeamOrchestrator.buildContextBlockForAccount(room, 11L));
        room.brief = "";
        assertEquals("", TeamOrchestrator.buildContextBlockForAccount(room, 11L));
        assertEquals("", TeamOrchestrator.buildContextBlockForAccount(null, 11L));
    }

    @Test
    public void seenCursors_resetWhenHistoryOrThreadGoesAway() {
        MemoryKv kv = new MemoryKv();
        TeamChatStore store = new TeamChatStore(kv);
        store.ensureConfigForAccounts(threeAccounts());
        TeamChatModels.TeamMessage m = store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "目标");
        store.markAccountSeenUpTo(1L, 11L, m.id);
        store.markAccountSeenUpTo(1L, 12L, m.id);
        store.markAccountSeenUpTo(99L, 11L, m.id);
        store.markAccountSeenUpTo(1L, -1L, m.id);
        assertEquals(0L, store.getAccountLastSeenMsgId(99L, 11L));

        // 第一次绑定会话不动游标；换会话后该账号重新全量同步
        store.setAccountThreadUrl(1L, 11L, "https://muse.ai/c/1");
        assertEquals(m.id, store.getAccountLastSeenMsgId(1L, 11L));
        store.setAccountThreadUrl(1L, 11L, "https://muse.ai/c/2");
        assertEquals(0L, store.getAccountLastSeenMsgId(1L, 11L));
        assertEquals(m.id, store.getAccountLastSeenMsgId(1L, 12L));

        // 清空消息后游标清零，且重启后新消息的 id 不会落到旧游标以下
        store.clearMessages(1L);
        assertEquals(0L, store.getAccountLastSeenMsgId(1L, 12L));
        store.markAccountSeenUpTo(1L, 12L, 50L);
        TeamChatStore reloaded = new TeamChatStore(kv);
        assertEquals(50L, reloaded.getAccountLastSeenMsgId(1L, 12L));
        TeamChatModels.TeamMessage next = reloaded.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "新目标");
        assertTrue(next.id > 50L);
        assertTrue(TeamOrchestrator.buildContextBlockForAccount(reloaded.getRoom(1L), 12L).contains("新目标"));

        // 账号被删除后游标一并清理
        reloaded.ensureConfigForAccounts(Arrays.asList(acc(10, "Muse 1", "muse"), acc(11, "Cue 1", "cue")));
        assertEquals(0L, reloaded.getAccountLastSeenMsgId(1L, 12L));
    }

    // ───────── v1.8：自主总管设置、任务板、动态任命 ─────────

    @Test
    public void autonomousSettings_defaultsClampAndPersist() {
        MemoryKv kv = new MemoryKv();
        TeamChatStore store = new TeamChatStore(kv);
        TeamChatModels.TeamRoom room = store.getRoom(1L);
        assertTrue(room.autonomousChief);
        assertEquals(6, room.maxAutonomousSteps);
        assertTrue(room.allowDynamicRoleAssign);

        store.updateAutonomousSettings(1L, false, 99, false);
        assertFalse(room.autonomousChief);
        assertEquals(12, room.maxAutonomousSteps);
        assertFalse(room.allowDynamicRoleAssign);
        store.updateAutonomousSettings(1L, true, 0, true);
        assertEquals(1, store.getRoom(1L).maxAutonomousSteps);
        store.updateAutonomousSettings(1L, false, 4, false);
        store.updateAutonomousSettings(99L, true, 4, true);

        TeamChatModels.TeamRoom back = new TeamChatStore(kv).getRoom(1L);
        assertFalse(back.autonomousChief);
        assertEquals(4, back.maxAutonomousSteps);
        assertFalse(back.allowDynamicRoleAssign);
        TeamChatModels.TeamRoom copy = store.duplicateRoom(1L, "副本");
        assertEquals(4, copy.maxAutonomousSteps);
        assertFalse(copy.autonomousChief);

        // 存坏的步数读回来也在 1..12 内
        org.json.JSONObject json = back.toJson();
        try {
            json.put("maxAutonomousSteps", 500);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        assertEquals(12, TeamChatModels.TeamRoom.fromJson(json).maxAutonomousSteps);
    }

    @Test
    public void boardItem_jsonRoundTripAndStatusNormalization() {
        TeamChatModels.BoardItem b = new TeamChatModels.BoardItem("b7", " 调研  竞品定价 ", "@调研员", "进行中", 42L);
        assertEquals("调研 竞品定价", b.title);
        assertEquals("调研员", b.ownerLabel);
        assertEquals(TeamChatModels.BOARD_RUNNING, b.status);
        TeamChatModels.BoardItem back = TeamChatModels.BoardItem.fromJson(b.toJson());
        assertEquals("b7", back.id);
        assertEquals("调研 竞品定价", back.title);
        assertEquals("调研员", back.ownerLabel);
        assertEquals(TeamChatModels.BOARD_RUNNING, back.status);
        assertEquals(42L, back.linkedMessageId);
        assertNull(TeamChatModels.BoardItem.fromJson(null));
        assertNull(TeamChatModels.BoardItem.fromJson(new org.json.JSONObject()));

        assertEquals("pending", TeamChatModels.BOARD_PENDING);
        assertEquals("running", TeamChatModels.BOARD_RUNNING);
        assertEquals("done", TeamChatModels.BOARD_DONE);
        assertEquals("blocked", TeamChatModels.BOARD_BLOCKED);
        assertEquals(TeamChatModels.BOARD_DONE, TeamChatModels.normalizeBoardStatus("已完成"));
        assertEquals(TeamChatModels.BOARD_DONE, TeamChatModels.normalizeBoardStatus("**DONE**"));
        assertEquals(TeamChatModels.BOARD_PENDING, TeamChatModels.normalizeBoardStatus("未完成"));
        assertEquals(TeamChatModels.BOARD_PENDING, TeamChatModels.normalizeBoardStatus("待办"));
        assertEquals(TeamChatModels.BOARD_BLOCKED, TeamChatModels.normalizeBoardStatus("阻塞"));
        assertEquals(TeamChatModels.BOARD_RUNNING, TeamChatModels.normalizeBoardStatus("in progress"));
        assertEquals(TeamChatModels.BOARD_PENDING, TeamChatModels.normalizeBoardStatus("???"));
        assertEquals(TeamChatModels.BOARD_PENDING, TeamChatModels.normalizeBoardStatus(null));
    }

    @Test
    public void taskBoard_upsertByTitlePersistsAndClears() {
        MemoryKv kv = new MemoryKv();
        TeamChatStore store = new TeamChatStore(kv);
        store.upsertBoardItem(1L, "调研竞品定价", TeamChatModels.BOARD_PENDING, "调研员", 0L);
        store.upsertBoardItem(1L, "输出对比表", "running", "执行员", 5L);
        store.upsertBoardItem(1L, "  ", "running", "执行员", 0L);
        store.upsertBoardItem(99L, "别的群", "running", "", 0L);
        List<TeamChatModels.BoardItem> board = store.getRoom(1L).taskBoard;
        assertEquals(2, board.size());
        assertEquals("b1", board.get(0).id);
        assertEquals("b2", board.get(1).id);

        // 标题相同即更新：空的负责人和 0 的关联消息不覆盖原值
        store.upsertBoardItem(1L, "调研竞品定价", "done", "", 9L);
        store.upsertBoardItem(1L, "输出对比表", null, "", 0L);
        assertEquals(2, board.size());
        assertEquals(TeamChatModels.BOARD_DONE, board.get(0).status);
        assertEquals("调研员", board.get(0).ownerLabel);
        assertEquals(9L, board.get(0).linkedMessageId);
        assertEquals(TeamChatModels.BOARD_RUNNING, board.get(1).status);
        assertEquals(5L, board.get(1).linkedMessageId);

        TeamChatModels.TeamRoom back = new TeamChatStore(kv).getRoom(1L);
        assertEquals(2, back.taskBoard.size());
        assertEquals("调研竞品定价", back.taskBoard.get(0).title);
        assertEquals(TeamChatModels.BOARD_DONE, back.taskBoard.get(0).status);
        assertEquals("执行员", back.taskBoard.get(1).ownerLabel);

        // 超出上限时先丢已完成的
        for (int i = 0; i < TeamChatModels.MAX_BOARD_ITEMS - 1; i++) {
            store.upsertBoardItem(1L, "任务" + i, "pending", "", 0L);
        }
        assertEquals(TeamChatModels.MAX_BOARD_ITEMS, board.size());
        assertNull(store.getRoom(1L).findBoardItem("调研竞品定价"));
        assertNotNull(store.getRoom(1L).findBoardItem("输出对比表"));

        store.clearTaskBoard(1L);
        assertTrue(store.getRoom(1L).taskBoard.isEmpty());
        assertTrue(new TeamChatStore(kv).getRoom(1L).taskBoard.isEmpty());
    }

    @Test
    public void assignOrUpdateRole_addsUpdatesAndProtectsChief() {
        MemoryKv kv = new MemoryKv();
        TeamChatStore store = new TeamChatStore(kv);
        store.ensureConfigForAccounts(threeAccounts());
        TeamChatModels.TeamConfig cfg = store.getRoom(1L).config;
        assertEquals(2, cfg.members.size());

        // 总管自己不能被改任
        assertNull(store.assignOrUpdateRole(1L, 10L, "打杂", "x"));
        assertEquals(10L, cfg.chiefAccountId);
        assertNull(cfg.findMember(10L));
        assertNull(store.assignOrUpdateRole(1L, -1L, "打杂", "x"));
        assertNull(store.assignOrUpdateRole(99L, 13L, "打杂", "x"));

        // 新账号作为专员加入
        TeamChatModels.TeamMember added = store.assignOrUpdateRole(1L, 13L, "@法务 顾问", "审查合规风险");
        assertNotNull(added);
        assertEquals("法务顾问", added.roleLabel);
        assertEquals(TeamChatModels.ROLE_CUSTOM, added.role);
        assertEquals("审查合规风险", added.instruction);
        assertTrue(added.enabled);
        assertEquals(3, cfg.activeSpecialists().size());

        // 已有成员：改角色名、启用；职责为空时保留原职责
        cfg.findMember(11L).enabled = false;
        TeamChatModels.TeamMember updated = store.assignOrUpdateRole(1L, 11L, "评审员", "");
        assertSame(cfg.findMember(11L), updated);
        assertEquals("评审员", updated.roleLabel);
        assertEquals(TeamChatModels.ROLE_REVIEWER, updated.role);
        assertTrue(updated.enabled);
        assertSame(updated, cfg.findReviewer());
        store.assignOrUpdateRole(1L, 11L, "评审员", "只看事实错误");
        assertEquals("只看事实错误", cfg.findMember(11L).instruction);
        store.assignOrUpdateRole(1L, 11L, "", "");
        assertEquals("评审员", cfg.findMember(11L).roleLabel);
        assertEquals("只看事实错误", cfg.findMember(11L).instruction);

        // 与别的成员重名时加后缀
        assertEquals("评审员-2", store.assignOrUpdateRole(1L, 13L, "评审员", "").roleLabel);
        assertEquals(3, cfg.members.size());

        TeamChatModels.TeamConfig back = new TeamChatStore(kv).getRoom(1L).config;
        assertEquals(3, back.members.size());
        assertEquals("评审员-2", back.findMember(13L).roleLabel);
        assertEquals("审查合规风险", back.findMember(13L).instruction);
    }

    // ───────── v1.8：自主总管指令协议 ─────────

    private TeamChatModels.TeamRoom teamRoom() {
        TeamChatModels.TeamRoom room = new TeamChatModels.TeamRoom(1L, "自主群");
        room.config.chiefAccountId = 10L;
        room.config.members.add(new TeamChatModels.TeamMember(11L, TeamChatModels.ROLE_RESEARCH, "调研员", "", true));
        room.config.members.add(new TeamChatModels.TeamMember(12L, TeamChatModels.ROLE_EXECUTION, "执行员", "", true));
        return room;
    }

    private TeamOrchestrator.ChiefDecision decide(String reply, TeamChatModels.TeamRoom room) {
        List<Account> accounts = fourAccounts();
        return TeamOrchestrator.parseChiefDecision(reply, room, accounts, mapOf(accounts));
    }

    @Test
    public void parseChiefDecision_callDirectives() {
        TeamOrchestrator.ChiefDecision d = decide("先分头行动。\n"
                + "[CALL @调研员] 调研 3 个竞品的定价\n"
                + "  重点看学生优惠\n"
                + "- **[CALL @执行员]**：搭好对比表模板\n"
                + "【CALL @调研员】补充各家的退款政策\n"
                + "[call @不存在的人] 做点什么", teamRoom());
        assertEquals(2, d.calls.size());
        assertEquals(11L, d.calls.get(0).account.id);
        assertEquals("调研员", d.calls.get(0).member.roleLabel);
        assertEquals("调研 3 个竞品的定价\n  重点看学生优惠\n补充各家的退款政策", d.calls.get(0).subtask);
        assertEquals(12L, d.calls.get(1).account.id);
        assertEquals("搭好对比表模板", d.calls.get(1).subtask);
        assertEquals(Arrays.asList("不存在的人"), d.unresolvedCallTags);
        assertTrue(d.hasDirectives);
        assertFalse(d.isFinal);
        assertFalse(d.needsUserInput);
        assertEquals("", d.finalAnswer);
        assertEquals("先分头行动。", d.cleanDisplayText);

        // 整条写在括号里、按账号名点名
        d = decide("[CALL @Cue1：查资料]\n[CALL @执行员 写初稿]", teamRoom());
        assertEquals(2, d.calls.size());
        assertEquals(11L, d.calls.get(0).account.id);
        assertEquals("查资料", d.calls.get(0).subtask);
        assertEquals("写初稿", d.calls.get(1).subtask);

        // 没用 [CALL] 时退而认旧写法
        d = decide("拆解如下：\n1. **@调研员**：调研定价\n2. @执行员: 输出表格", teamRoom());
        assertEquals(2, d.calls.size());
        assertEquals("调研定价", d.calls.get(0).subtask);
        assertFalse(d.isFinal);
        assertFalse(d.hasDirectives);
    }

    @Test
    public void parseChiefDecision_assignDirectives() {
        TeamChatModels.TeamRoom room = teamRoom();
        TeamOrchestrator.ChiefDecision d = decide(
                "[ASSIGN Claude 1 -> 法务顾问 | 审查合规风险，逐条给依据]\n"
                        + "**[ASSIGN Cue 1 → 事实核查｜核对数据来源]**\n"
                        + "[ASSIGN Muse 1 -> 打杂 | 不该生效]\n"
                        + "[ASSIGN 查无此人 -> 助手 | 不该生效]\n"
                        + "[ASSIGN] ChatGPT 1 -> 写手：负责成稿\n"
                        + "[CALL @法务顾问] 看看用户协议\n"
                        + "[CALL @事实核查] 核对第 2 节的数字", room);
        assertEquals(3, d.assignments.size());
        assertEquals(13L, d.assignments.get(0).account.id);
        assertEquals("法务顾问", d.assignments.get(0).roleLabel);
        assertEquals("审查合规风险，逐条给依据", d.assignments.get(0).instruction);
        assertEquals(11L, d.assignments.get(1).account.id);
        assertEquals("事实核查", d.assignments.get(1).roleLabel);
        assertEquals("核对数据来源", d.assignments.get(1).instruction);
        assertEquals(12L, d.assignments.get(2).account.id);
        assertEquals("写手", d.assignments.get(2).roleLabel);
        assertEquals("负责成稿", d.assignments.get(2).instruction);

        // 同一条回复里可以点刚任命的角色
        assertEquals(2, d.calls.size());
        assertEquals(13L, d.calls.get(0).account.id);
        assertEquals("法务顾问", d.calls.get(0).member.roleLabel);
        assertEquals(11L, d.calls.get(1).account.id);
        assertEquals("事实核查", d.calls.get(1).member.roleLabel);
        assertTrue(d.unresolvedCallTags.isEmpty());
        assertEquals("", d.cleanDisplayText);
        // 解析不改群配置，落库由 assignOrUpdateRole 负责
        assertNull(room.config.findMember(13L));
        assertEquals("调研员", room.config.findMember(11L).roleLabel);

        // 关闭动态任命后 [ASSIGN] 被忽略
        room.allowDynamicRoleAssign = false;
        d = decide("[ASSIGN Claude 1 -> 法务顾问 | 审查合规风险]\n[CALL @法务顾问] 看协议", room);
        assertTrue(d.assignments.isEmpty());
        assertTrue(d.calls.isEmpty());
        assertEquals(Arrays.asList("法务顾问"), d.unresolvedCallTags);
        assertFalse(d.isFinal);
    }

    @Test
    public void parseChiefDecision_boardDirectives() {
        TeamOrchestrator.ChiefDecision d = decide("更新一下计划。\n"
                + "[BOARD] 调研竞品定价 | running | 调研员\n"
                + "[BOARD] 输出对比表｜已完成｜@执行员\n"
                + "- [BOARD 汇总结论 | pending]\n"
                + "[BOARD] 只有标题\n"
                + "[BOARD]", teamRoom());
        assertEquals(4, d.boardUpdates.size());
        assertEquals("调研竞品定价", d.boardUpdates.get(0).title);
        assertEquals(TeamChatModels.BOARD_RUNNING, d.boardUpdates.get(0).status);
        assertEquals("调研员", d.boardUpdates.get(0).ownerLabel);
        assertEquals(TeamChatModels.BOARD_DONE, d.boardUpdates.get(1).status);
        assertEquals("执行员", d.boardUpdates.get(1).ownerLabel);
        assertEquals("汇总结论", d.boardUpdates.get(2).title);
        assertEquals("", d.boardUpdates.get(2).ownerLabel);
        assertEquals("只有标题", d.boardUpdates.get(3).title);
        assertEquals(TeamChatModels.BOARD_PENDING, d.boardUpdates.get(3).status);
        // 只更新任务板不算收尾
        assertFalse(d.isFinal);
        assertTrue(d.calls.isEmpty());
        assertEquals("更新一下计划。", d.cleanDisplayText);
    }

    @Test
    public void parseChiefDecision_askUser() {
        TeamOrchestrator.ChiefDecision d = decide("信息还不够。\n[ASK_USER] 预算上限是多少？\n目标平台是 iOS 还是安卓？\n\n等你回复。",
                teamRoom());
        assertTrue(d.needsUserInput);
        assertFalse(d.isFinal);
        assertEquals("预算上限是多少？\n目标平台是 iOS 还是安卓？", d.askUserQuestion);
        assertEquals("信息还不够。\n\n预算上限是多少？\n目标平台是 iOS 还是安卓？\n\n等你回复。", d.cleanDisplayText);

        d = decide("**【ASK USER】：** 要不要包含海外竞品？", teamRoom());
        assertTrue(d.needsUserInput);
        assertEquals("要不要包含海外竞品？", d.askUserQuestion);

        // 同时写了 [FINAL] 也先等用户
        d = decide("[ASK_USER] 选 A 还是 B？\n[FINAL] 暂定 A", teamRoom());
        assertTrue(d.needsUserInput);
        assertFalse(d.isFinal);
        assertEquals("暂定 A", d.finalAnswer);
    }

    @Test
    public void parseChiefDecision_finalBlocks() {
        String reply = "各位辛苦了。\n**[FINAL]**\n## 结论\n\n1. 选方案 A\n2. 预算 3 万\n\n"
                + "[MEMORY_UPDATE]\n- 已确认：选方案 A\n[/MEMORY_UPDATE]";
        TeamOrchestrator.ChiefDecision d = decide(reply, teamRoom());
        assertTrue(d.isFinal);
        assertFalse(d.needsUserInput);
        assertTrue(d.calls.isEmpty());
        assertEquals("## 结论\n\n1. 选方案 A\n2. 预算 3 万\n\n[MEMORY_UPDATE]\n- 已确认：选方案 A\n[/MEMORY_UPDATE]",
                d.finalAnswer);
        assertEquals("- 已确认：选方案 A", TeamOrchestrator.extractMemoryUpdate(d.finalAnswer));
        assertTrue(d.cleanDisplayText.startsWith("各位辛苦了。\n\n## 结论"));
        assertFalse(d.cleanDisplayText.contains("[FINAL]"));

        // 行内、中文括号、结束标记
        d = decide("好的。【FINAL】：答案是 42。\n[/FINAL]\n（以上）", teamRoom());
        assertTrue(d.isFinal);
        assertEquals("答案是 42。", d.finalAnswer);
        assertEquals("好的。\n\n答案是 42。\n\n（以上）", d.cleanDisplayText);

        // 标记后面没内容时取正文
        d = decide("答案是 42。\n[FINAL]", teamRoom());
        assertTrue(d.isFinal);
        assertEquals("答案是 42。", d.finalAnswer);

        // 还在派工就不算收尾
        d = decide("[CALL @调研员] 再查一下\n\n[FINAL] 初步结论", teamRoom());
        assertFalse(d.isFinal);
        assertEquals(1, d.calls.size());
        assertEquals("再查一下", d.calls.get(0).subtask);
        assertEquals("初步结论", d.finalAnswer);
    }

    @Test
    public void parseChiefDecision_multiDirectiveCombo() {
        TeamOrchestrator.ChiefDecision d = decide("这个任务需要多一个人手，我来安排。\n\n"
                + "[ASSIGN Claude 1 -> 法务顾问 | 审查合规风险]\n"
                + "[BOARD] 调研定价 | running | 调研员\n"
                + "[BOARD] 合规审查 | pending | 法务顾问\n"
                + "[CALL @调研员] 调研 3 家竞品定价\n"
                + "[CALL @法务顾问] 审查用户协议\n\n"
                + "结果出来后我再汇总。", teamRoom());
        assertEquals(1, d.assignments.size());
        assertEquals(2, d.boardUpdates.size());
        assertEquals(2, d.calls.size());
        assertEquals(11L, d.calls.get(0).account.id);
        assertEquals(13L, d.calls.get(1).account.id);
        assertEquals("审查用户协议", d.calls.get(1).subtask);
        assertEquals("", d.askUserQuestion);
        assertEquals("", d.finalAnswer);
        assertFalse(d.isFinal);
        assertFalse(d.needsUserInput);
        assertEquals("这个任务需要多一个人手，我来安排。\n\n结果出来后我再汇总。", d.cleanDisplayText);
    }

    @Test
    public void parseChiefDecision_plainTextIsDirectFinalAnswer() {
        String reply = "  1 + 1 = 2。\n\n这是个简单问题，我直接回答了。 ";
        TeamOrchestrator.ChiefDecision d = decide(reply, teamRoom());
        assertTrue(d.isFinal);
        assertFalse(d.hasDirectives);
        assertFalse(d.needsUserInput);
        assertEquals(reply.trim(), d.finalAnswer);
        assertEquals(reply.trim(), d.cleanDisplayText);
        assertTrue(d.calls.isEmpty());
        assertTrue(d.assignments.isEmpty());
        assertTrue(d.boardUpdates.isEmpty());

        // 正文里随口提到方括号不算指令
        d = decide("数组下标写作 a[0]，[FINALLY] 不是指令。", teamRoom());
        assertTrue(d.isFinal);
        assertEquals("数组下标写作 a[0]，[FINALLY] 不是指令。", d.finalAnswer);

        // 空回复既不是收尾也没有动作；room 和账号为空不崩
        d = decide("  ", teamRoom());
        assertFalse(d.isFinal);
        assertEquals("", d.finalAnswer);
        assertFalse(TeamOrchestrator.parseChiefDecision(null, null, null, null).isFinal);
        assertTrue(TeamOrchestrator.parseChiefDecision("直接回答", null, null, null).isFinal);
        assertTrue(TeamOrchestrator.parseChiefDecision("[CALL @调研员] x", null, null, null).calls.isEmpty());
    }

    @Test
    public void stripControlDirectives_removesTagsKeepsProse() {
        assertEquals("", TeamOrchestrator.stripControlDirectives(null));
        assertEquals("普通回复，没有指令。", TeamOrchestrator.stripControlDirectives("普通回复，没有指令。"));
        String text = "先说明一下思路。\n"
                + "[ASSIGN Claude 1 -> 法务顾问 | 审查合规风险]\n"
                + "[BOARD] 调研定价 | running | 调研员\n"
                + "**[CALL @调研员]** 调研定价\n"
                + "  附上来源\n\n"
                + "中间的说明。\n"
                + "[ASK_USER] 预算多少？\n\n"
                + "[FINAL] 最终结论：\n- 选 A";
        assertEquals("先说明一下思路。\n\n中间的说明。\n\n预算多少？\n\n最终结论：\n- 选 A",
                TeamOrchestrator.stripControlDirectives(text));
        String stripped = TeamOrchestrator.stripControlDirectives("好的 [CALL @调研员] 查一下\n收到后汇总。");
        assertFalse(stripped.contains("[CALL"));
        assertTrue(stripped.startsWith("好的"));
    }

    @Test
    public void buildAutonomousChiefPrompt_explainsBudgetTeamBoardAndSyntax() {
        TeamChatStore store = storeWithTeam();
        List<Account> accounts = fourAccounts();
        store.updateRoomBriefAndMemory(1L, "群规：结论要有出处", null);
        store.updateAutonomousSettings(1L, true, 5, true);
        store.upsertBoardItem(1L, "调研竞品定价", "running", "调研员", 0L);
        store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "上一轮的目标");
        store.addMessage(TeamChatModels.SENDER_CHIEF, 10L, "Muse 1", "总管", "muse", "上一轮的结论");
        TeamChatModels.TeamMessage goal = store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", "做竞品分析");
        TeamChatModels.TeamMessage chiefStep = store.addMessage(
                TeamChatModels.SENDER_CHIEF, 10L, "Muse 1", "总管", "muse", "总管第一步的派工");
        TeamChatModels.TeamMessage handoff = store.addMessage(
                TeamChatModels.SENDER_SPECIALIST, 11L, "Cue 1", "调研员", "cue", "产出：三家定价表" + repeat("。", 4000));
        List<TeamChatModels.TeamMessage> transcript = Arrays.asList(goal, chiefStep, handoff);
        TeamChatModels.TeamRoom room = store.getRoom(1L);

        String p = TeamOrchestrator.buildAutonomousChiefPrompt(room, "做竞品分析", 2, transcript, accounts, mapOf(accounts));
        assertTrue(p.startsWith("===== 群聊上下文"));
        assertTrue(p.contains("群规：结论要有出处"));
        assertTrue(p.contains("当前第 2 / 5 步"));
        assertTrue(p.contains("还剩 3 步"));
        assertTrue(p.contains("- @调研员（Cue 1）"));
        assertTrue(p.contains("- @执行员（ChatGPT 1）"));
        assertTrue(p.contains("【空闲账号】"));
        assertTrue(p.contains("- Claude 1\n"));
        assertFalse(p.contains("- Muse 1\n"));
        assertTrue(p.contains("- 调研竞品定价 | running | 调研员"));
        for (String syntax : new String[]{"[CALL @角色名]", "[ASSIGN 账号名 -> 角色名 | 职责说明]", "[BOARD]",
                "[ASK_USER]", "[FINAL]"}) {
            assertTrue(syntax, p.contains(syntax));
        }
        assertTrue(p.contains("用户目标：\n做竞品分析"));
        // 本轮专员交接原文完整带上，且不在上下文块里重复；上一轮的对话在上下文块里
        assertTrue(p.contains(handoff.content));
        assertEquals(p.indexOf(handoff.content), p.lastIndexOf(handoff.content));
        assertTrue(p.contains("上一轮的目标"));
        assertTrue(p.indexOf("上一轮的目标") < p.indexOf("【步数预算】"));
        // 总管沿用自己的网页会话：自己说过的不重复
        assertFalse(p.contains("总管第一步的派工"));
        assertFalse(p.contains("上一轮的结论"));

        // 游标推进后，已同步过的交接不再重复
        store.markAccountSeenUpTo(1L, 10L, handoff.id);
        String seen = TeamOrchestrator.buildAutonomousChiefPrompt(room, "做竞品分析", 3, transcript, accounts, null);
        assertFalse(seen.contains("产出：三家定价表"));
        assertFalse(seen.contains("上一轮的目标"));
        assertTrue(seen.contains("暂无新的专员回复"));

        // 最后一步：不再给派工指令；关闭动态任命后不列空闲账号
        store.updateAutonomousSettings(1L, true, 3, false);
        String last = TeamOrchestrator.buildAutonomousChiefPrompt(room, "做竞品分析", 3, transcript, accounts, null);
        assertTrue(last.contains("当前第 3 / 3 步"));
        assertTrue(last.contains("这是最后一步"));
        assertFalse(last.contains("[CALL @角色名]"));
        assertFalse(last.contains("[ASSIGN"));
        assertFalse(last.contains("【空闲账号】"));
        assertTrue(last.contains("[FINAL]"));

        // 每次新开会话的群：总管自己的话和全部交接都要带上
        store.updateRoomContextSettings(1L, null, TeamChatModels.THREAD_FRESH_EACH_TASK);
        String fresh = TeamOrchestrator.buildAutonomousChiefPrompt(room, "做竞品分析", 2, transcript, accounts, null);
        assertTrue(fresh.contains("总管第一步的派工"));
        assertTrue(fresh.contains("产出：三家定价表"));
        assertTrue(fresh.contains("上一轮的结论"));

        assertEquals("目标", TeamOrchestrator.buildAutonomousChiefPrompt(null, "目标", 1, null, null, null));
    }
}
