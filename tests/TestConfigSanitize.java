package com.terminalbane.agent;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 【2026-10-21 · 评审 P1-3】配置自救：列表值后的行内注释必须拆到独立注释行，且中文按 UTF-8 保留。 */
public class TestConfigSanitize {
    public static void main(String[] args) throws Exception {
        Path p = Files.createTempFile("tb-cfg-", ".properties");
        String in = "heldNsExtra=endlesschaos,arcanevortex  # 【车45BP·修558】内容模组加白\n"
                + "enabled=true\n";
        Files.write(p, in.getBytes(StandardCharsets.UTF_8));

        Class<?> c = Class.forName("com.terminalbane.agent.AgentConfig");
        Method m = c.getDeclaredMethod("sanitizeConfigFile", String.class);
        m.setAccessible(true);
        m.invoke(null, p.toString());

        String out = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        boolean valueOk = out.contains("heldNsExtra=endlesschaos,arcanevortex\n");
        boolean commentOk = out.contains("# 【车45BP·修558】内容模组加白");
        boolean noInline = !out.contains("heldNsExtra=endlesschaos,arcanevortex  #");
        System.out.println("值行=" + valueOk + " 注释独立=" + commentOk + " 无行内残留=" + noInline);
        if (!valueOk || !commentOk || !noInline) {
            System.out.println("FAIL: 配置自救没有把列表值的行内注释拆开/中文没有按 UTF-8 保留");
            System.out.println(out);
            System.exit(1);
        }
        System.out.println("PASS: 配置自救（列表值行内注释 + UTF-8）");
    }
}
