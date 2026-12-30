package com.terminalbane.client;

import com.terminalbane.client.ModernOptions.BooleanOption;
import com.terminalbane.client.ModernOptions.ButtonOption;
import com.terminalbane.client.ModernOptions.CategoryOption;
import com.terminalbane.client.ModernOptions.DoubleSliderOption;
import com.terminalbane.client.ModernOptions.EnumOption;
import com.terminalbane.client.ModernOptions.LabelOption;
import com.terminalbane.client.ModernOptions.ModernOption;
import com.terminalbane.client.ModernOptions.StringOption;
import com.terminalbane.core.BaneConfig;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 【修760】把「剑界面」（{@link BaneConfigScreen} 的 PAGE_TABLE）导出成 JSON，供 APK 在悬浮窗里重建。
 *
 * <p><b>为什么能这么做</b>：整张界面由唯一真源 {@code PAGE_TABLE} 驱动，每页是一个
 * {@code Consumer<BaneConfigScreen>}；{@code add()} 只是往 {@code options} 里塞对象。
 * 所以不开窗、不渲染，也能把某一页的控件树构建出来（headless）。
 *
 * <p><b>必须在客户端主线程调用</b>：控件类是 GUI 类，且 setter 里会改 BaneConfig 并 save。
 * 本类用 {@code Minecraft.execute} + 闩锁把调用切过去并等结果（超时 800ms，宁可不回也不卡桥）。
 */
public final class BaneUiExport {

    private BaneUiExport() {
    }

    // ------------------------------------------------------------------ 对外

    /** 页清单：{i,cat,short,full}。 */
    public static String pages() {
        return call(new Callable<String>() {
            @Override
            public String call() throws Exception {
                return pages0();
            }
        }, "{\"ok\":false,\"err\":\"client-timeout\"}");
    }

    /** 某一页的控件树。 */
    public static String dump(final int page) {
        return call(new Callable<String>() {
            @Override
            public String call() throws Exception {
                return dump0(page);
            }
        }, "{\"ok\":false,\"err\":\"client-timeout\"}");
    }

    /** 改一项。 */
    public static String set(final int page, final int item, final String value) {
        return call(new Callable<String>() {
            @Override
            public String call() throws Exception {
                return set0(page, item, value);
            }
        }, "{\"ok\":false,\"err\":\"client-timeout\"}");
    }

    // ------------------------------------------------------------------ 实现

    private static String pages0() throws Exception {
        Object[][] table = table();
        String[] cats = cats();
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"ok\":true,\"count\":").append(table.length).append(",\"cats\":[");
        for (int i = 0; i < cats.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(esc(cats[i])).append('"');
        }
        sb.append("],\"pages\":[");
        for (int i = 0; i < table.length; i++) {
            Object[] row = table[i];
            if (row == null || row.length < 4) {
                continue;
            }
            int cat = row[0] instanceof Integer ? ((Integer) row[0]).intValue() : 0;
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"i\":").append(i)
                    .append(",\"cat\":").append(cat)
                    .append(",\"catName\":\"").append(esc(catName(cats, cat))).append('"')
                    .append(",\"short\":\"").append(esc(String.valueOf(row[1]))).append('"')
                    .append(",\"full\":\"").append(esc(String.valueOf(row[2]))).append('"')
                    .append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String dump0(int page) throws Exception {
        List<ModernOption> opts = build(page);
        Object[][] table = table();
        String full = (page >= 0 && page < table.length) ? String.valueOf(table[page][2]) : "";
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"ok\":true,\"page\":").append(page)
                .append(",\"full\":\"").append(esc(full)).append("\",\"items\":[");
        for (int i = 0; i < opts.size(); i++) {
            ModernOption o = opts.get(i);
            String kind = kindOf(o);
            if (kind == null) {
                continue;
            }
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"i\":").append(i)
                    .append(",\"k\":\"").append(kind).append('"')
                    .append(",\"name\":\"").append(esc(plain(o))).append('"')
                    .append(",\"v\":\"").append(esc(valueOf(o))).append('"');
            if (o instanceof DoubleSliderOption) {
                DoubleSliderOption d = (DoubleSliderOption) o;
                sb.append(",\"min\":").append(fieldD(o, "min"))
                        .append(",\"max\":").append(fieldD(o, "max"))
                        .append(",\"step\":").append(fieldD(o, "step"))
                        .append(",\"int\":").append(fieldB(o, "integer"));
            }
            if (o instanceof EnumOption) {
                sb.append(",\"values\":[");
                Object[] vals = (Object[]) field(o, "values");
                if (vals != null) {
                    for (int k = 0; k < vals.length; k++) {
                        if (k > 0) {
                            sb.append(',');
                        }
                        sb.append('"').append(esc(String.valueOf(vals[k]))).append('"');
                    }
                }
                sb.append(']');
            }
            if (o instanceof ButtonOption) {
                sb.append(",\"text\":\"").append(esc(String.valueOf(field(o, "buttonText")))).append('"');
            }
            sb.append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String set0(int page, int item, String value) throws Exception {
        List<ModernOption> opts = build(page);
        if (item < 0 || item >= opts.size()) {
            return "{\"ok\":false,\"err\":\"bad-index\"}";
        }
        ModernOption o = opts.get(item);
        try {
            if (o instanceof BooleanOption) {
                setter(o).accept(Boolean.valueOf(Boolean.parseBoolean(value)));
            } else if (o instanceof DoubleSliderOption) {
                DoubleSliderOption d = (DoubleSliderOption) o;
                double v = Double.parseDouble(value);
                if (Boolean.TRUE.equals(fieldB(o, "integer"))) {
                    v = Math.rint(v);
                }
                setter(o).accept(Double.valueOf(v));
            } else if (o instanceof StringOption) {
                setter(o).accept(value == null ? "" : value);
            } else if (o instanceof EnumOption) {
                Object[] vals = (Object[]) field(o, "values");
                Object hit = null;
                if (vals != null) {
                    for (Object v : vals) {
                        if (v != null && String.valueOf(v).equalsIgnoreCase(value)) {
                            hit = v;
                            break;
                        }
                    }
                }
                if (hit == null) {
                    return "{\"ok\":false,\"err\":\"enum-value\"}";
                }
                setter(o).accept(hit);
            } else if (o instanceof ButtonOption) {
                Object action = field(o, "action");
                if (action instanceof Consumer) {
                    // 【修783】不能传 null：有 2 个按钮（DefenseCheckup「清屏模式」、LowLevel「触发 agent 重载」）
                    // 的 action 里会调用 button.setMessage(...) 之类 ⇒ 传 null 必 NPE，
                    // APK 那边看到的就是"点了没反应"。这里构造一个离屏 dummy Button 传进去。
                    Object dummy = dummyButton();
                    ((Consumer<Object>) action).accept(dummy);
                } else {
                    return "{\"ok\":false,\"err\":\"button-needs-screen\"}";
                }
            } else {
                return "{\"ok\":false,\"err\":\"readonly-item\"}";
            }
            BaneConfig.save();
            return "{\"ok\":true,\"i\":" + item + ",\"v\":\"" + esc(valueOf(build(page).size() > item
                    ? build(page).get(item) : o)) + "\"}";
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":\"" + esc(String.valueOf(t)) + "\"}";
        }
    }

    /** 离屏 dummy 按钮（1x1、无动作），只为了让 action 里的 setMessage 之类不炸。 */
    static Object dummyButton() {
        try {
            return net.minecraft.client.gui.components.Button
                    .builder(net.minecraft.network.chat.Component.literal("tb"), b -> {
                    })
                    .bounds(0, 0, 1, 1)
                    .build();
        } catch (Throwable t) {
            return null;
        }
    }

    /** headless 构建一页的控件树（不开窗、不渲染）。 */
    static List<ModernOption> build(int page) throws Exception {
        BaneConfigScreen s = new BaneConfigScreen();
        Field pf = BaneConfigScreen.class.getDeclaredField("page");
        pf.setAccessible(true);
        pf.setInt(s, page);
        Field of = BaneConfigScreen.class.getDeclaredField("options");
        of.setAccessible(true);
        Object list = of.get(s);
        if (!(list instanceof List)) {
            return new ArrayList<ModernOption>();
        }
        List<ModernOption> opts = (List<ModernOption>) list;
        opts.clear();
        Method m = BaneConfigScreen.class.getDeclaredMethod("buildCurrentPage");
        m.setAccessible(true);
        m.invoke(s);
        return opts;
    }

    static Object[][] table() throws Exception {
        Field f = BaneConfigScreen.class.getDeclaredField("PAGE_TABLE");
        f.setAccessible(true);
        return (Object[][]) f.get(null);
    }

    static String[] cats() throws Exception {
        Field f = BaneConfigScreen.class.getDeclaredField("CAT_NAMES");
        f.setAccessible(true);
        Object v = f.get(null);
        if (v instanceof String[]) {
            return (String[]) v;
        }
        return new String[0];
    }

    static String catName(String[] cats, int cat) {
        if (cat >= 0 && cat < cats.length) {
            return cats[cat];
        }
        return String.valueOf(cat);
    }

    static String kindOf(ModernOption o) {
        if (o instanceof LabelOption) {
            return "label";
        }
        if (o instanceof CategoryOption) {
            return "cat";
        }
        if (o instanceof BooleanOption) {
            return "bool";
        }
        if (o instanceof DoubleSliderOption) {
            return "slider";
        }
        if (o instanceof EnumOption) {
            return "enum";
        }
        if (o instanceof StringOption) {
            return "string";
        }
        if (o instanceof ButtonOption) {
            return "button";
        }
        return null;
    }

    static String plain(ModernOption o) {
        try {
            Object n = o.name;
            if (n instanceof net.minecraft.network.chat.Component) {
                return ((net.minecraft.network.chat.Component) n).getString();
            }
            return String.valueOf(o.name);
        } catch (Throwable t) {
            return "";
        }
    }

    static String valueOf(ModernOption o) {
        try {
            if (o instanceof BooleanOption) {
                Object v = ((Supplier<?>) field(o, "getter")).get();
                return String.valueOf(Boolean.TRUE.equals(v));
            }
            if (o instanceof DoubleSliderOption || o instanceof EnumOption || o instanceof StringOption) {
                Object g = field(o, "getter");
                if (g instanceof Supplier) {
                    Object v = ((Supplier<?>) g).get();
                    return v == null ? "" : String.valueOf(v);
                }
            }
            if (o instanceof ButtonOption) {
                return "";
            }
            return "";
        } catch (Throwable t) {
            return "";
        }
    }

    @SuppressWarnings("unchecked")
    static Consumer<Object> setter(ModernOption o) throws Exception {
        Object s = field(o, "setter");
        if (s instanceof Consumer) {
            return (Consumer<Object>) s;
        }
        throw new IllegalStateException("no-setter");
    }

    static Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    static double fieldD(Object o, String name) {
        try {
            Object v = field(o, name);
            return v instanceof Number ? ((Number) v).doubleValue() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    static boolean fieldB(Object o, String name) {
        try {
            Object v = field(o, name);
            return v instanceof Boolean && (Boolean) v;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 切到客户端主线程执行并等待（超时返回兜底值）。 */
    static <T> T call(final Callable<T> c, T fallback) {
        try {
            final Object[] res = new Object[1];
            final CountDownLatch latch = new CountDownLatch(1);
            net.minecraft.client.Minecraft.getInstance().execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        res[0] = c.call();
                    } catch (Throwable ignored) {
                        /* 允许：单次导出失败由兜底值承担 */
                    } finally {
                        latch.countDown();
                    }
                }
            });
            if (!latch.await(800, TimeUnit.MILLISECONDS)) {
                return fallback;
            }
            return res[0] == null ? fallback : (T) res[0];
        } catch (Throwable t) {
            return fallback;
        }
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (ch < 0x20) {
                        sb.append(' ');
                    } else {
                        sb.append(ch);
                    }
            }
        }
        return sb.toString();
    }
}
