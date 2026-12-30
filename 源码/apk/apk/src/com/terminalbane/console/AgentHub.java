package com.terminalbane.console;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/**
 * 与 agent 的**只读**文件通道 + 桥命令通道（修768 / 修990 / 修1025-APK）。
 *
 * <p>历史：1.8.9 之前命令走 {@code /sdcard/FCL/terminalbane-agent-cmd.txt}（零鉴权、同机可写）。
 * 修990 起命令改走 {@code POST /tb/agent-cmd}（同 JVM + token + HMAC）；但旧 APK 在桥不可用时
 * **静默回退**去写那个未签名文件——这正是审查 K6 指出的问题：失败时看起来"发了"，实际落进
 * 一条任何应用都能写的通道。
 *
 * <p>【修1025-APK】K6：删除文件回退。桥不可用/不支持 agent-cmd 时直接返回失败原因，
 * 由用户决定（升级 mod 或手动处理），不再写任何可被第三方伪造的命令文件。
 * 状态/告警/anatomy/规则命中仍走只读文件（agent 写、APK 读，不存在"APK 写命令"的风险）。
 */
public final class AgentHub {

    public static final String DIR = "/storage/emulated/0/FCL";
    public static final String STATE = DIR + "/terminalbane-agent-state.json";
    /** 旧文件命令通道（只保留常量用于界面提示"已废弃"，不再写）。 */
    public static final String CMD = DIR + "/terminalbane-agent-cmd.txt";
    public static final String ACK = DIR + "/terminalbane-agent-cmd-ack.txt";
    public static final String ALERT = DIR + "/terminalbane-alert.txt";
    public static final String DISARM = DIR + "/terminalbane-disarm.txt";
    public static final String ANATOMY = DIR + "/terminalbane-anatomy.txt";
    public static final String RULE_HITS = DIR + "/terminalbane-rule-hits.txt";

    private AgentHub() {
    }

    /** 【修815】APK 期望的 agent 协议版本（与 AgentSidecar.PROTO 对应）。 */
    public static final int PROTO_EXPECT = 1;

    public static final class State {
        public boolean ok;
        /** agent 自报协议版本；-1 = 老 agent 没有这个字段。 */
        public int proto = -1;

        public boolean protoMatch() {
            return proto == PROTO_EXPECT;
        }
        public long ts;
        public double ageSec;
        public long beats;
        public long selfMiss;
        public long trafo = -1;
        public int selfTest = -1;
        public long jvmtiRounds;
        public long cflhDead;
        public long capLost;
        public long neutered;
        public long cfgFixed;
        public long presenceMiss;
        public boolean disarmed;
        public String alert = "";
        public String trafoLine = "";
        public String err = "";

        /** 绿/黄/红（给界面用）。阈值与 agent 自报 watchAlert 口径一致。 */
        public int level() {
            if (!ok) {
                return 2;
            }
            // 【修1074】协议代差进红绿灯：旧版 protoMatch() 算了但不用——老 agent 的状态文件
            //   照样绿灯，协议不匹配只靠 UI 文字展示，用户不看说明就感知不到。
            //   proto != -1 且不匹配 ⇒ 红（字段在但代数不同 = 确认的代差）；
            //   proto == -1（老 agent 没有该字段）⇒ 至少黄（历史兼容，不红）。
            if (proto != -1 && !protoMatch()) {
                return 2;
            }
            if (selfMiss >= 5 || cflhDead > 0 || capLost > 0) {
                return 2;
            }
            if (selfMiss > 0 || selfTest == 1 || proto == -1) {
                return 1;
            }
            return 0;
        }
    }

    public static State state() {
        State s = new State();
        File f = new File(STATE);
        if (!f.isFile()) {
            s.err = "还没有状态快照（agent 未启动过 / 需要重启游戏）";
            return s;
        }
        try {
            String text = readAll(f, 64 * 1024);
            JSONObject o = new JSONObject(text);
            s.proto = o.has("proto") ? o.optInt("proto", -1) : -1;
            s.ok = o.optBoolean("ok", false);
            s.ts = o.optLong("ts", 0);
            s.beats = o.optLong("beats", 0);
            s.selfMiss = o.optLong("selfMiss", 0);
            s.trafo = o.optLong("trafo", -1);
            s.selfTest = o.optInt("selfTest", -1);
            s.jvmtiRounds = o.optLong("jvmtiRounds", 0);
            s.cflhDead = o.optLong("cflhDead", 0);
            s.capLost = o.optLong("capLost", 0);
            s.neutered = o.optLong("neutered", 0);
            s.cfgFixed = o.optLong("cfgFixed", 0);
            s.presenceMiss = o.optLong("presenceMiss", 0);
            s.disarmed = o.optBoolean("disarmed", new File(DISARM).isFile());
            s.alert = o.optString("alert", "");
            s.trafoLine = o.optString("trafoLine", "");
            s.ageSec = s.ts > 0 ? (System.currentTimeMillis() - s.ts) / 1000.0 : -1;
        } catch (Throwable t) {
            s.ok = false;
            s.err = "解析失败：" + t;
        }
        return s;
    }

    /** agent 告警文件内容（没有返回空串）。 */
    public static String alertText() {
        File f = new File(ALERT);
        if (!f.isFile()) {
            return "";
        }
        try {
            return readAll(f, 8 * 1024).trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 清掉告警（只删文件）。 */
    public static boolean clearAlert() {
        return new File(ALERT).delete();
    }

    public static boolean disarmed() {
        return new File(DISARM).isFile();
    }

    /**
     * 【修1025-APK】K6：发一条 agent 命令（只走桥 {@code /tb/agent-cmd}，不再回退未签名文件通道）。
     *
     * @return 人类可读结果；失败明示原因，不假装"已入队"。
     */
    public static String sendCmd(String cmd) {
        String c = cmd == null ? "" : cmd.trim();
        if (c.length() == 0) {
            return "空命令，未发送";
        }
        String r;
        try {
            r = BridgeClient.agentCmd(c);
        } catch (Throwable t) {
            /* 允许：桥客户端异常按"不可用"处理（下面统一给原因，不回退文件通道） */
            return "桥不可用（" + t + "）：未发送；请确认游戏已启动且 mod 支持 /tb/agent-cmd";
        }
        if (r == null) {
            return "桥不可用（" + BridgeClient.baseUrl()
                    + "）：未发送；旧版 mod 没有 /tb/agent-cmd，请升级 mod（不再回退 /sdcard 命令文件）";
        }
        if (BridgeClient.okTrue(r)) {
            // 【修1081-低危10】成功给一句人话，不把原始 JSON 糊到 toast 上。
            return "已发送（agent 接受：" + c + "）";
        }
        return "未执行：" + BridgeClient.failText(r);
    }

    public static String anatomy() {
        File f = new File(ANATOMY);
        if (!f.isFile()) {
            return "";
        }
        try {
            return readAll(f, 128 * 1024);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 保存 anatomy（agent 每 5 秒看 mtime，改完自动重扫）。 */
    public static boolean saveAnatomy(String text) {
        try {
            writeText(new File(ANATOMY), text == null ? "" : text);
            return true;
        } catch (Throwable t) {
            /* 允许：写失败由界面提示"保存失败" */
            return false;
        }
    }

    /** 规则命中表尾部。 */
    public static List<String> ruleHits(int n) {
        List<String> out = new ArrayList<String>();
        File f = new File(RULE_HITS);
        if (!f.isFile()) {
            return out;
        }
        try {
            List<String> all = LogReader.tail(f, Math.max(1, n));
            out.addAll(all);
        } catch (Throwable ignored) {
            /* 允许：读不到就是空列表 */
        }
        return out;
    }

    // ------------------------------------------------------------------ 工具

    static String readAll(File f, long max) throws Exception {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            long len = raf.length();
            long start = Math.max(0, len - max);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            return new String(buf, "UTF-8");
        } finally {
            try {
                raf.close();
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
    }

    /** 原子写：tmp → rename（【修1025-APK】P2：anatomy 写一半不残留半截文件）。 */
    static void writeText(File f, String text) throws Exception {
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory()) {
            parent.mkdirs();
        }
        File tmp = new File(f.getAbsolutePath() + ".tmp-tbconsole");
        FileOutputStream os = new FileOutputStream(tmp);
        try {
            os.write(text.getBytes("UTF-8"));
            os.flush();
            os.getFD().sync();
        } finally {
            try {
                os.close();
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
        if (!tmp.renameTo(f)) {
            throw new java.io.IOException("rename 失败：" + tmp);
        }
    }
}
