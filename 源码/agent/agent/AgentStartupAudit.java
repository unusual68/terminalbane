package com.terminalbane.agent;

/**
 * 【车D-3】启动期审计：从 TBAgent 抽出的自包含检查（剑 mod 在场 / javaagent 白名单 / 自跳服务）。
 *
 * <p>抽出原因：TBAgent 已到复杂度棘轮上限；这些方法只依赖 AgentConfig/AgentLog/SelfJump，
 * 放在独立类里既能降行数，也让“启动审计”有单一入口。
 */
final class AgentStartupAudit {

    private AgentStartupAudit() {
    }

    /** 第28轮修4：剑 mod（terminalbane）在不在 mods 目录里（排除 .disabled）。 */
    static boolean swordModPresent(AgentConfig cfg) {
        try {
            java.io.File dir = new java.io.File(cfg.modsDir);
            if (!dir.isDirectory()) {
                return false; // 目录都找不到：宁可静默，也不乱改字节码
            }
            java.io.File[] files = dir.listFiles();
            if (files == null) {
                return false;
            }
            for (java.io.File f : files) {
                String n = f.getName();
                if (n.startsWith("terminalbane") && n.endsWith(".jar")) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 第31轮修12：未知 javaagent 告警（白名单之外的一律点名）。 */
    static void auditJavaAgents(String audit, String[] knownAgents) {
        try {
            if (audit == null || !audit.contains("javaagent")) {
                return;
            }
            String tail = audit.substring(audit.indexOf("javaagent"));
            String[] pieces = tail.split("｜|,|\\|");
            for (String piece : pieces) {
                String p = piece.trim();
                if (!p.endsWith(".jar")) {
                    continue;
                }
                boolean known = false;
                for (String k : knownAgents) {
                    if (p.contains(k)) {
                        known = true;
                        break;
                    }
                }
                if (!known) {
                    AgentLog.warn("未知 javaagent（不在白名单）：" + p);
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /** 【第32轮修155】自跳服务审计：扫 mods 目录里带 ModLauncher ITransformationService 的 jar。只记录、不处置。 */
    static void auditTransformServices(AgentConfig cfg) {
        try {
            if (!cfg.hiddenAudit) {
                return;
            }
            java.io.File dir = new java.io.File(cfg.modsDir);
            try {
                SelfJump.scan(dir);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            java.io.File[] files = dir.listFiles();
            if (files == null) {
                return;
            }
            for (java.io.File f : files) {
                try {
                    String n = f.getName();
                    if (!n.endsWith(".jar") || n.endsWith(".disabled")) {
                        continue;
                    }
                    java.util.zip.ZipFile zf = new java.util.zip.ZipFile(f);
                    try {
                        boolean hit = zf.getEntry("META-INF/services/cpw.mods.modlauncher.api.ITransformationService") != null;
                        if (hit) {
                            AgentLog.info("[自跳审计] " + n + " 带 ModLauncher ITransformationService（可自跳注入）");
                        }
                    } finally {
                        try {
                            zf.close();
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }
}
