package com.seekstars.muselauncher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 代理节点池持久化与账号自动/手动分配策略（支持 JVM 单元测试）。
 */
public final class NodePoolStore {

    private static final String PREF = "ai_launcher_nodes";
    private static final String KEY_SUB_URL = "subscription_url";
    private static final String KEY_NODES = "nodes_json";
    private static final String KEY_RR_ASSIGN = "rr_assignments_json";

    private final KeyValueStore kv;
    private String subscriptionUrl = "";
    private final List<ProxyNode> nodes = new ArrayList<>();

    public NodePoolStore(Context ctx) {
        this(new SharedPreferencesStore(ctx, PREF));
    }

    NodePoolStore(KeyValueStore kv) {
        this.kv = kv;
        load();
    }

    private synchronized void load() {
        subscriptionUrl = kv.getString(KEY_SUB_URL, "");
        if (subscriptionUrl == null) subscriptionUrl = "";
        nodes.clear();
        String raw = kv.getString(KEY_NODES, null);
        if (raw == null || raw.trim().isEmpty()) return;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                ProxyNode n = ProxyNode.fromJson(arr.optJSONObject(i));
                if (n != null) nodes.add(n);
            }
        } catch (Exception ignored) {
        }
    }

    private synchronized void save() {
        JSONArray arr = new JSONArray();
        for (ProxyNode n : nodes) arr.put(n.toJson());
        kv.putString(KEY_SUB_URL, subscriptionUrl);
        kv.putString(KEY_NODES, arr.toString());
    }

    public synchronized String getSubscriptionUrl() {
        return subscriptionUrl;
    }

    public synchronized void setSubscriptionUrl(String url) {
        this.subscriptionUrl = url != null ? url.trim() : "";
        save();
    }

    public synchronized List<ProxyNode> list() {
        return Collections.unmodifiableList(new ArrayList<>(nodes));
    }

    public synchronized int size() {
        return nodes.size();
    }

    public synchronized void replaceNodes(List<ProxyNode> incoming, String subUrl) {
        nodes.clear();
        if (incoming != null) nodes.addAll(incoming);
        if (subUrl != null) this.subscriptionUrl = subUrl.trim();
        save();
    }

    public synchronized void appendNodes(List<ProxyNode> incoming) {
        if (incoming == null || incoming.isEmpty()) return;
        Map<String, ProxyNode> byName = new LinkedHashMap<>();
        for (ProxyNode existing : nodes) byName.put(existing.name, existing);
        for (ProxyNode n : incoming) byName.put(n.name, n);
        nodes.clear();
        nodes.addAll(byName.values());
        save();
    }

    public synchronized void clear() {
        nodes.clear();
        subscriptionUrl = "";
        save();
    }

    public synchronized ProxyNode findByName(String name) {
        if (name == null || name.isEmpty()) return null;
        for (ProxyNode n : nodes) {
            if (name.equals(n.name)) return n;
        }
        return null;
    }

    public synchronized void updateDelay(String nodeName, int delayMs) {
        for (ProxyNode n : nodes) {
            if (n.name.equals(nodeName)) {
                n.delayMs = delayMs;
                break;
            }
        }
    }

    public synchronized void persist() {
        save();
    }

    /**
     * 按账号的 nodeMode（manual / auto_rr / auto_fast）解析出实际应使用的节点。
     * 若 nodeMode 为 proxy 或节点池为空，返回 null。
     */
    public synchronized ProxyNode resolveNodeForAccount(Account account, List<Account> allAccounts) {
        if (account == null || nodes.isEmpty()) return null;
        String mode = account.nodeMode != null ? account.nodeMode : Account.NODE_MODE_PROXY;
        if (Account.NODE_MODE_MANUAL.equals(mode)) return findByName(account.nodeName);
        if (Account.NODE_MODE_AUTO_FAST.equals(mode)) return fastestNode();
        if (Account.NODE_MODE_AUTO_RR.equals(mode)) {
            return findByName(assignRoundRobin(account, allAccounts).get(account.id));
        }
        return null;
    }

    /**
     * 统计每个节点当前被多少个账号使用（按 resolveNodeForAccount 的结果）。
     * 返回的 Map 按节点池顺序包含所有节点，没人用的节点计数为 0。
     */
    public synchronized Map<String, Integer> getNodeUsageCounts(List<Account> accounts) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (ProxyNode n : nodes) counts.put(n.name, 0);
        if (accounts == null || nodes.isEmpty()) return counts;
        Map<Long, String> rr = null;
        ProxyNode fastest = null;
        for (Account a : accounts) {
            if (a == null || a.nodeMode == null) continue;
            String name = null;
            if (Account.NODE_MODE_MANUAL.equals(a.nodeMode)) {
                name = a.nodeName;
            } else if (Account.NODE_MODE_AUTO_FAST.equals(a.nodeMode)) {
                if (fastest == null) fastest = fastestNode();
                name = fastest != null ? fastest.name : null;
            } else if (Account.NODE_MODE_AUTO_RR.equals(a.nodeMode)) {
                if (rr == null) rr = assignRoundRobin(a, accounts);
                name = rr.get(a.id);
            }
            Integer old = name != null ? counts.get(name) : null;
            if (old != null) counts.put(name, old + 1);
        }
        return counts;
    }

    /** 自动分配的候选：先过滤机场信息占位节点（全为信息节点时回退）；再按已测通 > 未测 > 全部。 */
    private List<ProxyNode> autoCandidates() {
        List<ProxyNode> usable = new ArrayList<>();
        for (ProxyNode n : nodes) {
            if (!n.isInfoNode()) usable.add(n);
        }
        List<ProxyNode> pool = usable.isEmpty() ? nodes : usable;
        List<ProxyNode> alive = new ArrayList<>();
        List<ProxyNode> untested = new ArrayList<>();
        for (ProxyNode n : pool) {
            if (n.isAlive()) alive.add(n);
            else if (n.isUntested()) untested.add(n);
        }
        return !alive.isEmpty() ? alive : (!untested.isEmpty() ? untested : pool);
    }

    /** auto_fast：延迟最低的已测通节点 > 第一个未测节点 > 第一个超时节点。 */
    private ProxyNode fastestNode() {
        if (nodes.isEmpty()) return null;
        List<ProxyNode> candidates = autoCandidates();
        ProxyNode best = candidates.get(0);
        for (ProxyNode n : candidates) {
            if (n.isAlive() && (!best.isAlive() || n.delayMs < best.delayMs)) best = n;
        }
        return best;
    }

    /**
     * auto_rr 分配（账号 id -> 节点名）。
     * - 粘性：账号已有的分配只要节点仍可用且不超载就保持不变，所以增删别的账号不会让它换节点；
     * - 均衡：每个节点最多承载 ceil(账号数 / 候选节点数) 个 auto_rr 账号；
     * - 尽量独占：新账号按 id 顺序依次落到当前占用最少的节点（手动绑定的账号也算占用）。
     * 分配结果持久化，重启后与另一个 Activity 里的实例保持一致。
     */
    private Map<Long, String> assignRoundRobin(Account subject, List<Account> allAccounts) {
        // 以传入的 subject 为准（配置页预览时它可能尚未保存，或 nodeMode 与列表中的旧值不同）
        Map<Long, Account> byId = new TreeMap<>();
        if (allAccounts != null) {
            for (Account a : allAccounts) {
                if (a != null) byId.put(a.id, a);
            }
        }
        if (subject != null) byId.put(subject.id, subject);

        List<ProxyNode> candidates = autoCandidates();
        Map<String, Integer> load = new LinkedHashMap<>();
        for (ProxyNode n : candidates) load.put(n.name, 0);
        List<Long> rrIds = new ArrayList<>();
        for (Account a : byId.values()) {
            if (Account.NODE_MODE_AUTO_RR.equals(a.nodeMode)) {
                rrIds.add(a.id);
            } else if (Account.NODE_MODE_MANUAL.equals(a.nodeMode) && load.containsKey(a.nodeName)) {
                load.put(a.nodeName, load.get(a.nodeName) + 1);
            }
        }

        Map<Long, String> sticky = loadAssignments();
        Map<Long, String> result = new LinkedHashMap<>();
        if (rrIds.isEmpty() || candidates.isEmpty()) return result;
        int cap = (rrIds.size() + candidates.size() - 1) / candidates.size();
        Map<String, Integer> rrLoad = new HashMap<>();
        for (Long id : rrIds) {
            String prev = sticky.get(id);
            if (prev == null || !load.containsKey(prev)) continue;
            int used = rrLoad.containsKey(prev) ? rrLoad.get(prev) : 0;
            if (used >= cap) continue;
            rrLoad.put(prev, used + 1);
            load.put(prev, load.get(prev) + 1);
            result.put(id, prev);
        }
        for (Long id : rrIds) {
            if (result.containsKey(id)) continue;
            String pick = null;
            int pickLoad = Integer.MAX_VALUE;
            for (Map.Entry<String, Integer> e : load.entrySet()) {
                int used = rrLoad.containsKey(e.getKey()) ? rrLoad.get(e.getKey()) : 0;
                if (used < cap && e.getValue() < pickLoad) {
                    pick = e.getKey();
                    pickLoad = e.getValue();
                }
            }
            if (pick == null) pick = candidates.get(0).name;
            rrLoad.put(pick, (rrLoad.containsKey(pick) ? rrLoad.get(pick) : 0) + 1);
            load.put(pick, load.get(pick) + 1);
            result.put(id, pick);
        }

        // 只清理已删除账号的粘性记录；暂时切到别的模式的账号保留记录，切回 auto_rr 时优先回到原节点
        Map<Long, String> toSave = new LinkedHashMap<>();
        for (Map.Entry<Long, String> e : sticky.entrySet()) {
            if (allAccounts == null || byId.containsKey(e.getKey())) toSave.put(e.getKey(), e.getValue());
        }
        toSave.putAll(result);
        if (!toSave.equals(sticky)) saveAssignments(toSave);
        return result;
    }

    private Map<Long, String> loadAssignments() {
        Map<Long, String> out = new LinkedHashMap<>();
        String raw = kv.getString(KEY_RR_ASSIGN, null);
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONObject o = new JSONObject(raw);
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = o.optString(k, "");
                if (!v.isEmpty()) out.put(Long.parseLong(k), v);
            }
        } catch (Exception ignored) {
            out.clear();
        }
        return out;
    }

    private void saveAssignments(Map<Long, String> assignments) {
        JSONObject o = new JSONObject();
        try {
            for (Map.Entry<Long, String> e : assignments.entrySet()) {
                o.put(String.valueOf(e.getKey()), e.getValue());
            }
        } catch (Exception ignored) {
        }
        kv.putString(KEY_RR_ASSIGN, o.toString());
    }
}
