package com.seekstars.muselauncher;

import java.util.ArrayList;
import java.util.List;

public class Account {
    public final long id;
    public String name;
    /** 站点预设 ID（muse / cue / chatgpt / claude / gemini / deepseek / custom） */
    public String siteId = SitePreset.ID_MUSE;
    /** 该账号绑定的起始网址，默认 https://muse.ai/ */
    public String url = SitePreset.MUSE_URL;
    /** 文字头像：1-2 个字符或 emoji，默认 "m"；设置图片头像后作为图片清除时的回退 */
    public String avatar = "m";

    /** 图片头像：true 时使用 AvatarStore 保存的 acct_<id>.png（照片/SVG 转换而来） */
    public boolean hasImage;

    /** 桌面快捷方式令牌：创建 pinned shortcut 时生成，启动时校验（防第三方 intent 冒开账号） */
    public String shortcutToken;
    public static final String NODE_MODE_PROXY = "proxy";
    public static final String NODE_MODE_MANUAL = "manual";
    public static final String NODE_MODE_AUTO_RR = "auto_rr";
    public static final String NODE_MODE_AUTO_FAST = "auto_fast";

    /** 代理地址，空 = 跟随系统网络（当 nodeMode == NODE_MODE_PROXY 时生效） */
    public String proxy = "";
    /** 节点模式：proxy（手动代理/直连）、manual（指定节点）、auto_rr（自动轮询分配）、auto_fast（自动最快节点） */
    public String nodeMode = NODE_MODE_PROXY;
    /** 手动指定的节点名称（nodeMode == NODE_MODE_MANUAL 时生效） */
    public String nodeName = "";
    /** 标签（侧栏可按标签搜索） */
    public List<String> tags = new ArrayList<>();
    /** 登录态：运行时从 CookieManager 探测，不持久化 */
    public boolean logged;

    public Account(long id, String name) {
        this.id = id;
        this.name = name;
    }

    public String effectiveUrl() {
        return (url != null && !url.trim().isEmpty()) ? url.trim() : SitePreset.MUSE_URL;
    }

    public boolean isMuse() {
        return MuseUrlHelper.isMusePage(effectiveUrl());
    }

    public String siteLabel() {
        return SitePreset.siteDisplayName(siteId, effectiveUrl());
    }

    public String siteHost() {
        return MuseUrlHelper.displayHost(effectiveUrl());
    }
}
