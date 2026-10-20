package com.terminalbane.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 【2026-10-21】安全模式解析的纯离线测试（不碰实机取证目录）。
 *
 * <p>覆盖：marker 不存在 / 存在 / 删除；系统属性 1 / 0。
 * 通过 {@code -Dtb.safemode.marker=<临时文件>} 把 marker 路径指到 /tmp。
 */
public final class TestSafeMode {

    private static int ok;
    private static int fail;

    private TestSafeMode() {
    }

    public static void main(String[] args) throws Exception {
        String oldProp = System.getProperty(SafeMode.PROPERTY);
        String oldMarker = System.getProperty(SafeMode.MARKER_PROPERTY);
        Path tmp = Files.createTempFile("tb-safe-", ".txt");
        // 先删掉 createTempFile 创建的空文件：第一步要验证“marker 不存在”分支。
        Files.deleteIfExists(tmp);
        try {
            System.clearProperty(SafeMode.PROPERTY);
            System.setProperty(SafeMode.MARKER_PROPERTY, tmp.toString());
            check("marker 不存在 ⇒ false", !SafeMode.externalRequested());

            Files.write(tmp, "marker".getBytes(StandardCharsets.UTF_8));
            check("marker 存在 ⇒ true", SafeMode.externalRequested());

            Files.deleteIfExists(tmp);
            check("marker 删除 ⇒ false", !SafeMode.externalRequested());

            System.setProperty(SafeMode.PROPERTY, "1");
            check("系统属性=1 ⇒ true", SafeMode.externalRequested());

            System.setProperty(SafeMode.PROPERTY, "0");
            check("系统属性=0 ⇒ false", !SafeMode.externalRequested());
        } finally {
            restore(SafeMode.PROPERTY, oldProp);
            restore(SafeMode.MARKER_PROPERTY, oldMarker);
            try {
                Files.deleteIfExists(tmp);
            } catch (Throwable ignored) {
                /* 允许：临时文件清理失败不影响测试结论 */
            }
        }
        System.out.println("== 安全模式解析：通过 " + ok + " / 失败 " + fail + " ==");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static void restore(String key, String value) {
        try {
            if (value == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, value);
            }
        } catch (Throwable ignored) {
            /* 允许：属性恢复失败不影响测试结论 */
        }
    }

    private static void check(String name, boolean cond) {
        if (cond) {
            ok++;
        } else {
            fail++;
            System.out.println("❌ " + name);
        }
    }
}
