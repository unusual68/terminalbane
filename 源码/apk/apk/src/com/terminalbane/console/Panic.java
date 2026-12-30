package com.terminalbane.console;

/**
 * panic：一键把"会动世界"的东西全关掉（修769 / 修1025-APK）。
 *
 * <p>【修1025-APK】K2/K8：mod 修952/修1021 起，{@code /tb/toggle} 会拒封条键与危险键
 * （safeMode/mixinAttack/clientHooks 都在拒绝集里）。旧版这里不解析失败原因 + 调用方
 * 固定 toast"已执行"，操作者会以为止血成功。现在每一步都检查 {@code "ok":true}，
 * 失败带上 mod 给的原因；被拒的键明确提示"需在游戏内 K 界面/命令改"。
 *
 * <p>顺序有意义：先开安全模式，再关攻击类，最后降档 —— 任何一步失败都不影响后面的。
 */
public final class Panic {

    private Panic() {
    }

    /** 一步的结果（给界面显示，不塞进字符串里靠猜）。 */
    public static final class Step {
        public final String key;
        public final String value;
        public final boolean ok;
        public final String reason;

        Step(String key, String value, boolean ok, String reason) {
            this.key = key;
            this.value = value;
            this.ok = ok;
            this.reason = reason == null ? "" : reason;
        }

        @Override
        public String toString() {
            return key + "=" + value + (ok ? " ✓" : " ✗" + (reason.length() > 0 ? "（" + reason + "）" : ""));
        }
    }

    /** 执行并把每步结果拼成文本。 */
    public static String run() {
        return render(runSteps());
    }

    /** 结构化的分步结果（界面用它显示"成功 x / 被拒 y"）。 */
    public static java.util.List<Step> runSteps() {
        java.util.List<Step> out = new java.util.ArrayList<Step>();
        String[][] steps = {
                {"safeMode", "true"},
                {"mixinAttack", "false"},
                {"clientHooks", "false"},
                {"counterLevel", "0"},
        };
        for (String[] s : steps) {
            String r = BridgeClient.toggle(s[0], s[1]);
            boolean ok = BridgeClient.okTrue(r);
            out.add(new Step(s[0], s[1], ok, ok ? "" : BridgeClient.failText(r)));
        }
        // 【修1075】panic 补刀 agent 字节层（旧版四步全在 mod 侧，agent 生效档不动 = 止血不彻底）：
        //  ① agent 持久档 → 1（防御档）：写 agent 配置文件并重签；选 1 不选 0 是因为 agent 修1069
        //     守卫会拒绝"文件直写降到 0"（防第三方一键关停我方），1 档合法且已停止自动进攻。
        //  ② mod 配置文件 interceptionTier → 0：agent 侧 TierAlign 每 5 秒热读该键并取 min()
        //     ⇒ 数秒内 agent 生效档=0（观测档全停）。这是"当下全停"的正道（不经守卫，因为是
        //     mod 自己配置文件的单键；与用户游戏内切档同一个文件）。
        String b1 = AgentProps.setKey("interceptionTier", "1");
        out.add(new Step("agent:interceptionTier", "1", b1 != null,
                b1 != null ? "已写持久档（重启游戏后仍为防御档）" : "写 agent 配置失败（文件不存在/被占用）"));
        boolean b2 = false;
        String why2 = "";
        try {
            java.io.File modCfg = new java.io.File(
                    new java.io.File(TbPaths.versionDir(), "config"), "terminalbane.properties");
            if (modCfg.isFile()) {
                b2 = AgentProps.setKeyIn(modCfg, "interceptionTier", "0", false) != null;
                why2 = b2 ? "TierAlign ≤5s 生效：agent 生效档=0（全停）"
                          : "写 mod 配置失败";
            } else {
                why2 = "找不到 mod 配置：" + modCfg.getPath();
            }
        } catch (Throwable t) {
            why2 = "异常：" + t;
        }
        out.add(new Step("mod:interceptionTier", "0", b2, why2));
        return out;
    }

    /** 把分步结果渲染成文本（含 agent disarm 一步）。 */
    public static String render(java.util.List<Step> steps) {
        StringBuilder sb = new StringBuilder();
        int ok = 0;
        for (Step s : steps) {
            sb.append(s.toString()).append('\n');
            if (s.ok) {
                ok++;
            }
        }
        String a = AgentHub.sendCmd("disarm");
        sb.append("agent disarm → ").append(a).append('\n');
        sb.append("小结：").append(ok).append('/').append(steps.size())
                .append(" 步通过");
        if (ok < steps.size()) {
            sb.append("；被 mod 写面拒绝的键（封条/危险键）需在游戏内 K 界面改");
        }
        sb.append("；agent 生效档=min(agent 配置, mod 配置) ⇒ 本组合为数秒内全停")
                .append("（agent 持久档=1 需重启游戏生效，但热对账已先行全停）");
        return sb.toString().trim();
    }
}
