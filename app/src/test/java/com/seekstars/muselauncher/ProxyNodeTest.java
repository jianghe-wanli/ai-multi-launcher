package com.seekstars.muselauncher;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ProxyNodeTest {

    @Test
    public void detectsSubscriptionUrlVsDirectHttpProxy() {
        assertTrue(ProxyNodeParser.isSubscriptionUrl("https://sub.example.com/api/v1/client/subscribe?token=abc"));
        assertTrue(ProxyNodeParser.isSubscriptionUrl("http://airport.example.com/clash.yaml"));
        assertFalse(ProxyNodeParser.isSubscriptionUrl("http://user:pass@1.2.3.4:8080"));
        assertFalse(ProxyNodeParser.isSubscriptionUrl("http://127.0.0.1:7890"));
        assertFalse(ProxyNodeParser.isSubscriptionUrl("vless://uuid@1.2.3.4:443#HK"));
    }

    @Test
    public void parsesClashYamlFlowAndBlockStyle() {
        String yaml = "port: 7890\n"
                + "proxies:\n"
                + "  - {name: \"HK 01\", type: ss, server: hk1.example.com, port: 443, cipher: aes-128-gcm, password: secret}\n"
                + "  - name: US Reality\n"
                + "    type: vless\n"
                + "    server: us1.example.com\n"
                + "    port: 443\n"
                + "    uuid: 11111111-2222-3333-4444-555555555555\n"
                + "    tls: true\n"
                + "    reality-opts:\n"
                + "      public-key: abcdef\n"
                + "proxy-groups:\n"
                + "  - name: PROXY\n"
                + "    type: select\n";

        List<ProxyNode> nodes = ProxyNodeParser.parse(yaml);
        assertEquals(2, nodes.size());
        assertEquals("HK 01", nodes.get(0).name);
        assertEquals("ss", nodes.get(0).type);
        assertEquals("hk1.example.com", nodes.get(0).server);
        assertEquals(443, nodes.get(0).port);

        assertEquals("US Reality", nodes.get(1).name);
        assertEquals("vless", nodes.get(1).type);
        assertEquals("us1.example.com", nodes.get(1).server);
        assertTrue(nodes.get(1).yamlBlock.contains("public-key: abcdef"));
    }

    @Test
    public void parsesAllCommonNodeUrisAndBase64Sub() {
        String vmessJson = "{\"v\":\"2\",\"ps\":\"Tokyo VMess\",\"add\":\"jp.example.com\",\"port\":\"443\","
                + "\"id\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\",\"aid\":\"0\",\"net\":\"ws\",\"tls\":\"tls\","
                + "\"host\":\"cdn.example.com\",\"path\":\"/ws\"}";
        String vmessUri = "vmess://" + Base64.getEncoder().encodeToString(vmessJson.getBytes(StandardCharsets.UTF_8));
        String vlessUri = "vless://11111111-2222-3333-4444-555555555555@sg.example.com:443"
                + "?security=reality&sni=www.apple.com&pbk=pub123&sid=01ab&fp=chrome#SG%20VLESS";
        String trojanUri = "trojan://pass123@tw.example.com:443?sni=tw.example.com#TW%20Trojan";
        String ssUser = Base64.getEncoder().encodeToString("aes-256-gcm:myPass".getBytes(StandardCharsets.UTF_8));
        String ssUri = "ss://" + ssUser + "@kr.example.com:8388#KR%20SS";
        String hy2Uri = "hy2://hyPass@us.example.com:8443?sni=us.example.com&insecure=1#US%20Hy2";
        String socksUri = "socks5://u:p@127.0.0.1:1080#Local%20Socks";

        String rawList = String.join("\n", Arrays.asList(vmessUri, vlessUri, trojanUri, ssUri, hy2Uri, socksUri));
        String b64Sub = Base64.getEncoder().encodeToString(rawList.getBytes(StandardCharsets.UTF_8));

        List<ProxyNode> nodes = ProxyNodeParser.parse(b64Sub);
        assertEquals(6, nodes.size());
        assertEquals("Tokyo VMess", nodes.get(0).name);
        assertEquals("vmess", nodes.get(0).type);
        assertEquals("SG VLESS", nodes.get(1).name);
        assertTrue(nodes.get(1).yamlBlock.contains("public-key: \"pub123\""));
        assertEquals("TW Trojan", nodes.get(2).name);
        assertEquals("KR SS", nodes.get(3).name);
        assertEquals("US Hy2", nodes.get(4).name);
        assertEquals("hysteria2", nodes.get(4).type);
        assertEquals("Local Socks", nodes.get(5).name);
        assertEquals("socks5", nodes.get(5).type);
    }

    @Test
    public void deduplicatesDuplicateNodeNames() {
        String raw = "trojan://p1@a.example.com:443#HK\ntrojan://p2@b.example.com:443#HK";
        List<ProxyNode> nodes = ProxyNodeParser.parse(raw);
        assertEquals(2, nodes.size());
        assertEquals("HK", nodes.get(0).name);
        assertEquals("HK #2", nodes.get(1).name);
        assertTrue(nodes.get(1).yamlBlock.contains("\"HK #2\""));
    }

    @Test
    public void resolvesManualAutoRoundRobinAndAutoFastest() {
        InMemoryKv kv = new InMemoryKv();
        NodePoolStore pool = new NodePoolStore(kv);
        List<ProxyNode> parsed = ProxyNodeParser.parse(
                "trojan://p1@n1.example.com:443#NodeA\n"
                        + "trojan://p2@n2.example.com:443#NodeB\n"
                        + "trojan://p3@n3.example.com:443#NodeC");
        parsed.get(0).delayMs = 220;
        parsed.get(1).delayMs = 0;   // timeout -> skipped when alive nodes exist
        parsed.get(2).delayMs = 85;  // fastest
        pool.replaceNodes(parsed, "https://sub.example.com/sub");

        Account a1 = new Account(1, "Muse 1");
        a1.nodeMode = Account.NODE_MODE_AUTO_RR;
        Account a2 = new Account(2, "Muse 2");
        a2.nodeMode = Account.NODE_MODE_AUTO_RR;
        Account a3 = new Account(3, "Muse 3");
        a3.nodeMode = Account.NODE_MODE_AUTO_FAST;
        Account a4 = new Account(4, "Cue 1");
        a4.nodeMode = Account.NODE_MODE_MANUAL;
        a4.nodeName = "NodeB";
        Account a5 = new Account(5, "Direct");
        a5.nodeMode = Account.NODE_MODE_PROXY;

        List<Account> all = Arrays.asList(a1, a2, a3, a4, a5);

        // Alive nodes are [NodeA, NodeC], so a1 -> NodeA, a2 -> NodeC (distinct!)
        assertEquals("NodeA", pool.resolveNodeForAccount(a1, all).name);
        assertEquals("NodeC", pool.resolveNodeForAccount(a2, all).name);
        // Fastest -> NodeC (85ms)
        assertEquals("NodeC", pool.resolveNodeForAccount(a3, all).name);
        // Manual -> NodeB
        assertEquals("NodeB", pool.resolveNodeForAccount(a4, all).name);
        // Proxy mode -> null (falls back to account.proxy)
        assertNull(pool.resolveNodeForAccount(a5, all));
    }

    @Test
    public void buildsValidMihomoYamlWithListeners() {
        List<ProxyNode> nodes = ProxyNodeParser.parse("trojan://p1@a.example.com:443#HK01");
        Map<String, Integer> ports = new LinkedHashMap<>();
        ports.put("HK01", 18100);
        String yaml = MihomoCoreManager.buildConfigYaml(nodes, ports);
        assertTrue(yaml.contains("external-controller: 127.0.0.1:19090"));
        assertTrue(yaml.contains("proxies:\n"));
        assertTrue(yaml.contains("listeners:\n"));
        assertTrue(yaml.contains("port: 18100"));
        assertTrue(yaml.contains("proxy: \"HK01\""));
    }

    @Test
    public void accountJsonCodecPersistsNodeModeAndName() {
        Account a = new Account(7, "Muse 7");
        a.nodeMode = Account.NODE_MODE_MANUAL;
        a.nodeName = "HK 01";
        String json = AccountJsonCodec.toJson(Collections.singletonList(a));
        List<Account> parsed = AccountJsonCodec.fromJsonOrNull(json);
        assertNotNull(parsed);
        assertEquals(1, parsed.size());
        assertEquals(Account.NODE_MODE_MANUAL, parsed.get(0).nodeMode);
        assertEquals("HK 01", parsed.get(0).nodeName);
    }

    @Test
    public void cueAnonymousCookieDoesNotTriggerFalseLoggedIn() {
        assertFalse(SitePreset.hasLikelyLoginCookie("https://cue.im/", "visitor_id=abc; _ga=123"));
        assertTrue(SitePreset.hasLikelyLoginCookie("https://cue.im/", "session=xyz123"));
    }

    // ------------------------------------------------------------------ 订阅文本清洗 / Base64

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String b64Url(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void stripsBomBlankLinesAndComments() {
        String raw = "\uFEFF# airport notice: expires 2030\r\n"
                + "\r\n"
                + "   \r\n"
                + "trojan://p1@a.example.com:443#HK\r\n"
                + "# another comment\r\n"
                + "// slash comment\r\n"
                + "trojan://p2@b.example.com:443#JP\r\n";
        List<ProxyNode> nodes = ProxyNodeParser.parse(raw);
        assertEquals(2, nodes.size());
        assertEquals("HK", nodes.get(0).name);
        assertEquals("JP", nodes.get(1).name);
        assertEquals("b.example.com", nodes.get(1).server);
    }

    @Test
    public void bomBeforeBase64AndYamlIsIgnored() {
        List<ProxyNode> fromB64 = ProxyNodeParser.parse("\uFEFF" + b64("trojan://p1@a.example.com:443#HK\n"));
        assertEquals(1, fromB64.size());
        assertEquals("HK", fromB64.get(0).name);

        List<ProxyNode> fromYaml = ProxyNodeParser.parse("\uFEFFproxies:\n"
                + "  - {name: A, type: ss, server: a.example.com, port: 443, cipher: aes-128-gcm, password: x}\n");
        assertEquals(1, fromYaml.size());
        assertEquals("A", fromYaml.get(0).name);
    }

    @Test
    public void decodesUrlSafeBase64WithoutPadding() {
        // "?>" / "~~" 之类的字节组合会在标准 Base64 里产生 + 和 /，URL-safe 变体里是 - 和 _
        String list = "trojan://p%3F%3E@a.example.com:443#HK>>?~~\n"
                + "trojan://p2@b.example.com:443#日本 01\n"
                + "ss://" + b64Url("aes-256-gcm:pw?>~") + "@c.example.com:8388#SG\n";
        String urlSafe = b64Url(list);
        assertFalse(urlSafe.contains("="));
        assertTrue("sample must exercise the url-safe alphabet", urlSafe.contains("-") || urlSafe.contains("_"));

        List<ProxyNode> nodes = ProxyNodeParser.parse(urlSafe);
        assertEquals(3, nodes.size());
        assertEquals("HK>>?~~", nodes.get(0).name);
        assertEquals("日本 01", nodes.get(1).name);
        assertEquals("SG", nodes.get(2).name);
        assertTrue(nodes.get(2).yamlBlock.contains("password: \"pw?>~\""));
    }

    @Test
    public void decodesBase64WithMissingPaddingAndLineWraps() {
        String list = "trojan://p1@a.example.com:443#A\ntrojan://p2@b.example.com:443#BB\n";
        String std = b64(list);
        assertTrue(std.endsWith("="));
        String stripped = std.replace("=", "");
        assertEquals(2, ProxyNodeParser.parse(stripped).size());

        // 有些面板按 76 列折行输出
        StringBuilder wrapped = new StringBuilder();
        for (int i = 0; i < std.length(); i += 76) {
            wrapped.append(std, i, Math.min(std.length(), i + 76)).append("\r\n");
        }
        assertEquals(2, ProxyNodeParser.parse(wrapped.toString()).size());
    }

    @Test
    public void garbageAndEmptyInputYieldNoNodes() {
        assertTrue(ProxyNodeParser.parse(null).isEmpty());
        assertTrue(ProxyNodeParser.parse("").isEmpty());
        assertTrue(ProxyNodeParser.parse("\uFEFF  \n\n").isEmpty());
        assertTrue(ProxyNodeParser.parse("<html><body>403 Forbidden</body></html>").isEmpty());
        assertTrue(ProxyNodeParser.parse("vless://broken").isEmpty());
        assertNull(ProxyNodeParser.parseSingleUri("trojan://nopass-no-host"));
    }

    // ------------------------------------------------------------------ Clash YAML

    @Test
    public void clashYamlKeepsNestedWsAndRealityOpts() {
        String yaml = "mixed-port: 7890\n"
                + "proxies:\n"
                + "  - name: \"🇭🇰 HK: [IEPL] 01\"   # premium line\n"
                + "    type: vmess\n"
                + "    server: hk.example.com\n"
                + "    port: 443\n"
                + "    uuid: aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\n"
                + "    alterId: 0\n"
                + "    cipher: auto\n"
                + "    tls: true\n"
                + "    network: ws\n"
                + "    ws-opts:\n"
                + "      path: /ray?ed=2048\n"
                + "      headers:\n"
                + "        Host: cdn.example.com\n"
                + "    smux:\n"
                + "      enabled: true\n"
                + "      protocol: h2mux\n"
                + "  - name: 'US Reality'\n"
                + "    type: vless\n"
                + "    server: us.example.com\n"
                + "    port: 8443 # inline comment\n"
                + "    uuid: 11111111-2222-3333-4444-555555555555\n"
                + "    tls: true\n"
                + "    flow: xtls-rprx-vision\n"
                + "    servername: www.apple.com\n"
                + "    client-fingerprint: chrome\n"
                + "    reality-opts:\n"
                + "      public-key: PUBKEY_abc-123\n"
                + "      short-id: 0a1b\n"
                + "  - name: JP gRPC\n"
                + "    type: trojan\n"
                + "    server: jp.example.com\n"
                + "    port: 443\n"
                + "    password: pw\n"
                + "    network: grpc\n"
                + "    grpc-opts:\n"
                + "      grpc-service-name: svc\n"
                + "    alpn:\n"
                + "      - h2\n"
                + "      - http/1.1\n"
                + "proxy-groups:\n"
                + "  - name: PROXY\n"
                + "    type: select\n"
                + "    proxies:\n"
                + "      - JP gRPC\n"
                + "rules:\n"
                + "  - MATCH,PROXY\n";

        List<ProxyNode> nodes = ProxyNodeParser.parse(yaml);
        assertEquals(3, nodes.size());

        ProxyNode hk = nodes.get(0);
        assertEquals("🇭🇰 HK: [IEPL] 01", hk.name);
        assertEquals("vmess", hk.type);
        assertEquals("hk.example.com", hk.server);
        assertEquals(443, hk.port);
        assertTrue(hk.yamlBlock.contains("ws-opts:"));
        assertTrue(hk.yamlBlock.contains("path: /ray?ed=2048"));
        assertTrue(hk.yamlBlock.contains("Host: cdn.example.com"));
        assertTrue(hk.yamlBlock.contains("smux:"));
        assertTrue(hk.yamlBlock.contains("protocol: h2mux"));

        ProxyNode us = nodes.get(1);
        assertEquals("US Reality", us.name);
        assertEquals(8443, us.port);
        assertTrue(us.yamlBlock.contains("reality-opts:"));
        assertTrue(us.yamlBlock.contains("public-key: PUBKEY_abc-123"));
        assertTrue(us.yamlBlock.contains("short-id: 0a1b"));
        assertTrue(us.yamlBlock.contains("flow: xtls-rprx-vision"));

        ProxyNode jp = nodes.get(2);
        assertEquals("JP gRPC", jp.name);
        assertTrue(jp.yamlBlock.contains("grpc-service-name: svc"));
        assertTrue(jp.yamlBlock.contains("- http/1.1"));
        // proxy-groups 里的 proxies: 不是节点
        assertFalse(jp.yamlBlock.contains("select"));

        // 每个节点块都必须能直接放进 mihomo 的 proxies: 下（两格缩进的列表项）
        for (ProxyNode n : nodes) {
            assertTrue(n.name, n.yamlBlock.startsWith("  - "));
            assertFalse(n.name, n.yamlBlock.contains("\t"));
        }
    }

    @Test
    public void clashYamlAcceptsAnyProxiesIndentation() {
        String[] listIndents = {"", "  ", "    "};
        for (String indent : listIndents) {
            String yaml = "proxies:\n"
                    + indent + "- name: A\n"
                    + indent + "  type: ss\n"
                    + indent + "  server: a.example.com\n"
                    + indent + "  port: 8388\n"
                    + indent + "  cipher: aes-128-gcm\n"
                    + indent + "  password: pw\n"
                    + indent + "  plugin-opts:\n"
                    + indent + "    mode: websocket\n"
                    + indent + "- {name: B, type: trojan, server: b.example.com, port: 443, password: pw}\n"
                    + "rules:\n"
                    + "  - MATCH,DIRECT\n";
            List<ProxyNode> nodes = ProxyNodeParser.parse(yaml);
            assertEquals("indent=" + indent.length(), 2, nodes.size());
            assertEquals("A", nodes.get(0).name);
            assertEquals(8388, nodes.get(0).port);
            assertTrue(nodes.get(0).yamlBlock.contains("mode: websocket"));
            assertTrue(nodes.get(0).yamlBlock.startsWith("  - "));
            assertEquals("B", nodes.get(1).name);
            assertEquals("trojan", nodes.get(1).type);
        }
    }

    @Test
    public void clashYamlFlowEntriesWithNestedMapsAndTrickyNames() {
        String yaml = "proxies:\n"
                + "  - {name: \"SG: [x2] {test}, 01\", type: vless, server: sg.example.com, port: 443,"
                + " uuid: 11111111-2222-3333-4444-555555555555, tls: true, network: ws,"
                + " ws-opts: {path: \"/a,b\", headers: {Host: sg.cdn.example.com}}}  # trailing comment\n"
                + "  - { name: '台湾 #1', type: ss, server: tw.example.com, port: 8388, cipher: aes-128-gcm, password: \"p#w\" }\n"
                + "  - {name: \"\\U0001F1EF\\U0001F1F5 JP\", type: ss, server: jp.example.com, port: 1, cipher: aes-128-gcm, password: x}\n";
        List<ProxyNode> nodes = ProxyNodeParser.parse(yaml);
        assertEquals(3, nodes.size());
        assertEquals("SG: [x2] {test}, 01", nodes.get(0).name);
        assertEquals("sg.example.com", nodes.get(0).server);
        assertTrue(nodes.get(0).yamlBlock.contains("ws-opts: {path: \"/a,b\", headers: {Host: sg.cdn.example.com}}"));
        assertFalse(nodes.get(0).yamlBlock.contains("trailing comment"));
        assertEquals("台湾 #1", nodes.get(1).name);
        assertTrue(nodes.get(1).yamlBlock.contains("\"p#w\""));
        assertEquals("🇯🇵 JP", nodes.get(2).name);
    }

    @Test
    public void clashYamlSkipsEntriesMissingRequiredFieldsAndDedupesNames() {
        String yaml = "proxies:\n"
                + "  - name: OK\n"
                + "    type: ss\n"
                + "    server: a.example.com\n"
                + "    port: 1\n"
                + "    cipher: aes-128-gcm\n"
                + "    password: x\n"
                + "  - name: NoServer\n"
                + "    type: ss\n"
                + "  - name: OK\n"
                + "    type: trojan\n"
                + "    server: b.example.com\n"
                + "    port: 2\n"
                + "    password: \"OK\"\n";
        List<ProxyNode> nodes = ProxyNodeParser.parse(yaml);
        assertEquals(2, nodes.size());
        assertEquals("OK", nodes.get(0).name);
        assertEquals("OK #2", nodes.get(1).name);
        // 只改 name，不能误伤内容恰好等于旧名字的其它字段
        assertTrue(nodes.get(1).yamlBlock.contains("password: \"OK\""));
        assertTrue(nodes.get(1).yamlBlock.contains("OK #2"));
    }

    // ------------------------------------------------------------------ URI

    @Test
    public void vlessRealityVisionUri() {
        ProxyNode n = ProxyNodeParser.parseSingleUri(
                "vless://11111111-2222-3333-4444-555555555555@reality.example.com:443"
                        + "?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.microsoft.com"
                        + "&fp=firefox&pbk=Zm9vYmFy_-pub&sid=6ba85179e30d4fc2&spx=%2Fabc&type=tcp&headerType=none"
                        + "#%F0%9F%87%BA%F0%9F%87%B8%20US%20Reality");
        assertNotNull(n);
        assertEquals("🇺🇸 US Reality", n.name);
        assertEquals("vless", n.type);
        assertEquals("reality.example.com", n.server);
        assertEquals(443, n.port);
        String y = n.yamlBlock;
        assertTrue(y, y.contains("uuid: \"11111111-2222-3333-4444-555555555555\""));
        assertTrue(y, y.contains("flow: \"xtls-rprx-vision\""));
        assertTrue(y, y.contains("tls: true"));
        assertTrue(y, y.contains("servername: \"www.microsoft.com\""));
        assertTrue(y, y.contains("client-fingerprint: \"firefox\""));
        assertTrue(y, y.contains("reality-opts:"));
        assertTrue(y, y.contains("public-key: \"Zm9vYmFy_-pub\""));
        assertTrue(y, y.contains("short-id: \"6ba85179e30d4fc2\""));
    }

    @Test
    public void vlessAcceptsLongFormRealityKeys() {
        ProxyNode n = ProxyNodeParser.parseSingleUri(
                "vless://11111111-2222-3333-4444-555555555555@r.example.com:443"
                        + "?security=reality&sni=a.com&client-fingerprint=safari&public-key=PK&short-id=ab#R");
        assertNotNull(n);
        assertTrue(n.yamlBlock.contains("client-fingerprint: \"safari\""));
        assertTrue(n.yamlBlock.contains("public-key: \"PK\""));
        assertTrue(n.yamlBlock.contains("short-id: \"ab\""));
    }

    @Test
    public void vlessWsGrpcAndHttpUpgradeTransports() {
        ProxyNode ws = ProxyNodeParser.parseSingleUri(
                "vless://11111111-2222-3333-4444-555555555555@ws.example.com:443"
                        + "?security=tls&sni=ws.example.com&type=ws&host=cdn.example.com&path=%2Fws%3Fed%3D2048#WS");
        assertNotNull(ws);
        assertTrue(ws.yamlBlock, ws.yamlBlock.contains("network: \"ws\""));
        assertTrue(ws.yamlBlock, ws.yamlBlock.contains("ws-opts:"));
        assertTrue(ws.yamlBlock, ws.yamlBlock.contains("path: \"/ws\""));
        assertTrue(ws.yamlBlock, ws.yamlBlock.contains("max-early-data: 2048"));
        assertTrue(ws.yamlBlock, ws.yamlBlock.contains("Host: \"cdn.example.com\""));

        ProxyNode grpc = ProxyNodeParser.parseSingleUri(
                "vless://11111111-2222-3333-4444-555555555555@g.example.com:443"
                        + "?security=tls&type=grpc&serviceName=my-svc&mode=gun#GRPC");
        assertNotNull(grpc);
        assertTrue(grpc.yamlBlock, grpc.yamlBlock.contains("network: \"grpc\""));
        assertTrue(grpc.yamlBlock, grpc.yamlBlock.contains("grpc-service-name: \"my-svc\""));

        ProxyNode hu = ProxyNodeParser.parseSingleUri(
                "vless://11111111-2222-3333-4444-555555555555@h.example.com:80"
                        + "?security=none&type=httpupgrade&host=up.example.com&path=%2Fup#HU");
        assertNotNull(hu);
        assertTrue(hu.yamlBlock, hu.yamlBlock.contains("network: \"ws\""));
        assertTrue(hu.yamlBlock, hu.yamlBlock.contains("v2ray-http-upgrade: true"));
        assertTrue(hu.yamlBlock, hu.yamlBlock.contains("path: \"/up\""));
        assertTrue(hu.yamlBlock, hu.yamlBlock.contains("Host: \"up.example.com\""));
        assertFalse(hu.yamlBlock, hu.yamlBlock.contains("tls: true"));
    }

    @Test
    public void vlessIpv6ServerAndMissingName() {
        ProxyNode n = ProxyNodeParser.parseSingleUri(
                "vless://11111111-2222-3333-4444-555555555555@[2001:db8::1]:8443?security=tls");
        assertNotNull(n);
        assertEquals("2001:db8::1", n.server);
        assertEquals(8443, n.port);
        assertFalse(n.name.isEmpty());
    }

    @Test
    public void trojanWsSniAndAllowInsecure() {
        ProxyNode n = ProxyNodeParser.parseSingleUri(
                "trojan://p%40ss%3Aword@t.example.com:443?type=ws&host=cdn.example.com&path=%2Ftj"
                        + "&sni=sni.example.com&allowInsecure=1&alpn=h2%2Chttp%2F1.1#TJ%20WS");
        assertNotNull(n);
        assertEquals("TJ WS", n.name);
        assertEquals("trojan", n.type);
        String y = n.yamlBlock;
        assertTrue(y, y.contains("password: \"p@ss:word\""));
        assertTrue(y, y.contains("sni: \"sni.example.com\""));
        assertTrue(y, y.contains("skip-cert-verify: true"));
        assertTrue(y, y.contains("network: \"ws\""));
        assertTrue(y, y.contains("path: \"/tj\""));
        assertTrue(y, y.contains("Host: \"cdn.example.com\""));

        ProxyNode plain = ProxyNodeParser.parseSingleUri("trojan://pw@t.example.com:443?allowInsecure=0#P");
        assertNotNull(plain);
        assertFalse(plain.yamlBlock.contains("skip-cert-verify: true"));
        assertFalse(plain.yamlBlock.contains("ws-opts"));
    }

    @Test
    public void hysteria2ObfsSniAndInsecure() {
        for (String scheme : new String[]{"hy2", "hysteria2"}) {
            ProxyNode n = ProxyNodeParser.parseSingleUri(
                    scheme + "://hy%20pass@hy.example.com:8443/?obfs=salamander&obfs-password=ob%26fs"
                            + "&sni=hy.sni.example.com&insecure=1#HY2");
            assertNotNull(scheme, n);
            assertEquals("hysteria2", n.type);
            assertEquals("hy.example.com", n.server);
            assertEquals(8443, n.port);
            String y = n.yamlBlock;
            assertTrue(y, y.contains("password: \"hy pass\""));
            assertTrue(y, y.contains("obfs: \"salamander\""));
            assertTrue(y, y.contains("obfs-password: \"ob&fs\""));
            assertTrue(y, y.contains("sni: \"hy.sni.example.com\""));
            assertTrue(y, y.contains("skip-cert-verify: true"));
        }
        ProxyNode secure = ProxyNodeParser.parseSingleUri("hy2://pw@hy.example.com:443?insecure=0#S");
        assertNotNull(secure);
        assertFalse(secure.yamlBlock.contains("skip-cert-verify: true"));
        assertFalse(secure.yamlBlock.contains("obfs"));
    }

    @Test
    public void shadowsocksSip002Variants() {
        // 1) userinfo 为 url-safe 无 padding 的 base64
        ProxyNode a = ProxyNodeParser.parseSingleUri(
                "ss://" + b64Url("chacha20-ietf-poly1305:p@ss/w:rd") + "@ss.example.com:8388/?#SIP002%20A");
        assertNotNull(a);
        assertEquals("SIP002 A", a.name);
        assertEquals("ss", a.type);
        assertEquals("ss.example.com", a.server);
        assertEquals(8388, a.port);
        assertTrue(a.yamlBlock, a.yamlBlock.contains("cipher: \"chacha20-ietf-poly1305\""));
        assertTrue(a.yamlBlock, a.yamlBlock.contains("password: \"p@ss/w:rd\""));

        // 2) SS2022：userinfo 明文 + 百分号编码
        ProxyNode b = ProxyNodeParser.parseSingleUri(
                "ss://2022-blake3-aes-256-gcm:YctPZ6U7xPPcU%2Bgp3u%2B0tx%2FtRizJN9K8y%2BuKlW2qjlI%3D"
                        + "@ss22.example.com:443#SS2022");
        assertNotNull(b);
        assertTrue(b.yamlBlock, b.yamlBlock.contains("cipher: \"2022-blake3-aes-256-gcm\""));
        assertTrue(b.yamlBlock, b.yamlBlock.contains("password: \"YctPZ6U7xPPcU+gp3u+0tx/tRizJN9K8y+uKlW2qjlI=\""));

        // 3) 带 obfs 插件
        ProxyNode c = ProxyNodeParser.parseSingleUri(
                "ss://" + b64("aes-128-gcm:pw") + "@p.example.com:443"
                        + "/?plugin=obfs-local%3Bobfs%3Dhttp%3Bobfs-host%3Dwww.bing.com#Plugin");
        assertNotNull(c);
        assertEquals("p.example.com", c.server);
        assertTrue(c.yamlBlock, c.yamlBlock.contains("plugin: \"obfs\""));
        assertTrue(c.yamlBlock, c.yamlBlock.contains("mode: \"http\""));
        assertTrue(c.yamlBlock, c.yamlBlock.contains("host: \"www.bing.com\""));
    }

    @Test
    public void shadowsocksLegacyFullyEncodedUri() {
        ProxyNode n = ProxyNodeParser.parseSingleUri(
                "ss://" + b64Url("aes-256-gcm:le:ga@cy@legacy.example.com:9000") + "#Legacy%20SS");
        assertNotNull(n);
        assertEquals("Legacy SS", n.name);
        assertEquals("legacy.example.com", n.server);
        assertEquals(9000, n.port);
        assertTrue(n.yamlBlock, n.yamlBlock.contains("cipher: \"aes-256-gcm\""));
        assertTrue(n.yamlBlock, n.yamlBlock.contains("password: \"le:ga@cy\""));
    }

    @Test
    public void vmessBase64JsonWithMissingPaddingAndNumericFields() {
        String json = "{\"v\":\"2\",\"ps\":\"🇯🇵 东京 01\",\"add\":\"jp.example.com\",\"port\":8443,"
                + "\"id\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\",\"aid\":0,\"scy\":\"auto\",\"net\":\"grpc\","
                + "\"tls\":\"tls\",\"sni\":\"jp.sni.example.com\",\"path\":\"grpc-svc\"}";
        ProxyNode n = ProxyNodeParser.parseSingleUri("vmess://" + b64(json).replace("=", ""));
        assertNotNull(n);
        assertEquals("🇯🇵 东京 01", n.name);
        assertEquals("vmess", n.type);
        assertEquals("jp.example.com", n.server);
        assertEquals(8443, n.port);
        assertTrue(n.yamlBlock, n.yamlBlock.contains("network: \"grpc\""));
        assertTrue(n.yamlBlock, n.yamlBlock.contains("grpc-service-name: \"grpc-svc\""));
        assertTrue(n.yamlBlock, n.yamlBlock.contains("tls: true"));
        assertTrue(n.yamlBlock, n.yamlBlock.contains("servername: \"jp.sni.example.com\""));
    }

    @Test
    public void socksAndHttpProxyUris() {
        ProxyNode s = ProxyNodeParser.parseSingleUri("socks5://us%40er:p%3Aw@10.0.0.1:1080#S5");
        assertNotNull(s);
        assertEquals("socks5", s.type);
        assertTrue(s.yamlBlock, s.yamlBlock.contains("username: \"us@er\""));
        assertTrue(s.yamlBlock, s.yamlBlock.contains("password: \"p:w\""));

        ProxyNode h = ProxyNodeParser.parseSingleUri("https://u:p@proxy.example.com:8443#H");
        assertNotNull(h);
        assertEquals("http", h.type);
        assertEquals(8443, h.port);
        assertTrue(h.yamlBlock, h.yamlBlock.contains("tls: true"));

        ProxyNode plain = ProxyNodeParser.parseSingleUri("http://127.0.0.1:7890");
        assertNotNull(plain);
        assertEquals("127.0.0.1", plain.server);
        assertEquals(7890, plain.port);
        assertFalse(plain.yamlBlock.contains("tls: true"));
    }

    @Test
    public void namesThatNeedYamlQuotingStayIntact() {
        List<ProxyNode> nodes = ProxyNodeParser.parse(
                "trojan://p@a.example.com:443#" + "%E9%A6%99%E6%B8%AF%3A%20%5BIEPL%5D%20%22A%22%20%5Cx%20%231\n"
                        + "trojan://p@b.example.com:443#DIRECT\n");
        assertEquals(2, nodes.size());
        assertEquals("香港: [IEPL] \"A\" \\x #1", nodes.get(0).name);
        assertTrue(nodes.get(0).yamlBlock.contains("name: \"香港: [IEPL] \\\"A\\\" \\\\x #1\""));
        // DIRECT/REJECT 等是 mihomo 的保留名，不能直接当节点名
        assertFalse("DIRECT".equals(nodes.get(1).name));

        Map<String, Integer> ports = new LinkedHashMap<>();
        ports.put(nodes.get(0).name, 18100);
        String cfg = MihomoCoreManager.buildConfigYaml(nodes, ports);
        assertTrue(cfg.contains("proxy: \"香港: [IEPL] \\\"A\\\" \\\\x #1\""));
    }

    // ------------------------------------------------------------------ 节点分配

    private static NodePoolStore poolOf(int... delays) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < delays.length; i++) {
            sb.append("trojan://p@n").append(i).append(".example.com:443#N").append(i).append('\n');
        }
        List<ProxyNode> parsed = ProxyNodeParser.parse(sb.toString());
        for (int i = 0; i < delays.length; i++) parsed.get(i).delayMs = delays[i];
        NodePoolStore pool = new NodePoolStore(new InMemoryKv());
        pool.replaceNodes(parsed, "");
        return pool;
    }

    private static Account acct(long id, String mode, String node) {
        Account a = new Account(id, "A" + id);
        a.nodeMode = mode;
        a.nodeName = node == null ? "" : node;
        return a;
    }

    @Test
    public void autoFastSkipsDeadNodesAndPrefersUntestedOverTimedOut() {
        Account fast = acct(1, Account.NODE_MODE_AUTO_FAST, null);
        List<Account> all = Collections.singletonList(fast);

        // 有测通的：取延迟最低，跳过超时(0 / -2)与未测(-1)
        assertEquals("N3", poolOf(0, 300, -1, 120, -2).resolveNodeForAccount(fast, all).name);
        // 没有测通的：未测 优先于 超时
        assertEquals("N2", poolOf(0, -2, -1, -1).resolveNodeForAccount(fast, all).name);
        // 全部超时：仍给出一个节点而不是 null
        assertEquals("N0", poolOf(-2, 0, -2).resolveNodeForAccount(fast, all).name);
        // 全部未测：第一个
        assertEquals("N0", poolOf(-1, -1).resolveNodeForAccount(fast, all).name);
        // 空池
        assertNull(poolOf().resolveNodeForAccount(fast, all));
    }

    @Test
    public void delayStateHelpersTreatZeroAndMinusTwoAsTimeout() {
        ProxyNode n = new ProxyNode("N", "ss", "a.example.com", 1, "  - {name: N}");
        assertTrue(n.isUntested());
        assertFalse(n.isAlive());
        assertFalse(n.isTimedOut());
        assertEquals("", n.delayLabel());
        n.delayMs = 0;
        assertTrue(n.isTimedOut());
        assertEquals("超时", n.delayLabel());
        n.delayMs = -2;
        assertTrue(n.isTimedOut());
        assertFalse(n.isUntested());
        assertEquals("超时", n.delayLabel());
        n.delayMs = 42;
        assertTrue(n.isAlive());
        assertEquals("42ms", n.delayLabel());
    }

    @Test
    public void autoAssignmentSkipsAirportInfoBannerNodes() {
        NodePoolStore pool = new NodePoolStore(new InMemoryKv());
        ProxyNode info1 = new ProxyNode("到期时间：不限时", "hysteria2", "sg11.example.com", 8443, "  - {name: \"到期时间：不限时\"}");
        info1.delayMs = 50;
        ProxyNode info2 = new ProxyNode("已用：70.58G，总共：128.00G", "hysteria2", "sg11.example.com", 8443, "  - {name: \"已用：70.58G，总共：128.00G\"}");
        info2.delayMs = 60;
        ProxyNode sg = new ProxyNode("🇸🇬 新加坡 | 11 | *0.2", "hysteria2", "sg11.example.com", 8443, "  - {name: \"🇸🇬 新加坡 | 11 | *0.2\"}");
        sg.delayMs = 120;
        ProxyNode jp = new ProxyNode("🇯🇵 日本 | 11 | *0.2", "hysteria2", "jp11.example.com", 8443, "  - {name: \"🇯🇵 日本 | 11 | *0.2\"}");
        jp.delayMs = 95;
        pool.replaceNodes(Arrays.asList(info1, info2, sg, jp), "https://sub.example.com");

        assertTrue(info1.isInfoNode());
        assertTrue(info2.isInfoNode());
        assertFalse(sg.isInfoNode());
        assertFalse(jp.isInfoNode());

        Account a1 = acct(1, Account.NODE_MODE_AUTO_RR, null);
        Account a2 = acct(2, Account.NODE_MODE_AUTO_RR, null);
        Account fast = acct(3, Account.NODE_MODE_AUTO_FAST, null);
        List<Account> all = Arrays.asList(a1, a2, fast);

        assertEquals(sg.name, pool.resolveNodeForAccount(a1, all).name);
        assertEquals(jp.name, pool.resolveNodeForAccount(a2, all).name);
        assertEquals(jp.name, pool.resolveNodeForAccount(fast, all).name);
    }

    @Test
    public void autoRoundRobinGivesDistinctNodesAndSkipsDeadOnes() {
        NodePoolStore pool = poolOf(100, 0, 200, -1, 300);
        Account a1 = acct(1, Account.NODE_MODE_AUTO_RR, null);
        Account a2 = acct(2, Account.NODE_MODE_AUTO_RR, null);
        Account a3 = acct(3, Account.NODE_MODE_AUTO_RR, null);
        List<Account> all = Arrays.asList(a3, a1, a2); // 列表顺序不影响结果

        assertEquals("N0", pool.resolveNodeForAccount(a1, all).name);
        assertEquals("N2", pool.resolveNodeForAccount(a2, all).name);
        assertEquals("N4", pool.resolveNodeForAccount(a3, all).name);
        // 重复解析结果稳定
        assertEquals("N2", pool.resolveNodeForAccount(a2, Arrays.asList(a1, a2, a3)).name);
    }

    @Test
    public void autoRoundRobinStaysStableWhenAccountsAreDeletedOrAdded() {
        NodePoolStore pool = poolOf(100, 100, 100);
        Account a1 = acct(1, Account.NODE_MODE_AUTO_RR, null);
        Account a2 = acct(2, Account.NODE_MODE_AUTO_RR, null);
        Account a3 = acct(3, Account.NODE_MODE_AUTO_RR, null);
        List<Account> three = Arrays.asList(a1, a2, a3);
        assertEquals("N0", pool.resolveNodeForAccount(a1, three).name);
        assertEquals("N1", pool.resolveNodeForAccount(a2, three).name);
        assertEquals("N2", pool.resolveNodeForAccount(a3, three).name);

        // 删除 a1：a2 / a3 不应该因此换节点（换节点 = 换出口 IP）
        List<Account> two = Arrays.asList(a2, a3);
        assertEquals("N1", pool.resolveNodeForAccount(a2, two).name);
        assertEquals("N2", pool.resolveNodeForAccount(a3, two).name);

        // 新增 a4：落到空出来的 N0，而不是和别人挤在一起
        Account a4 = acct(4, Account.NODE_MODE_AUTO_RR, null);
        List<Account> again = Arrays.asList(a2, a3, a4);
        assertEquals("N0", pool.resolveNodeForAccount(a4, again).name);
        assertEquals("N1", pool.resolveNodeForAccount(a2, again).name);
        assertEquals("N2", pool.resolveNodeForAccount(a3, again).name);
    }

    @Test
    public void autoRoundRobinBalancesWhenAccountsOutnumberNodes() {
        NodePoolStore pool = poolOf(100, 100, 100);
        List<Account> all = new java.util.ArrayList<>();
        for (int i = 1; i <= 7; i++) all.add(acct(i, Account.NODE_MODE_AUTO_RR, null));
        Map<String, Integer> counts = pool.getNodeUsageCounts(all);
        assertEquals(3, counts.size());
        int total = 0;
        for (int c : counts.values()) {
            assertTrue("each node carries 2 or 3 accounts, got " + counts, c == 2 || c == 3);
            total += c;
        }
        assertEquals(7, total);

        // 删掉 3 个后剩 4 个账号 / 3 个节点：最多 2 个共用一个节点
        all.remove(0);
        all.remove(0);
        all.remove(0);
        counts = pool.getNodeUsageCounts(all);
        for (int c : counts.values()) assertTrue(counts.toString(), c >= 1 && c <= 2);
    }

    @Test
    public void autoRoundRobinAvoidsNodesTakenByManualAccounts() {
        NodePoolStore pool = poolOf(100, 100, 100);
        Account manual = acct(1, Account.NODE_MODE_MANUAL, "N0");
        Account rr = acct(2, Account.NODE_MODE_AUTO_RR, null);
        assertEquals("N1", pool.resolveNodeForAccount(rr, Arrays.asList(manual, rr)).name);
    }

    @Test
    public void autoRoundRobinMovesAccountOffNodeThatDied() {
        NodePoolStore pool = poolOf(100, 100);
        Account a1 = acct(1, Account.NODE_MODE_AUTO_RR, null);
        Account a2 = acct(2, Account.NODE_MODE_AUTO_RR, null);
        List<Account> all = Arrays.asList(a1, a2);
        assertEquals("N0", pool.resolveNodeForAccount(a1, all).name);
        assertEquals("N1", pool.resolveNodeForAccount(a2, all).name);
        pool.updateDelay("N0", 0);
        assertEquals("N1", pool.resolveNodeForAccount(a1, all).name);
        assertEquals("N1", pool.resolveNodeForAccount(a2, all).name);
    }

    @Test
    public void autoRoundRobinAssignmentSurvivesRestart() {
        InMemoryKv kv = new InMemoryKv();
        NodePoolStore pool = new NodePoolStore(kv);
        pool.replaceNodes(ProxyNodeParser.parse(
                "trojan://p@a.example.com:443#A\ntrojan://p@b.example.com:443#B\ntrojan://p@c.example.com:443#C"), "");
        Account a1 = acct(1, Account.NODE_MODE_AUTO_RR, null);
        Account a2 = acct(2, Account.NODE_MODE_AUTO_RR, null);
        assertEquals("B", pool.resolveNodeForAccount(a2, Arrays.asList(a1, a2)).name);

        // 进程重启 + a1 被删除后，a2 仍然在 B
        NodePoolStore reopened = new NodePoolStore(kv);
        assertEquals("B", reopened.resolveNodeForAccount(a2, Collections.singletonList(a2)).name);
    }

    @Test
    public void nodeUsageCountsMatchResolvedNodes() {
        NodePoolStore pool = poolOf(200, 50, 0, -1);
        Account m1 = acct(1, Account.NODE_MODE_MANUAL, "N0");
        Account m2 = acct(2, Account.NODE_MODE_MANUAL, "N2");
        Account gone = acct(3, Account.NODE_MODE_MANUAL, "Deleted Node");
        Account f1 = acct(4, Account.NODE_MODE_AUTO_FAST, null);
        Account f2 = acct(5, Account.NODE_MODE_AUTO_FAST, null);
        Account rr = acct(6, Account.NODE_MODE_AUTO_RR, null);
        Account direct = acct(7, Account.NODE_MODE_PROXY, null);
        List<Account> all = Arrays.asList(m1, m2, gone, f1, f2, rr, direct);

        Map<String, Integer> counts = pool.getNodeUsageCounts(all);
        assertEquals(Arrays.asList("N0", "N1", "N2", "N3"), new java.util.ArrayList<>(counts.keySet()));

        Map<String, Integer> expected = new LinkedHashMap<>();
        for (String name : counts.keySet()) expected.put(name, 0);
        for (Account a : all) {
            ProxyNode n = pool.resolveNodeForAccount(a, all);
            if (n != null) expected.put(n.name, expected.get(n.name) + 1);
        }
        assertEquals(expected, counts);
        assertEquals(Integer.valueOf(1), counts.get("N0"));
        assertEquals(Integer.valueOf(3), counts.get("N1")); // f1 + f2 + rr（N0 已被手动占用）
        assertEquals(Integer.valueOf(1), counts.get("N2"));
        assertEquals(Integer.valueOf(0), counts.get("N3"));

        assertEquals(4, pool.getNodeUsageCounts(null).size());
        assertTrue(poolOf().getNodeUsageCounts(all).isEmpty());
    }

    // ------------------------------------------------------------------ Mihomo 配置 / 订阅拉取辅助

    @Test
    public void configSkipsDuplicateNamesAndDanglingListeners() {
        List<ProxyNode> nodes = new java.util.ArrayList<>(ProxyNodeParser.parse(
                "trojan://p@a.example.com:443#A\ntrojan://p@b.example.com:443#B"));
        ProxyNode dup = ProxyNodeParser.parseSingleUri("trojan://p@dup.example.com:443#A");
        nodes.add(dup);
        Map<String, Integer> ports = new LinkedHashMap<>();
        ports.put("A", 18100);
        ports.put("Ghost", 18101);
        String cfg = MihomoCoreManager.buildConfigYaml(nodes, ports);
        assertFalse(cfg.contains("dup.example.com"));
        assertFalse(cfg.contains("Ghost"));
        assertFalse(cfg.contains("18101"));
        assertTrue(cfg.contains("port: 18100"));
        assertTrue(cfg.endsWith("rules:\n  - MATCH,DIRECT\n"));

        String noListeners = MihomoCoreManager.buildConfigYaml(nodes, new LinkedHashMap<String, Integer>());
        assertFalse(noListeners.contains("listeners:"));
    }

    @Test
    public void listenerPortsStayStableAcrossReloads() {
        List<ProxyNode> nodes = ProxyNodeParser.parse(
                "trojan://p@a.example.com:443#A\ntrojan://p@b.example.com:443#B\ntrojan://p@c.example.com:443#C");
        java.util.Set<String> order = new java.util.LinkedHashSet<>(Arrays.asList("A", "B", "C"));
        Map<String, Integer> first = MihomoCoreManager.allocatePorts(order, nodes, null);
        assertEquals(Integer.valueOf(18100), first.get("A"));
        assertEquals(Integer.valueOf(18101), first.get("B"));
        assertEquals(Integer.valueOf(18102), first.get("C"));

        // A 被删除、优先级顺序变化、新增 D：B / C 的端口不变，D 复用空出来的端口
        List<ProxyNode> next = new java.util.ArrayList<>(nodes.subList(1, 3));
        next.add(ProxyNodeParser.parseSingleUri("trojan://p@d.example.com:443#D"));
        java.util.Set<String> order2 = new java.util.LinkedHashSet<>(Arrays.asList("D", "C", "B", "A"));
        Map<String, Integer> second = MihomoCoreManager.allocatePorts(order2, next, first);
        assertEquals(Integer.valueOf(18101), second.get("B"));
        assertEquals(Integer.valueOf(18102), second.get("C"));
        assertEquals(Integer.valueOf(18100), second.get("D"));
        assertFalse(second.containsKey("A"));
        assertEquals(3, new java.util.HashSet<>(second.values()).size());
    }

    @Test
    public void parsesMihomoConfigTestErrors() {
        String line = "time=\"2026-01-01T00:00:00Z\" level=error msg=\"proxy 12: unsupport proxy type: foo\"";
        assertEquals(12, MihomoCoreManager.badProxyIndex(line));
        assertEquals("proxy 12: unsupport proxy type: foo", MihomoCoreManager.logMessage(line));
        assertEquals(-1, MihomoCoreManager.badProxyIndex("yaml: line 3: mapping values are not allowed"));
        assertEquals(-1, MihomoCoreManager.badProxyIndex(null));
        assertEquals("plain text", MihomoCoreManager.logMessage("  plain text "));
    }

    @Test
    public void resolvesRedirectTargets() throws Exception {
        for (int code : new int[]{301, 302, 303, 307, 308}) assertTrue(MihomoCoreManager.isRedirect(code));
        for (int code : new int[]{200, 204, 304, 404, 500}) assertFalse(MihomoCoreManager.isRedirect(code));

        String base = "http://sub.example.com/api/v1/sub?token=abc";
        // http -> https 跨协议
        assertEquals("https://sub.example.com/api/v1/sub?token=abc",
                MihomoCoreManager.resolveRedirect(base, "https://sub.example.com/api/v1/sub?token=abc"));
        assertEquals("http://sub.example.com/new?x=1", MihomoCoreManager.resolveRedirect(base, "/new?x=1"));
        assertEquals("http://sub.example.com/api/v1/other", MihomoCoreManager.resolveRedirect(base, "other"));
        assertEquals("http://cdn.example.com/s", MihomoCoreManager.resolveRedirect(base, "//cdn.example.com/s"));
        assertEquals("http://plain.example.com/s",
                MihomoCoreManager.resolveRedirect("https://sub.example.com/a", " http://plain.example.com/s "));
        try {
            MihomoCoreManager.resolveRedirect(base, "clash://install-config?url=x");
            org.junit.Assert.fail("non-http redirect must be rejected");
        } catch (java.io.IOException expected) {
            assertTrue(expected.getMessage().contains(" / "));
        }
    }

    private static byte[] gzip(byte[] data) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(bos)) {
            gz.write(data);
        }
        return bos.toByteArray();
    }

    @Test
    public void decodesGzipDeflateAndBomSubscriptionBodies() throws Exception {
        String text = "proxies:\n  - {name: 香港, type: ss, server: a.example.com, port: 1, cipher: aes-128-gcm, password: x}\n";
        byte[] plain = text.getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[plain.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(plain, 0, withBom, 3, plain.length);

        assertEquals(text, MihomoCoreManager.decodeSubscriptionBody(plain, null));
        assertEquals(text, MihomoCoreManager.decodeSubscriptionBody(withBom, null));
        assertEquals(text, MihomoCoreManager.decodeSubscriptionBody(gzip(withBom), "gzip"));
        // 服务端没声明 Content-Encoding 但内容其实是 gzip
        assertEquals(text, MihomoCoreManager.decodeSubscriptionBody(gzip(plain), null));
        // 声明了 gzip 但已经被透明解压过
        assertEquals(text, MihomoCoreManager.decodeSubscriptionBody(plain, "gzip"));

        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.util.zip.DeflaterOutputStream d = new java.util.zip.DeflaterOutputStream(bos)) {
            d.write(plain);
        }
        assertEquals(text, MihomoCoreManager.decodeSubscriptionBody(bos.toByteArray(), "deflate"));

        assertEquals("", MihomoCoreManager.decodeSubscriptionBody(new byte[0], "gzip"));
        assertEquals("", MihomoCoreManager.decodeSubscriptionBody(null, null));
        assertEquals(1, ProxyNodeParser.parse(MihomoCoreManager.decodeSubscriptionBody(gzip(withBom), "gzip")).size());
    }

    @Test
    public void describesHttpAndNetworkErrorsBilingually() {
        assertTrue(MihomoCoreManager.describeHttpError(404).startsWith("HTTP 404"));
        assertTrue(MihomoCoreManager.describeHttpError(404).contains("not found"));
        assertTrue(MihomoCoreManager.describeHttpError(403).contains("拒绝"));
        assertTrue(MihomoCoreManager.describeHttpError(429).contains("频繁"));
        assertTrue(MihomoCoreManager.describeHttpError(502).contains("unavailable"));
        assertTrue(MihomoCoreManager.describeHttpError(500).contains("Server error"));
        assertTrue(MihomoCoreManager.describeHttpError(418).startsWith("HTTP 418"));

        assertTrue(MihomoCoreManager.describeNetworkError(new java.net.UnknownHostException("x"), "sub.example.com")
                .getMessage().contains("sub.example.com"));
        assertTrue(MihomoCoreManager.describeNetworkError(new java.net.SocketTimeoutException(), "h")
                .getMessage().contains("timed out"));
        assertTrue(MihomoCoreManager.describeNetworkError(new javax.net.ssl.SSLHandshakeException("bad cert"), "h")
                .getMessage().contains("TLS"));
        assertTrue(MihomoCoreManager.describeNetworkError(new java.net.ConnectException("refused"), "h")
                .getMessage().contains("refused"));
        java.io.IOException own = new java.io.IOException("HTTP 404：x");
        assertTrue(own == MihomoCoreManager.describeNetworkError(own, "h"));

        assertTrue(MihomoCoreManager.looksLikeHtml("\n <!DOCTYPE html><html>"));
        assertTrue(MihomoCoreManager.looksLikeHtml("<html><head>"));
        assertFalse(MihomoCoreManager.looksLikeHtml("proxies:\n  - name: <html>"));
    }

    @Test
    public void fetchSubscriptionRejectsBadUrlsWithoutNetwork() {
        String[] bad = {null, "", "   ", "ftp://example.com/sub", "not a url"};
        for (String url : bad) {
            try {
                MihomoCoreManager.fetchSubscription(url);
                org.junit.Assert.fail("expected failure for " + url);
            } catch (Exception e) {
                assertTrue(String.valueOf(url), e instanceof java.io.IOException);
                assertTrue(e.getMessage(), e.getMessage().contains(" / "));
            }
        }
    }

    /** 极简本机 HTTP 服务（android.jar 里没有 com.sun.net.httpserver）。 */
    private static final class TinyHttpServer implements AutoCloseable {
        final java.net.ServerSocket socket;
        final Map<String, byte[]> responses = new HashMap<>();

        TinyHttpServer() throws Exception {
            socket = new java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
            Thread t = new Thread(() -> {
                while (!socket.isClosed()) {
                    try (java.net.Socket c = socket.accept()) {
                        java.io.BufferedReader r = new java.io.BufferedReader(
                                new java.io.InputStreamReader(c.getInputStream(), StandardCharsets.ISO_8859_1));
                        String requestLine = r.readLine();
                        String line;
                        while ((line = r.readLine()) != null && !line.isEmpty()) {
                            // skip headers
                        }
                        String path = requestLine == null ? "" : requestLine.split(" ")[1];
                        int q = path.indexOf('?');
                        if (q >= 0) path = path.substring(0, q);
                        byte[] resp = responses.get(path);
                        if (resp == null) resp = response("404 Not Found", new byte[0]);
                        c.getOutputStream().write(resp);
                        c.getOutputStream().flush();
                    } catch (Exception ignored) {
                    }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        int port() {
            return socket.getLocalPort();
        }

        static byte[] response(String status, byte[] body, String... headers) {
            StringBuilder head = new StringBuilder("HTTP/1.1 ").append(status).append("\r\n");
            for (String h : headers) head.append(h).append("\r\n");
            head.append("Content-Length: ").append(body.length).append("\r\nConnection: close\r\n\r\n");
            byte[] h = head.toString().getBytes(StandardCharsets.ISO_8859_1);
            byte[] out = new byte[h.length + body.length];
            System.arraycopy(h, 0, out, 0, h.length);
            System.arraycopy(body, 0, out, h.length, body.length);
            return out;
        }

        void redirect(String path, int code, String location) {
            responses.put(path, response(code + " Redirect", new byte[0], "Location: " + location));
        }

        @Override
        public void close() throws Exception {
            socket.close();
        }
    }

    @Test
    public void fetchSubscriptionFollowsRedirectsAndDecodesGzip() throws Exception {
        final String body = "trojan://p@a.example.com:443#HK\n";
        byte[] gz = gzip(("\uFEFF" + body).getBytes(StandardCharsets.UTF_8));
        int port;
        try (TinyHttpServer server = new TinyHttpServer()) {
            port = server.port();
            String base = "http://127.0.0.1:" + port;
            server.redirect("/start", 301, "/hop2?token=a%20b");
            server.redirect("/hop2", 307, base + "/hop3");
            server.redirect("/hop3", 308, "final");
            server.redirect("/loop", 302, "/loop");
            server.responses.put("/final", TinyHttpServer.response("200 OK", gz,
                    "Content-Encoding: gzip", "Subscription-Userinfo: upload=1; download=2; total=3; expire=4"));
            server.responses.put("/html", TinyHttpServer.response("200 OK",
                    "<!DOCTYPE html><html><body>Just a moment...</body></html>".getBytes(StandardCharsets.UTF_8)));
            server.responses.put("/empty", TinyHttpServer.response("200 OK", new byte[0]));

            assertEquals(body, MihomoCoreManager.fetchSubscription("  " + base + "/start  "));
            assertEquals("upload=1; download=2; total=3; expire=4", MihomoCoreManager.getLastSubscriptionUserInfo());
            assertEquals(1, ProxyNodeParser.parse(MihomoCoreManager.fetchSubscription(base + "/start")).size());

            assertFetchFails(base + "/loop", "Too many redirects");
            assertFetchFails(base + "/gone", "HTTP 404");
            assertFetchFails(base + "/html", "HTML page");
            assertFetchFails(base + "/empty", "empty body");
        }
        // 端口已关闭 -> 连接被拒绝，报错里带主机名与中英文说明
        assertFetchFails("http://127.0.0.1:" + port + "/start", "127.0.0.1");
    }

    private static void assertFetchFails(String url, String expectedFragment) {
        try {
            MihomoCoreManager.fetchSubscription(url);
            org.junit.Assert.fail("expected failure for " + url);
        } catch (Exception e) {
            assertTrue(e.getClass() + ": " + e.getMessage(),
                    e.getMessage() != null && e.getMessage().contains(expectedFragment));
        }
    }

    private static final class InMemoryKv implements KeyValueStore {
        private final Map<String, Object> map = new HashMap<>();

        @Override
        public String getString(String key, String defValue) {
            Object v = map.get(key);
            return v instanceof String ? (String) v : defValue;
        }

        @Override
        public long getLong(String key, long defValue) {
            Object v = map.get(key);
            return v instanceof Long ? (Long) v : defValue;
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            Object v = map.get(key);
            return v instanceof Boolean ? (Boolean) v : defValue;
        }

        @Override
        public void putString(String key, String value) {
            map.put(key, value);
        }

        @Override
        public void putLong(String key, long value) {
            map.put(key, value);
        }

        @Override
        public void putBoolean(String key, boolean value) {
            map.put(key, value);
        }

        @Override
        public void putAll(Map<String, Object> values) {
            map.putAll(values);
        }
    }
}
