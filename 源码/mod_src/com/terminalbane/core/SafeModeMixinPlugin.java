package com.terminalbane.core;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

/**
 * 【修626-BJ · 1】**真·零干预安全模式（mod 侧）**：safeMode 打开时**所有我方 mixin 一律不注入**。
 *
 * <p>为什么不是"在 mixin 里判 safeMode 然后返回"：那只是"不动作"，但 mixin 仍会**改写目标类字节**
 * （注入方法、加接口），依然可能和别的 mod/原版冲突。这个插件让 mixin 在**注入之前**就被跳过 ⇒
 * 目标类**保持原样**，这是真正"什么都不做"。
 *
 * <p>读取（任一命中即视为安全模式，只需在**启动前**存在）：
 * <ol>
 *   <li>系统属性 {@code -Dterminalbane.safeMode=1}；</li>
 *   <li>mod 配置文件里 {@code safeMode=true}；</li>
 *   <li>标记文件 {@code /storage/emulated/0/FCL/terminalbane-safemode.txt}（存在即安全模式）。</li>
 * </ol>
 * 读不到 ⇒ 按正常模式（安全模式是"显式选择"，不能因为读不到文件就把功能全关）。
 */
public class SafeModeMixinPlugin implements IMixinConfigPlugin {

    private static volatile Boolean cached = null;

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        // 【修626-BL】统一交给 MixinPolicy 裁决：
        //   安全模式 ⇒ 全跳过；否则按类别（attack/defense/observe）开关；未分类的（core）一律保留。
        try {
            return MixinPolicy.shouldApply(mixinClassName);
        } catch (Throwable t) {
            return !safeMode();
        }
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    /** 是否安全模式（一次判定后缓存）。 */
    public static boolean safeMode() {
        Boolean c = cached;
        if (c != null) {
            return c.booleanValue();
        }
        boolean v = false;
        try {
            if ("1".equals(System.getProperty("terminalbane.safeMode", "0"))) {
                v = true;
            }
        } catch (Throwable ignored) {
        }
        if (!v) {
            try {
                if (new File("/storage/emulated/0/FCL/terminalbane-safemode.txt").isFile()) {
                    v = true;
                }
            } catch (Throwable ignored) {
            }
        }
        if (!v) {
            try {
                File f = new File("/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties");
                if (f.isFile()) {
                    for (String ln : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                        String t = ln == null ? "" : ln.trim();
                        if (t.startsWith("safeMode=") && t.toLowerCase(java.util.Locale.ROOT).contains("true")) {
                            v = true;
                        }
                    }
                }
            } catch (Throwable ignored) {
        }
        }
        cached = Boolean.valueOf(v);
        return v;
    }
}
