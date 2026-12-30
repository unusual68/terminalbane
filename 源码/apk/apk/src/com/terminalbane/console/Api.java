package com.terminalbane.console;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 桥的高层 API 封装（A+B 批次）。
 *
 * <p>每个方法都把"HTTP 失败 / JSON 解析失败 / 后端 ok=false"统一成"抛一个带原因的异常"，
 * 让界面只需要 try/catch 一次就能给出可读错误 —— 不要把 null 传上去再崩。
 */
public final class Api {

    /** 调用失败（带可读原因）。 */
    public static final class ApiError extends Exception {
        public ApiError(String msg) {
            super(msg);
        }
    }

    /** 一个配置字段（来自 /tb/schema）。 */
    public static final class Field {
        public String name = "";
        public String type = "string";
        public boolean readonly;
        public String value = "";
        /**
         * 【修1030-APK】K2：mod schema 自报的可写性。null = 旧 mod 没这个字段（回退 GuardKeys）。
         */
        public Boolean toggleAllowed = null;
    }

    /** 一个注入点（来自 /tb/mixins）。 */
    public static final class Mixin {
        public String id = "";
        public boolean off;
    }

    /** 一条嫌疑（来自 /tb/suspects）。 */
    public static final class Suspect {
        public String source = "";
        public String root = "";
        public String detail = "";
    }

    /** 指标快照（来自 /tb/metrics）。 */
    public static final class Metrics {
        public int fps = -1;
        public double tps = -1;
        public int entities = -1;
        public int players = -1;
        public int tick = -1;
        public long memUsed = -1;
        public long memMax = -1;
        public boolean server;
    }

    private Api() {
    }

    private static JSONObject getJson(String path) throws ApiError {
        String raw = BridgeClient.get(path);
        if (raw == null) {
            throw new ApiError("连不上桥（" + BridgeClient.baseUrl() + "）");
        }
        try {
            return new JSONObject(raw);
        } catch (Throwable t) {
            throw new ApiError("返回不是 JSON：" + head(raw));
        }
    }

    private static String head(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }

    private static void ensureOk(JSONObject o) throws ApiError {
        if (!o.optBoolean("ok", true)) {
            throw new ApiError(o.optString("err", "后端返回 ok=false"));
        }
    }

    // ------------------------------------------------------------------ schema

    public static List<Field> schema() throws ApiError {
        JSONObject o = getJson("/tb/schema");
        ensureOk(o);
        JSONArray arr = o.optJSONArray("fields");
        List<Field> out = new ArrayList<Field>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f == null) {
                continue;
            }
            Field x = new Field();
            x.name = f.optString("name", "");
            x.type = f.optString("type", "string");
            x.readonly = f.optBoolean("readonly", false);
            x.value = f.optString("value", "");
            // 【修1030-APK】K2：优先用 mod 自报的 toggleAllowed；旧 mod 无该字段 ⇒ null。
            x.toggleAllowed = f.has("toggleAllowed")
                    ? Boolean.valueOf(f.optBoolean("toggleAllowed", false)) : null;
            if (x.name.length() > 0) {
                out.add(x);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ mixins

    public static List<Mixin> mixins() throws ApiError {
        JSONObject o = getJson("/tb/mixins");
        ensureOk(o);
        JSONArray arr = o.optJSONArray("items");
        List<Mixin> out = new ArrayList<Mixin>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.optJSONObject(i);
            if (m == null) {
                continue;
            }
            Mixin x = new Mixin();
            x.id = m.optString("id", "");
            x.off = m.optBoolean("off", false);
            if (x.id.length() > 0) {
                out.add(x);
            }
        }
        return out;
    }

    public static String setMixin(String id, boolean on) throws ApiError {
        String raw = BridgeClient.post("/tb/mixin?id=" + id + "&on=" + on, null);
        if (raw == null) {
            throw new ApiError("连不上桥");
        }
        try {
            JSONObject o = new JSONObject(raw);
            ensureOk(o);
            return o.toString();
        } catch (Throwable t) {
            throw new ApiError("返回异常：" + head(raw));
        }
    }

    // ------------------------------------------------------------------ suspects

    public static List<Suspect> suspects(int n) throws ApiError {
        JSONObject o = getJson("/tb/suspects?n=" + Math.max(1, Math.min(200, n)));
        ensureOk(o);
        JSONArray arr = o.optJSONArray("items");
        List<Suspect> out = new ArrayList<Suspect>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s == null) {
                continue;
            }
            Suspect x = new Suspect();
            x.source = s.optString("source", "");
            x.root = s.optString("root", "");
            x.detail = s.optString("detail", "");
            out.add(x);
        }
        return out;
    }

    // ------------------------------------------------------------------ metrics

    public static Metrics metrics() throws ApiError {
        JSONObject o = getJson("/tb/metrics");
        ensureOk(o);
        Metrics m = new Metrics();
        m.fps = o.optInt("fps", -1);
        if (o.has("tps") && !o.isNull("tps")) {
            try {
                m.tps = o.optDouble("tps", -1);
            } catch (Throwable ignored) {
                m.tps = -1;
            }
        }
        m.entities = o.optInt("entities", -1);
        m.players = o.optInt("players", -1);
        m.tick = o.optInt("tick", -1);
        m.memUsed = o.optLong("memUsedMb", -1);
        m.memMax = o.optLong("memMaxMb", -1);
        m.server = o.optBoolean("server", false);
        return m;
    }

    // ------------------------------------------------------------------ forensics

    /** 触发取证包，返回 zip 路径（失败抛错）。 */
    public static String forensics() throws ApiError {
        JSONObject o = getJson("/tb/forensics");
        ensureOk(o);
        String path = o.optString("path", "");
        if (path.length() == 0) {
            throw new ApiError("后端没给路径");
        }
        return path;
    }

    /** 剑界面的一个页（来自 /tb/ui 的 pages）。 */
    public static final class Page {
        public int index;
        public int cat;
        public String catName = "";
        public String shortName = "";
        public String full = "";
    }

    /** 剑界面的一个控件（来自 /tb/ui?page=）。 */
    public static final class UiItem {
        public int index;
        public String kind = "";
        public String name = "";
        public String value = "";
        public String text = "";
        public double min;
        public double max;
        public double step;
        public boolean integer;
        public List<String> values = new ArrayList<String>();
    }

    public static List<Page> uiPages() throws ApiError {
        JSONObject o = getJson("/tb/ui");
        ensureOk(o);
        JSONArray arr = o.optJSONArray("pages");
        List<Page> out = new ArrayList<Page>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = arr.optJSONObject(i);
            if (p == null) {
                continue;
            }
            Page x = new Page();
            x.index = p.optInt("i", out.size());
            x.cat = p.optInt("cat", 0);
            x.catName = p.optString("catName", "");
            x.shortName = p.optString("short", "");
            x.full = p.optString("full", "");
            out.add(x);
        }
        return out;
    }

    public static List<UiItem> uiDump(int page) throws ApiError {
        JSONObject o = getJson("/tb/ui?page=" + page);
        ensureOk(o);
        JSONArray arr = o.optJSONArray("items");
        List<UiItem> out = new ArrayList<UiItem>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) {
                continue;
            }
            UiItem x = new UiItem();
            x.index = it.optInt("i", i);
            x.kind = it.optString("k", "");
            x.name = it.optString("name", "");
            x.value = it.optString("v", "");
            x.text = it.optString("text", "");
            x.min = it.optDouble("min", 0);
            x.max = it.optDouble("max", 0);
            x.step = it.optDouble("step", 1);
            x.integer = it.optBoolean("int", false);
            JSONArray vals = it.optJSONArray("values");
            if (vals != null) {
                for (int k = 0; k < vals.length(); k++) {
                    x.values.add(String.valueOf(vals.opt(k)));
                }
            }
            if (x.kind.length() > 0) {
                out.add(x);
            }
        }
        return out;
    }

    /**
     * 【修807】对手监听器清理开关。
     *
     * @return mod 返回的 JSON（含 reaped 条数与状态行）
     */
    public static String reap(boolean on) throws ApiError {
        return reap("listener", on);
    }

    /**
     * 【修811】三种清理：{@code listener}（事件总线）/ {@code plugin}（加载器）/ {@code object}（方块实体）。
     */
    public static String reap(String what, boolean on) throws ApiError {
        String raw = BridgeClient.post("/tb/reap?what=" + what + "&on=" + (on ? "1" : "0"), null);
        if (raw == null) {
            throw new ApiError("连不上桥");
        }
        try {
            JSONObject o = new JSONObject(raw);
            ensureOk(o);
            return o.toString();
        } catch (Throwable t) {
            throw new ApiError("返回异常：" + head(raw));
        }
    }

    /**
     * 【修819】对抗总闸：observe / defend / counter / purge / auto。
     *
     * @return mod 返回的 JSON（含当前档位与自证摘要）
     */
    public static String escalate(String level) throws ApiError {
        String raw = BridgeClient.post("/tb/escalate?level="
                + android.net.Uri.encode(level == null ? "auto" : level), null);
        if (raw == null) {
            throw new ApiError("连不上桥");
        }
        try {
            JSONObject o = new JSONObject(raw);
            ensureOk(o);
            return raw;
        } catch (Throwable t) {
            throw new ApiError("返回异常：" + head(raw));
        }
    }

    /**
     * 【修814】事件流增量拉取。
     *
     * @param since 上次拿到的序号（0 = 从头）
     * @return mod 返回的 JSON
     */
    public static String events(long since) throws ApiError {
        String raw = BridgeClient.get("/tb/events?since=" + since);
        if (raw == null) {
            throw new ApiError("连不上桥");
        }
        try {
            JSONObject o = new JSONObject(raw);
            ensureOk(o);
            return raw;
        } catch (Throwable t) {
            throw new ApiError("返回异常：" + head(raw));
        }
    }

    /** 战斗摘要。 */
    public static final class Combat {
        public long owed;
        public long paid;
        public long dead;
        public long kills;
        public int pending;
    }

    /** 雷达条目。 */
    public static final class RadarItem {
        public String name = "";
        public double hp;
        public double max;
        public double dist;
        /** 【修1212】相对视线方位角：0=正前，+90=正右，-90=正左。旧 mod 恒为 0（画同心环）。 */
        public double yaw;
        public boolean player;
    }

    public static Combat combat() throws ApiError {
        JSONObject o = getJson("/tb/combat");
        ensureOk(o);
        Combat c = new Combat();
        c.owed = o.optLong("owed", 0);
        c.paid = o.optLong("paid", 0);
        c.dead = o.optLong("dead", 0);
        c.kills = o.optLong("kills", 0);
        c.pending = o.optInt("pending", 0);
        return c;
    }

    public static List<RadarItem> radar() throws ApiError {
        JSONObject o = getJson("/tb/radar");
        ensureOk(o);
        JSONArray arr = o.optJSONArray("items");
        List<RadarItem> out = new ArrayList<RadarItem>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) {
                continue;
            }
            RadarItem r = new RadarItem();
            r.name = it.optString("name", "");
            r.hp = it.optDouble("hp", 0);
            r.max = it.optDouble("max", 0);
            r.dist = it.optDouble("dist", 0);
            r.yaw = it.optDouble("yaw", 0);
            r.player = it.optBoolean("player", false);
            out.add(r);
        }
        return out;
    }

    /**
     * 【修1025-APK】统一切换一个白名单键：失败抛 ApiError（带 mod 的真实原因）。
     *
     * <p>不在这里预判 GuardKeys——预判只用于 UI 只读渲染；真正说话的是 mod 的响应，
     * 这样 mod 以后放开某个键时 APK 不需要重编。
     */
    public static String toggle(String key, String value) throws ApiError {
        String raw = BridgeClient.toggle(key, value);
        if (raw == null) {
            throw new ApiError("连不上桥（" + BridgeClient.baseUrl() + "）");
        }
        if (!BridgeClient.okTrue(raw)) {
            throw new ApiError(BridgeClient.failText(raw));
        }
        return raw;
    }

    // ------------------------------------------------------------------ 动作回执

    /** 与 mod 侧 BaneBridgeCore.expand 同一张表（短名 → 实际命令）。 */
    public static String expandShort(String cmd) {
        if (cmd == null) {
            return "";
        }
        String b = cmd.trim();
        if (b.startsWith("raw:")) {
            return b.substring(4).trim();
        }
        if (b.startsWith("/")) {
            return b.substring(1);
        }
        if ("clear".equals(b)) {
            return "clear @s";
        }
        if ("kill".equals(b)) {
            return "tbk all";
        }
        if ("spawn".equals(b)) {
            return "tbk radius 16";
        }
        // 【修831】修830 给 /tb/exec 加了白名单，短名必须先展开成白名单内的命令
        if ("heal".equals(b)) {
            return "effect give @s minecraft:instant_health 1 5";
        }
        return b;
    }

    /**
     * 【修1025-APK】请求前台账基线：数一下当前台账里已经出现多少次 needle。
     *
     * <p>为什么：旧 waitReceipt 只要"台账 12 行里出现过命令"就报"已执行"，重复执行同一命令
     * 时会拿旧行当新回执（假成功）。现在必须"计数超过基线"才算新回执。
     */
    public static int countNeedle(String cmd, String ledgerRaw) {
        String needle = expandShort(cmd);
        if (ledgerRaw == null || needle.length() == 0) {
            return 0;
        }
        int n = 0;
        try {
            JSONArray arr = new JSONObject(ledgerRaw).optJSONArray("lines");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    if (String.valueOf(arr.opt(i)).indexOf(needle) >= 0) {
                        n++;
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：台账不是 JSON 时基线按 0 处理（宁可多等一轮，不谎报已执行） */
        }
        return n;
    }

    /** 请求前的台账基线（供 waitReceipt 只认新行）。 */
    public static String ledgerBaseline() {
        return BridgeClient.ledger(12);
    }

    /**
     * 等一条命令**新增**到台账里（最多 waitMs）。
     *
     * @param baseline 请求前 countNeedle 的计数
     * @return 命中的台账行；超时返回 null
     */
    public static String waitReceipt(String cmd, long waitMs, int baseline) {
        String needle = expandShort(cmd);
        long deadline = System.currentTimeMillis() + waitMs;
        while (System.currentTimeMillis() < deadline) {
            String raw = BridgeClient.ledger(12);
            if (raw != null) {
                try {
                    JSONArray arr = new JSONObject(raw).optJSONArray("lines");
                    if (arr != null) {
                        int seen = 0;
                        String last = null;
                        for (int i = 0; i < arr.length(); i++) {
                            String s = String.valueOf(arr.opt(i));
                            if (needle.length() > 0 && s.indexOf(needle) >= 0) {
                                seen++;
                                last = s;
                            }
                        }
                        if (seen > baseline && last != null) {
                            return last;
                        }
                    }
                } catch (Throwable ignored) {
                    /* 允许：台账不是 JSON 时继续等下一轮 */
                }
            }
            try {
                Thread.sleep(350);
            } catch (Throwable t) {
                /* 允许：等待被中断时按超时返回 */
                return null;
            }
        }
        return null;
    }

}
