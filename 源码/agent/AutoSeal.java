package com.terminalbane.agent;

/**
 * 【修626-BJ · 4】**自动封印的唯一出口**：所有"自动判据想封这个类"的地方都走这里 ——
 * 提议制打开时只写提议、不动手；你批准后才真正加入封印名单。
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
