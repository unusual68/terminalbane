package com.terminalbane.client;

import com.terminalbane.client.ui.BaneButton;
import com.terminalbane.client.ui.BaneSlider;
import com.terminalbane.client.ui.BaneSwitch;
import com.terminalbane.client.ui.BaneTheme;
import com.terminalbane.client.ui.RoundedRectRenderer;
import com.terminalbane.client.ui.WanyueLayout;
import com.terminalbane.client.ui.ColorHelper;
import com.terminalbane.client.ui.WanyueSkin;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 「Modern 配置组件库」（第23轮；第31轮修37 去针对化重写注释）——一套现代风格的配置界面组件体系：
 * <ul>
 *   <li>行样式：半透明黑底条 {@code 0x40000000} + 名称在左上 + 控件在下一行；</li>
 *   <li>组件类型齐全：{@code CategoryOption / BooleanOption / IntSliderOption / DoubleSliderOption /
 *       EnumOption / StringOption}；</li>
 *   <li>悬停显示说明（tooltip）。</li>
 * </ul>
 * 说明：这是一套**自研实现**，不读取也不依赖任何第三方 mod 的类。
 */
public final class ModernOptions {

    /** 行高（第32轮修248 版面优化：42→36，标题行+控件条 52→42 ⇒ 一屏多 2~3 行）。 */
    public static final int ROW_HEIGHT = 36;
    /** 行宽（标准）。 */
    public static final int ROW_WIDTH = 320;

    private ModernOptions() {
    }

    // ------------------------------------------------------------------ 基类

    /** 选项行基类（仿它的 {@code ConfigOption}）。 */
    public static abstract class ModernOption {
        public final Component name;
        public final Component tooltip;
        /** 【P1-2026-10-31 界面帧率】`name` 是 final ⇒ 纯文本只算一次（原来每帧 tbPlain+getString）。 */
        private final String plainCache;
        /** heightFor 缓存：宽度不变就直接返回（原来每行每帧要 split 3~6 次）。 */
        private int cachedH = -1;
        private int cachedHW = -1;
        protected int x;
        protected int y;
        protected int rowWidth = ROW_WIDTH;

        protected ModernOption(String name, String tooltip) {
            this.name = Component.literal(name);
            this.tooltip = Component.literal(tooltip);
            this.plainCache = tbPlain(name);
        }

        /** 纯文本名称（已去粗体标记）。子类与渲染都用它，别每次重算。 */
        protected final String plainName() {
            return this.plainCache;
        }

        public void place(int x, int y) {
            this.x = x;
            this.y = y;
        }

        public void place(int x, int y, int rowWidth) {
            this.x = x;
            this.y = y;
            this.rowWidth = rowWidth;
        }

        // ------------------------------------------------------------------ 【修649】控件复用
        //
        // 为什么要有这一层：修410/553 的做法是“每次重排都 buildWidget 一遍可见行”，
        // 滚动 60fps 时就是每秒上千次 removeWidget + new 控件 ⇒ 手机上滑动明显卡。
        // 现在控件**只建一次**（init 时），之后滚动只改 y —— 见 BaneConfigScreen.relayoutContent。

        /** 已建好的控件（null = 本行没有独立控件，或还没建过）。 */
        private AbstractWidget widget;

        /** 取本行的控件；没建过就建一个并记住。 */
        public AbstractWidget widget() {
            if (this.widget == null) {
                this.widget = buildWidget(this.x, this.y);
            }
            return this.widget;
        }

        /** 已经建过控件了吗（滚动时只需要它就能决定“要不要重建”）。 */
        public boolean hasWidget() {
            return this.widget != null;
        }

        /** 行内控件的 y 偏移（控件相对行顶的位置；各选项类自己说了算）。 */
        public int widgetOffsetY() {
            return 0;
        }

        /** 构建控件（返回 null = 这一行没有独立控件，比如分类标题）。 */
        public abstract AbstractWidget buildWidget(int x, int y);

        /**
         * 【修648】这一行需要多高。婉月皮肤下用**参照物口径**：
         * 开关 28 / 数值 42 / 文本 44（见参照物 rebuildRows 的 rowHeight 分支），
         * 说明类行再按折行数另算（见 LabelOption/StatusOption 的覆写）。
         * <p>旧皮肤保持原样返回 {@link #ROW_HEIGHT}：不动旧路径 = 不制造新回归。</p>
         */
        public int heightFor(int width) {
            return ROW_HEIGHT;
        }

        /** 带缓存的 heightFor（宽度不变就不重算 split）。 */
        protected final int heightCached(int width, java.util.function.IntSupplier calc) {
            if (cachedH > 0 && cachedHW == width) {
                return cachedH;
            }
            int h;
            try {
                h = calc.getAsInt();
            } catch (Throwable t) {
                h = ROW_HEIGHT;
            }
            cachedH = h;
            cachedHW = width;
            return h;
        }

        /** 让缓存失效（文本/皮肤变化时调）。 */
        protected final void invalidateHeight() {
            cachedH = -1;
            cachedHW = -1;
        }

        /**
         * 【修647】婉月皮肤下控件是否与名称<b>同一行</b>（开关/枚举/按钮 = 是，放右侧；滑条/文本框 = 否，放下一行）。
         * <p>这是参照物那套“左边名字、右边控件”的排版依据；名称的垂直位置也由它决定。</p>
         */
        public boolean inlineControl() {
            return false;
        }

        /** 【修647】名称右侧还要留多少像素（滑条行给数值、开关行给轨道）。 */
        protected int nameReserve() {
            return inlineControl() ? 168 : 24;
        }

        /** 画行背景 + 名称（在 widgets 之下）。第30轮修1：换风格——纯色深底 + 青蓝细描边 + 左强调条（无彩虹/无扫光）。 */
        public void renderRow(GuiGraphics graphics, int mouseX, int mouseY) {
            boolean hovered = isHovered(mouseX, mouseY);
            // 【第32轮修93】MC 原版风格：不画行底/描边/强调条（与原版选项屏一样，只有文字 + 右侧控件）
            // 【第32轮修94】修「按钮压字」：行名画在**上半格**（y+5），控件条从 y+20 开始，互不遮挡
            if (WanyueSkin.active()) {
                // 【修648】婉月皮肤：**不铺卡片**。参照物的行就是“浅色面板上的一行字 + 右侧控件 + 一条细分隔线”，
                //   没有白卡片、没有描边。悬停只让文字变深（不整行刷底），和参照物一致。
                int nameY = inlineControl() ? y + (heightFor(rowWidth) - 8) / 2 : y + 5;
                WanyueSkin.text(graphics, Minecraft.getInstance().font,
                        ellipsize(plainName(), rowWidth - nameReserve()), x + 2, nameY,
                        hovered ? WanyueSkin.TEXT : WanyueSkin.TEXT_DIM, false);
                WanyueSkin.rowDivider(graphics, x + 1, y + heightFor(rowWidth),
                        rowWidth - 1);
                return;
            }
            if (BaneConfig.vanillaUi) {
                graphics.drawString(Minecraft.getInstance().font, plainName(), x + 5, y + 5,
                        hovered ? 0xFFFFA0 : 0xE0E0E0, false);
                return;
            }
            RoundedRectRenderer.fillRounded(graphics, x, y, rowWidth, ROW_HEIGHT, BaneTheme.RADIUS_ROW,
                    null, hovered ? BaneTheme.ROW_BG_HOVER : BaneTheme.ROW_BG);
            RoundedRectRenderer.borderRounded(graphics, x, y, rowWidth, ROW_HEIGHT, BaneTheme.RADIUS_ROW,
                    null, hovered ? BaneTheme.ROW_BORDER : 0x331E3350, 1);
            RoundedRectRenderer.fillRounded(graphics, x + 2.0F, y + 4.0F, 2.0F, ROW_HEIGHT - 8.0F, 1.0F,
                    null, hovered ? BaneTheme.ACCENT : 0x5538E1FF);
            graphics.drawString(Minecraft.getInstance().font, plainName(), x + 9, y + 4, BaneTheme.TEXT, false);
        }

        /** 【修647】超宽文字裁成「…」结尾（白底面板上不许文字冲出卡片）。 */
        /** 【P1-2026-10-31】ellipsize 缓存：原实现每字符都 out.toString()+font.width（O(n²)），
         *  而 name/tooltip 都是 final ⇒ 同一 (text,width) 的结果可以复用。 */
        private String lastEllIn;
        private int lastEllW;
        private String lastEllOut;

        protected String ellipsize(String text, int maxWidth) {
            if (text == lastEllIn && maxWidth == lastEllW && lastEllOut != null) {
                return lastEllOut;
            }
            String r = ellipsize0(text, maxWidth);
            lastEllIn = text;
            lastEllW = maxWidth;
            lastEllOut = r;
            return r;
        }

        protected static String ellipsize0(String text, int maxWidth) {
            net.minecraft.client.gui.Font font = Minecraft.getInstance().font;
            if (text == null || maxWidth <= 0 || font.width(text) <= maxWidth) {
                return text == null ? "" : text;
            }
            String suffix = "…";
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < text.length(); i++) {
                if (font.width(out.toString() + text.charAt(i) + suffix) > maxWidth) {
                    break;
                }
                out.append(text.charAt(i));
            }
            return out + suffix;
        }

        public boolean isHovered(int mouseX, int mouseY) {
            // 【修647】婉月皮肤下说明行会折行（高度不是 ROW_HEIGHT）⇒ 悬停判定要用**该行自己的高度**，
            //   否则折行的下半截不算悬停：行高亮闪一下、tooltip 消失，看起来像“界面在跳”。
            int h = WanyueSkin.active() ? Math.max(ROW_HEIGHT, heightFor(this.rowWidth)) : ROW_HEIGHT;
            return mouseX >= x && mouseX <= x + rowWidth && mouseY >= y && mouseY <= y + h;
        }

        public void renderTooltipIfHovered(GuiGraphics graphics, int mouseX, int mouseY) {
            if (tooltip.getString().isEmpty()) {
                return; // 空说明不显示悬停框（LabelOption 等）
            }
            if (isHovered(mouseX, mouseY)) {
                // 【第32轮修248】长 tooltip 按 160px 折行（原来渲染成一条长龙，横穿整屏遮住半边内容）
                java.util.List<net.minecraft.util.FormattedCharSequence> lines =
                        Minecraft.getInstance().font.split(tooltip, 160);
                graphics.renderTooltip(Minecraft.getInstance().font, lines, mouseX, mouseY);
            }
        }
    }

    // ------------------------------------------------------------------ 分类标题

    public static class CategoryOption extends ModernOption {
        public CategoryOption(String name) {
            super(name, "");
        }

        @Override
        public AbstractWidget buildWidget(int x, int y) {
            return null;
        }

        @Override
        public void renderRow(GuiGraphics graphics, int mouseX, int mouseY) {
            // 【修648】婉月皮肤：分类标题 = 左对齐的小节标题（深色粗字 + 下方一条淡线），
            //   参照物就是这么处理 “处决与暴击 / 无穷湮灭（连锁）…” 这些小节的，不铺胶囊也不铺条。
            if (WanyueSkin.active()) {
                WanyueSkin.text(graphics, Minecraft.getInstance().font, plainName(), x + 2, y + 6,
                        WanyueSkin.TEXT, true);
                WanyueSkin.rowDivider(graphics, x + 1, y + 22, rowWidth - 1);
                return;
            }
            // 【第32轮修93】MC 原版风格：分类标题 = 纯白文字行
            if (BaneConfig.vanillaUi) {
                graphics.drawString(Minecraft.getInstance().font, plainName(), x + 5, y + 8, 0xFFFFFFFF, false);
                return;
            }
            // 第30轮修1：分类标题 = 深色条 + 左侧青色块 + 白字（不再彩虹字/胶囊）
            RoundedRectRenderer.fillRounded(graphics, x, y, rowWidth, 24, 4.0F, null, BaneTheme.ROW_BG_HEAD);
            RoundedRectRenderer.borderRounded(graphics, x, y, rowWidth, 24, 4.0F, null, 0x5538E1FF, 1);
            RoundedRectRenderer.fillRounded(graphics, x + 3.0F, y + 5.0F, 3.0F, 14.0F, 1.0F, null, BaneTheme.ACCENT);
            graphics.drawString(Minecraft.getInstance().font, plainName(), x + 12, y + 8, 0xFFFFFFFF, false);
        }
    }

    // ------------------------------------------------------------------ 状态文本

    /** 纯文本行（第26轮）：矮行高、无控件，用于显示状态（tooltip 为空时不会显示悬停框）。 */
    public static class LabelOption extends ModernOption {
        public LabelOption(String text) {
            super(text, "");
        }

        @Override
        public AbstractWidget buildWidget(int x, int y) {
            return null;
        }

        /** 【修647】婉月皮肤下按折行数给高度（白底折行后固定 24 会把下一行压掉）。 */
        @Override
        public int heightFor(int width) {
            return heightCached(width, () -> {
                if (!WanyueSkin.active()) {
                    return 24;
                }
                int lines = Minecraft.getInstance().font
                        .split(WanyueSkin.component(plainName(), false), Math.max(40, width - 12)).size();
                return Math.max(20, lines * 10 + 6);
            });
        }

        @Override
        public void renderRow(GuiGraphics graphics, int mouseX, int mouseY) {
            // 【修647】婉月皮肤：纯文字行（深灰、可折行；说明文案不再压在白底上看不清）
            if (WanyueSkin.active()) {
                java.util.List<net.minecraft.util.FormattedCharSequence> lines =
                        Minecraft.getInstance().font.split(WanyueSkin.component(plainName(), false), rowWidth - 12);
                int ly = y + 4;
                for (net.minecraft.util.FormattedCharSequence line : lines) {
                    graphics.drawString(Minecraft.getInstance().font, line, x + 2, ly, WanyueSkin.TEXT_DIM, false);
                    ly += 10;
                }
                return;
            }
            // 【第32轮修93】MC 原版风格：纯文字行（原版灰字）
            if (BaneConfig.vanillaUi) {
                graphics.drawString(Minecraft.getInstance().font, plainName(), x + 5, y + 8, 0xA0A0A0, false);
                return;
            }
            RoundedRectRenderer.fillRounded(graphics, x, y, rowWidth, 24, 4.0F, null, 0x44101A2C);
            graphics.drawString(Minecraft.getInstance().font, plainName(), x + 10, y + 8, BaneTheme.TEXT_DIM, false);
        }
    }

    // ------------------------------------------------------------------ 开关

    // ------------------------------------------------------------------ 动态状态文本（修317）
    /** 【修317】动态状态行：每次渲染都取 supplier 的文本 ⇒ 可以显示**实时计数**（桥拦截数等）。 */
    public static class StatusOption extends ModernOption {
        private final java.util.function.Supplier<String> textSupplier;
        /** 【P1-2026-10-31 界面帧率】状态文本 500ms 缓存：K 菜单每帧都要读，
         *  而 6 个状态行各自会跑一遍 `GuardPulse.lines()`（约 6.7KB 拼接 + 反射）。 */
        private String cachedText = "";
        private long cachedTextAt;

        public StatusOption(java.util.function.Supplier<String> textSupplier) {
            super("", "");
            this.textSupplier = textSupplier;
        }

        /** 取状态文本（500ms 缓存；文本变化时让高度缓存失效）。 */
        private String statusText() {
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - cachedTextAt < 500L) {
                return cachedText;
            }
            String sv = "";
            try {
                sv = textSupplier == null ? "" : String.valueOf(textSupplier.get());
            } catch (Throwable ignored) {
                /* 允许：状态取不到就显示空，不能让界面崩 */
            }
            if (!sv.equals(cachedText)) {
                invalidateHeight();
            }
            cachedText = sv;
            cachedTextAt = now;
            return sv;
        }

        @Override
        public AbstractWidget buildWidget(int x, int y) {
            return null;
        }

        /** 【修647】同 LabelOption：按当前状态文本的折行数给高度。 */
        @Override
        public int heightFor(int width) {
            return heightCached(width, () -> {
                if (!WanyueSkin.active()) {
                    return 24;
                }
                int lines = Minecraft.getInstance().font
                        .split(WanyueSkin.component(statusText(), false), Math.max(40, width - 12)).size();
                return Math.max(20, lines * 10 + 6);
            });
        }

        @Override
        public void renderRow(GuiGraphics graphics, int mouseX, int mouseY) {
            String s = statusText();
            if (WanyueSkin.active()) {
                java.util.List<net.minecraft.util.FormattedCharSequence> lines =
                        Minecraft.getInstance().font.split(WanyueSkin.component(s, false), rowWidth - 12);
                int ly = y + 4;
                for (net.minecraft.util.FormattedCharSequence line : lines) {
                    graphics.drawString(Minecraft.getInstance().font, line, x + 2, ly, WanyueSkin.TEXT_DIM, false);
                    ly += 10;
                }
                return;
            }
            if (BaneConfig.vanillaUi) {
                graphics.drawString(Minecraft.getInstance().font, s, x + 5, y + 8, 0xA0A0A0, false);
                return;
            }
            RoundedRectRenderer.fillRounded(graphics, x, y, rowWidth, 24, 4.0F, null, 0x44101A2C);
            graphics.drawString(Minecraft.getInstance().font, s, x + 10, y + 8, BaneTheme.TEXT_DIM, false);
        }
    }
    public static class BooleanOption extends ModernOption {
        private final Supplier<Boolean> getter;
        private final Consumer<Boolean> setter;

        public BooleanOption(String name, String tooltip, Supplier<Boolean> getter, Consumer<Boolean> setter) {
            super(name, tooltip);
            this.getter = getter;
            this.setter = setter;
        }

        private Component text() {
            boolean value = Boolean.TRUE.equals(getter.get());
            return Component.literal(value ? "§a✓ 开启" : "§c✗ 关闭");
        }

        /** 【修648】婉月皮肤下开关与名称同一行，行高 28（参照物口径）。 */
        @Override
        public boolean inlineControl() {
            return WanyueSkin.active();
        }

        @Override
        public int heightFor(int width) {
            return WanyueSkin.active() ? WanyueLayout.ROW_BOOL : ROW_HEIGHT;
        }

        @Override
        public int widgetOffsetY() {
            int trackH = 20;
            return WanyueSkin.active() ? (heightFor(rowWidth) - trackH) / 2 : 15;
        }

        @Override
        public AbstractWidget buildWidget(int x, int y) {
            if (WanyueSkin.active()) {
                int trackW = 40;
                int trackH = 20;
                return new BaneSwitch(x + rowWidth - trackW - 12, y + (heightFor(rowWidth) - trackH) / 2,
                        trackW, trackH, name, getter, next -> {
                            setter.accept(next);
                            BaneConfig.save();
                        });
            }
            // 第30轮修1：布尔项 = 全宽可点的行条 + 右侧拨动开关（内部只画一个「开/关」字，不再与标签重叠）
            return new BaneSwitch(x + 8, y + 15, rowWidth - 16, 20, name, getter, next -> {
                setter.accept(next);
                BaneConfig.save();
            });
        }
    }

    // ------------------------------------------------------------------ 滑块（double / int 通用）

    public static class DoubleSliderOption extends ModernOption {
        private final Supplier<Double> getter;
        private final Consumer<Double> setter;
        private final double min;
        private final double max;
        private final double step;
        private final boolean integer;

        public DoubleSliderOption(String name, String tooltip,
                                  Supplier<Double> getter, Consumer<Double> setter,
                                  double min, double max, double step, boolean integer) {
            super(name, tooltip);
            this.getter = getter;
            this.setter = setter;
            this.min = min;
            this.max = max;
            this.step = step;
            this.integer = integer;
        }

        /** 【修648】婉月皮肤下数值画在名称行右端 ⇒ 名称要给它让出 56px；行高 42（参照物）。 */
        @Override
        protected int nameReserve() {
            return WanyueSkin.active() ? 56 : super.nameReserve();
        }

        @Override
        public int heightFor(int width) {
            return WanyueSkin.active() ? WanyueLayout.ROW_NUM : ROW_HEIGHT;
        }

        @Override
        public int widgetOffsetY() {
            return WanyueSkin.active() ? WanyueLayout.ROW_NUM - 16 : 15;
        }

        @Override
        public AbstractWidget buildWidget(int x, int y) {
            // 【修647】婉月皮肤：名称在卡片上半行，滑条贴底边（数值由 BaneSlider 画在名称右侧）
            final boolean wanyue = WanyueSkin.active();
            final int sx = x + (wanyue ? 12 : 8);
            final int sy = wanyue ? y + WanyueLayout.ROW_NUM - 16 : y + 15;
            final int sw = rowWidth - (wanyue ? 24 : 16);
            final int sh = wanyue ? 14 : 20;
            // 第29轮修2：圆角滑块（渐变进度 + 圆形滑钮）
            return new BaneSlider(sx, sy, sw, sh, Component.empty(),
                    toRatio(getter.get(), min, max)) {
                {
                    updateMessage();
                }

                private double current() {
                    double raw = min + (max - min) * this.value;
                    if (step > 0.0D) {
                        raw = Math.round(raw / step) * step;
                    }
                    return Math.max(min, Math.min(max, raw));
                }

                @Override
                protected void updateMessage() {
                    double value = current();
                    setMessage(Component.literal(integer ? Long.toString(Math.round(value))
                            : String.format(Locale.ROOT, "%.2f", value)));
                }

                private long lastSaveMs = 0L;

                @Override
                protected void applyValue() {
                    setter.accept(current());   // 内存值立刻生效（拖动时要看到实时数字）
                    // 【接手轮 · 复核 P1】★节流落盘★：AbstractSliderButton 在**每次拖动事件**都会调
                    //   applyValue（javap 实证 onDrag→applyValue 无条件）⇒ 原来每次都 `BaneConfig.save()`
                    //   （整文件读写，且跑在**渲染线程**）⇒ 拖动时掉帧/IO 抖动。
                    //   现在最多每 400ms 写一次；`onRelease` 与「保存并关闭」都会补一次 ⇒ 最终状态必落盘。
                    long nowS = com.terminalbane.core.TrustedClock.monoMillis();
                    if (nowS - lastSaveMs >= 400L) {
                        lastSaveMs = nowS;
                        BaneConfig.save();
                    }
                }

                @Override
                public void onRelease(double mx, double my) {
                    super.onRelease(mx, my);
                    // 松手兜底：立刻落盘（保证"拖完马上关界面/切页"也不丢）
                    BaneConfig.save();
                }
            };
        }

        private static double toRatio(double value, double min, double max) {
            return max <= min ? 0.0D : Math.max(0.0D, Math.min(1.0D, (value - min) / (max - min)));
        }
    }

    // ------------------------------------------------------------------ 颜色（修651）

    /**
     * 【修651 · 2026-10-29】**可调颜色行**：一个色块预览 + 四根滑条（R/G/B/A）。
     *
     * <h3>为什么做成"四根滑条"而不是取色器</h3>
     * 手机端取色器（色相盘 + 拖动手势）在这套按行布局的界面里很难塞进去：盘子要么太小
     * （6 寸屏上摸不准），要么占掉半屏。而颜色项有 13 个 —— 给每个都配一个色相盘不现实。
     * 四根滑条是**行内布局天然适配**的：它和现有的 {@link DoubleSliderOption} 长得一样，
     * 用户已经会拖了；而且能精确调**透明度**（面板/文字半透明色必须能调 alpha）。
     *
     * <p>色块会按当前 alpha 叠在**棋盘格**上画 —— 否则 alpha=0 的颜色看上去和黑色一样，
     * 用户会以为"没生效"。</p>
     *
     * <p>每根滑条拖动都立刻 {@link WanyueSkin#applyPalette()} + 重绘 ⇒ 调整是**实时**可见的。</p>
     */
    public static class ColorOption extends ModernOption {
        private final Supplier<Integer> getter;
        private final Consumer<Integer> setter;

        /** 四个通道的滑条（懒建；同一行只建一次，见基类 widget 复用约定）。 */
        private final java.util.List<AbstractWidget> channels = new java.util.ArrayList<AbstractWidget>();

        public ColorOption(String name, String tooltip,
                           Supplier<Integer> getter, Consumer<Integer> setter) {
            super(name, tooltip);
            this.getter = getter;
            this.setter = setter;
        }

        /** 色块高度 + 四根滑条 = 一行放不下 ⇒ 婉月皮肤下给足高度。 */
        @Override
        public int heightFor(int width) {
            return WanyueSkin.active() ? 128 : 118;
        }

        @Override
        public boolean inlineControl() {
            return false;   // 滑条在名称下一行
        }

        @Override
        public int widgetOffsetY() {
            return 0;       // 控件容器自己带相对定位
        }

        @Override
        public AbstractWidget buildWidget(int x, int y) {
            // 返回一个"容器"：它自身不画东西，只负责把四根滑条挂到屏幕上。
            // 为什么用容器而不是返回 4 个控件：基类的 widget 复用约定只存一个。
            final int baseY = y + 26;
            final int baseX = x + 12;
            final int w = rowWidth - 24;
            final int h = 14;
            channels.clear();
            String[] labels = {"R", "G", "B", "A"};
            for (int i = 0; i < 4; i++) {
                final int idx = i;
                final Component label = Component.literal(labels[i]);
                BaneSlider slider = new BaneSlider(baseX, baseY + i * (h + 6), w, h, label,
                        channelValue(idx) / 255.0D) {
                    @Override
                    protected void updateMessage() {
                        setMessage(Component.literal(labels[idx] + " " + channelValue(idx)));
                    }

                    @Override
                    protected void applyValue() {
                        int cur = getter.get();
                        int v = (int) Math.round(this.value * 255.0D);
                        // 滑条、getter 和写回统一按 R/G/B/A 排列；颜色本身仍是 ARGB int。
                        int next = idx == 0 ? ColorHelper.argb(ColorHelper.alpha(cur), v,
                                        ColorHelper.green(cur), ColorHelper.blue(cur))
                                : idx == 1 ? ColorHelper.argb(ColorHelper.alpha(cur),
                                        ColorHelper.red(cur), v, ColorHelper.blue(cur))
                                : idx == 2 ? ColorHelper.argb(ColorHelper.alpha(cur), ColorHelper.red(cur),
                                        ColorHelper.green(cur), v)
                                : ColorHelper.withAlpha(cur, v);
                        setter.accept(next);
                        WanyueSkin.applyPalette();   // 【修651】立刻灌进皮肤字段 ⇒ 下一帧就能看到
                        BaneConfig.save();
                    }

                    @Override
                    public void onRelease(double mx, double my) {
                        super.onRelease(mx, my);
                        BaneConfig.save();
                    }
                };
                channels.add(slider);
            }
            return new ChannelHost(baseX, y, w, channels, getter);
        }

        /** 取当前颜色的第 idx 个通道（0=R 1=G 2=B 3=A）。 */
        private int channelValue(int idx) {
            int c = getter.get();
            return idx == 0 ? ColorHelper.red(c) : idx == 1 ? ColorHelper.green(c)
                    : idx == 2 ? ColorHelper.blue(c) : ColorHelper.alpha(c);
        }

        /**
         * 承载四根滑条的容器：自己画**色块 + 棋盘格底**，并把四根滑条作为子控件挂出去。
         * <p>这里继承 {@code AbstractWidget} 只为拿到 x/y 并让它进 widget 列表，
         * 真正的滑条由 {@link #subWidgets()} 交给屏幕去 addRenderableWidget。</p>
         */
        public static class ChannelHost extends AbstractWidget {
            private final java.util.List<AbstractWidget> children;
            private final Supplier<Integer> colorSource;

            ChannelHost(int x, int y, int w, java.util.List<AbstractWidget> children,
                        Supplier<Integer> colorSource) {
                super(x, y, w, 30, Component.empty());
                this.children = children;
                this.colorSource = colorSource;
            }

            public java.util.List<AbstractWidget> subWidgets() {
                return children;
            }

            /** 屏幕只移动父行；保留子滑条的相对位置，并让绘制与点击命中使用同一坐标。 */
            @Override
            public void setX(int x) {
                int dx = x - getX();
                super.setX(x);
                for (AbstractWidget child : children) {
                    child.setX(child.getX() + dx);
                }
            }

            @Override
            public void setY(int y) {
                int dy = y - getY();
                super.setY(y);
                for (AbstractWidget child : children) {
                    child.setY(child.getY() + dy);
                }
            }

            @Override
            protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
                // 【修651】色块 + 当前值文本。**每帧现取** getter 的颜色 ⇒ 拖动滑条时色块立刻跟着变，
                //   不需要重建控件（重建会在拖动手势中途把控件换掉，手感会断）。
                int c = colorSource.get();
                WanyueSkin.colorSwatch(g, getX(), getY(), Math.min(96, getWidth()), 22, c);
                String hex = String.format("#%08X", c);
                String argb = "A" + ColorHelper.alpha(c) + " R" + ColorHelper.red(c)
                        + " G" + ColorHelper.green(c) + " B" + ColorHelper.blue(c);
                WanyueSkin.text(g, Minecraft.getInstance().font, hex,
                        getX() + Math.min(96, getWidth()) + 8, getY() + 3, WanyueSkin.TEXT, false);
                WanyueSkin.text(g, Minecraft.getInstance().font, argb,
                        getX() + Math.min(96, getWidth()) + 8, getY() + 13, WanyueSkin.TEXT_MUTED, false);
            }

            @Override
            protected void updateWidgetNarration(net.minecraft.client.gui.narration.NarrationElementOutput out) {
                // 颜色行不走朗读
            }
        }
    }

    // ------------------------------------------------------------------ 枚举

    public static class EnumOption<T extends Enum<T>> extends ModernOption {
        private final Supplier<T> getter;
        private final Consumer<T> setter;
        private final T[] values;

        public EnumOption(String name, String tooltip, Supplier<T> getter, Consumer<T> setter, Class<T> type) {
            super(name, tooltip);
            this.getter = getter;
            this.setter = setter;
            this.values = type.getEnumConstants();
        }

        /** 【修647】婉月皮肤下枚举控件放在名称右侧（同一行）。 */
        @Override
        public boolean inlineControl() {
            return WanyueSkin.active();
        }

        @Override
        public AbstractWidget buildWidget(int x, int y) {
            if (WanyueSkin.active()) {
                BaneButton chip = new BaneButton(x + rowWidth - 132, y + (heightFor(rowWidth) - 20) / 2, 120, 20,
                        Component.literal(enumText(false)), button -> {
                            T cur = getter.get();
                            int idx = 0;
                            for (int i = 0; i < values.length; i++) {
                                if (values[i] == cur) {
                                    idx = i;
                                    break;
                                }
                            }
                            setter.accept(values[(idx + 1) % values.length]);
                            button.setMessage(Component.literal(enumText(false)));
                            BaneConfig.save();
                        });
                return chip;
            }
            return new BaneButton(x + 8, y + 15, rowWidth - 16, 20, text(), button -> {
                T current = getter.get();
                int index = 0;
                for (int i = 0; i < values.length; i++) {
                    if (values[i] == current) {
                        index = i;
                        break;
                    }
                }
                T next = values[(index + 1) % values.length];
                setter.accept(next);
                button.setMessage(text());
                BaneConfig.save();
            });
        }

        /** 【CR85s2】条目超过 10 条 ⇒ 不能用 Map.of（最多 10 对），改成静态块。 */
        private static final java.util.Map<String, String> ENUM_CN;

        static {
            java.util.Map<String, String> m = new java.util.HashMap<String, String>();
            m.put("KNOWN_ONLY", "只拦已知对手");
            m.put("ALL", "拦所有非玩家实体");
            m.put("OFF", "关闭");
            m.put("LOW", "弱（少量粒子）");
            m.put("MID", "中（标准）");
            m.put("HIGH", "强（全特效）");
            m.put("BLOCK", "硬拦（不启动）");
            m.put("MARK", "仅标记");
            m.put("EXECUTE", "全链处决");
            m.put("HEALTH_CHANGE", "改血");
            ENUM_CN = java.util.Collections.unmodifiableMap(m);
        }

        private Component text() {
            return Component.literal(enumText(true));
        }

        /** 【修647】枚举文案：{@code hint=false} 时去掉「(点击切换)」尾巴（胶囊本身就是按钮，不需要提示）。 */
        private String enumText(boolean hint) {
            String raw = String.valueOf(getter.get());
            String cn = ENUM_CN.getOrDefault(raw, raw);
            return hint ? "§e" + cn + " §7(点击切换)" : "§e" + cn;
        }
    }

    // ------------------------------------------------------------------ 文本

    public static class StringOption extends ModernOption {
        private final Supplier<String> getter;
        private final Consumer<String> setter;
        private final String hint;

        public StringOption(String name, String tooltip, Supplier<String> getter, Consumer<String> setter, String hint) {
            super(name, tooltip);
            this.getter = getter;
            this.setter = setter;
            this.hint = hint;
        }

        @Override
        public int heightFor(int width) {
            return WanyueSkin.active() ? WanyueLayout.ROW_STR : ROW_HEIGHT;
        }

        @Override
        public int widgetOffsetY() {
            return WanyueSkin.active() ? 18 : 16;
        }

        @Override
        public AbstractWidget buildWidget(int x, int y) {
            final boolean wanyue = WanyueSkin.active();
            EditBox box = new EditBox(Minecraft.getInstance().font,
                    x + (wanyue ? 12 : 8), y + (wanyue ? 18 : 16), rowWidth - (wanyue ? 24 : 16), wanyue ? 16 : 18,
                    Component.literal(""));
            if (wanyue) {
                // 【修647】原版 EditBox 自带深色边框和浅色字 ⇒ 白面板上会画成一块深色方块。
                //   关掉边框、把正文与提示都改成深色，外观才对得上参照物。
                box.setBordered(false);
                box.setTextColor(WanyueSkin.TEXT);
                box.setTextColorUneditable(WanyueSkin.TEXT_MUTED);
            }
            // 【接手轮 · 复核 P2-9】★上限从 512 提到 64K★：这里编辑的是 callFixes / sealMethods /
            //   drillTargets 这类**名单**键，超长会被 EditBox 在 setValue/输入时**静默截断**并落盘
            //   ⇒ 用户"改完保存了"其实丢了一半（javap 实证：EditBox.setValue 超长先 substring 再回调 responder）。
            box.setMaxLength(65536);
            String value = getter.get();
            box.setValue(value == null ? "" : value);
            box.setHint(Component.literal(hint));
            box.setResponder(text -> setter.accept(text));
            return box;
        }
    }

    // ------------------------------------------------------------------ 按钮行

    /** 带按钮的行（第27轮修1）：用于"清空名单"这类一次性操作。 */
    public static class ButtonOption extends ModernOption {
        private final String buttonText;
        private final Consumer<Button> action;

        public ButtonOption(String name, String tooltip, String buttonText, Consumer<Button> action) {
            super(name, tooltip);
            this.buttonText = buttonText;
            this.action = action;
        }

        /** 【修647】婉月皮肤下按钮放在名称右侧（同一行）。 */
        @Override
        public boolean inlineControl() {
            return WanyueSkin.active();
        }

        @Override
        public AbstractWidget buildWidget(int x, int y) {
            if (WanyueSkin.active()) {
                return new BaneButton(x + rowWidth - 92, y + (heightFor(rowWidth) - 20) / 2, 80, 20,
                        Component.literal(buttonText), b -> UiAction.run(b, "§a已完成", action));
            }
            return new BaneButton(x + 8, y + 15, rowWidth - 16, 20, Component.literal(buttonText), b -> UiAction.run(b, "§a已完成", action));
        }
    }

    /** 【审查 P2-20】MC 不解析 markdown：把 UI 文案里的 `**` 去掉（一次性修掉 90 处）。 */
    static String tbPlain(String s) {
        return s == null ? "" : s.replace("**", "");
    }

    /** 【审查 P2-20】有些位置的名字是 Component ⇒ 同样去掉 markdown 星号。 */
    static net.minecraft.network.chat.Component tbPlain(net.minecraft.network.chat.Component c) {
        return c == null ? net.minecraft.network.chat.Component.empty()
                : net.minecraft.network.chat.Component.literal(tbPlain(c.getString()));
    }
}