package com.terminalbane.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;

/**
 * 【2026-12-19 · 通用做法 StableClassWriter / ClassStruct】
 * 帧计算用的 {@link ClassWriter}：{@link #getCommonSuperClass} 走离线层次解析，
 * 不触发 Class.forName；字节取不到时退回 {@code java/lang/Object}（不产坏帧、不阻断写入）。
 */
public final class StableClassWriter extends ClassWriter {

    private final ClassLoader loader;

    public StableClassWriter(ClassReader cr, int flags, ClassLoader loader) {
        super(cr, flags);
        this.loader = loader;
    }

    @Override
    protected String getCommonSuperClass(String type1, String type2) {
        try {
            String r = ClassHierarchy.commonSuper(type1, type2, loader);
            return r == null ? "java/lang/Object" : r;
        } catch (Throwable t) {
            return "java/lang/Object";
        }
    }
}
