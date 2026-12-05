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
        assertEquals(TeamChatModels.CONTEXT_STANDARD, store.listRooms().get(0).contextBudgetMode);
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
        assertEquals(TeamChatModels.CONTEXT_STANDARD, store.getRoom(1L).contextBudgetMode);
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
}
