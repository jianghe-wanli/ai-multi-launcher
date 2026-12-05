package com.seekstars.muselauncher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class BackupManagerTest {

    private static Account account(long id, String name, String url) {
        Account a = new Account(id, name);
        a.url = url;
        a.siteId = SitePreset.inferSiteId("", url);
        return a;
    }

    private static TeamChatModels.TeamRoom room(long id, String name) {
        TeamChatModels.TeamRoom r = new TeamChatModels.TeamRoom(id, name);
        r.brief = "只用中文回答";
        r.sharedMemory = "结论 A";
        r.addPinnedFact("钉选一");
        r.addPinnedFact("钉选二");
        r.contextBudgetMode = TeamChatModels.CONTEXT_FULL;
        r.threadIsolationMode = TeamChatModels.THREAD_FRESH_EACH_TASK;
        r.autonomousChief = false;
        r.maxAutonomousSteps = 9;
        r.allowDynamicRoleAssign = false;
        r.config.chiefAccountId = 1L;
        r.config.enableReviewerRound = true;
        r.config.enforceHandoffContract = false;
        r.config.members.add(new TeamChatModels.TeamMember(
                1L, TeamChatModels.ROLE_CHIEF, "总管", "", true));
        r.config.members.add(new TeamChatModels.TeamMember(
                2L, TeamChatModels.ROLE_REVIEWER, "审稿", "挑错", false));
        return r;
    }

    @Test
    public void roundTripKeepsAccountsAndRooms() {
        Account a1 = account(1, "主号", "https://chatgpt.com/");
        a1.avatar = "主";
        a1.proxy = "socks5://10.0.0.2:1080";
        a1.tags = new ArrayList<>(Arrays.asList("工作", "gpt"));
        Account a2 = account(2, "备用", "https://claude.ai/");
        a2.nodeMode = Account.NODE_MODE_MANUAL;
        a2.nodeName = "香港 01";

        BackupManager.BackupPayload p = BackupManager.importJson(
                BackupManager.exportJson(Arrays.asList(a1, a2), Collections.singletonList(room(7, "写作群"))));

        assertTrue(p.isValid());
        assertNull(p.error);
        assertEquals(2, p.accounts.size());
        Account r1 = p.accounts.get(0);
        assertEquals(1L, r1.id);
        assertEquals("主号", r1.name);
        assertEquals("https://chatgpt.com/", r1.url);
        assertEquals(a1.siteId, r1.siteId);
        assertEquals("主", r1.avatar);
        assertEquals("socks5://10.0.0.2:1080", r1.proxy);
        assertEquals(Arrays.asList("工作", "gpt"), r1.tags);
        Account r2 = p.accounts.get(1);
        assertEquals(Account.NODE_MODE_MANUAL, r2.nodeMode);
        assertEquals("香港 01", r2.nodeName);

        assertEquals(1, p.rooms.size());
        TeamChatModels.TeamRoom r = p.rooms.get(0);
        assertEquals(7L, r.id);
        assertEquals("写作群", r.name);
        assertEquals("只用中文回答", r.brief);
        assertEquals("结论 A", r.sharedMemory);
        assertEquals(Arrays.asList("钉选一", "钉选二"), r.pinnedFacts);
        assertEquals(TeamChatModels.CONTEXT_FULL, r.contextBudgetMode);
        assertEquals(TeamChatModels.THREAD_FRESH_EACH_TASK, r.threadIsolationMode);
        assertFalse(r.autonomousChief);
        assertEquals(9, r.maxAutonomousSteps);
        assertFalse(r.allowDynamicRoleAssign);
        assertEquals(1L, r.config.chiefAccountId);
        assertTrue(r.config.enableReviewerRound);
        assertFalse(r.config.enforceHandoffContract);
        assertEquals(2, r.config.members.size());
        TeamChatModels.TeamMember m = r.config.findMember(2L);
        assertEquals(TeamChatModels.ROLE_REVIEWER, m.role);
        assertEquals("审稿", m.roleLabel);
        assertEquals("挑错", m.instruction);
        assertFalse(m.enabled);
    }

    @Test
    public void sanitizeProxyStripsCredentials() {
        assertEquals("socks5://1.2.3.4:1080", BackupManager.sanitizeProxy("socks5://user:pa55@1.2.3.4:1080"));
        assertEquals("http://proxy.example.com:8080/",
                BackupManager.sanitizeProxy("http://user:p@ss@proxy.example.com:8080/"));
        assertEquals("1.2.3.4:8080", BackupManager.sanitizeProxy("user:pass@1.2.3.4:8080"));
        assertEquals("https://h:1", BackupManager.sanitizeProxy(" https://tokenonly@h:1 "));
        assertEquals("http://1.2.3.4:8080", BackupManager.sanitizeProxy("http://1.2.3.4:8080"));
        assertEquals("http://h/path?x=a@b", BackupManager.sanitizeProxy("http://h/path?x=a@b"));
        assertEquals("", BackupManager.sanitizeProxy(""));
        assertEquals("", BackupManager.sanitizeProxy(null));
    }

    @Test
    public void exportNeverContainsSecrets() throws Exception {
        Account a = account(1, "主号", "https://chatgpt.com/");
        a.proxy = "socks5://alice:s3cretPw@10.0.0.2:1080";
        a.shortcutToken = "tok-SHORTCUT";
        a.hasImage = true;
        TeamChatModels.TeamRoom r = room(3, "群");
        r.accountThreadUrls.put(1L, "https://chatgpt.com/c/private-thread");
        r.accountLastSeenMsgId.put(1L, 5L);
        r.messages.add(new TeamChatModels.TeamMessage(1, TeamChatModels.SENDER_USER, -1, "我", "", "",
                "机密消息正文", 1L));

        String json = BackupManager.exportJson(Collections.singletonList(a), Collections.singletonList(r));

        assertFalse(json.contains("s3cretPw"));
        assertFalse(json.contains("alice"));
        assertFalse(json.contains("tok-SHORTCUT"));
        assertFalse(json.contains("private-thread"));
        assertFalse(json.contains("机密消息正文"));
        JSONObject root = new JSONObject(json);
        assertEquals(BackupManager.FORMAT, root.getString("format"));
        assertEquals("socks5://10.0.0.2:1080",
                root.getJSONArray("accounts").getJSONObject(0).getString("proxy"));
        assertFalse(root.has("subscriptionUrl"));
        assertFalse(root.has("nodes"));

        BackupManager.BackupPayload p = BackupManager.importJson(json);
        assertNull(p.accounts.get(0).shortcutToken);
        assertFalse(p.accounts.get(0).hasImage);
        assertTrue(p.rooms.get(0).messages.isEmpty());
        assertTrue(p.rooms.get(0).accountThreadUrls.isEmpty());
    }

    @Test
    public void importStripsCredentialsFromHandEditedBackup() {
        String json = "{\"format\":\"muse-launcher-backup\",\"version\":1,\"accounts\":["
                + "{\"id\":1,\"name\":\"a\",\"url\":\"https://claude.ai/\",\"proxy\":\"http://u:p@1.1.1.1:80\","
                + "\"shortcut_token\":\"x\",\"hasImage\":true}]}";
        BackupManager.BackupPayload p = BackupManager.importJson(json);
        assertTrue(p.isValid());
        assertEquals("http://1.1.1.1:80", p.accounts.get(0).proxy);
        assertNull(p.accounts.get(0).shortcutToken);
        assertFalse(p.accounts.get(0).hasImage);
        assertTrue(p.rooms.isEmpty());
    }

    @Test
    public void invalidOrEmptyJsonFailsGracefully() {
        assertEquals(BackupManager.ERROR_EMPTY, BackupManager.importJson(null).error);
        assertEquals(BackupManager.ERROR_EMPTY, BackupManager.importJson("").error);
        assertEquals(BackupManager.ERROR_EMPTY, BackupManager.importJson("  \n ").error);
        assertEquals(BackupManager.ERROR_INVALID_JSON, BackupManager.importJson("not json").error);
        assertEquals(BackupManager.ERROR_INVALID_JSON, BackupManager.importJson("{\"format\":").error);
        assertEquals(BackupManager.ERROR_INVALID_JSON, BackupManager.importJson("[1,2]").error);
        assertEquals(BackupManager.ERROR_WRONG_FORMAT, BackupManager.importJson("{}").error);
        assertEquals(BackupManager.ERROR_WRONG_FORMAT,
                BackupManager.importJson("{\"format\":\"other\",\"version\":1}").error);
        assertEquals(BackupManager.ERROR_UNSUPPORTED_VERSION,
                BackupManager.importJson("{\"format\":\"muse-launcher-backup\",\"version\":99}").error);

        BackupManager.BackupPayload bad = BackupManager.importJson("oops");
        assertFalse(bad.isValid());
        assertTrue(bad.accounts.isEmpty());
        assertTrue(bad.rooms.isEmpty());
    }

    @Test
    public void corruptEntriesAreSkipped() {
        String json = "{\"format\":\"muse-launcher-backup\",\"version\":1,"
                + "\"accounts\":[{\"name\":\"no id\"},42,{\"id\":3,\"name\":\"ok\"},{\"id\":4,\"name\":\"  \"}],"
                + "\"rooms\":[\"x\",{\"name\":\"no id\"},{\"id\":2,\"name\":\"好群\"}]}";
        BackupManager.BackupPayload p = BackupManager.importJson(json);
        assertTrue(p.isValid());
        assertEquals(1, p.accounts.size());
        assertEquals("ok", p.accounts.get(0).name);
        assertEquals(1, p.rooms.size());
        assertEquals("好群", p.rooms.get(0).name);

        BackupManager.BackupPayload empty = BackupManager.importJson(
                "{\"format\":\"muse-launcher-backup\",\"version\":1,\"accounts\":\"x\"}");
        assertTrue(empty.isValid());
        assertTrue(empty.isEmpty());
    }

    @Test
    public void exportHandlesNullLists() {
        BackupManager.BackupPayload p = BackupManager.importJson(BackupManager.exportJson(null, null));
        assertTrue(p.isValid());
        assertTrue(p.isEmpty());
    }

    @Test
    public void remapConfigDropsUnknownAccounts() {
        TeamChatModels.TeamConfig src = room(1, "r").config;
        Map<Long, Long> idMap = new HashMap<>();
        idMap.put(2L, 20L);
        TeamChatModels.TeamConfig out = BackupManager.remapConfig(src, idMap);
        assertEquals(-1L, out.chiefAccountId);
        assertEquals(1, out.members.size());
        assertEquals(20L, out.members.get(0).accountId);
        assertEquals("审稿", out.members.get(0).roleLabel);
        assertTrue(out.enableReviewerRound);

        idMap.put(1L, 10L);
        out = BackupManager.remapConfig(src, idMap);
        assertEquals(10L, out.chiefAccountId);
        assertEquals(2, out.members.size());
        assertNotNull(BackupManager.remapConfig(null, idMap));
    }

    @Test
    public void mergeImportedUpdatesMatchesAndAddsTheRest() {
        AccountsStoreTest.FakeKv kv = new AccountsStoreTest.FakeKv();
        AccountsStore store = new AccountsStore(kv);
        Account local = store.addCustom("https://claude.ai/", "备用", "http://u:p@9.9.9.9:80");
        long localId = local.id;

        Account same = account(50, "备用", "https://claude.ai/");
        same.proxy = "http://9.9.9.9:80";
        same.tags = new ArrayList<>(Collections.singletonList("新标签"));
        Account fresh = account(51, "新号", "https://chatgpt.com/");
        fresh.proxy = "socks5://1.1.1.1:1";
        List<Account> incoming = BackupManager.importJson(
                BackupManager.exportJson(Arrays.asList(same, fresh), null)).accounts;

        Map<Long, Long> idMap = store.mergeImported(incoming);

        assertNotNull(idMap);
        assertEquals(2, store.all().size());
        assertEquals(Long.valueOf(localId), idMap.get(50L));
        Account merged = store.findById(localId);
        // 本机带凭据的代理与备份里去掉凭据后的地址一致：保留本机原值
        assertEquals("http://u:p@9.9.9.9:80", merged.proxy);
        assertEquals(Collections.singletonList("新标签"), merged.tags);
        Account added = store.findById(idMap.get(51L));
        assertEquals("新号", added.name);
        assertEquals("socks5://1.1.1.1:1", added.proxy);
        assertTrue(added.id != localId);
        assertEquals(localId, store.getCurrentId());

        // 落盘后重新加载结果一致；再次导入同一份备份不产生重复账号
        AccountsStore reloaded = new AccountsStore(kv);
        assertEquals(2, reloaded.all().size());
        assertNotNull(reloaded.mergeImported(incoming));
        assertEquals(2, reloaded.all().size());
    }
}
