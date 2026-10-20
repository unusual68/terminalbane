package com.terminalbane.agent;
/** 【修626-BG · 2】验证"按类豁免"：复活/守护/每tick链不再豁免，渲染/物品/基建仍放过。 */
public class TestDrillExempt {
    public static void main(String[] a) {
        String[][] cases = {
            {"net.minecraft.FantasyBoundary.util.ServerTickHandler", "false", "每tick重建 ⇒ 可打"},
            {"net.minecraft.FantasyBoundary.util.YukariList",        "false", "备份名单 ⇒ 可打"},
            {"net.minecraft.FantasyBoundary.util.GuardianThreadManager", "false", "守护线程 ⇒ 可打"},
            {"net.minecraft.FantasyBoundary.util.EntityTypeGuardian","false", "实体类型守护 ⇒ 可打"},
            {"net.minecraft.FantasyBoundary.entity.yukari.Yukari",   "false", "本体 ⇒ 可打"},
            {"net.minecraft.FantasyBoundary.util.RendererGuardian",  "true",  "渲染守护 ⇒ 仍放过"},
            {"net.minecraft.FantasyBoundary.client.gui.YukariScreen","true",  "界面 ⇒ 仍放过"},
            {"net.minecraft.FantasyBoundary.item.YukariItem",        "true",  "物品 ⇒ 仍放过"},
            {"mio.Wrapper",                                          "true",  "启动器基建 ⇒ 仍放过"},
            {"flashfur.omnimobs.entities.alarm.AlarmModel",          "true",  "模型 ⇒ 仍放过"},
            {"flashfur.omnimobs.entities.base.BossEntity",           "false", "Boss 行为 ⇒ 可打"},
            {"net.other.NotDrill",                                   "false", "名单外 ⇒ 照旧可打"},
        };
        int bad = 0;
        for (String[] c : cases) {
            boolean got = DrillTargets.onlyAudit(c[0]);
            boolean want = Boolean.parseBoolean(c[1]);
            if (got != want) { System.out.println("✗ " + c[0] + " 期望" + want + " 实际" + got); bad++; }
            else System.out.println("✓ " + (got ? "放过" : "可打") + "  " + c[0] + "  ← " + c[2]);
        }
        System.out.println(bad == 0 ? "== 按类豁免 全部符合预期 ==" : "== 有 " + bad + " 项不符 ==");
        System.out.println(DrillTargets.summary());
    }
}
