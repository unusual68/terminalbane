package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 【修759】配置 schema：把配置类的 public static 字段渲染成 JSON，供 APK 自动生成表单。
 *
 * <p>为什么不在 APK 里硬编码键名：BaneConfig 有 354 个键、还在长；硬编码的表单永远落后，
 * 而且"改了键名/删了键" APK 不知道。schema 由 mod 自报，APK 只负责画。
 *
 * <p>安全：<b>不输出</b>名字里带 token / secret / password / key 的字段（那些是凭据，不是配置）。
 */
public final class BaneSchema {

    /** 【修793】凭据类关键词：命中即不输出（schema 只该给"可调的配置"，不该给密钥）。 */
    private static final String[] DENY = {
            "token", "secret", "password", "passwd", "key", "auth",
            "credential", "session", "apikey", "privatekey", "signature"
    };

    private BaneSchema() {
    }

    /** 渲染 JSON（数组，按字段名排序，稳定输出便于 diff）。 */
    public static String render(Class<?> cls) {
        if (cls == null) {
            return "{\"ok\":false,\"err\":\"no-class\",\"fields\":[]}";
        }
        List<String> items = new ArrayList<String>();
        try {
            Field[] fs = cls.getFields();
            List<Field> keep = new ArrayList<Field>();
            for (Field f : fs) {
                int m = f.getModifiers();
                if (!Modifier.isStatic(m)) {
                    continue;
                }
                if (denied(f.getName())) {
                    continue;
                }
                String t = typeName(f.getType());
                if (t == null) {
                    continue;
                }
                keep.add(f);
            }
            Collections.sort(keep, new java.util.Comparator<Field>() {
                @Override
                public int compare(Field a, Field b) {
                    return a.getName().compareTo(b.getName());
                }
            });
            for (Field f : keep) {
                String t = typeName(f.getType());
                Object v;
                try {
                    v = f.get(null);
                } catch (Throwable e) {
                    v = null;
                }
                items.add("{\"name\":\"" + BaneBridgeCore.jsonEscape(f.getName())
                        + "\",\"type\":\"" + t + "\""
                        + ",\"readonly\":" + Modifier.isFinal(f.getModifiers())
                        // 【修1029·K2】桥可写性由 mod 自报：APK 不再靠本地镜像猜哪些键会被 403。
                        //   计算口径就是 /tb/toggle 真正使用的 toggleAllowedDynamic（封条+危险+防御命名+白名单）。
                        + ",\"toggleAllowed\":" + BaneBridgeCore.toggleAllowedDynamic(cls, f.getName())
                        + ",\"value\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(v)) + "\"}");
            }
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(t))
                    + "\",\"fields\":[]}";
        }
        StringBuilder sb = new StringBuilder(64 + items.size() * 64);
        sb.append("{\"ok\":true,\"count\":").append(items.size()).append(",\"fields\":[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(items.get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    static boolean denied(String name) {
        if (name == null) {
            return true;
        }
        // 【审查P1-1】内部状态字段不渲染进 /tb/schema（名单统一来自 BaneBridgeCore）
        if (BaneBridgeCore.isInternalState(name)) {
            return true;
        }
        String n = name.toLowerCase();
        for (String d : DENY) {
            if (n.indexOf(d) >= 0) {
                return true;
            }
        }
        return false;
    }

    /** 只支持能安全往返的类型；其余返回 null（不渲染）。 */
    static String typeName(Class<?> c) {
        if (c == boolean.class) {
            return "bool";
        }
        if (c == int.class) {
            return "int";
        }
        if (c == long.class) {
            return "long";
        }
        if (c == double.class || c == float.class) {
            return "num";
        }
        if (c == String.class) {
            return "string";
        }
        return null;
    }
}
