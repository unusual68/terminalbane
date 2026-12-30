package com.terminalbane.console;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 桥协议解析（**纯 Java，不依赖 android**）。
 *
 * <p>为什么单独抽出来：APK 里原来用 `org.json`，但那是 Android 平台的类，容器里没法跑单测，
 * 于是"mod 改了字段、APK 静默解析不到"这种问题只能靠装机发现。抽成纯 Java 后，
 * `tests/test_apk_proto.py` 可以在容器里直接编译并与真实响应样本对账。
 *
 * <p>只实现本项目用到的 JSON 子集：对象 / 数组 / 字符串（含 \\u 转义）/ 数字 / true / false / null。
 */
public final class Proto {

    /** 协议版本：与 {@code BaneBridgeCore.PROTO} 对应。 */
    public static final int EXPECT = 2;   // 【修990】协议 2：/tb/agent-cmd + 写面签名

    private Proto() {
    }

    /** 桥状态。 */
    public static final class State {
        public boolean ok;
        public int proto = -1;
        public boolean bridge;
        public boolean server;
        public boolean safeMode;
        public String err = "";
        /** 【修804】对抗阶段（observe/defend/counter/purge）+ 幽灵实体巡检摘要。 */
        public String escalation = "";
        public String ghosts = "";
        /** 【修807】对手监听器清理状态。 */
        public String reaper = "";
        /** 【修809/810/811】tick 归因 / 对象级执法 / 插件清理。 */
        public String tickStall = "";
        public String objectPurge = "";
        public String pluginReaper = "";
        /** 【修812】非系统 native 库（mod 带入的 .so）巡检结果。 */
        public String nativeLibs = "";
        /** 【修816】mod 读到的 agent 告警/disarm 状态（agent → mod 的方向通了）。 */
        public String agentNotice = "";
        /** 【修817】能力自证（命中率 + 前后观测）。 */
        public String proof = "";
        /** 【修1086】守护健康一行式摘要（结算/队列/语义摘除/引用校验/物品身份）。 */
        public String health = "";
        /** 【修990】三件指纹 + 签名强制开关（mod 侧 /tb/state 新增字段）。 */
        public String modHash = "";
        public String agentHash = "";
        public boolean sigEnforced;
        /** 【修1025-APK】K3：签名拒绝/告警计数与队列丢弃（mod BaneBridge.stateJson 已输出）。 */
        public int sigDenied;
        public int sigWarn;
        public int queueDrop;
        public int port;
        public int requests;
        public int denied;
        public int executed;
        public int queue;
        public int counterLevel = -1;
        public int players = -1;
        public int tick = -1;
        public boolean protoMatch() {
            return proto == EXPECT;
        }
    }

    /** 解析 `/tb/state`。 */
    public static State parseState(String json) {
        State s = new State();
        Object root = J.parse(json);
        if (!(root instanceof Map)) {
            s.err = "不是 JSON 对象";
            return s;
        }
        Map<?, ?> m = (Map<?, ?>) root;
        s.ok = J.bool(m.get("ok"), false);
        s.proto = J.integer(m.get("proto"), -1);
        s.bridge = J.bool(m.get("bridge"), false);
        s.server = J.bool(m.get("server"), false);
        s.safeMode = J.bool(m.get("safeMode"), false);
        s.err = J.str(m.get("bridgeError"));
        s.escalation = J.str(m.get("escalation"));
        s.ghosts = J.str(m.get("ghosts"));
        s.reaper = J.str(m.get("reaper"));
        s.tickStall = J.str(m.get("tickStall"));
        s.objectPurge = J.str(m.get("objectPurge"));
        s.pluginReaper = J.str(m.get("pluginReaper"));
        s.nativeLibs = J.str(m.get("native"));
        s.agentNotice = J.str(m.get("agentNotice"));
        s.proof = J.str(m.get("proof"));
        s.health = J.str(m.get("health"));
        s.modHash = J.str(m.get("modHash"));
        s.agentHash = J.str(m.get("agentHash"));
        s.sigEnforced = J.bool(m.get("sigEnforced"), false);
        // 【修1025-APK】K3：COMPAT 承诺的三个字段，旧版完全没解析（操作者看不到签名拒绝）。
        s.sigDenied = J.integer(m.get("sigDenied"), 0);
        s.sigWarn = J.integer(m.get("sigWarn"), 0);
        s.queueDrop = J.integer(m.get("queueDrop"), 0);
        s.port = J.integer(m.get("port"), 0);
        s.requests = J.integer(m.get("requests"), 0);
        s.denied = J.integer(m.get("denied"), 0);
        s.executed = J.integer(m.get("executed"), 0);
        s.queue = J.integer(m.get("queue"), 0);
        s.counterLevel = J.integer(m.get("counterLevel"), -1);
        s.players = J.integer(m.get("players"), -1);
        s.tick = J.integer(m.get("tick"), -1);
        return s;
    }

    /** 解析 `/tb/ledger?n=` 的 lines 数组。 */
    public static List<String> parseLedger(String json) {
        List<String> out = new ArrayList<String>();
        Object root = J.parse(json);
        if (!(root instanceof Map)) {
            return out;
        }
        Object lines = ((Map<?, ?>) root).get("lines");
        if (lines instanceof List) {
            for (Object o : (List<?>) lines) {
                out.add(J.str(o));
            }
        }
        return out;
    }

    /** 解析 `/tb/radar`：每项 {name,hp,max,dist,player}。 */
    public static List<Map<String, Object>> parseRadar(String json) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Object root = J.parse(json);
        if (!(root instanceof Map)) {
            return out;
        }
        Object items = ((Map<?, ?>) root).get("items");
        if (!(items instanceof List)) {
            return out;
        }
        for (Object o : (List<?>) items) {
            if (!(o instanceof Map)) {
                continue;
            }
            Map<?, ?> m = (Map<?, ?>) o;
            Map<String, Object> row = new HashMap<String, Object>();
            row.put("name", J.str(m.get("name")));
            row.put("hp", Double.valueOf(J.num(m.get("hp"), 0)));
            row.put("max", Double.valueOf(J.num(m.get("max"), 0)));
            row.put("dist", Double.valueOf(J.num(m.get("dist"), 0)));
            row.put("player", Boolean.valueOf(J.bool(m.get("player"), false)));
            out.add(row);
        }
        return out;
    }

    /** 解析 `/tb/combat`。 */
    public static Map<String, Long> parseCombat(String json) {
        Map<String, Long> out = new HashMap<String, Long>();
        Object root = J.parse(json);
        if (!(root instanceof Map)) {
            return out;
        }
        Map<?, ?> m = (Map<?, ?>) root;
        out.put("owed", Long.valueOf(J.integer(m.get("owed"), 0)));
        out.put("paid", Long.valueOf(J.integer(m.get("paid"), 0)));
        out.put("dead", Long.valueOf(J.integer(m.get("dead"), 0)));
        out.put("kills", Long.valueOf(J.integer(m.get("kills"), 0)));
        out.put("pending", Long.valueOf(J.integer(m.get("pending"), 0)));
        return out;
    }

    /** 解析 `/tb/schema`：字段列表（name/type/readonly/value）。 */
    public static List<Map<String, Object>> parseSchema(String json) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Object root = J.parse(json);
        if (!(root instanceof Map)) {
            return out;
        }
        Object items = ((Map<?, ?>) root).get("fields");
        if (!(items instanceof List)) {
            return out;
        }
        for (Object o : (List<?>) items) {
            if (!(o instanceof Map)) {
                continue;
            }
            Map<?, ?> m = (Map<?, ?>) o;
            Map<String, Object> row = new HashMap<String, Object>();
            row.put("name", J.str(m.get("name")));
            row.put("type", J.str(m.get("type")));
            row.put("readonly", Boolean.valueOf(J.bool(m.get("readonly"), false)));
            row.put("value", J.str(m.get("value")));
            // 【修1030-APK】K2：mod 修1029 起 schema 自报"桥是否可写"；缺失（旧 mod）= null，
            //   调用方回退 GuardKeys 本地镜像。注意：加字段不升 proto（旧 APK 忽略即可）。
            row.put("toggleAllowed",
                    m.containsKey("toggleAllowed")
                            ? Boolean.valueOf(J.bool(m.get("toggleAllowed"), false)) : null);
            out.add(row);
        }
        return out;
    }

    /** 极简 JSON（递归下降）。 */
    static final class J {

        private final String s;
        private int i;

        private J(String s) {
            this.s = s == null ? "" : s;
        }

        static Object parse(String s) {
            try {
                J p = new J(s);
                p.ws();
                Object v = p.value();
                p.ws();
                return v;
            } catch (Throwable t) {
                return null;
            }
        }

        private void ws() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                    i++;
                } else {
                    break;
                }
            }
        }

        private Object value() {
            if (i >= s.length()) {
                return null;
            }
            char c = s.charAt(i);
            if (c == '{') {
                return obj();
            }
            if (c == '[') {
                return arr();
            }
            if (c == '"') {
                return str();
            }
            if (s.startsWith("true", i)) {
                i += 4;
                return Boolean.TRUE;
            }
            if (s.startsWith("false", i)) {
                i += 5;
                return Boolean.FALSE;
            }
            if (s.startsWith("null", i)) {
                i += 4;
                return null;
            }
            return number();
        }

        private Map<String, Object> obj() {
            Map<String, Object> m = new HashMap<String, Object>();
            i++; // {
            ws();
            if (i < s.length() && s.charAt(i) == '}') {
                i++;
                return m;
            }
            while (i < s.length()) {
                ws();
                if (i >= s.length() || s.charAt(i) != '"') {
                    break;
                }
                String k = str();
                ws();
                if (i < s.length() && s.charAt(i) == ':') {
                    i++;
                }
                ws();
                m.put(k, value());
                ws();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == '}') {
                    i++;
                    break;
                }
                break;
            }
            return m;
        }

        private List<Object> arr() {
            List<Object> l = new ArrayList<Object>();
            i++; // [
            ws();
            if (i < s.length() && s.charAt(i) == ']') {
                i++;
                return l;
            }
            while (i < s.length()) {
                ws();
                l.add(value());
                ws();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == ']') {
                    i++;
                    break;
                }
                break;
            }
            return l;
        }

        private String str() {
            StringBuilder sb = new StringBuilder();
            i++; // "
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') {
                    break;
                }
                if (c == '\\' && i < s.length()) {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'u':
                            if (i + 4 <= s.length()) {
                                try {
                                    sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                                } catch (Throwable ignored) {
                                    /* 允许：坏转义原样丢弃 */
                                }
                                i += 4;
                            }
                            break;
                        case '"':
                        case '\\':
                        case '/':
                        default:
                            sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private Double number() {
            int start = i;
            while (i < s.length()) {
                char c = s.charAt(i);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    i++;
                } else {
                    break;
                }
            }
            try {
                return Double.valueOf(Double.parseDouble(s.substring(start, i)));
            } catch (Throwable t) {
                return Double.valueOf(0);
            }
        }

        // ---------------------------------------------------------------- 取值

        static String str(Object o) {
            return o == null ? "" : String.valueOf(o);
        }

        static boolean bool(Object o, boolean def) {
            if (o instanceof Boolean) {
                return ((Boolean) o).booleanValue();
            }
            if (o instanceof String) {
                return "true".equalsIgnoreCase((String) o) || "1".equals(o);
            }
            return def;
        }

        static int integer(Object o, int def) {
            if (o instanceof Double) {
                return (int) ((Double) o).doubleValue();
            }
            if (o instanceof Boolean) {
                return ((Boolean) o).booleanValue() ? 1 : 0;
            }
            if (o instanceof String) {
                try {
                    return Integer.parseInt(((String) o).trim());
                } catch (Throwable t) {
                    return def;
                }
            }
            return def;
        }

        static double num(Object o, double def) {
            if (o instanceof Double) {
                return ((Double) o).doubleValue();
            }
            if (o instanceof String) {
                try {
                    return Double.parseDouble(((String) o).trim());
                } catch (Throwable t) {
                    return def;
                }
            }
            return def;
        }
    }
}
