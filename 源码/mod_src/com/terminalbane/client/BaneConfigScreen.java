package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.client.ModernOptions.BooleanOption;
import com.terminalbane.client.ModernOptions.ButtonOption;
import com.terminalbane.client.ModernOptions.CategoryOption;
import com.terminalbane.client.ModernOptions.DoubleSliderOption;
import com.terminalbane.client.ModernOptions.EnumOption;
import com.terminalbane.client.ModernOptions.LabelOption;
import com.terminalbane.client.ModernOptions.ModernOption;
import com.terminalbane.client.ui.BaneButton;
import com.terminalbane.client.ui.BaneTab;
import com.terminalbane.client.ui.BaneTheme;
import com.terminalbane.client.ui.RoundedRectRenderer;
import com.terminalbane.client.ui.WanyueLayout;
import com.terminalbane.client.ui.WanyueSkin;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.List;

/**
 * 「元设定权柄」游戏内控制台（**去针对化** 版本：只有通用页面）。
 * <p>
 * 打开：聊天栏 {@code /terminalbane}（手机推荐）或按 <b>K</b>。
 * <p>
 * 【修379 · 布局重排】38 页收进 <b>7 大类</b>，顺序按「使用动线」而不是历史加车顺序：
 * <ol>
 *   <li><b>剑</b>（10）：攻击 · 范围 · 强化 · 追猎 · 靶向 · 清场 · 神剑 · 附魔 · 剑典 · 时序 ——
 *       从「打谁/打多远/打多狠/追到底/清场/剑自身/剑的规则」一路排下来；</li>
 *   <li><b>防御</b>（4）：防御 · 护体 · 防线 · 应急（挨打不亏 → 护体 → 防线 → 出事一键安全）；</li>
 *   <li><b>对抗</b>（8）：对抗 · 手段 · 底层 · 循环 · 容器 · IO面 · 存档 · 侦察
 *       （总开关 → 手段清单 → 底层手段 → 五个专项战场；原「攻防I~V」改名成描述性名字）；</li>
 *   <li><b>agent</b>（5）：硬拦 · 拦截 · 封印 · 全返 · 补课（硬拦截 → 拦截面 → 封印 → 全返回 → 补课）；</li>
 *   <li><b>自检</b>（4）：体检 · 审计 · 情报 · 系统（先看结论，再看数据，最后看系统信息）；</li>
 *   <li><b>世界</b>（5）：世界 · 法则 · 生存 · 世界M · 杂项（世界规则 → 法则 → MC 三页）；</li>
 *   <li><b>视觉</b>（2）：视觉 · 视II。</li>
 * </ol>
 * <p>
 * <b>实现要点（【修379】）</b>：整张界面由 {@link #PAGE_TABLE} 一张表驱动 ——
 * 大类 / 顺序 / 页片短名 / 完整页名 / 构建器都在表里，短名与分组由表**推导**；
 * 改布局只改表，不再维护「switch + 短名 + 分组」三份（历史上三处不同步导致页序与短名错位）。
 * <p>
 * 导航：顶部一行「大类页签」（点击跳到该大类第一页）+ 下面一行「页片」（点击跳到那一页）+
 * 键盘 ◀ ▶ 在本大类内翻页；原来的「上一页 / 下一页」按钮已由页片取代。
 */
public class BaneConfigScreen extends Screen {

    /** 【修379】页定义表 —— **唯一真源**：{ 大类索引, 页片短名, 完整页名, 构建器 }。
     * <p>顺序 = 界面顺序；大类索引 = 导航页签分组（见 {@link #CAT_NAMES}）。
     * 改布局只改这张表（行顺序 / 大类号 / 名字），**不要再手写 switch**、也不要在别处另维护一份短名 ——
     * 历史上正是「switch 一份、短名一份、分组一份」三处各写，才出现页序与短名对不上、空页夹在中间的问题。 */
    private static final Object[][] PAGE_TABLE = {
            // ① 剑（首屏总闸 → 进攻链：打谁 → 打多远 → 打多狠 → 追到底 → 清场 → 剑自身 → 剑的规则）
            {0, "总闸", "总闸 · 六组元开关 + 四套预设（首屏）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildMetaPage},
            {0, "攻击", "攻击 · 处决与暴击", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildAttackPage},
            {0, "范围", "范围 · 封印与斩杀半径", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildRangePage},
            {0, "强化", "强化 · 硬实力与补刀", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildStrengthenPage},
            {0, "追猎", "追猎 · 复活压制", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildHuntPage},
            {0, "打什么", "选择要打的目标：其他实体 / 地上的东西 / 方块实体", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildTargetPage},
            {0, "清场", "清场 · 非原版实体与方块", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildPurgePage},
            {0, "剑属性", "剑的耐久、自带光环（力量/速度等）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildSwordPage},
            {0, "附魔", "附魔", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildEnchantPage},
            {0, "剑特效", "剑的特效与特殊能力", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildSwordTechPage},
            {0, "蓄力斩", "按住右键蓄力后放出的斩击", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildSwordTech5Page},
            // ② 防御（被打不亏 → 护体 → 防线 → 出事应急）
            {1, "总开关", "保命功能的开关与生存设置", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildDefensePage},
            {1, "护体", "防对手改我们的类（反注入）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildShieldPage},
            {1, "防踢", "守护我们的东西、不让人踢你", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildLinePage},
            {1, "应急", "一键进入安全模式（出事时用）", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildEmergencyPage},
            // 【车45EH ·修598】持剑神躯（参照「全知之刃」ProtectList：读取层 / 移除层 / 硬免疫）
            {1, "持剑不死", "拿着剑时免伤/免死（核心保命）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildWardPage},
            // ③ 对抗（总开关 → 手段清单 → 底层手段 → 五个专项战场）
            {2, "反制开关", "所有反制手段的总开关", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildCounterPage},
            {2, "反制手段", "已经做好的各种反制手段", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildMeansPage},
            {2, "底层手段", "跨层手段、重载底层代码", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildLowLevelPage},
            {2, "卡死", "对手让你游戏卡死时的拦截", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildGuardTechPage},
            {2, "容器", "防对手清空/篡改我们的名单", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildGuardTech2Page},
            {2, "线程文件", "防对手用线程池/文件/仪器绕过", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildGuardTech3Page},
            {2, "存档", "存档相关防护与观察", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildGuardTech4Page},
            {2, "反侦察", "防对手侦察我们在做什么", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildGuardTech5Page},
            // ④ agent（硬拦截 → 拦截面 → 封印 → 全返回 → 补课）
            // 【接手轮 · 2026-10-16】单项关闭页：出事时的**减法排查入口**。
            //   放进"保命/防线"组（组 2）的末尾 —— 因为它管的就是这一组的每一条防线。
            {2, "单项关闭", "只关掉某一条防线（即时生效）—— 出事时先来这里做减法", (java.util.function.Consumer<BaneConfigScreen>) GateSwitchPage::build},
            {3, "硬拦", "底层代码(agent)：最硬的拦截总控", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildAgentPage},
            {3, "拦退出", "拦对手强制退出游戏/掐线程", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildInterceptPage},
            {3, "封印", "把对手的类封成空壳、被改回就再封", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildSealPage},
            {3, "全返回", "让对手的方法一律返回默认值", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildAllReturnPage},
            {3, "补课", "对已经加载的类补做封印", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildRetrofitPage},
            // 【2026-10-21】原「底层键①…⑦」是按行数切片的数字页；现在按语义分组，放在「高级」类目。
            {7, "封印规则", "高级 · 封印与规则（按前缀自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentGroup(s, 0)},
            {7, "调用点", "高级 · 调用点与类改写", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentGroup(s, 1)},
            {7, "线程原生", "高级 · 线程 / 原生 / 退出", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentGroup(s, 2)},
            {7, "观测日志", "高级 · 观测 / 日志 / 台账", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentGroup(s, 3)},
            {7, "性能保护", "高级 · 性能 / 预算 / 节流", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentGroup(s, 4)},
            {7, "其他·agent", "高级 · 未归类的 agent 开关", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentGroup(s, 5)},
            {7, "规则文本", "高级 · 名单 / 规则文本", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentStrings(s)},
            {7, "数值参数", "高级 · 数值参数", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentNumeric(s)},
            // ⑤ 自检（体检 → 审计 → 情报 → 系统信息）
            {4, "体检", "各项防线是否正常", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildCheckupPage},
            {4, "统计", "底层代码的统计数据", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildAuditPage},
            {4, "情报", "检测到的危险技术与对手画像", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildIntelPage},
            {4, "系统", "系统信息与诊断", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildInfoPage},
            // ⑥ 世界（世界规则 → 法则 → MC 生存 → MC 世界 → MC 杂项）
            {5, "世界", "死亡保护与区块护航", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildWorldPage},
            {5, "法则", "法则 · 时间/天气/刷怪", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildLawPage},
            {5, "生存(原版)", "原版生存相关设置", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildMcSurvivalPage},
            {5, "世界(原版)", "原版世界相关设置", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildMcWorldPage},
            {5, "杂项(原版)", "原版杂项与特效", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildMcMiscPage},
            // 【修626-R】召唤页：列出其他模组的生物，点击就地生成
            {5, "召唤/假玩家", "召唤其他模组的生物、生成假玩家", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildSpawnPage},
            // 【2026-10-21】原「设置①…⑫」是按行数切片的数字页；现在按语义分组，放在「高级」类目。
            {7, "剑与攻击", "高级 · 剑与攻击（按前缀自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 0)},
            {7, "防御保命", "高级 · 防御与保命", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 1)},
            {7, "世界修复", "高级 · 世界与修复", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 2)},
            {7, "对抗容器", "高级 · 对抗与容器", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 3)},
            {7, "观测自检", "高级 · 观测与自检", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 4)},
            {7, "界面视觉", "高级 · 界面与视觉", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 5)},
            {7, "其他·mod", "高级 · 未归类的 mod 开关", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 6)},
            {7, "数值阈值", "高级 · 数值与阈值", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModNumeric(s)},
            // ⑦ 视觉
            {6, "界面", "界面与剑的显示", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildVisualPage},
            {6, "模型着色", "模型与着色器效果", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildVisual2Page},
            // 【修415】审计规则页（吸收永爱 RuleConfigManager/GUI 思路：规则集中、逐项可关）
            {4, "档位", "档位 · 保守/标准/激进/纯靶（一屏决定打多狠）",  (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildPresetPage},
            {4, "提议", "提议 · agent 想封但先问你（批准后才封印）",  (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildProposalPage},
            {4, "规则", "审计规则（可逐项开关）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildAuditRulesPage},
            // 【车45DK · 修582】哨兵矩阵 / 嫌疑与一键点名（P1）
            {4, "心跳", "哨兵心跳与过载保护", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildSentinelMatrixPage},
            // 【车45EX ·修614】矩阵拆两页：原来 26 行 ≈572px（一屏放不下要滑）⇒ 反制/取证类挪到「矩II」
            {4, "取证", "反制与取证记录", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildSentinelMatrix2Page},
            {4, "嫌疑人", "嫌疑对象与一键点名", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildSuspectsPage},
            // 【修626-Y E4】战报页：共享台账 → 一页看清"谁动了什么"
            {4, "战报", "这一局到底发生了什么（一页看完）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildBattleReportPage},
            // 【修626-Z】防线体检：把全部新防线汇成一页
            {4, "防线状态", "新防线一屏看全（封印/包闸/幽灵/清包…）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildDefenseCheckupPage},
            // 【车45DY · 修591】闸门总览（V3-6）
            {4, "拦截总览", "各处闸门各挡了多少", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildGatesPage}
    };

    /** 页总数（由页表长度推导，不再手写数字）。 */
    private static final int PAGES = PAGE_TABLE.length;

    /** 【修379】7 大类（导航页签；索引与页表第一列对应）。 */
    private static final String[] CAT_NAMES = {"剑", "保命", "反制", "底层代码", "自检", "世界", "画面", "高级"};

    /** 页片短名（由页表推导）。 */
    private static final String[] PAGE_SHORT = new String[PAGES];
    /** 完整页名（badge / 提示用；由页表推导）。 */
    private static final String[] PAGE_FULL = new String[PAGES];
    /** 大类 → 页序号（由页表推导：同大类内按表内顺序）。 */
    private static final int[][] CAT_PAGES;

    static {
        java.util.List<java.util.List<Integer>> groups = new java.util.ArrayList<java.util.List<Integer>>();
        for (int c = 0; c < CAT_NAMES.length; c++) {
            groups.add(new java.util.ArrayList<Integer>());
        }
        for (int i = 0; i < PAGES; i++) {
            Object[] row = PAGE_TABLE[i];
            int c = ((Integer) row[0]).intValue();
            PAGE_SHORT[i] = (String) row[1];
            PAGE_FULL[i] = (String) row[2];
            if (c >= 0 && c < groups.size()) {
                groups.get(c).add(Integer.valueOf(i));
            }
        }
        CAT_PAGES = new int[CAT_NAMES.length][];
        for (int c = 0; c < CAT_NAMES.length; c++) {
            java.util.List<Integer> lst = groups.get(c);
            int[] arr = new int[lst.size()];
            for (int k = 0; k < arr.length; k++) {
                arr[k] = lst.get(k).intValue();
            }
            CAT_PAGES[c] = arr;
        }
    }

    /** 大类页签的 y（页片紧跟其下，正文行再往下）。 */
    private static final int TAB_Y = 34;
    /** 页签/页片高度（【车45BH ·修552】13/12 → 18/16：手机上好点、不再挤压）。 */
    private static final int TAB_H = 18;
    private static final int CHIP_H = 16; // 【修281】10→12；【修552】12→16（触屏命中面积）
    /** 【修248】页片分行布局（对抗组页片多，一行挤不下 ⇒ 多行多列，每片更宽）。 */
    private static final int CHIP_ROWS = 3;
    /** 正文第一行的 y（导航 3 行 + 余量；【车45BH ·修552】90→108：页签加高后重新对齐，防压行）。 */
    private static final int CONTENT_TOP = 108;

    // 【修405】★底部三条带，彻底治“按钮重叠 / 跑出屏幕”★
    //   正文带：CONTENT_TOP .. (height - CONTENT_BOTTOM_OFF)
    //   提示带：height-52（提示文本）
    //   按钮带：height-42（保存并关闭，高 20）
    private static final int CONTENT_BOTTOM_OFF = 58;
    private static final int HINT_Y_OFF = 52;
    private static final int SAVE_Y_OFF = 42;
    /** 【修248】Label 行高（ModernOptions.ROW_HEIGHT 压缩后同步 26→22）。 */
    private static final int LABEL_STEP = 22;

    /** 【车45BH ·修552】底部布局“按需加高”：溢出时多一行滚动按钮带 ⇒ 正文/提示整体上移，防与保存按钮重叠。 */
    private int bottomOff() {
        return this.overflow ? CONTENT_BOTTOM_OFF + 26 : CONTENT_BOTTOM_OFF;
    }

    /** 【车45BH ·修552】提示文本的 y（跟着底部带一起上移）。 */
    private int hintY() {
        return this.height - (this.overflow ? HINT_Y_OFF + 26 : HINT_Y_OFF);
    }

    /** 【车45BH ·修552】滚动按钮自己一行（在保存按钮上方 26px）⇒ 手机窄屏不再和保存按钮挤在一起。 */
    private int scrollRowY() {
        return this.height - SAVE_Y_OFF - 26;
    }

    /** 第31轮修18（流畅度）：底部提示hoist 成常量（原来每帧 new Component + 解析 § 码）。 */
    private static final String HINT = "§8◀ ▶ 切本类页 · 点上方大类 / 页片跳转 · 改动实时保存";

    private final int page;
    private final List<ModernOption> options = new ArrayList<>();
    private int centerX;
    private int cursorY;
    /** 【修405】正文滚动偏移（超屏时用滚轮/拖动；0=顶部）。 */
    private int scrollY;
    /** 【修405】本轮内容是否溢出（用于画“可滚动”提示）。 */
    private boolean overflow;
    /** 【修407】本次触摸是否为“拖动滚动”（用于吞掉随之而来的 click）。 */
    private boolean dragScroll;
    /** 【修410】缓存 init 算出的行距/正文底（滚动重排时复用，不再全量 rebuildWidgets）。 */
    private int rowStep = ModernOptions.ROW_HEIGHT + 2;
    private int labelStep = LABEL_STEP;
    private int contentBottom;
    /** 【修410】正文区控件（滚动时只重建这批，导航页签/页片不动）。 */
    private final List<AbstractWidget> contentWidgets = new ArrayList<>();
    /** 【修410】拖动累积的待滚动量 + 上次重排时间（帧节流）。 */
    private int pendingScroll;
    private long lastRelayoutMs;
    /** 第31轮修18：顶栏徽标文本（本页固定，init 时算一次即可，不再每帧拼字符串）。 */
    private String badgeText = "";

    /** 【修647】婉月皮肤的几何（init 时按屏宽算一次；滚动只改正文偏移，不重算面板）。 */
    private WanyueLayout wl;

    public BaneConfigScreen() {
        this(0);
    }

    public BaneConfigScreen(int page) {
        super(Component.literal("§b§l元设定权柄 · 根源中枢"));
        this.page = Math.max(0, Math.min(PAGES - 1, page));
    }

    // ------------------------------------------------------------------ 构建

    /** 【修405】鼠标滚轮滚动正文（溢出时；手机无滚轮，见下面的拖动与 ▲▼ 按钮）。 */
    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        if (this.overflow && delta != 0.0D) {
            scrollBy((int) (-delta * 24.0D));
            return true;
        }
        return super.mouseScrolled(mx, my, delta);
    }

    /**
     * 【修407】触摸拖动滚动（**手机专用**：用户反馈“操作不了滚轮”）。
     *
     * 在空白处按住上下拖动 ⇒ 正文跟着滚；拖出拖动⇒忽略（避免与点击冲突）。
     */
    @Override
    public boolean mouseDragged(double mx, double my, int button, double dragX, double dragY) {
        try {
            // 【车45BH ·修552】拖动死区 1px → 3px：手指轻点/微抖不再误触滚动（手感）
            if (this.overflow && (dragY > 3.0D || dragY < -3.0D)) {
                // 【修410】累积后按帧节流重排（原来每个拖动事件都 rebuildWidgets ⇒ 卡）
                this.pendingScroll += (int) (-dragY);
                flushScroll(false);
                this.dragScroll = true;
                return true; // 吞掉这次拖动（不让它变成点击）
            }
        } catch (Throwable ignored) {
        }
        return super.mouseDragged(mx, my, button, dragX, dragY);
    }

    /** 【修407】放开：若本次是拖动滚动，则不再触发点击。 */
    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean wasDrag = this.dragScroll;
        this.dragScroll = false;
        flushScroll(true); // 【修410】松手时把剩余累积量一次抹平
        if (wasDrag) {
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    /** 【修407】滚动工具（供滚轮/拖动/▲▼ 按钮共用）。 */
    private void scrollBy(int d) {
        try {
            int avail = bandAvail();
            int span = WanyueSkin.active() && this.wl != null
                    ? spanWanyue(this.wl.rowWidth)
                    : contentSpan(ModernOptions.ROW_HEIGHT + 2, LABEL_STEP);
            int max = Math.max(0, span - avail);
            int v = this.scrollY + d;
            if (v < 0) {
                v = 0;
            }
            if (v > max) {
                v = max;
            }
            if (v != this.scrollY) {
                this.scrollY = v;
                this.lastRelayoutMs = com.terminalbane.core.TrustedClock.monoMillis();
                relayoutContent(); // 【修410】只重排正文（原来 rebuildWidgets 整页重建）
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修647】正文带的上边界（婉月皮肤 = 页片下方；旧皮肤 = 固定 CONTENT_TOP）。 */
    private int bandTop() {
        return WanyueSkin.active() && this.wl != null ? this.wl.listTop : CONTENT_TOP;
    }

    /** 【修647】正文带的下边界（不含）。 */
    private int bandBottom() {
        return WanyueSkin.active() && this.wl != null ? this.wl.listBottom
                : (this.contentBottom > 0 ? this.contentBottom
                : this.height - (this.overflow ? CONTENT_BOTTOM_OFF + 26 : CONTENT_BOTTOM_OFF));
    }

    /** 【修647】正文带回剩余高度（不低于 120：极端小屏也别滚不动）。 */
    private int bandAvail() {
        return Math.max(120, bandBottom() - bandTop());
    }

    /** 【修647】婉月皮肤下行高（说明类文字按折行数算，其余固定行高）。 */
    private int rowHeightOf(ModernOption option, int width) {
        if (!WanyueSkin.active()) {
            return option instanceof LabelOption ? 20 : ModernOptions.ROW_HEIGHT;
        }
        return option.heightFor(width);
    }

    /** 【修647】按当前皮肤算正文总高（婉月皮肤下每行高度不同，不能用「行数×行高」）。 */
    private int spanWanyue(int width) {
        int y = 0;
        for (ModernOption option : options) {
            y += rowHeightOf(option, width) + 2;
        }
        return Math.max(0, y - 2);
    }

    /** 【修410】注册正文控件（记录引用，供滚动时局部清除重建）。 */
    private void addContentWidget(AbstractWidget widget) {
        this.contentWidgets.add(widget);
        addRenderableWidget(widget);
    }

    /**
     * 【修410】只重建正文区控件（导航页签/页片不动）——滚动走这里。
     *
     * <p>原来 scrollBy ⇒ {@code rebuildWidgets()} 会把「页签 + 38 个页片 + 全部控件」全量重建；
     * 触摸拖动每秒 60~120 个事件 ⇒ 每秒重建上百次 ⇒ 卡。现在只重排正文，并按帧节流。
     */
    private void relayoutContent() {
        try {
            // 【修649】★滑动卡的真正原因★ 修410 的写法是“每次重排：先删掉全部正文控件、再按可见行重建”。
            //   删 + 建 = 每个滚动步长都要 removeWidget(全部) + new 十几个控件 + 重新注册监听/narration。
            //   滚动 60fps 时这就是每秒上千次对象分配 + 上千次控件表增删 ⇒ 手机上明显掉帧。
            //
            //   现在改成**控件复用**：一次 init 把本页所有行的控件建好并留在 this.contentWidgets 里，
            //   滚动时只做两件事 —— 改行 y（place）和改控件 y（setY）。
            //   · 不在视野内的控件用 visible=false 隐藏（不渲染、不响应点击），不删表、不 new。
            //   · setY 是纯字段写，没有分配。
            //   于是“滚动”从 O(可见行·新建) 降到 O(总行·一次字段写)。
            final boolean wy = WanyueSkin.active() && this.wl != null;
            int top = bandTop();
            int bottom = bandBottom();
            int y = top - this.scrollY;
            for (ModernOption option : this.options) {
                int rowH = wy ? option.heightFor(this.wl.rowWidth) : ModernOptions.ROW_HEIGHT;
                option.place(this.centerX, y, wy ? this.wl.rowWidth : ModernOptions.ROW_WIDTH);
                AbstractWidget widget = option.widget();
                if (widget != null) {
                    boolean inBandNow = y + rowH > top - 2 && y < bottom + 2;
                    widget.visible = inBandNow;
                    widget.active = inBandNow;
                    widget.setY(y + option.widgetOffsetY());
                }
                y += wy ? rowH + 2 : ((option instanceof LabelOption) ? this.labelStep : this.rowStep);
            }
            this.cursorY = top - this.scrollY;
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修410】拖动累积量 → 帧节流重排（≥ 4px 且距上次 ≥ 33ms；松手时 force）。
     *
     * <p>这样即使拖动事件到 200 次/秒，实际重排最多 ~30 次/秒，且不丢位移。
     */
    private void flushScroll(boolean force) {
        if (this.pendingScroll == 0) {
            return;
        }
        long now = com.terminalbane.core.TrustedClock.monoMillis();
        // 【车45BH ·修552】阈值 4px → 6px：小抖动不算滚动（手感；松手时仍会 force 收尾）
        // 【修649】手感：用户反馈“滑动有点卡”。
        //   根因不是“重建次数多”本身，而是**每次重建都 new 控件对象**（removeWidget + buildWidget）。
        //   这里把阈值 6px→3px、节流 33ms→16ms（≈60fps）：位移更跟手，且单帧重建量已经被
        //   relayoutContent 的“只建相交行”限住（一屏 ≈10 行）。
        //   另外把丢弃阈值改成“位移**或**超时任一满足”而不是两者都满足 —— 原来慢速拖动时
        //   小位移会被一路攒到松手才生效，看起来就是“拖了不动、然后猛跳一下”。
        if (!force && Math.abs(this.pendingScroll) < 3 && now - this.lastRelayoutMs < 16L) {
            return;
        }
        int d = this.pendingScroll;
        this.pendingScroll = 0;
        scrollBy(d);
    }

    @Override
    protected void init() {
        // 【修618】开场清缓存：界面读的是**文件真值**，不再被“首读兜底默认”钉住整局
        try {
            AgentBridge.refresh();
        } catch (Throwable ignored) {
        }
        // 【修647】婉月皮肤：几何与行宽都由 WanyueLayout 统一切带，不再用固定的 ROW_WIDTH 居中
        this.wl = new WanyueLayout(this.width, this.height,
                CAT_PAGES[categoryOf(this.page)].length);
        this.centerX = WanyueSkin.active()
                ? this.wl.contentX
                : (this.width - ModernOptions.ROW_WIDTH) / 2;
        this.options.clear();
        this.contentWidgets.clear(); // 【修410】clearWidgets 已把它一并移除，这里只清引用
        // 第31轮修18：徽标文本只算一次（本页固定），render 里不再拼字符串
        int catIndex = categoryOf(this.page);
        // 【修409】徽标加上“▍ 当前”标记：一眼看出自己在哪个大类/哪一页
        this.badgeText = "▍" + CAT_NAMES[catIndex] + " " + (indexInCategory(this.page) + 1) + "/"
                + CAT_PAGES[catIndex].length + "  ·  " + PAGE_FULL[this.page] + "  ·  " + PAGES + " 页";

        // 【修379】页表分发（唯一真源）：原来这里是一段 38 分支的 switch，与短名/分组三处各写一份。
        buildCurrentPage();

        // 【修647】婉月皮肤：走独立的一套排版（左侧竖排大类 + 顶部页片 + 白色行卡片）。
        //   两条路径**共用** options 列表与页表，只换“怎么摆”；旧路径原样保留，关掉 wanyueUi 即回退。
        if (WanyueSkin.active()) {
            layoutWanyue();
            return;
        }

        // 排版 + 注册控件（行距 44 / Label 26）；第31轮修13：正文从 CONTENT_TOP 开始（上面两行是导航）
        // 【车45BH ·修552】先按“底部只有一行按钮”的底界压行距；若仍溢出 ⇒ 判定 overflow，
        // 再把底界往上移一行（滚动按钮带），上下各带互不重叠。
        int baseOff = CONTENT_BOTTOM_OFF;
        int step = ModernOptions.ROW_HEIGHT + 2;
        int labelStep = LABEL_STEP;
        int availBase = Math.max(120, (this.height - baseOff) - CONTENT_TOP);
        while (contentSpan(step, labelStep) > availBase && step > 30) {
            step -= 4;
            if (labelStep > 18) {
                labelStep -= 2;
            }
        }
        this.overflow = contentSpan(step, labelStep) > availBase;
        int off = this.overflow ? baseOff + 26 : baseOff;
        int contentBottom = this.height - off;
        int avail = Math.max(120, contentBottom - CONTENT_TOP);
        this.rowStep = step;         // 【修410】缓存给 relayoutContent 用
        this.labelStep = labelStep;
        this.contentBottom = contentBottom;
        if (this.overflow) {
            // 还塞不下 ⇒ 启用滚动：把正文整体上移 scrollY（widget 在裁剪带内的才注册）
            int maxScroll = Math.max(0, contentSpan(step, labelStep) - avail);
            if (this.scrollY > maxScroll) {
                this.scrollY = maxScroll;
            }
            if (this.scrollY < 0) {
                this.scrollY = 0;
            }
        } else {
            this.scrollY = 0;
        }
        this.cursorY = CONTENT_TOP - this.scrollY;
        for (ModernOption option : options) {
            option.place(centerX, cursorY);
            // 【车45BI ·修553】★界面卡的主因★ 原来对**每一行**都 buildWidget（新补全页 200+ 行 ⇒
            // 首屏就要新建 200 个控件对象，滚动时每次都重来一遍）⇒ 现在只给“落在正文带内”的行建控件。
            boolean visible = cursorY + ModernOptions.ROW_HEIGHT > CONTENT_TOP - 2 && cursorY < contentBottom + 2;
            if (visible) {
                AbstractWidget widget = option.buildWidget(centerX, cursorY);
                if (widget != null) {
                    addContentWidget(widget); // 【修410】登记到正文控件表
                }
            }
            cursorY += (option instanceof LabelOption) ? labelStep : step;
        }

        // 第31轮修13：导航 = 顶部大类页签 + 页片两行（取代原来的「上一页 / 下一页」）
        // 【修405】导航不再需要 bottom（保存按钮已由 SAVE_Y_OFF 固定）
        buildNavigation();
    }

    /**
     * 【修408】全局滚动条（所有大类页共用同一排按钮）：**▲上 / ▼下 / ⤒顶部**。
     *
     * <p>手机没有滚轮（修407 的痛点）；本排不依赖滚轮、也不依赖触摸拖动，**点按即可**。
     * 只有内容溢出时才出现，位置固定在底部按钮带左侧（与「保存并关闭」同一行，不重叠）。
     */
    private void buildScrollBar(int saveY2) {
        try {
            if (!this.overflow) {
                return;
            }
            int step = Math.max(80, (this.height / 2) - 70); // 一步≈半屏（至少 80px）
            addRenderableWidget(new BaneButton(12, saveY2, 46, 20, Component.literal("§e▲ 上"),
                    b -> scrollBy(-step)));
            addRenderableWidget(new BaneButton(62, saveY2, 46, 20, Component.literal("§e▼ 下"),
                    b -> scrollBy(step)));
            addRenderableWidget(new BaneButton(112, saveY2, 66, 20, Component.literal("§e⤒ 顶部"),
                    b -> scrollTop()));
        } catch (Throwable ignored) {
        }
    }

    /** 【修408】回到顶部（scrollY → 0）。 */
    private void scrollTop() {
        try {
            if (this.scrollY != 0) {
                this.scrollY = 0;
                this.lastRelayoutMs = com.terminalbane.core.TrustedClock.monoMillis();
                relayoutContent(); // 【修410】回顶也走局部重排（原来整页重建）
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修379】按页表构建当前页；任何异常都兜底到「攻击」页（绝不让控制台开不出来）。 */
    @SuppressWarnings("unchecked")
    private void buildCurrentPage() {
        try {
            Object builder = PAGE_TABLE[this.page][3];
            if (builder instanceof java.util.function.Consumer) {
                ((java.util.function.Consumer<BaneConfigScreen>) builder).accept(this);
                return;
            }
        } catch (Throwable t) {
            try {
                com.terminalbane.core.SilentWatch.note("BaneConfigScreen.buildCurrentPage", t);
            } catch (Throwable ignored) {
            }
        }
        BanePages.buildAttackPage(this);
    }

    /** 第31轮修13：本页正文实际占用的竖直高度（含最后一行自身行高，用于小屏自动压缩行距）。 */
    private int contentSpan(int step, int labelStep) {
        if (options.isEmpty()) {
            return 0;
        }
        int y = 0;
        int lastAdvance = step;
        int lastHeight = ModernOptions.ROW_HEIGHT;
        for (ModernOption option : options) {
            boolean isLabel = option instanceof LabelOption;
            lastAdvance = isLabel ? labelStep : step;
            lastHeight = isLabel ? 20 : ModernOptions.ROW_HEIGHT;
            y += lastAdvance;
        }
        return y - lastAdvance + lastHeight;
    }

    /** 第31轮修13：顶部两行导航——大类页签（点一下跳到该大类第一页）+ 当前大类的页片（点一下跳到那一页）。 */
    private void buildNavigation() {
        int gap = 4;
        int left = 12;
        int total = Math.max(120, this.width - left * 2);
        int cat = categoryOf(this.page);

        // 第一行：大类页签
        int tabW = (total - gap * (CAT_NAMES.length - 1)) / CAT_NAMES.length;
        for (int i = 0; i < CAT_NAMES.length; i++) {
            final int target = CAT_PAGES[i][0];
            BaneTab tab = new BaneTab(left + i * (tabW + gap), TAB_Y, tabW, TAB_H,
                    Component.literal(CAT_NAMES[i]), i == cat, b -> jumpTo(target));
            // 【修404】原来这里把当前大类 tab.active=false ⇒ 控件进入**禁用态渲染**（实机截图看就是“空白按钮”）。
            //   现在保留 active（点自己 = 重建本页，无副作用），只由构造参数做高亮。
            addRenderableWidget(tab);
        }

        // 第二行：本大类的页片（【修248】两行双列：每片更宽、名字看得清）
        int[] pages = CAT_PAGES[cat];
        if (pages.length > 1) {
            int chipY = TAB_Y + TAB_H + 1;
            int perRow = (pages.length + CHIP_ROWS - 1) / CHIP_ROWS;
            int chipW = (total - gap * (perRow - 1)) / perRow;
            for (int i = 0; i < pages.length; i++) {
                final int target = pages[i];
                int row = i / perRow;
                int col = i % perRow;
                BaneTab chip = new BaneTab(left + col * (chipW + gap), chipY + row * (CHIP_H + 1),
                        chipW, CHIP_H, Component.literal(PAGE_SHORT[target]), target == this.page, b -> jumpTo(target));
                // 【修404】同上：当前页不再置禁用（那会让它渲染成空白/灰暗）
                addRenderableWidget(chip);
            }
        }

        // 底部：保存并关闭（◀▶ 已由页片取代）【修248】按钮加宽 120→150
        int saveY2 = this.height - SAVE_Y_OFF; // 【修405】按钮带：height-42（高度20）
        // 【修408】滚动条：任何大类页只要溢出就有同一组按钮（▲上 / ▼下 / ⤒顶部）
        // 【车45BH ·修552】改成**独立一行**（保存按钮上方 26px）⇒ 手机窄屏不再和保存按钮横向挤在一起
        buildScrollBar(this.scrollRowY());
        int saveW = Math.min(150, Math.max(110, this.width - 24));
        addRenderableWidget(new BaneButton((this.width - saveW) / 2, saveY2, saveW, 20, Component.literal("§a保存并关闭"), b -> {
            com.terminalbane.core.BaneConfig.save();
            AgentBridge.flush();
            this.onClose();
        }));
    }

    /** 【修383】重建本页（供「刷新」类按钮用：重读统计文件后立刻看到新值，不必退出重进）。 */
    public void reloadCurrent() {
        try {
            if (this.minecraft != null) {
                this.minecraft.setScreen(new BaneConfigScreen(this.page));
            }
        } catch (Throwable t) {
            try {
                com.terminalbane.core.SilentWatch.note("BaneConfigScreen.reloadCurrent", t);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 第31轮修13：跳到某一页（同页不重建，避免白闪一下）。 */
    private void jumpTo(int targetPage) {
        if (targetPage == this.page || this.minecraft == null) {
            return;
        }
        AgentBridge.flush();
        this.minecraft.setScreen(new BaneConfigScreen(targetPage));
    }

    /** 第31轮修13：某页属于哪个大类。 */
    private static int categoryOf(int page) {
        for (int c = 0; c < CAT_PAGES.length; c++) {
            for (int p : CAT_PAGES[c]) {
                if (p == page) {
                    return c;
                }
            }
        }
        return 0;
    }

    /** 第31轮修13：某页在当前大类里的序号（从 0 起）。 */
    private static int indexInCategory(int page) {
        int[] pages = CAT_PAGES[categoryOf(page)];
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] == page) {
                return i;
            }
        }
        return 0;
    }

    /** 第31轮修13：键盘 ◀ ▶ 在本大类内翻页（跨大类请点顶部页签）。 */
    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        int[] pages = CAT_PAGES[categoryOf(this.page)];
        int idx = -1;
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] == this.page) {
                idx = i;
            }
        }
        if (idx >= 0 && keyCode == 263 && idx > 0) {            // ←
            jumpTo(pages[idx - 1]);
            return true;
        }
        if (idx >= 0 && keyCode == 262 && idx < pages.length - 1) { // →
            jumpTo(pages[idx + 1]);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    public net.minecraft.client.Minecraft mc() { return this.minecraft; }
    void add(ModernOption option) {
        options.add(option);
    }

    /** 【车45BG ·修551】行是否落在「正文带」内（滚动重叠修复用；同包可直接读 protected y）。 */
    private static boolean inBand(ModernOption option, int bandTop, int bandBot) {
        try {
            int y = option.y;
            // 【修647】婉月皮肤下说明行会折行 ⇒ 判定要用该行自己的高度，否则最后一行会被判成不可见
            int h = WanyueSkin.active() ? Math.max(ModernOptions.ROW_HEIGHT, option.heightFor(option.rowWidth))
                    : ModernOptions.ROW_HEIGHT;
            return y + h > bandTop && y < bandBot;
        } catch (Throwable t) {
            return true; // 读不到就当可见（宁可多画一行，不要整页空白）
        }
    }


    // ================================================================== 婉月皮肤（修648）
    //
    // 外观与几何**逐条对齐参照物**（wanyue-n-key-ui 的 LegacyWanYueConfigScreen）：
    //   顶栏：左侧标题 + 右侧 [重置][保存] 两个胶囊 + 圆形 ×
    //   侧栏：竖排大类页签（选中=淡灰底+细边）
    //   内容：搜索胶囊 → 页片一行 → 小节标题 → 行列表（行=文字+右侧控件+细分隔线）
    // 我方比参照物多出的**只有一层页片**：它 4 个类目就装完，我方 8 类共 69 页。
    // 为什么整块单列：旧皮肤的坐标散在 init/render/mouseClicked 三处各算，历史上正是这样
    // 才反复出现“按钮压字 / 点不中”。这里几何全在 WanyueLayout，本块只做“取位 + 画 + 命中”。

    /** 婉月皮肤：构建控件。 */
    private void layoutWanyue() {
        this.rowStep = ModernOptions.ROW_HEIGHT + 2;
        this.labelStep = LABEL_STEP;
        this.contentBottom = this.wl.listBottom;

        int span = spanWanyue(this.wl.rowWidth);
        int avail = bandAvail();
        this.overflow = span > avail;
        this.scrollY = Mth.clamp(this.scrollY, 0, Math.max(0, span - avail));

        int y = this.wl.listTop - this.scrollY;
        for (ModernOption option : this.options) {
            int rowH = option.heightFor(this.wl.rowWidth);
            option.place(this.centerX, y, this.wl.rowWidth);
            // 【修649】★只在这里 new 一次★：以后滚动走 relayoutContent，那里只改 y / visible，
            //   不再 removeWidget + buildWidget（那是用户反馈“滑动卡”的真正原因）。
            AbstractWidget widget = option.widget();
            if (widget != null) {
                addContentWidget(widget);
                boolean inBandNow = y + rowH > this.wl.listTop - 2 && y < this.wl.listBottom + 2;
                widget.visible = inBandNow;
                widget.active = inBandNow;
                widget.setY(y + option.widgetOffsetY());
            }
            y += rowH + 2;
        }
        this.cursorY = this.wl.listTop - this.scrollY;

        // 左侧竖排大类（页签高/间距由可用高度反算，见 WanyueLayout.tabH）
        int tabN = CAT_NAMES.length;
        for (int i = 0; i < tabN; i++) {
            final int target = CAT_PAGES[i][0];
            addRenderableWidget(new BaneTab(this.wl.tabX(), this.wl.tabY(i, tabN), this.wl.tabW(),
                    this.wl.tabH(tabN), Component.literal(CAT_NAMES[i]), i == categoryOf(this.page),
                    b -> jumpTo(target)));
        }
        // 页片：永远一行，放不下就左右翻页（多行会把正文带挤没，教训 L-30）
        int[] pages = CAT_PAGES[categoryOf(this.page)];
        int start = this.wl.chipWindowStart(indexInCategory(this.page));
        int slots = Math.min(pages.length - start, this.wl.chipPerRow);
        for (int slot = 0; slot < slots; slot++) {
            final int target = pages[start + slot];
            addRenderableWidget(new BaneTab(this.wl.chipXAt(slot), this.wl.chipTop, this.wl.chipW(),
                    WanyueLayout.CHIP_H, Component.literal(PAGE_SHORT[target]), target == this.page,
                    b -> jumpTo(target)));
        }
        if (this.wl.chipArrows) {
            final int shift = Math.max(1, this.wl.chipPerRow);
            addRenderableWidget(new BaneTab(this.wl.arrowLeftX(), this.wl.chipTop, this.wl.arrowW(),
                    WanyueLayout.CHIP_H, Component.literal("‹"), false, b -> jumpChipWindow(start - shift)));
            addRenderableWidget(new BaneTab(this.wl.arrowRightX(), this.wl.chipTop, this.wl.arrowW(),
                    WanyueLayout.CHIP_H, Component.literal("›"), false, b -> jumpChipWindow(start + shift)));
        }
        // 顶栏胶囊按钮（参照物把「保存 / 重置」放在顶栏，而不是底部一条大按钮）
        int bh = this.wl.headerButtonH();
        int bw = this.wl.headerButtonW();
        int by = this.wl.headerButtonY();
        // 参照物顶栏是「重置 / 保存」。我方**不做一键重置**：docs/20 危险开关清单里
        //   “把全部配置恢复默认”正是要防的动作（会连带把安全模式、封印名单、保护键一起改掉）。
        //   同一个位置放「刷新」：重读 agent 统计与画像后重建本页，语义安全且真有用。
        addRenderableWidget(new BaneButton(this.wl.resetX(), by, bw, bh, Component.literal("刷新"),
                b -> reloadCurrent()).flat(true));
        addRenderableWidget(new BaneButton(this.wl.saveX(), by, bw, bh, Component.literal("保存"), b -> {
            BaneConfig.save();
            AgentBridge.flush();
        }).flat(true).strong(true));
        // 滚动：参照物没有滚动按钮（它 4 类共 29 行，一屏放得下）；我方 69 页必须能滚。
        //   手机无滚轮 ⇒ 保留三个小按钮，但放到**侧栏底部**（不占正文、也不破坏顶栏结构）。
        // 【修649】内容超出屏幕时，侧栏底部给「▲ 上 / ▼ 下」两个翻页键。
        //   为什么不用滚轮：手机上根本没有滚轮；为什么不用“整页拖动”：那是拖动，容易和点击混。
        //   标签必须写**人话**：原来只画一个 ▲▼，用户直接问“这两个按钮是干什么的”（2026-10-29 截图）。
        //   「上/下」两个字 + 箭头，一眼就知道是翻页，不再靠猜。
        if (this.overflow) {
            int sy = this.wl.panelY + this.wl.panelH - 10 - 18;
            int sx = this.wl.tabX();
            int halfW = (this.wl.tabW() - 4) / 2;
            addRenderableWidget(new BaneButton(sx, sy, halfW, 18, Component.literal("▲ 上"),
                    b -> scrollBy(-stepPx())).flat(true));
            addRenderableWidget(new BaneButton(sx + halfW + 4, sy, halfW, 18, Component.literal("▼ 下"),
                    b -> scrollBy(stepPx())).flat(true));
        }
    }

    /** 页片窗口翻页：跳到窗口移动 {@code shift} 格后最左那一页。 */
    private void jumpChipWindow(int index) {
        int[] pages = CAT_PAGES[categoryOf(this.page)];
        if (pages.length == 0) {
            return;
        }
        jumpTo(pages[Mth.clamp(index, 0, pages.length - 1)]);
    }

    /** 一格滚动的像素（约半屏）。 */
    private int stepPx() {
        return Math.max(80, bandAvail() / 2);
    }

    /** 婉月皮肤：整屏绘制（顺序即图层：底 → 面板 → 顶栏/侧栏 → 内容 → 控件 → tooltip）。 */
    private void renderWanyue(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        WanyueSkin.backdrop(graphics, this.width, this.height);
        WanyueSkin.panel(graphics, this.wl.panelX, this.wl.panelY, this.wl.panelW, this.wl.panelH,
                Math.max(12.0F, this.wl.panelH / 17.0F));

        // 顶栏下分隔线 + 侧栏竖分隔线（参照物 drawPanel / drawSidebar）
        WanyueSkin.divider(graphics, this.wl.panelX + 12, this.wl.panelY + this.wl.headerH,
                this.wl.panelW - 24);
        int divX = this.wl.sidebarDividerX();
        graphics.fill(divX, this.wl.panelY + this.wl.headerH + 8, divX + 1,
                this.wl.panelY + this.wl.panelH - 10, WanyueSkin.HAIRLINE);

        drawWanyueHeader(graphics, mouseX, mouseY);
        drawWanyueSearch(graphics, mouseX, mouseY);
        drawWanyueTitle(graphics);
        drawWanyueBody(graphics, mouseX, mouseY);

        // 页签/页片/开关/滑条/按钮统一由 Screen 画（它们在 layoutWanyue 里注册）
        super.render(graphics, mouseX, mouseY, partialTick);
        for (ModernOption option : options) {
            if (inBand(option, bandTop() - 2, bandBottom())) {
                option.renderTooltipIfHovered(graphics, mouseX, mouseY);
            }
        }
    }

    /** 顶栏：标题 + [重置][保存] + 圆形 ×（参照物 drawHeader）。 */
    private void drawWanyueHeader(GuiGraphics graphics, int mouseX, int mouseY) {
        WanyueSkin.text(graphics, this.font, "元设定权柄", this.wl.titleX(), this.wl.titleY(),
                WanyueSkin.TEXT, true);
        String badge = CAT_NAMES[categoryOf(this.page)] + " " + (indexInCategory(this.page) + 1) + "/"
                + CAT_PAGES[categoryOf(this.page)].length;
        // 【修649】徽标要按**放大后**的标题宽度定位，否则字一放大就和标题叠在一起（截图里“剑 1/11”贴字）
        WanyueSkin.text(graphics, this.font, badge,
                this.wl.titleX() + WanyueSkin.width(this.font, "元设定权柄", true) + 8,
                this.wl.titleY() + 1, WanyueSkin.TEXT_DIM, false);

        int d = this.wl.closeD();
        int cx = this.wl.closeCx();
        int cy = this.wl.closeCy();
        boolean hover = inside(mouseX, mouseY, cx - d / 2, cy - d / 2, d, d);
        WanyueSkin.button(graphics, cx - d / 2, cy - d / 2, d, d, hover, false, true);
        WanyueSkin.centered(graphics, this.font, "×", cx, cy - 4,
                hover ? WanyueSkin.TEXT : WanyueSkin.TEXT_DIM, false);
    }

    /** 搜索胶囊（参照物 drawSearch 的静态版：我方搜索是“点开输入框”，这里先做外观与命中）。 */
    private void drawWanyueSearch(GuiGraphics graphics, int mouseX, int mouseY) {
        int h = this.wl.searchH;
        int w = this.wl.rowWidth;
        boolean hover = inside(mouseX, mouseY, this.wl.contentX, this.wl.searchY, w, h);
        WanyueSkin.search(graphics, this.wl.contentX, this.wl.searchY, w, h, false, hover);
        // 【修649】放大镜图标：原来是连画 4 条直线边 ⇒ 看起来像复选框（用户截图里就是那个“小方框”）。
        //   改成“细圆环（外圆盖内圆）+ 45° 短柄”，这才是放大镜。
        int icon = 8;
        int ix = this.wl.contentX + 10;
        int iy = this.wl.searchY + (h - icon) / 2;
        int ringColor = 0xFF7F8791;
        RoundedRectRenderer.fillRounded(graphics, ix, iy, icon, icon, icon / 2.0F, null, ringColor);
        RoundedRectRenderer.fillRounded(graphics, ix + 2, iy + 2, icon - 4, icon - 4, (icon - 4) / 2.0F, null,
                WanyueSkin.SEARCH);
        for (int k = 0; k < 4; k++) {
            graphics.fill(ix + icon - 2 + k, iy + icon - 2 + k, ix + icon - 1 + k + 1, iy + icon + k + 1, ringColor);
        }
        WanyueSkin.text(graphics, this.font, "按上方页片切换 · 本页 " + this.options.size() + " 项",
                this.wl.contentX + 24, this.wl.searchY + (h - 9) / 2, WanyueSkin.TEXT_DIM, false);
    }

    /** 小节标题（参照物 drawList 的 sectionTitle）。 */
    private void drawWanyueTitle(GuiGraphics graphics) {
        WanyueSkin.text(graphics, this.font, PAGE_SHORT[this.page], this.wl.contentX + 1, this.wl.titleTop,
                WanyueSkin.TEXT, true);
        WanyueSkin.rowDivider(graphics, this.wl.contentX, this.wl.titleTop + 13,
                this.wl.rowWidth);
    }

    /** 正文：只在列表带内裁剪绘制行（裁剪必须 try/finally 配对，见修555）。 */
    private void drawWanyueBody(GuiGraphics graphics, int mouseX, int mouseY) {
        int top = bandTop();
        int bottom = bandBottom();
        graphics.enableScissor(this.wl.contentX - 4, Math.max(0, top - 2),
                this.wl.contentRight + 4, Math.min(this.height, bottom + 2));
        try {
            for (ModernOption option : options) {
                if (inBand(option, top - 2, bottom)) {
                    option.renderRow(graphics, mouseX, mouseY);
                }
            }
        } finally {
            graphics.disableScissor();
        }
    }

    /**
     * 【修647】点击：婉月皮肤下**只**接管右上角关闭钮，其余一律交给控件与拖动逻辑。
     *
     * <p>为什么必须补这一处：旧皮肤的关闭钮是在顶栏里单独判的，婉月皮肤的关闭钮换了位置
     * （右上角 22px 圆），不在这里接管就**点不中** —— 界面上画着一个 × 却关不掉，
     * 比没有这个按钮更糟。</p>
     */
    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (WanyueSkin.active() && this.wl != null && button == 0) {
            int d = this.wl.closeD();
            if (inside(mouseX, mouseY, this.wl.closeCx() - d / 2, this.wl.closeCy() - d / 2, d, d)) {
                this.onClose();
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    /** 【修647】矩形命中（婉月块用；旧皮肤仍用各自的内联判定，不改动）。 */
    private static boolean inside(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    /** 【修647】按像素宽度把文字裁成「…」结尾（白底面板上不许文字冲出卡片）。 */
    private String ellipsize(String text, int maxWidth, boolean bold) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (this.font.width(text) <= maxWidth) {
            return text;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            if (this.font.width(out.toString() + text.charAt(i) + "…") > maxWidth) {
                break;
            }
            out.append(text.charAt(i));
        }
        return out + "…";
    }


    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        flushScroll(false); // 【修410】拖动中的待滚量按帧推进（松手会 force 收尾）
        this.renderBackground(graphics);
        // 【修647】婉月皮肤：压暗背景 + 白色圆角面板 + 顶栏/侧栏/说明条/页片/正文/底栏。
        //   这条分支**先于** vanillaUi 判定 —— 否则上一轮留下的 vanillaUi=true 会把新皮肤整段跳过。
        if (WanyueSkin.active() && this.wl != null) {
            renderWanyue(graphics, mouseX, mouseY, partialTick);
            return;
        }
        // 【第32轮修93】MC 原版风格：不铺玻璃面板 / 不画彩虹标题；像原版那样：左上白标题 + 右侧灰徽标
        if (BaneConfig.vanillaUi) {
            graphics.drawString(this.font, this.title, 12, 10, 0xFFFFFFFF, false);
            graphics.drawString(this.font, this.badgeText,
                    this.width - 8 - this.font.width(this.badgeText), 10, 0xA0A0A0, false);
        } else if (BaneConfig.fancyUi) {
            BaneTheme.scrim(graphics, this.width, this.height);
            float headerX = 10.0F;
            float headerY = 4.0F;
            float headerW = this.width - 20.0F;
            // 第31轮修13：顶栏矮一档（32），把空间让给下面两行导航
            BaneTheme.panel(graphics, headerX, headerY, headerW, 32.0F, BaneTheme.RADIUS_PANEL);
            graphics.drawString(this.font, "▍", 20, 9, BaneTheme.ACCENT, false);
            BaneTheme.rainbowText(graphics, this.font, "元设定权柄 · 根源中枢", 30, 9,
                    TrustedClock.monoMillis(), 0.0F);
            graphics.drawString(this.font, this.badgeText,
                    (int) (headerX + headerW - 8 - this.font.width(this.badgeText)), 11, BaneTheme.TEXT_DIM, false);
        } else {
            graphics.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        }
        // 第31轮修13：提示挪到左下（顶部两行让给导航）；第31轮修18：改用预置字符串
        // 【修405】提示带固定在 height-52（正文带下方、按钮带上方），不再与任何东西重叠；
        //   溢出时在右侧提示可滚动。
        graphics.drawString(this.font, HINT, 12, this.hintY(), 0x888888, false);
        if (this.overflow) {
            String sctx = this.scrollY <= 0 ? "§7▼ 点左下「▼ 下」翻页（也可拖动）"
                    : "§7▲▼ 偏移 " + this.scrollY + "（点▲/▼翻页、⤒回顶、也可拖动）";
            graphics.drawString(this.font, sctx,
                    Math.max(12, this.width - 8 - this.font.width(sctx)), this.hintY(),
                    0xAAAAAA, false);
        }
        // 【车45BG ·修551】滚动重叠修复：行**只在正文带内绘制**（原来整页所有行都画 ⇒
        // 往上滚的行会盖到顶部页签、往下滚的行盖到底部按钮/提示上，就是“上下滑动会重叠”）
        int bandTop = bandTop() - 2;
        int bandBot = bandBottom();
        if (this.overflow) {
            graphics.enableScissor(0, Math.max(0, bandTop), this.width, Math.min(this.height, bandBot));
        }
        // 【车45BK ·修555 自查修补】enable/disable 必须 try/finally 配对：
        //  原来若某行 renderRow 抛异常 ⇒ disableScissor 不执行 ⇒ **整个游戏 GUI 被永久裁剪成一条**
        // （GuiGraphics 的裁剪是栈式状态，不平衡会一直生效到下次配对）。
        try {
            for (ModernOption option : options) {
                if (inBand(option, bandTop, bandBot)) {
                    option.renderRow(graphics, mouseX, mouseY);
                }
            }
        } finally {
            if (this.overflow) {
                graphics.disableScissor();
            }
        }
        super.render(graphics, mouseX, mouseY, partialTick);
        for (ModernOption option : options) {
            if (inBand(option, bandTop, bandBot)) {
                option.renderTooltipIfHovered(graphics, mouseX, mouseY);
            }
        }
        if (!BaneConfig.vanillaUi && BaneConfig.fancyUi) {
            BaneTheme.separator(graphics, 16.0F, this.height - 9.0F, this.width - 32.0F);
        }
    }

    @Override
    public void tick() {
        super.tick();
        AgentBridge.tick();
    }

    @Override
    public void onClose() {
        // 【审查 P1-2】关闭界面必须落盘（原来只 flush AgentBridge，BaneConfig 的文本/开关改动会丢）
        try {
            BaneConfig.save();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("BaneConfigScreen.onClose", t);
        }
        AgentBridge.flush();
        super.onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}