package com.seekstars.muselauncher;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

import javax.net.ssl.SSLException;

/**
 * 内置 mihomo 代理核心进程管理器：
 * - 从 nativeLibraryDir 启动 libmihomo.so（Android 10+ SELinux 允许 execve）
 * - 为每个活跃节点分配独立本地 127.0.0.1:<port> mixed 入站，确保多账号各自走独立节点
 * - 通过 127.0.0.1:19090 REST API 支持热重载与节点真实延迟测速
 * - 保留核心最近的输出（getLastCoreLog），核心意外退出时自动拉起
 */
public final class MihomoCoreManager {

    private static final int CONTROLLER_PORT = 19090;
    private static final int LISTENER_BASE_PORT = 18100;
    private static final int MAX_LISTENERS = 64;
    /** 与 FlClash / Clash Meta 一致使用 HTTP 204，避免额外远端 TLS 握手拉高测速延迟 */
    static final String DELAY_TEST_URL = "http://www.gstatic.com/generate_204";

    private static final int LOG_CAPACITY = 30;
    private static final int LOG_LINE_MAX = 400;
    /** 一份订阅里最多自动剔除多少个 mihomo 不认识的节点 */
    private static final int MAX_DROPPED_NODES = 20;
    private static final long READY_TIMEOUT_MS = 5000L;
    /** 启动后轮询 controller 的间隔：前几次很短（冷启动通常几百毫秒内就绪），之后退避到 250ms */
    private static final long[] READY_BACKOFF_MS = {30L, 50L, 80L, 80L, 100L, 100L, 150L, 150L};
    private static final long READY_BACKOFF_MAX_MS = 250L;
    private static final String[] PROXY_ENV_VARS = {
            "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"};
    private static final int HEALTH_TIMEOUT_MS = 2500;
    private static final int MAX_FAILOVER_ATTEMPTS = 4;
    /** 运行不足这么久就退出，视为启动失败而不是意外崩溃，不自动重启 */
    private static final long MIN_UPTIME_FOR_RESTART_MS = 3000L;
    private static final int MAX_RESTARTS_PER_WINDOW = 3;
    private static final long RESTART_WINDOW_MS = 60_000L;

    private static final int DELAY_POOL_SIZE = 8;
    private static final int DELAY_TIMEOUT_MS = 3000;
    private static final long DELAY_TOTAL_BUDGET_MS = 30_000L;

    private static final int MAX_REDIRECTS = 8;
    private static final int MAX_BODY_BYTES = 8 * 1024 * 1024;
    private static final Pattern BAD_PROXY = Pattern.compile("proxy (\\d+):");

    private static MihomoCoreManager instance;

    private Process process;
    private long processStartedAt;
    /** 上一次根据节点池拼出的配置（校验前），用于判断是否需要重新校验/重载 */
    private String lastConfigYaml = "";
    private final Map<String, Integer> nodePortMap = new LinkedHashMap<>();

    private File lastBin;
    private File lastWorkDir;
    private File lastConfigFile;
    private final ArrayDeque<Long> restartTimes = new ArrayDeque<>();

    private final ArrayDeque<String> coreLog = new ArrayDeque<>();
    private volatile String lastError = "";
    private static volatile String lastSubscriptionUserInfo = "";

    private MihomoCoreManager() {
    }

    public static synchronized MihomoCoreManager get() {
        if (instance == null) instance = new MihomoCoreManager();
        return instance;
    }

    public boolean isBinaryAvailable(Context ctx) {
        return getBinaryFile(ctx).exists();
    }

    private File getBinaryFile(Context ctx) {
        return new File(ctx.getApplicationInfo().nativeLibraryDir, "libmihomo.so");
    }

    public synchronized boolean isRunning() {
        return process != null && process.isAlive();
    }

    /** 核心进程存活且控制端口能正常应答。会发起一次本机 HTTP 请求，请勿在主线程调用。 */
    public boolean isHealthy() {
        return isRunning() && isControllerReady();
    }

    /**
     * 健康检查：核心意外退出（或控制端口失去响应）时用最后一份已校验的配置重新拉起。
     * 在后台线程调用；从未启动过或已被 stop() 时返回 false。
     */
    public synchronized boolean ensureHealthy() {
        if (isRunning() && isControllerReady()) return true;
        if (lastBin == null || lastConfigFile == null || !lastConfigFile.exists()) return false;
        appendLog("[launcher] core not healthy, restarting");
        stopAndWait();
        return startProcess(lastBin, lastWorkDir, lastConfigFile);
    }

    /** mihomo 最近约 30 行 stdout/stderr（含启动器自己记录的诊断行），用于在界面上展示失败原因。 */
    public String getLastCoreLog() {
        synchronized (coreLog) {
            StringBuilder sb = new StringBuilder();
            for (String line : coreLog) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
            return sb.toString();
        }
    }

    /** 最近一次启动/校验/重载失败的一句话原因；成功后清空。 */
    public String getLastError() {
        return lastError;
    }

    private void appendLog(String line) {
        if (line == null) return;
        String t = line.trim();
        if (t.isEmpty()) return;
        if (t.length() > LOG_LINE_MAX) t = t.substring(0, LOG_LINE_MAX) + "…";
        synchronized (coreLog) {
            while (coreLog.size() >= LOG_CAPACITY) coreLog.pollFirst();
            coreLog.addLast(t);
        }
    }

    private void fail(String message) {
        lastError = message;
        appendLog("[launcher] " + message);
    }

    /**
     * 同步节点配置并确保 mihomo 核心正在运行（在后台线程调用）。
     * 返回 true 表示核心就绪。
     */
    public synchronized boolean syncAndEnsureRunning(
            Context ctx, List<ProxyNode> allNodes, List<Account> accounts, NodePoolStore poolStore) {
        if (allNodes == null || allNodes.isEmpty()) {
            stop();
            nodePortMap.clear();
            lastConfigYaml = "";
            return false;
        }
        File bin = getBinaryFile(ctx);
        if (!bin.exists()) {
            fail("未找到内置代理核心 libmihomo.so / bundled core binary missing");
            return false;
        }

        // 确定需要分配独立本地端口的节点：优先所有账号绑定/分配到的节点，其次池中前 N 个节点
        Set<String> prioritized = new LinkedHashSet<>();
        if (accounts != null && poolStore != null) {
            for (Account a : accounts) {
                ProxyNode resolved = poolStore.resolveNodeForAccount(a, accounts);
                if (resolved != null) prioritized.add(resolved.name);
            }
        }
        for (ProxyNode n : allNodes) {
            if (prioritized.size() >= MAX_LISTENERS) break;
            prioritized.add(n.name);
        }

        List<ProxyNode> usable = new ArrayList<>(allNodes);
        Map<String, Integer> nextMap = allocatePorts(prioritized, usable, nodePortMap);
        String yaml = buildConfigYaml(usable, nextMap);
        File workDir = new File(ctx.getFilesDir(), "mihomo");
        if (!workDir.exists()) workDir.mkdirs();
        File configFile = new File(workDir, "config.yaml");

        boolean configChanged = !yaml.equals(lastConfigYaml) || !configFile.exists();
        if (configChanged) {
            // 先写到临时文件并用 `mihomo -t` 校验；校验通过才替换正在使用的配置，
            // 这样一份坏订阅不会把还在正常工作的核心搞挂。
            File candidate = new File(workDir, "config.candidate.yaml");
            String candidateYaml = yaml;
            int dropped = 0;
            while (true) {
                if (!writeUtf8(candidate, candidateYaml)) {
                    fail("写入配置失败 / cannot write config: " + candidate.getAbsolutePath());
                    return false;
                }
                String problem = testConfig(bin, workDir, candidate);
                if (problem == null) break;
                int badIndex = badProxyIndex(problem);
                List<ProxyNode> emitted = emittedNodes(usable);
                if (badIndex < 0 || badIndex >= emitted.size() || dropped >= MAX_DROPPED_NODES
                        || emitted.size() <= 1) {
                    candidate.delete();
                    fail("配置校验失败 / config rejected: " + problem);
                    return false;
                }
                // mihomo 不认识的节点（协议/参数不支持）只剔除它自己，其余节点照常可用
                ProxyNode bad = emitted.get(badIndex);
                appendLog("[launcher] skip node \"" + bad.name + "\": " + problem);
                usable.remove(bad);
                dropped++;
                nextMap = allocatePorts(prioritized, usable, nodePortMap);
                candidateYaml = buildConfigYaml(usable, nextMap);
            }
            if (!candidate.renameTo(configFile)) {
                if (!writeUtf8(configFile, candidateYaml)) {
                    fail("写入配置失败 / cannot write config: " + configFile.getAbsolutePath());
                    return false;
                }
                candidate.delete();
            }
            lastConfigYaml = yaml;
            nodePortMap.clear();
            nodePortMap.putAll(nextMap);
        }
        lastBin = bin;
        lastWorkDir = workDir;
        lastConfigFile = configFile;

        if (isRunning()) {
            if (!configChanged && isControllerReady()) return true;
            if (reloadViaApi(configFile.getAbsolutePath())) {
                lastError = "";
                return true;
            }
            stopAndWait();
        }

        return startProcess(bin, workDir, configFile);
    }

    public synchronized String getLocalProxyForNode(String nodeName) {
        if (nodeName == null || nodeName.isEmpty()) return "";
        Integer port = nodePortMap.get(nodeName);
        if (port == null) return "";
        return "http://127.0.0.1:" + port;
    }

    /** 会被写进配置的节点（有内容且名称不重复），顺序与 mihomo 报错里的 "proxy N" 下标一致。 */
    private static List<ProxyNode> emittedNodes(List<ProxyNode> allNodes) {
        List<ProxyNode> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (allNodes == null) return out;
        for (ProxyNode n : allNodes) {
            if (n == null || n.name == null || n.yamlBlock == null || n.yamlBlock.trim().isEmpty()) continue;
            if (seen.add(n.name)) out.add(n);
        }
        return out;
    }

    /**
     * 给节点分配本地端口。已有端口的节点保持原端口不变，
     * 这样增删节点/账号后热重载不会让其它账号正在使用的本地代理地址发生变化。
     */
    static Map<String, Integer> allocatePorts(
            Set<String> prioritized, List<ProxyNode> usable, Map<String, Integer> previous) {
        Set<String> valid = new HashSet<>();
        for (ProxyNode n : emittedNodes(usable)) valid.add(n.name);
        Map<String, Integer> next = new LinkedHashMap<>();
        Set<Integer> taken = new HashSet<>();
        List<String> pending = new ArrayList<>();
        for (String name : prioritized) {
            if (!valid.contains(name) || next.containsKey(name)) continue;
            if (next.size() + pending.size() >= MAX_LISTENERS) break;
            Integer old = previous != null ? previous.get(name) : null;
            if (old != null && old >= LISTENER_BASE_PORT && old < LISTENER_BASE_PORT + MAX_LISTENERS
                    && taken.add(old)) {
                next.put(name, old);
            } else {
                pending.add(name);
            }
        }
        int port = LISTENER_BASE_PORT;
        for (String name : pending) {
            while (taken.contains(port)) port++;
            taken.add(port);
            next.put(name, port);
        }
        return next;
    }

    /**
     * 拼装 mihomo 配置：每个活跃节点绑定一个独立的 mixed 入站端口，无需外部 GeoIP 数据库。
     * 重名节点只保留第一个、指向不存在节点的入站会被跳过（两者都会让 mihomo 拒绝整份配置）。
     */
    static String buildConfigYaml(List<ProxyNode> allNodes, Map<String, Integer> listenerPorts) {
        StringBuilder sb = new StringBuilder();
        sb.append("allow-lan: false\n");
        sb.append("mode: rule\n");
        sb.append("log-level: warning\n");
        sb.append("ipv6: false\n");
        sb.append("unified-delay: true\n");
        sb.append("tcp-concurrent: true\n");
        sb.append("external-controller: 127.0.0.1:").append(CONTROLLER_PORT).append('\n');
        sb.append("geodata-mode: false\n");
        sb.append("dns:\n");
        sb.append("  enable: true\n");
        sb.append("  ipv6: false\n");
        sb.append("  enhanced-mode: redir-host\n");
        sb.append("  default-nameserver:\n");
        sb.append("    - 223.5.5.5\n");
        sb.append("    - 119.29.29.29\n");
        sb.append("    - 8.8.8.8\n");
        sb.append("  proxy-server-nameserver:\n");
        sb.append("    - 223.5.5.5\n");
        sb.append("    - 119.29.29.29\n");
        sb.append("    - 8.8.8.8\n");
        sb.append("  nameserver:\n");
        sb.append("    - 223.5.5.5\n");
        sb.append("    - 119.29.29.29\n");
        sb.append("    - https://dns.alidns.com/dns-query\n");
        sb.append("    - https://doh.pub/dns-query\n");
        sb.append("proxies:\n");
        Set<String> names = new HashSet<>();
        for (ProxyNode n : emittedNodes(allNodes)) {
            names.add(n.name);
            sb.append(n.yamlBlock).append('\n');
        }
        if (listenerPorts != null && !listenerPorts.isEmpty()) {
            StringBuilder ls = new StringBuilder();
            int idx = 0;
            for (Map.Entry<String, Integer> e : listenerPorts.entrySet()) {
                if (!names.contains(e.getKey()) || e.getValue() == null) continue;
                ls.append("  - name: in-").append(idx++).append('\n');
                ls.append("    type: mixed\n");
                ls.append("    port: ").append(e.getValue()).append('\n');
                ls.append("    listen: 127.0.0.1\n");
                ls.append("    proxy: ").append(ProxyNodeParser.yamlQuote(e.getKey())).append('\n');
            }
            if (ls.length() > 0) sb.append("listeners:\n").append(ls);
        }
        sb.append("rules:\n");
        sb.append("  - MATCH,DIRECT\n");
        return sb.toString();
    }

    static int badProxyIndex(String testOutput) {
        if (testOutput == null) return -1;
        Matcher m = BAD_PROXY.matcher(testOutput);
        if (!m.find()) return -1;
        try {
            return Integer.parseInt(m.group(1));
        } catch (Exception e) {
            return -1;
        }
    }

    /** 从 mihomo 的 logrus 行里取出 msg="..." 的内容，取不到返回原文。 */
    static String logMessage(String line) {
        if (line == null) return "";
        int i = line.indexOf("msg=\"");
        if (i < 0) return line.trim();
        int end = line.lastIndexOf('"');
        if (end <= i + 5) return line.trim();
        return line.substring(i + 5, end).replace("\\\"", "\"");
    }

    /**
     * 用 `mihomo -t` 校验配置。返回 null 表示通过（或无法执行校验，此时不阻塞启动），
     * 否则返回 mihomo 给出的错误原因。
     */
    private String testConfig(File bin, File workDir, File configFile) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    bin.getAbsolutePath(), "-t",
                    "-d", workDir.getAbsolutePath(),
                    "-f", configFile.getAbsolutePath());
            pb.directory(workDir);
            pb.redirectErrorStream(true);
            p = pb.start();
            final Process proc = p;
            final List<String> lines = new ArrayList<>();
            Thread reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        synchronized (lines) {
                            if (lines.size() < 200) lines.add(line);
                        }
                    }
                } catch (Exception ignored) {
                }
            }, "mihomo-test");
            reader.setDaemon(true);
            reader.start();
            if (!p.waitFor(8, TimeUnit.SECONDS)) {
                appendLog("[launcher] config test timed out, skipping validation");
                return null;
            }
            reader.join(500L);
            if (p.exitValue() == 0) return null;
            String reason = "";
            synchronized (lines) {
                for (String line : lines) {
                    if (line.contains("level=error") || line.contains("level=fatal")) {
                        reason = logMessage(line);
                        break;
                    }
                }
                if (reason.isEmpty() && !lines.isEmpty()) reason = logMessage(lines.get(lines.size() - 1));
            }
            return reason.isEmpty() ? "exit " + p.exitValue() : reason;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            appendLog("[launcher] config test unavailable: " + e);
            return null;
        } finally {
            if (p != null && p.isAlive()) p.destroyForcibly();
        }
    }

    private boolean startProcess(File bin, File workDir, File configFile) {
        try {
            if (isPortOpen(CONTROLLER_PORT)) {
                appendLog("[launcher] port " + CONTROLLER_PORT + " is already in use before start");
            }
            ProcessBuilder pb = new ProcessBuilder(
                    bin.getAbsolutePath(),
                    "-d", workDir.getAbsolutePath(),
                    "-f", configFile.getAbsolutePath());
            pb.directory(workDir);
            pb.redirectErrorStream(true);
            clearProxyEnv(pb.environment());
            process = pb.start();
            processStartedAt = System.currentTimeMillis();
            // 异步读取 stdout/stderr：既避免缓冲区阻塞，也把最近的输出留给 getLastCoreLog()
            final Process p = process;
            Thread drainer = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        appendLog(line);
                    }
                } catch (Exception ignored) {
                }
                int code = -1;
                try {
                    code = p.waitFor();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                onProcessExit(p, code);
            }, "mihomo-log");
            drainer.setDaemon(true);
            drainer.start();

            // 等待 controller 真正能应答（而不只是端口被占用）
            long deadline = System.currentTimeMillis() + READY_TIMEOUT_MS;
            int attempt = 0;
            while (System.currentTimeMillis() < deadline) {
                if (!p.isAlive()) {
                    process = null;
                    fail("代理核心启动后立即退出 / core exited on start (exit " + exitCodeOf(p) + ")"
                            + lastCoreLineSuffix());
                    return false;
                }
                if (isControllerReady()) {
                    lastError = "";
                    return true;
                }
                Thread.sleep(readyPollDelayMs(attempt++));
            }
            if (p.isAlive()) {
                appendLog("[launcher] controller not ready after " + READY_TIMEOUT_MS + "ms, continuing");
                return true;
            }
            process = null;
            fail("代理核心启动失败 / core failed to start" + lastCoreLineSuffix());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop();
            return false;
        } catch (Exception e) {
            stop();
            fail("无法启动代理核心 / cannot launch core: " + e.getMessage());
            return false;
        }
    }

    /** 第 attempt 次（从 0 起）就绪检查失败后的等待时间。 */
    static long readyPollDelayMs(int attempt) {
        if (attempt < 0) attempt = 0;
        return attempt < READY_BACKOFF_MS.length ? READY_BACKOFF_MS[attempt] : READY_BACKOFF_MAX_MS;
    }

    /** 子进程不继承系统代理变量，避免核心自己的出站/本机控制请求被绕进代理。 */
    static void clearProxyEnv(Map<String, String> env) {
        if (env == null) return;
        for (String key : PROXY_ENV_VARS) env.remove(key);
    }

    private static int exitCodeOf(Process p) {
        try {
            return p.exitValue();
        } catch (Exception e) {
            return -1;
        }
    }

    private String lastCoreLineSuffix() {
        synchronized (coreLog) {
            java.util.Iterator<String> it = coreLog.descendingIterator();
            while (it.hasNext()) {
                String line = it.next();
                if (!line.startsWith("[launcher]")) return ": " + logMessage(line);
            }
        }
        return "";
    }

    /** 核心进程结束时由日志线程回调：不是我们主动 stop 的才算意外退出，并限频自动重启。 */
    private void onProcessExit(Process exited, int code) {
        synchronized (this) {
            if (process != exited) return;
            process = null;
            long uptime = System.currentTimeMillis() - processStartedAt;
            appendLog("[launcher] core exited unexpectedly (exit " + code + ", uptime " + uptime + "ms)");
            if (uptime < MIN_UPTIME_FOR_RESTART_MS || lastBin == null || lastConfigFile == null) {
                lastError = "代理核心已退出 / core exited (exit " + code + ")";
                return;
            }
            long now = System.currentTimeMillis();
            while (!restartTimes.isEmpty() && now - restartTimes.peekFirst() > RESTART_WINDOW_MS) {
                restartTimes.pollFirst();
            }
            if (restartTimes.size() >= MAX_RESTARTS_PER_WINDOW) {
                fail("代理核心反复崩溃，已停止自动重启 / core keeps crashing, auto-restart paused");
                return;
            }
            restartTimes.addLast(now);
            appendLog("[launcher] restarting core (" + restartTimes.size() + "/" + MAX_RESTARTS_PER_WINDOW + ")");
            startProcess(lastBin, lastWorkDir, lastConfigFile);
        }
    }

    private boolean reloadViaApi(String configPath) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://127.0.0.1:" + CONTROLLER_PORT + "/configs?force=true");
            conn = (HttpURLConnection) url.openConnection(java.net.Proxy.NO_PROXY);
            conn.setRequestMethod("PUT");
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(5000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            JSONObject body = new JSONObject();
            body.put("path", configPath);
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) return true;
            String detail = "";
            try (InputStream es = conn.getErrorStream()) {
                if (es != null) detail = new String(readAllBytes(es), StandardCharsets.UTF_8).trim();
            } catch (Exception ignored) {
            }
            appendLog("[launcher] reload failed: HTTP " + code + " " + detail);
            return false;
        } catch (Exception e) {
            appendLog("[launcher] reload failed: " + e);
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 控制端口是否真的是 mihomo 在应答（GET /version 返回 200）。 */
    private static boolean isControllerReady() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("http://127.0.0.1:" + CONTROLLER_PORT + "/version")
                    .openConnection(java.net.Proxy.NO_PROXY);
            conn.setConnectTimeout(300);
            conn.setReadTimeout(1000);
            return conn.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * 对节点池并发测速（通过 mihomo REST API），返回每个节点测得延迟（0 = 超时/失败，>0 = ms）。
     * 结果按传入节点顺序排列；有总时限，超出时限仍未返回的节点记为 0。
     */
    public Map<String, Integer> testAllDelays(
            Context ctx, List<ProxyNode> nodes, List<Account> accounts, NodePoolStore poolStore) {
        final Map<String, Integer> results = new LinkedHashMap<>();
        if (nodes == null || nodes.isEmpty()) return results;
        List<String> toTest = new ArrayList<>();
        for (ProxyNode n : nodes) {
            results.put(n.name, 0);
            if (!n.isInfoNode()) toTest.add(n.name);
        }
        if (toTest.isEmpty()) {
            toTest.addAll(results.keySet());
        }
        if (!syncAndEnsureRunning(ctx, nodes, accounts, poolStore)) return results;

        ExecutorService pool = Executors.newFixedThreadPool(Math.min(DELAY_POOL_SIZE, toTest.size()));
        for (final String name : toTest) {
            pool.execute(() -> {
                int delay = queryNodeDelay(name);
                synchronized (results) {
                    results.put(name, delay);
                }
            });
        }
        pool.shutdown();
        try {
            if (!pool.awaitTermination(DELAY_TOTAL_BUDGET_MS, TimeUnit.MILLISECONDS)) pool.shutdownNow();
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
        synchronized (results) {
            return new LinkedHashMap<>(results);
        }
    }

    private int queryNodeDelay(String nodeName) {
        return queryNodeDelay(controllerBase(), nodeName, DELAY_TIMEOUT_MS);
    }

    private static String controllerBase() {
        return "http://127.0.0.1:" + CONTROLLER_PORT;
    }

    /** 通过 mihomo controller 测一个节点的真实延迟；0 = 超时/失败。始终直连本机，不走任何代理。 */
    static int queryNodeDelay(String controllerBase, String nodeName, int timeoutMs) {
        if (nodeName == null || nodeName.isEmpty()) return 0;
        HttpURLConnection conn = null;
        try {
            String encoded = URLEncoder.encode(nodeName, "UTF-8").replace("+", "%20");
            String urlStr = controllerBase + "/proxies/" + encoded
                    + "/delay?url=" + URLEncoder.encode(DELAY_TEST_URL, "UTF-8") + "&timeout=" + timeoutMs;
            conn = (HttpURLConnection) new URL(urlStr).openConnection(java.net.Proxy.NO_PROXY);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(timeoutMs + 1500);
            int code = conn.getResponseCode();
            if (code != 200) return 0;
            String resp = new String(readAllBytes(conn.getInputStream()), StandardCharsets.UTF_8);
            JSONObject o = new JSONObject(resp);
            int delay = o.optInt("delay", 0);
            return delay > 0 ? delay : 0;
        } catch (Exception e) {
            return 0;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 节点健康检查与自动切换
    // ---------------------------------------------------------------------------------------------

    /** 节点探测器：返回延迟毫秒，0 表示不可用。 */
    interface NodeProber {
        int probe(String nodeName);
    }

    /**
     * 通过本机 mihomo controller 检查单个节点是否可用，返回延迟毫秒（0 = 不可用或核心未就绪）。
     * 要求核心已在运行且配置里有该节点；会发起网络请求，请勿在主线程调用。
     */
    public int checkNodeHealth(String nodeName) {
        return queryNodeDelay(controllerBase(), nodeName, HEALTH_TIMEOUT_MS);
    }

    /**
     * 检查节点，失效时自动换到可用的替补：
     * 失效节点会在 pool 里标记为不可用并记为超时，再按 {@link NodePoolStore#pickFallbackNode} 依次探测替补，
     * 最多探测 MAX_FAILOVER_ATTEMPTS 个替补。返回可用节点（原节点仍可用时就是它本身）；都不可用返回 null。
     * 核心未就绪时不做判定，直接返回原节点，避免把所有节点误标为失效。
     * 返回替补后，调用方需重新 syncAndEnsureRunning 才能拿到替补的本地端口。请勿在主线程调用。
     */
    public ProxyNode probeAndSelectHealthyNode(String nodeName, NodePoolStore pool, Set<String> avoidNames) {
        if (pool == null) return null;
        if (!isHealthy()) return pool.findByName(nodeName);
        return probeAndSelectHealthyNode(this::checkNodeHealth, nodeName, pool, avoidNames, MAX_FAILOVER_ATTEMPTS);
    }

    static ProxyNode probeAndSelectHealthyNode(
            NodeProber prober, String nodeName, NodePoolStore pool, Set<String> avoidNames, int maxFallbacks) {
        if (prober == null || pool == null) return null;
        Set<String> avoid = new HashSet<>();
        if (avoidNames != null) avoid.addAll(avoidNames);
        ProxyNode current = pool.findByName(nodeName);
        String failedName = nodeName;
        boolean changed = false;
        ProxyNode result = null;
        for (int tried = 0; ; tried++) {
            if (current != null) {
                int delay = prober.probe(current.name);
                changed = true;
                if (delay > 0) {
                    pool.updateDelay(current.name, delay);
                    pool.clearNodeUnhealthy(current.name);
                    result = current;
                    break;
                }
                pool.updateDelay(current.name, ProxyNode.DELAY_TIMEOUT);
                pool.markNodeUnhealthy(current.name);
                avoid.add(current.name);
                failedName = current.name;
            }
            if (tried >= maxFallbacks) break;
            current = pool.pickFallbackNode(failedName, avoid);
            if (current == null) break;
        }
        if (changed) pool.persist();
        return result;
    }

    // ---------------------------------------------------------------------------------------------
    // 订阅拉取
    // ---------------------------------------------------------------------------------------------

    /**
     * 拉取远程订阅链接内容（使用 Clash Meta UA，兼容机场 Clash YAML 与 Base64 订阅）。
     * 手动跟随 301/302/303/307/308（含 HTTP↔HTTPS 跨协议跳转），处理 gzip/deflate 与 UTF-8 BOM；
     * 失败时抛出带中英文原因的 IOException。
     */
    public static String fetchSubscription(String subUrl) throws Exception {
        if (subUrl == null || subUrl.trim().isEmpty()) {
            throw new IOException("订阅链接为空 / Subscription URL is empty");
        }
        String current = subUrl.trim();
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            URL u;
            try {
                u = new URL(current);
            } catch (MalformedURLException e) {
                throw new IOException("订阅链接格式不正确 / Invalid subscription URL: " + current);
            }
            String scheme = u.getProtocol() == null ? "" : u.getProtocol().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                throw new IOException("仅支持 http/https 订阅链接 / Only http(s) subscription URLs are supported");
            }
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) u.openConnection();
                conn.setRequestMethod("GET");
                // HttpURLConnection 自带的跟随不会跨协议（http→https），这里统一自己处理
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("User-Agent", "clash.meta/1.19.34");
                conn.setRequestProperty("Accept", "*/*");
                conn.setRequestProperty("Accept-Encoding", "gzip");
                int code = conn.getResponseCode();
                if (isRedirect(code)) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.trim().isEmpty()) {
                        throw new IOException("HTTP " + code + "：跳转缺少目标地址 / redirect without Location");
                    }
                    current = resolveRedirect(current, location);
                    continue;
                }
                if (code < 200 || code >= 300) {
                    throw new IOException(describeHttpError(code));
                }
                String info = conn.getHeaderField("subscription-userinfo");
                lastSubscriptionUserInfo = info != null ? info.trim() : "";
                byte[] raw;
                try (InputStream is = conn.getInputStream()) {
                    raw = readAllBytes(is);
                }
                String body = decodeSubscriptionBody(raw, conn.getContentEncoding());
                if (body.trim().isEmpty()) {
                    throw new IOException("订阅内容为空，请确认链接是否有效 / Subscription returned an empty body");
                }
                if (looksLikeHtml(body)) {
                    throw new IOException("订阅返回的是网页而不是节点列表（链接失效或需要登录/验证）"
                            + " / Got an HTML page instead of a subscription");
                }
                return body;
            } catch (IOException e) {
                throw describeNetworkError(e, u.getHost());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw new IOException("订阅链接跳转次数过多 / Too many redirects (>" + MAX_REDIRECTS + ")");
    }

    /** 最近一次成功拉取订阅时服务端返回的 subscription-userinfo（upload=..; download=..; total=..; expire=..），没有则为空串。 */
    public static String getLastSubscriptionUserInfo() {
        return lastSubscriptionUserInfo;
    }

    static boolean isRedirect(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    /** 把 Location（绝对、协议相对 //host/x、站内相对 /x 或 x）解析成绝对地址。 */
    static String resolveRedirect(String base, String location) throws IOException {
        try {
            URL next = new URL(new URL(base), location.trim());
            String scheme = next.getProtocol().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                throw new IOException("订阅跳转到了不支持的地址 / Redirected to unsupported URL: " + location);
            }
            return next.toString();
        } catch (MalformedURLException e) {
            throw new IOException("订阅跳转地址无效 / Invalid redirect target: " + location);
        }
    }

    /** 按 Content-Encoding（或 gzip 魔数）解压，按 UTF-8 解码并去掉 BOM。 */
    static String decodeSubscriptionBody(byte[] raw, String contentEncoding) throws IOException {
        if (raw == null || raw.length == 0) return "";
        byte[] data = raw;
        String enc = contentEncoding == null ? "" : contentEncoding.toLowerCase(Locale.ROOT);
        boolean gzipMagic = raw.length >= 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B;
        // Android 的 HttpURLConnection 有时已经透明解压却仍保留响应头，所以以魔数为准
        if (gzipMagic) {
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(raw))) {
                data = readAllBytes(in);
            }
        } else if (enc.contains("deflate")) {
            try (InputStream in = new InflaterInputStream(new ByteArrayInputStream(raw))) {
                byte[] inflated = readAllBytes(in);
                if (inflated.length > 0) data = inflated;
            } catch (IOException ignored) {
                // 不是 zlib 流就按原文处理
            }
        }
        String text = new String(data, StandardCharsets.UTF_8);
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    static boolean looksLikeHtml(String body) {
        String head = body.length() > 256 ? body.substring(0, 256) : body;
        head = head.trim().toLowerCase(Locale.ROOT);
        return head.startsWith("<!doctype html") || head.startsWith("<html");
    }

    static String describeHttpError(int code) {
        String reason;
        switch (code) {
            case 400:
                reason = "请求无效，请检查订阅链接是否完整 / Bad request";
                break;
            case 401:
            case 403:
                reason = "订阅服务器拒绝访问，令牌可能已失效或被重置 / Access denied (token expired or reset?)";
                break;
            case 404:
            case 410:
                reason = "订阅不存在，请检查链接或重新复制 / Subscription not found";
                break;
            case 429:
                reason = "请求过于频繁，请稍后再试 / Too many requests, retry later";
                break;
            case 502:
            case 503:
            case 504:
            case 520:
            case 521:
            case 522:
            case 523:
            case 524:
                reason = "订阅服务器暂时不可用，请稍后再试 / Subscription server unavailable";
                break;
            default:
                reason = code >= 500 ? "订阅服务器内部错误 / Server error"
                        : "订阅服务器返回异常状态 / Unexpected response";
                break;
        }
        return "HTTP " + code + "：" + reason;
    }

    /** 把底层网络异常翻译成用户能看懂的原因；已经是我们自己抛出的带说明异常则原样返回。 */
    static IOException describeNetworkError(IOException e, String host) {
        String h = host == null ? "" : host;
        if (e instanceof UnknownHostException) {
            return new IOException("无法解析域名 " + h + "，请检查网络或链接 / DNS lookup failed", e);
        }
        if (e instanceof SocketTimeoutException) {
            return new IOException("连接 " + h + " 超时，请检查网络后重试 / Connection timed out", e);
        }
        if (e instanceof SSLException) {
            return new IOException("与 " + h + " 的 TLS 握手失败（证书无效或被拦截） / TLS handshake failed: "
                    + e.getMessage(), e);
        }
        if (e instanceof ConnectException) {
            return new IOException("无法连接 " + h + "（连接被拒绝或网络不可达） / Connection failed: "
                    + e.getMessage(), e);
        }
        if (e.getMessage() == null || e.getMessage().isEmpty()) {
            return new IOException("网络错误 / Network error: " + e.getClass().getSimpleName(), e);
        }
        return e;
    }

    // ---------------------------------------------------------------------------------------------

    public synchronized void stop() {
        Process p = process;
        process = null;
        lastBin = null;
        lastConfigFile = null;
        restartTimes.clear();
        if (p != null) {
            try {
                p.destroy();
            } catch (Exception ignored) {
            }
        }
    }

    /** 内部重启用：结束旧进程并等它真正退出，避免新进程起来时端口还被占着。 */
    private void stopAndWait() {
        Process p = process;
        process = null;
        if (p == null) return;
        try {
            p.destroy();
            if (!p.waitFor(1500, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                p.waitFor(1000, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
        }
    }

    private static boolean isPortOpen(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 150);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean writeUtf8(File file, String content) {
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] readAllBytes(InputStream is) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while (total < MAX_BODY_BYTES && (n = is.read(buf)) > 0) {
            baos.write(buf, 0, n);
            total += n;
        }
        return baos.toByteArray();
    }
}
