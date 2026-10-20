package com.terminalbane.agent;

import java.io.File;
import java.io.FileWriter;

/** 【修626-G】动作台账/生死判定/熔断 的单测（容器内合成数据，不碰设备）。 */
public class TestLedger626G {
    public static void main(String[] args) throws Exception {
        String dir = args[0];
        String mode = args[1];
        new File(dir).mkdirs();
        File hb = new File(dir + "/terminalbane-hb.txt");
        if ("phase1".equals(mode)) {
            // 合成：两条动作（一条 5 秒前 = 死亡窗口内；一条 10 分钟前 = 窗口外）
            long now = System.currentTimeMillis();
            FileWriter w = new FileWriter(dir + "/terminalbane-actions.log", false);
            w.write("[" + ts(now - 600000) + "] chop257|老动作|epoch=" + (now - 600000) + "\n");
            w.write("[" + ts(now - 5000) + "] chop624|SS-Thread｜证据=PLZBase#getField|epoch=" + (now - 5000) + "\n");
            w.close();
            // 上次会话没有 CLEAN_EXIT ⇒ 应判硬终止
            FileWriter s = new FileWriter(dir + "/terminalbane-session.txt", false);
            s.write("SESSION_START 10-11 03:00:00.000 ver=old\n");
            s.close();
            hb.createNewFile();
            hb.setLastModified(now);   // 死亡时刻 ≈ 现在
            ActionLedger.beginSession("test");
            System.out.println("--- phase1 判因 = " + ActionLedger.deathVerdict());
            System.out.println("--- phase1 台账  = " + ActionLedger.report());
        } else if ("phase2".equals(mode)) {
            // 再来一次同样的硬终止 ⇒ 应触发熔断 + 写 nointerrupt 到拆弹文件
            long now = System.currentTimeMillis();
            FileWriter w = new FileWriter(dir + "/terminalbane-actions.log", true);
            w.write("[" + ts(now - 3000) + "] chop624|又一条|epoch=" + (now - 3000) + "\n");
            w.close();
            FileWriter s = new FileWriter(dir + "/terminalbane-session.txt", false);
            s.write("SESSION_START 10-11 04:00:00.000 ver=old\n");
            s.close();
            hb.setLastModified(now);
            ActionLedger.beginSession("test");
            System.out.println("--- phase2 判因 = " + ActionLedger.deathVerdict());
            System.out.println("--- phase2 熔断查询 fused(chop624) = " + ActionLedger.fused("chop624"));
            System.out.println("--- phase2 熔断查询 fused(chop257) = " + ActionLedger.fused("chop257"));
        } else if ("phase3".equals(mode)) {
            // 干净退出后不应判硬终止
            FileWriter s = new FileWriter(dir + "/terminalbane-session.txt", false);
            s.write("SESSION_START 10-11 05:00:00.000 ver=old\nCLEAN_EXIT 10-11 05:30:00.000\n");
            s.close();
            ActionLedger.beginSession("test");
            System.out.println("--- phase3 判因 = " + ActionLedger.deathVerdict() + "（应为 - ⇒ 干净退出）");
        }
    }
    private static String ts(long t) {
        return new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS").format(new java.util.Date(t));
    }
}
