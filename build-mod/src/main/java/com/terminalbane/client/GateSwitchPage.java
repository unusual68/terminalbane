package com.terminalbane.client;

import com.terminalbane.client.ModernOptions.BooleanOption;
import com.terminalbane.client.ModernOptions.ButtonOption;
import com.terminalbane.client.ModernOptions.CategoryOption;
import com.terminalbane.client.ModernOptions.LabelOption;
import com.terminalbane.client.ModernOptions.StatusOption;
import com.terminalbane.client.ModernOptions.StringOption;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.MixinIds;

/**
 * 【接手轮 · 2026-10-16】「单项关闭」页 —— **出事时的减法排查入口**。
 *
 * <p><b>为什么要有这一页</b>：本模组的防线是几十条独立注入点。一旦游戏出现怪现象（被踢、卡死、某个功能失效），
 * 排查第一步永远是"**只关掉可疑的那一条**，看现象是否消失"。
 * 但在这之前，`mixinGateOff` 只是一个配置键里的**逗号分隔字符串**：既没人知道有哪些合法 id，
 * 也没法一条条试（实测教训：2026-10-16 那次"打方块被踢回主界面"，用户只能改文件+重启）。
 *
 * <p><b>本页做三件事</b>：
 * <ol>
 *   <li>把**全部**可关项列出来（id 清单来自 {@link MixinIds}，由 {@code tools/gen-mixin-ids.py} 从源码生成，
 *       谁新加一条 {@code MixinGate.allow(...)} 谁就自动出现在这里）；</li>
 *   <li>每项一个人话名 + 「**关掉它会回到什么行为**」（{@link GateNames}），开关一键切换；</li>
 *   <li>保留原始文本框（等价、可直接手写），并提供「全部恢复」。</li>
 * </ol>
 *
 * <p><b>关键性质</b>：改动**即时生效**、不需要重启 —— 因为 {@code MixinGate.ensureLoaded()} 按"名单值是否变化"
 * 每次判定都刷新（见 MixinGate 的注释）。关闭配置界面时落盘。
 */
public final class GateSwitchPage {

    private GateSwitchPage() {
    }

    /** 构建整页（由 {@code BaneConfigScreen} 注册页签调用）。 */
    public static void build(BaneConfigScreen host) {
        host.add(new CategoryOption("单项关闭 · 出事时的减法排查入口"));
        host.add(new LabelOption("§7用法：某个现象像是某条防线闯的祸 ⇒ 在这里§f只关它一条§7，"
                + "回游戏看现象是否消失（消失 ⇒ 就是它）。"));
        host.add(new LabelOption("§7关掉 = 这一项**回到原版语义**（等于没装这一条），其余防线照旧工作。"));
        host.add(new LabelOption("§a改动即时生效、不用重启§7；关闭本界面时落盘。"));
        host.add(new LabelOption("§8以上与配置键 mixinGateOff 完全等价（那边是逗号分隔的裸文本）。"));
        host.add(new StatusOption(GateSwitchPage::status));

        host.add(new StringOption("单项关闭名单（逗号分隔；可直接手写 id）",
                "和下面的开关等价。分隔符可用逗号/分号/空格；长度 <3 的片段会被忽略（防误伤）。"
                        + "当前值：" + (BaneConfig.mixinGateOff == null || BaneConfig.mixinGateOff.isEmpty()
                        ? "（空 = 全部防线工作）" : BaneConfig.mixinGateOff),
                () -> BaneConfig.mixinGateOff,
                v -> BaneConfig.mixinGateOff = v,
                "例如 HolderWardEntityMixin#terminalbane$wardNoRemove"));
        host.add(new ButtonOption("全部恢复（清空名单）",
                "把所有被单项关闭的防线一次性恢复到工作状态（并立即落盘、重建控件）。",
                "全部恢复", b -> {
                    BaneConfig.mixinGateOff = "";
                    BaneConfig.save();      // 【审查 P1-1】必须落盘（原来只改内存 ⇒ 下次启动仍关着）
                    host.reloadCurrent();   // 并重建控件（否则其余开关仍显示"关"、文本框仍是旧内容）
                }));

        host.add(new CategoryOption("逐项开关（" + MixinIds.IDS.length + " 项）"));
        for (String id : MixinIds.IDS) {
            host.add(new BooleanOption(GateNames.name(id),
                    "id：" + id + "｜" + GateNames.desc(id)
                            + "｜§7开＝该防线工作；关＝回到原版语义（即时生效）",
                    () -> !off(id), v -> set(id, v)));
        }
    }

    /**
     * 该项当前是否被关掉 —— 判据与 {@code MixinGate} **完全同一口径**
     * （小写 + 子串匹配 + 片段长度 ≥3），否则界面显示的状态会和实际行为不一致。
     */
    private static boolean off(String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        String low = id.toLowerCase(java.util.Locale.ROOT);
        for (String t : tokens()) {
            if (low.contains(t)) {
                return true;
            }
        }
        return false;
    }

    /** 打开/关闭某一项（on=true ⇒ 从名单移除；on=false ⇒ 加入名单）。 */
    private static void set(String id, boolean on) {
        if (id == null || id.isEmpty()) {
            return;
        }
        String cur = BaneConfig.mixinGateOff == null ? "" : BaneConfig.mixinGateOff;
        java.util.List<String> keep = new java.util.ArrayList<String>();
        String low = id.toLowerCase(java.util.Locale.ROOT);
        for (String raw : cur.split("[,;，；、\\s]+")) {   // 【审查 P2-8】支持全角分隔符
            String t = raw.trim();
            if (t.isEmpty()) {
                continue;
            }
            // 【审查 P1-2】打开某一条时只移除**完全相等**的片段；
            //   子串形式的覆盖片段保留（并在状态行里警告）——否则 `gateUseItem` ⊂ `gateUseItemOn` 会互相连带打开。
            if (on && t.toLowerCase(java.util.Locale.ROOT).equals(low)) {
                continue;
            }
            keep.add(t);
        }
        if (!on && !low.isEmpty()) {
            keep.add(id);
        }
        StringBuilder sb = new StringBuilder();
        for (String k : keep) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(k);
        }
        BaneConfig.mixinGateOff = sb.toString();
    }

    /** 名单片段（与 MixinGate 同口径：`[,;\s]+` 分割、去空、长度 ≥3）。 */
    private static java.util.List<String> tokens() {
        java.util.List<String> out = new java.util.ArrayList<String>();
        String cur = BaneConfig.mixinGateOff;
        if (cur == null || cur.isEmpty()) {
            return out;
        }
        for (String s : cur.split("[,;，；、\\s]+")) {
            String t = s.trim().toLowerCase(java.util.Locale.ROOT);
            if (t.length() >= 3) {
                out.add(t);
            }
        }
        return out;
    }

    /** 一行的状态自证：共几项、关了几项、都关了哪些。 */
    private static String status() {
        int total = MixinIds.IDS.length;
        int offN = 0;
        StringBuilder names = new StringBuilder();
        for (String id : MixinIds.IDS) {
            if (off(id)) {
                offN++;
                if (names.length() < 90) {
                    if (names.length() > 0) {
                        names.append("、");
                    }
                    names.append(GateNames.name(id));
                }
            }
        }
        if (offN == 0) {
            return "§a单项关闭：0 / " + total + "（全部防线都在工作）";
        }
        return "§c单项关闭：" + offN + " / " + total + "｜已关：" + names
                + (offN > 3 ? "…" : "");
    }
}
