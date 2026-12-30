package com.terminalbane.agent;

/**
 * 【修626-BJ · 4】**自动封印的唯一出口**：所有"自动判据想封这个类"的地方都走这里 ——
 * 提议制打开时只写提议、不动手；你批准后才真正加入封印名单。
 *
 * 【修650 · 2026-10-29】这里同时是**来源登记**的入口：自动判据加进来的条目，
 * 绝不能在下一次被实体护栏当成"用户点名"放行（详见 {@link SealProvenance}）。
 */
final class AutoSeal {

    private AutoSeal() {
    }

    /** @return true = 已加入封印名单（或提议制关闭）；false = 只写了提议 */
    static boolean add(AgentConfig cfg, String dotOrSlash, String reason) {
        try {
            if (dotOrSlash == null || dotOrSlash.length() < 4) {
                return false;
            }
            String dot = dotOrSlash.replace('/', '.');
            // 【修650】先登记来源：无论这次是否真的加进名单，这条都是**自动判据**加的，
            //   不是用户写的 ⇒ 实体护栏不该把它算成用户意图。
            SealProvenance.noteAuto(dot, reason);
            if (!Proposals.allowAutoSeal(cfg, dot, reason)) {
                return false;
            }
            if (cfg != null && !cfg.sealClasses.contains(dot)) {
                cfg.sealClasses.add(dot);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
