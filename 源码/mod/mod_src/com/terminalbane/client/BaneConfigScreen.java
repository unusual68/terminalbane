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
 * 「元设定权柄」游戏内控制台（K 键或聊天栏 {@code /terminalbane} 打开）。
 * <p>
 * 导航分两层：左侧 9 个大类 + 顶部本大类的页片。相关功能按「先总览、再按使用动线」放在同一类或相邻页：
 * <ol>
 *   <li><b>常用</b>：常用聚合 → 五组总闸 → 剑/全局档位；</li>
 *   <li><b>剑</b>：攻击（处决/强化/表现/全维清除）→ 链路档位/链图 → 范围 → 追猎 → 打什么 → 清场 → 剑属性/附魔 → 剑特效 → 蓄力斩；</li>
 *   <li><b>保命</b>：总开关 → 持剑不死 → 防御档位（护盾/剑契）→ 护体 → 防踢 → 单项关闭 → 应急；</li>
 *   <li><b>反制</b>：反制开关 → 反制手段 → 规则 → 卡死/容器/线程文件/存档/反侦察 → 回响；</li>
 *   <li><b>底层代码</b>：硬拦、拦退出、封印、全返回、补课、底层手段、提议 + agent 自动枚举页；</li>
 *   <li><b>自检</b>：体检 → 防线状态 → 拦截总览 → 观测 → 统计 → 心跳 → 取证 → 情报 → 嫌疑人 → 战报 → 系统；</li>
 *   <li><b>世界</b>：世界与死亡 → 法则 → 研究台 → 召唤/假玩家 → 盟友/NBT；</li>
 *   <li><b>画面</b>：界面（皮肤/配色/剑表现）→ 模型姿态；</li>
 *   <li><b>高级</b>：按域自动枚举的 mod 开关 + 数值阈值。</li>
 * </ol>
 * <p>
 * <b>实现要点</b>：整张界面由 {@link #PAGE_TABLE} 一张表驱动 —— 大类 / 顺序 / 页片短名 / 完整页名 / 构建器都在表里，
 * 短名与分组由表推导；改布局只改表，不再维护「switch + 短名 + 分组」多份。
 * <p>
 * 导航：左侧竖排大类（婉月皮肤）/ 顶部大类页签（经典皮肤）；本大类页片优先多行铺开，
 * 放不下才用 ‹ › 分组翻页；正文支持拖动、滚轮与侧栏「上/下」。顶栏右侧「刷新」重读状态、
 * 「保存」立即落盘、右上角 × 保存并关闭。
 */
public class BaneConfigScreen extends Screen {

    /** 【修379】页定义表 —— **唯一真源**：{ 大类索引, 页片短名, 完整页名, 构建器 }。
     * <p>顺序 = 界面顺序；大类索引 = 导航页签分组（见 {@link #CAT_NAMES}）。
     * 改布局只改这张表（行顺序 / 大类号 / 名字），**不要再手写 switch**、也不要在别处另维护一份短名 ——
     * 历史上正是「switch 一份、短名一份、分组一份」三处各写，才出现页序与短名对不上、空页夹在中间的问题。 */
    private static final Object[][] PAGE_TABLE = {
            {0, "常用", "常用开关聚合：全返回、自愈收容、假玩家、性能、清包", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildRecentPage},
            {0, "总闸", "总闸 · 五组元开关（可逆）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildMetaPage},
            {0, "档位", "档位 · 剑三档 + 全局四档 + 对照模式", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildPresetPage},

            {1, "攻击", "攻击 · 处决 / 强化 / 命中表现 / 全维清除", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildAttackPage},
            {1, "链路档位", "攻击链 / 防御链分段 + 六槽 + 链图编排", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildChainPage},
            {1, "范围", "范围 · 封印半径与右键清掉落物", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildRangePage},
            {1, "追猎", "追猎 · 复活压制与类型追猎", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildHuntPage},
            {1, "打什么", "打什么：其他实体 / 掉落物 / 方块实体 / 假玩家", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildTargetPage},
            {1, "清场", "清场 · 第三方实体 / 方块 / 可见性 / 一键清理", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildPurgePage},
            {1, "剑属性", "剑的耐久、光环、附魔与概念武装（万能工具 / 永存 / 弹箭 / 必掉）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildSwordPage},
            {1, "蓄力斩", "时序删去斩 · 格挡防砍 · 完美格挡反击", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildSwordTech5Page},

            {2, "总开关", "保命总开关与金身生存（免饥饿 / 回血 / 反伤 / 净化）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildDefensePage},
            {2, "持剑不死", "持剑神躯 · 免伤 / 免死 / 死亡界面防护", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildWardPage},
            {2, "防御档位", "防御档位 · 护盾池参数与剑契（离线金身）", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildDefenseModePage},
            {2, "护体", "防对手改我们的类、传送、方块与虚空平台", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildShieldPage},
            {2, "防踢", "守护背包 / 实体 / 界面，不让人踢你", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildLinePage},
            {2, "单项关闭", "只关掉某一条防线（即时生效）—— 出事时先来做减法", (java.util.function.Consumer<BaneConfigScreen>) GateSwitchPage::build},
            {2, "应急", "一键进入安全模式与启动安全标记（出事时用）", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildEmergencyPage},

            {3, "防护开关", "防护总开关：字节码 / 线程 / 命令 / 属性基线 + 规则总览", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildCounterPage},
            {3, "反制手段", "已经落地的反制手段（agent / 事件 / 读取层）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildMeansPage},
            {3, "卡死", "对手让你游戏卡死时的拦截", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildGuardTechPage},
            {3, "容器", "防对手清空 / 篡改我们的名单", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildGuardTech2Page},
            {3, "线程文件", "防对手用线程池 / 文件 / 仪器绕过", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildGuardTech3Page},
            {3, "存档", "存档相关防护与观察", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildGuardTech4Page},
            {3, "反侦察", "防对手侦察我们在做什么", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildGuardTech5Page},
            {3, "回响", "回响物语对等开关：软空壳 / 事件闸门 / Mixin 抹除 / 调用剥除 / 全布尔清零", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildEchoPage},

            {4, "硬拦", "底层代码(agent)：最硬的拦截总控", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildAgentPage},
            {4, "拦退出", "拦对手强制退出游戏 / 掐线程", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildInterceptPage},
            {4, "封印", "把对手的类封成空壳、被改回就再封", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildSealPage},
            {4, "全返回", "让对手的方法一律返回默认值", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildAllReturnPage},
            {4, "补课", "对已经加载的类补做封印", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildRetrofitPage},
            {4, "底层手段", "幽灵渲染 / 封印重载 / 第三方 Unsafe", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildLowLevelPage},
            {4, "提议", "提议 · agent 想封但先问你（批准后才封印）", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildProposalPage},
            {4, "封印规则", "agent 高级开关 · 封印与规则（按前缀自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentGroup(s, 0)},
            {4, "调用点", "agent 高级开关 · 调用点与类改写（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentGroup(s, 1)},
            {4, "线程原生", "agent 高级开关 · 线程 / 原生 / 退出（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentGroup(s, 2)},
            {4, "观测日志", "agent 高级开关 · 观测 / 日志 / 台账（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentGroup(s, 3)},
            {4, "其他·agent", "agent 高级开关 · 未归类（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentGroup(s, 5)},

            {5, "体检", "各项防线是否正常（状态 / 纠正 / 防御自检）", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildCheckupPage},
            {5, "防线状态", "防线状态一屏看全（封印 / 包闸 / 幽灵 / 清包…）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildDefenseCheckupPage},
            {5, "拦截总览", "各处闸门各挡了多少", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildGatesPage},
            {5, "观测", "只读观测与血量诊断（对账 / 探针 / Capability）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildObservationPage},
            {5, "统计", "底层代码的统计数据与最近事件", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildAuditPage},
            {5, "心跳", "哨兵心跳与过载保护", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildSentinelMatrixPage},
            {5, "取证", "反制与取证记录", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildSentinelMatrix2Page},
            {5, "情报", "检测到的危险技术与对手画像", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildIntelPage},
            {5, "嫌疑人", "嫌疑对象与一键点名", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildSuspectsPage},
            {5, "战报", "这一局到底发生了什么（一页看完）", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildBattleReportPage},
            {5, "系统", "系统信息与诊断", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildInfoPage},

            {6, "世界", "世界与死亡 · 规则守护 / 字段回溯 / 语义击杀", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildWorldPage},
            {6, "法则", "法则 · 时间 / 天气 / 刷怪 / 拾取光环", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildLawPage},
            {6, "禁生场", "附近活体类型扫描预览 → 勾选 → 随身禁生场 / 全局禁生", (java.util.function.Consumer<BaneConfigScreen>) SpawnFieldPage::buildSpawnFieldPage},
            {6, "研究台", "研究台 · 主权封印 / tick 冻结 / 归零兽 / 危险物品", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildResearchPage},
            {6, "召唤/假玩家", "召唤其他模组的生物、生成假玩家", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildSpawnPage},
            {6, "盟友/NBT", "盟友 mod 名单（我方不拦它）与无限 NBT 获取器", (java.util.function.Consumer<BaneConfigScreen>) BanePagesExtra::buildAllyPage},

            {7, "界面", "界面 · 皮肤 / 配色 / 剑与画面表现", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildVisualPage},
            {7, "模型姿态", "模型与姿态 · 举剑 / 模组渲染 / 着色器", (java.util.function.Consumer<BaneConfigScreen>) BanePages::buildVisual2Page},

            {8, "剑与攻击", "mod 高级开关 · 剑与攻击（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 0)},
            {8, "防御保命", "mod 高级开关 · 防御与保命（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 1)},
            {8, "世界修复", "mod 高级开关 · 世界与修复（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 2)},
            {8, "对抗容器", "mod 高级开关 · 对抗与容器（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 3)},
            {8, "观测自检", "mod 高级开关 · 观测与自检（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 4)},
            {8, "界面视觉", "mod 高级开关 · 界面与视觉（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 5)},
            {8, "其他·mod", "mod 高级开关 · 未归类（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModGroup(s, 6)},
            {8, "数值阈值", "mod 高级开关 · 数值与阈值（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildModNumeric(s)},
            {8, "规则文本", "agent 高级开关 · 名单 / 规则 / 路径文本（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentStrings(s)},
            {8, "数值参数", "agent 高级开关 · 数值参数（自动枚举）", (java.util.function.Consumer<BaneConfigScreen>) s -> AutoPages.buildAgentNumeric(s)},
    };

    /** 页总数（由页表长度推导，不再手写数字）。 */
    private static final int PAGES = PAGE_TABLE.length;

    /** 9 大类（导航页签；索引与页表第一列对应）。 */
    private static final String[] CAT_NAMES = {"常用", "剑", "保命", "反制", "底层代码", "自检", "世界", "画面", "高级"};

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
        return hintYFor(this.overflow ? CONTENT_BOTTOM_OFF + 26 : CONTENT_BOTTOM_OFF);
    }

    /** 【修662】提示行的 y：跟正文下界同源，保证提示不会被按钮盖住。 */
    private int hintYFor(int bandOff) {
        int saveY = Math.max(CONTENT_TOP + 24, this.height - bandOff + (this.overflow ? 26 : 0));
        return Math.max(CONTENT_TOP + 12, saveY - 12);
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
    /** 渲染裁剪成员查询走身份集合，避免长页面逐帧 O(n²) 扫描控件列表。 */
    private final java.util.Set<AbstractWidget> contentWidgetSet =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    /** 【修410】拖动累积的待滚动量 + 上次重排时间（帧节流）。 */
    private int pendingScroll;
    private long lastRelayoutMs;
    /** 第31轮修18：顶栏徽标文本（本页固定，init 时算一次即可，不再每帧拼字符串）。 */
    private String badgeText = "";
    /** 当前页真正可操作的设置项数量（不含小节标题 / 说明 / 状态行）。 */
    private int settingCount = 0;
    /** 触屏/鼠标点击选项名称后固定的说明（再点空白或控件会清除）。 */
    private ModernOption pinnedTip;
    private int pinnedTipX;
    private int pinnedTipY;

    /** 【20261226】本界面实例是否已拍过配置磁盘 baseline（避免 init 多次调用重复拍、吞掉外部改动）。 */
    private boolean tbUiBaselineStarted = false;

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
                this.pinnedTip = null;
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
        return Math.max(WanyueSkin.active() && this.wl != null ? 1 : 120, bandBottom() - bandTop());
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

    /** 【修651】取一个"容器型选项"的子控件（不是容器 ⇒ 空表）。 */
    private static java.util.List<AbstractWidget> subWidgetsOf(AbstractWidget widget) {
        if (widget instanceof ModernOptions.ColorOption.ChannelHost host) {
            return host.subWidgets();
        }
        return java.util.Collections.emptyList();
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
                    // 【修651】颜色行的子滑条同步可见性（容器隐藏时滑条也要消失）
                    for (AbstractWidget sub : subWidgetsOf(widget)) {
                        sub.visible = inBandNow;
                        sub.active = inBandNow;
                    }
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
        // 【修1215】编辑期间的字段变化属于用户，别让配置漂移守卫 5 秒后把它还原掉
        try {
            com.terminalbane.core.ConfigDriftGuard.setUiEditing(true);
        } catch (Throwable ignored) {
        }
        // 【20261226】配置落盘护栏：打开界面时拍磁盘 baseline；保存时若磁盘上键已被外部改动则拒绝静默覆盖
        if (!this.tbUiBaselineStarted) {
            this.tbUiBaselineStarted = true;
            try {
                com.terminalbane.core.BaneConfigIO.beginUiBaseline();
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("BaneConfigScreen.beginUiBaseline", t);
            }
        }
        // 【修618】开场清缓存：界面读的是**文件真值**，不再被“首读兜底默认”钉住整局
        try {
            AgentBridge.refresh();
        } catch (Throwable ignored) {
        }
        // 【修647】婉月皮肤：几何与行宽都由 WanyueLayout 统一切带，不再用固定的 ROW_WIDTH 居中
        WanyueSkin.applyPalette(); // 修653：打开/刷新都取配置真值，不依赖首次客户端事件。
        this.wl = new WanyueLayout(this.width, this.height,
                CAT_PAGES[categoryOf(this.page)].length);
        this.centerX = WanyueSkin.active()
                ? this.wl.contentX
                : (this.width - ModernOptions.ROW_WIDTH) / 2;
        this.options.clear();
        this.pinnedTip = null;
        this.contentWidgets.clear(); // 【修410】clearWidgets 已把它一并移除，这里只清引用
        // 第31轮修18：徽标文本只算一次（本页固定），render 里不再拼字符串
        int catIndex = categoryOf(this.page);
        // 【修409】徽标加上“▍ 当前”标记：一眼看出自己在哪个大类/哪一页
        this.badgeText = "▍" + CAT_NAMES[catIndex] + " " + (indexInCategory(this.page) + 1) + "/"
                + CAT_PAGES[catIndex].length + "  ·  " + PAGE_FULL[this.page] + "  ·  " + PAGES + " 页";

        // 【修379】页表分发（唯一真源）：原来这里是一段 38 分支的 switch，与短名/分组三处各写一份。
        buildCurrentPage();
        this.settingCount = countSettings(this.options);

        // 【修647】婉月皮肤：走独立的一套排版（左侧竖排大类 + 顶部页片 + 白色行卡片）。
        //   两条路径**共用** options 列表与页表，只换“怎么摆”；旧路径原样保留，关掉 wanyueUi 即回退。
        if (WanyueSkin.active()) {
            // 说明/实时状态原实现直接用原版 Font；视觉适配器统一放大并按同一倍率重新量高。
            for (int i = 0; i < this.options.size(); i++) {
                ModernOption option = this.options.get(i);
                if (option instanceof LabelOption || option instanceof ModernOptions.StatusOption) {
                    this.options.set(i, new WanyueTextRow(option));
                }
            }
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

    /** 当前页可操作设置项数量（不含小节标题、说明文本与实时状态行）。 */
    private static int countSettings(List<ModernOption> list) {
        int n = 0;
        if (list == null) {
            return 0;
        }
        for (ModernOption option : list) {
            if (option instanceof CategoryOption || option instanceof LabelOption
                    || option instanceof ModernOptions.StatusOption) {
                continue;
            }
            n++;
        }
        return n;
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
        // 【修662 · 2026-11-04】底部按钮带防重叠：旧版 saveY = height-42、滚动条 = height-68，
        //   在 180~240 高的 GUI 上滚动条会压到提示行、保存按钮会贴到屏幕底。
        //   现在先按"溢出状态"决定按钮带高度，再按同一套 bottomOff() 反推 y —— 与正文用的
        //   contentBottom 同源，三样东西（正文/提示/按钮）永不会互相覆盖。
        int bandOff = this.overflow ? CONTENT_BOTTOM_OFF + 26 : CONTENT_BOTTOM_OFF;
        int saveH = 20;
        int saveY2 = Math.max(CONTENT_TOP + 24, this.height - bandOff + (this.overflow ? 26 : 0));
        saveY2 = Math.min(saveY2, this.height - saveH - 2);
        // 【修408】滚动条：独立一行，放在保存按钮上方 26px；不足时贴正文底（永不压保存按钮）
        int scrollY = Math.max(CONTENT_TOP, saveY2 - 26);
        buildScrollBar(scrollY);
        int saveW = Math.min(150, Math.max(110, this.width - 24));
        addRenderableWidget(new BaneButton((this.width - saveW) / 2, saveY2, saveW, saveH, Component.literal("§a保存并关闭"), b -> {
            saveWithNotice();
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
        if (keyCode == 256 && this.pinnedTip != null) { // ESC 先关说明，再按才关界面
            this.pinnedTip = null;
            return true;
        }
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
    // 我方比参照物多出的**只有一层页片**：它 4 个类目就装完，我方 9 类共 66 页。
    // 为什么整块单列：旧皮肤的坐标散在 init/render/mouseClicked 三处各算，历史上正是这样
    // 才反复出现“按钮压字 / 点不中”。这里几何全在 WanyueLayout，本块只做“取位 + 画 + 命中”。

    /** 纯视觉代理：继续调用原说明/状态的 getter 与折行，只统一缩放及高度。 */
    private static final class WanyueTextRow extends ModernOption {
        private final ModernOption delegate;
        WanyueTextRow(ModernOption delegate) {
            super(delegate.name.getString(), delegate.tooltip.getString());
            this.delegate = delegate;
        }
        private int logicalWidth(int width) {
            return Math.max(40, (int) Math.floor(width / WanyueSkin.textScale()));
        }
        @Override public int heightFor(int width) {
            return (int) Math.ceil(this.delegate.heightFor(logicalWidth(width)) * WanyueSkin.textScale());
        }
        @Override public AbstractWidget buildWidget(int x, int y) { return null; }
        @Override public void renderRow(GuiGraphics graphics, int mouseX, int mouseY) {
            int oldX = this.delegate.x, oldY = this.delegate.y, oldW = this.delegate.rowWidth;
            var pose = graphics.pose();
            pose.pushPose();
            try {
                pose.translate(this.x, this.y, 0);
                pose.scale(WanyueSkin.textScale(), WanyueSkin.textScale(), 1.0F);
                this.delegate.place(0, 0, logicalWidth(this.rowWidth));
                this.delegate.renderRow(graphics, -1, -1);
            } finally {
                this.delegate.place(oldX, oldY, oldW);
                pose.popPose();
            }
        }
    }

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
                // 【修651】颜色行是"容器 + 4 根子滑条"：子滑条也要挂到屏幕上，
                //   否则只有容器可见、滑条根本不存在（拖不了）。子控件与容器共享可见性。
                java.util.List<AbstractWidget> subs = subWidgetsOf(widget);
                if (!subs.isEmpty()) {
                    for (AbstractWidget sub : subs) {
                        addContentWidget(sub);
                    }
                }
                boolean inBandNow = y + rowH > this.wl.listTop - 2 && y < this.wl.listBottom + 2;
                widget.visible = inBandNow;
                widget.active = inBandNow;
                widget.setY(y + option.widgetOffsetY());
                for (AbstractWidget sub : subs) {
                    sub.visible = inBandNow;
                    sub.active = inBandNow;
                }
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
        // 【修662 · 2026-11-04】页片：先折行、再翻页（教训 L-30 的边界由 WanyueLayout 的 rowsCap 守住）。
        //   事故：新增一页后「世界」变 7 页，旧实现永远单行 + 箭头 ⇒ 手机上只看见 2~3 片，
        //   用户报「按钮没了」。折行把全部页片摆在明面上；只有正文带真的放不下才退回翻页。
        int[] pages = CAT_PAGES[categoryOf(this.page)];
        int start = this.wl.chipArrows ? this.wl.chipWindowStart(indexInCategory(this.page)) : 0;
        int perRow = Math.max(1, this.wl.chipPerRow());
        int slots = Math.min(pages.length - start, perRow * Math.max(1, this.wl.chipRows));
        for (int slot = 0; slot < slots; slot++) {
            final int target = pages[start + slot];
            int row = slot / perRow;
            int col = slot % perRow;
            addRenderableWidget(new BaneTab(this.wl.chipXAt(col), this.wl.chipYAt(row), this.wl.chipW(),
                    WanyueLayout.CHIP_H, Component.literal(PAGE_SHORT[target]), target == this.page,
                    b -> jumpTo(target)));
        }
        if (this.wl.chipArrows) {
            final int win = Math.max(1, perRow * Math.max(1, this.wl.chipRows));
            if (start > 0) {
                addRenderableWidget(new BaneTab(this.wl.arrowLeftX(), this.wl.arrowY(), this.wl.arrowW(),
                        WanyueLayout.CHIP_H, Component.literal("‹"), false, b -> jumpChipWindow(start - win)));
            }
            if (start + win < pages.length) {
                addRenderableWidget(new BaneTab(this.wl.arrowRightX(), this.wl.arrowY(), this.wl.arrowW(),
                        WanyueLayout.CHIP_H, Component.literal("›"), false, b -> jumpChipWindow(start + win)));
            }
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
            saveWithNotice();
            AgentBridge.flush();
        }).flat(true).strong(true));
        // 滚动：参照物没有滚动按钮（它 4 类共 29 行，一屏放得下）；我方 66 页必须能滚。
        //   手机无滚轮 ⇒ 保留三个小按钮，但放到**侧栏底部**（不占正文、也不破坏顶栏结构）。
        // 【修649】内容超出屏幕时，侧栏底部给「▲ 上 / ▼ 下」两个翻页键。
        //   为什么不用滚轮：手机上根本没有滚轮；为什么不用“整页拖动”：那是拖动，容易和点击混。
        //   标签必须写**人话**：原来只画一个 ▲▼，用户直接问“这两个按钮是干什么的”（2026-10-29 截图）。
        //   「上/下」两个字 + 箭头，一眼就知道是翻页，不再靠猜。
        if (this.overflow) {
            int sy = this.wl.scrollButtonY();
            int sx = this.wl.tabX();
            int halfW = (this.wl.tabW() - 4) / 2;
            addRenderableWidget(new BaneButton(sx, sy, halfW, this.wl.scrollButtonH(), Component.literal("上"),
                    b -> scrollBy(-stepPx())).flat(true));
            addRenderableWidget(new BaneButton(sx + halfW + 4, sy, halfW, this.wl.scrollButtonH(), Component.literal("下"),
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
        WanyueSkin.panel(graphics, this.wl.panelX, this.wl.panelY, this.wl.panelW, this.wl.panelH, 10.0F);
        RoundedRectRenderer.fillRounded(graphics, this.wl.contentX - 4, this.wl.listTop - 2,
                this.wl.rowWidth + 8, this.wl.listBottom - this.wl.listTop + 4, 6, null, WanyueSkin.SURFACE);
        graphics.fill(this.wl.titleX(), this.wl.panelY + 2,
                this.wl.titleX() + 28, this.wl.panelY + 4, WanyueSkin.SECONDARY);
        graphics.fill(this.wl.titleX() + 30, this.wl.panelY + 2,
                this.wl.titleX() + 46, this.wl.panelY + 4, WanyueSkin.accent(1.0F));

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

        // 修653：正文控件沿用同一批对象，但必须和行共用裁剪带；导航不裁剪。
        for (net.minecraft.client.gui.components.Renderable renderable : this.renderables) {
            boolean content = renderable instanceof AbstractWidget && this.contentWidgetSet.contains(renderable);
            // 【P0-2026-10-30 实机 · 界面帧率】只渲染正文带内的控件；旧实现把整页 100+ 行控件
            //   每帧都 render 一遍（靠 scissor 裁掉像素，但字符串/宽度/布局照样算）⇒ 打开 K 菜单掉帧。
            if (content && renderable instanceof AbstractWidget cw) {
                int top = cw.getY();
                int bottom = top + cw.getHeight();
                if (bottom < this.wl.listTop - 2 || top > this.wl.listBottom + 2) {
                    continue;
                }
            }
            if (content) graphics.enableScissor(this.wl.contentX - 4, this.wl.listTop,
                    this.wl.contentRight + 4, this.wl.listBottom);
            try {
                renderable.render(graphics, mouseX, mouseY, partialTick);
            } finally {
                if (content) graphics.disableScissor();
            }
        }
        for (ModernOption option : options) {
            if (option == this.pinnedTip) {
                continue;
            }
            if (inBand(option, bandTop() - 2, bandBottom())) {
                option.renderTooltipIfHovered(graphics, mouseX, mouseY);
            }
        }
        ModernOption pinned = this.pinnedTip;
        if (pinned != null && !pinned.tooltip.getString().isEmpty()) {
            java.util.List<net.minecraft.util.FormattedCharSequence> lines =
                    this.font.split(pinned.tooltip, Math.min(220, Math.max(120, this.wl.rowWidth - 40)));
            graphics.renderTooltip(this.font, lines, this.pinnedTipX, this.pinnedTipY);
        }
    }

    /** 顶栏：标题 + [重置][保存] + 圆形 ×（参照物 drawHeader）。 */
    private void drawWanyueHeader(GuiGraphics graphics, int mouseX, int mouseY) {
        String title = WanyueSkin.fit(this.font, "终端断罪", this.wl.titleMaxW(), true);
        WanyueSkin.text(graphics, this.font, title, this.wl.titleX(), this.wl.titleY(), WanyueSkin.TEXT, true);
        int badgeX = this.wl.titleX() + WanyueSkin.width(this.font, title, true) + 12;
        String badge = "TERMINAL / 设置";
        if (badgeX + WanyueSkin.width(this.font, badge, false) < this.wl.resetX() - 8) {
            WanyueSkin.text(graphics, this.font, badge, badgeX, this.wl.titleY() + 1, WanyueSkin.TEXT_MUTED, false);
        }

        int d = this.wl.closeD();
        int cx = this.wl.closeCx();
        int cy = this.wl.closeCy();
        boolean hover = inside(mouseX, mouseY, cx - d / 2, cy - d / 2, d, d);
        WanyueSkin.button(graphics, cx - d / 2, cy - d / 2, d, d, hover, false, true);
        WanyueSkin.centered(graphics, this.font, "×", cx, cy - 4,
                hover ? WanyueSkin.TEXT : WanyueSkin.TEXT_DIM, false);
    }

    /** 修653：这是当前页状态条（面包屑 + 页码 + 设置项数），不伪装成搜索框。 */
    private void drawWanyueSearch(GuiGraphics graphics, int mouseX, int mouseY) {
        int h = this.wl.searchH;
        WanyueSkin.search(graphics, this.wl.contentX, this.wl.searchY, this.wl.rowWidth, h, false, false);
        int cy = this.wl.searchY + h / 2;
        RoundedRectRenderer.fillRounded(graphics, this.wl.contentX + 8, cy - 2, 4, 4, 2, null, WanyueSkin.SECONDARY);
        int cat = categoryOf(this.page);
        int pageNo = indexInCategory(this.page) + 1;
        int total = CAT_PAGES[cat].length;
        String left = CAT_NAMES[cat] + " / " + PAGE_SHORT[this.page];
        String right = "第 " + pageNo + "/" + total + " 页 · " + this.settingCount + " 项设置";
        int ty = this.wl.searchY + (h - WanyueSkin.textHeight()) / 2;
        int leftMax = this.wl.rowWidth - 26;
        String tipHint = " · 点名称看说明";
        if (WanyueSkin.width(this.font, left, true) + WanyueSkin.width(this.font, right + tipHint, false) + 70 <= leftMax) {
            right += tipHint;
        }
        int rightW = WanyueSkin.width(this.font, right, false);
        if (leftMax >= rightW + 80) {
            WanyueSkin.text(graphics, this.font, WanyueSkin.fit(this.font, left, leftMax - rightW - 10, true),
                    this.wl.contentX + 18, ty, WanyueSkin.TEXT, true);
            WanyueSkin.text(graphics, this.font, right,
                    this.wl.contentX + this.wl.rowWidth - 10 - rightW, ty, WanyueSkin.TEXT_DIM, false);
        } else {
            String compact = left + " · " + pageNo + "/" + total;
            WanyueSkin.text(graphics, this.font, WanyueSkin.fit(this.font, compact, leftMax, false),
                    this.wl.contentX + 18, ty, WanyueSkin.TEXT_DIM, false);
        }
    }

    /** 小节标题：页片短名（粗体）+ 完整页说明（灰字，放不下自动省略）。 */
    private void drawWanyueTitle(GuiGraphics graphics) {
        String shortName = PAGE_SHORT[this.page];
        WanyueSkin.text(graphics, this.font, WanyueSkin.fit(this.font, shortName, this.wl.rowWidth, true),
                this.wl.contentX + 1, this.wl.titleTop, WanyueSkin.TEXT, true);
        int shortW = WanyueSkin.width(this.font, shortName, true);
        int remain = this.wl.rowWidth - shortW - 16;
        if (remain > 48) {
            String desc = WanyueSkin.fit(this.font, PAGE_FULL[this.page], remain, false);
            if (!desc.isEmpty()) {
                WanyueSkin.text(graphics, this.font, "· " + desc, this.wl.contentX + 1 + shortW + 8,
                        this.wl.titleTop, WanyueSkin.TEXT_DIM, false);
            }
        }
        WanyueSkin.rowDivider(graphics, this.wl.contentX, this.wl.listTop - 4, this.wl.rowWidth);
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
                    drawWanyueOption(graphics, option, mouseX, mouseY);
                }
            }
        } finally {
            graphics.disableScissor();
        }
    }

    /** 只替换视觉：名称按真实控件左边界留白；setter/点击/缓存仍由原选项负责。 */
    private void drawWanyueOption(GuiGraphics graphics, ModernOption option, int mouseX, int mouseY) {
        int h = option.heightFor(option.rowWidth);
        String name = ModernOptions.tbPlain(option.name).getString();
        if (option instanceof CategoryOption) {
            WanyueSkin.section(graphics, option.x, option.y + 3, option.rowWidth, 26);
            WanyueSkin.text(graphics, this.font, WanyueSkin.fit(this.font, name, option.rowWidth - 20, true),
                    option.x + 10, option.y + 8, WanyueSkin.TEXT, true);
            return;
        }
        if (option instanceof WanyueTextRow || option instanceof LabelOption || option instanceof ModernOptions.StatusOption) {
            // 动态状态仍走原 getter/折行，保留其语义与高度，不复制业务。
            option.renderRow(graphics, mouseX, mouseY);
            return;
        }
        int x = option.x + 8;
        int y = option.inlineControl() ? option.y + (h - WanyueSkin.textHeight()) / 2 : option.y + 5;
        int available = option.rowWidth - 16;
        if (option.inlineControl()) {
            AbstractWidget widget = option.widget();
            if (widget != null) available = widget.getX() - x - 10;
        } else if (option instanceof DoubleSliderOption) {
            available -= 72;
        } else if (option instanceof ModernOptions.ColorOption) {
            // 色块/四根通道位置保持 F7/F8 协议；名称移到通道下方，不再与色块叠在行顶。
            y = option.y + h - WanyueSkin.textHeight() - 4;
        }
        WanyueSkin.text(graphics, this.font, WanyueSkin.fit(this.font, name, available, false), x, y,
                option.isHovered(mouseX, mouseY) ? WanyueSkin.TEXT : WanyueSkin.TEXT_DIM, false);
        WanyueSkin.rowDivider(graphics, option.x + 6, option.y + h, option.rowWidth - 12);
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
        if (WanyueSkin.active() && this.wl != null) {
            if (button == 0) {
                int d = this.wl.closeD();
                if (inside(mouseX, mouseY, this.wl.closeCx() - d / 2, this.wl.closeCy() - d / 2, d, d)) {
                    this.onClose();
                    return true;
                }
            }
            boolean handled = super.mouseClicked(mouseX, mouseY, button);
            if (button == 0) {
                if (handled) {
                    // 点到开关/滑条/页签：清除固定说明，交给控件处理。
                    this.pinnedTip = null;
                } else {
                    // 触屏没有 hover：点选项名称（非控件区）固定显示该项说明；点空白清除。
                    ModernOption hit = findTooltipAt(mouseX, mouseY);
                    this.pinnedTip = hit;
                    if (hit != null) {
                        this.pinnedTipX = (int) mouseX;
                        this.pinnedTipY = (int) mouseY;
                    }
                }
            }
            return handled;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    /** 找出落在可见行内、带说明的选项（点名称固定说明用）。 */
    private ModernOption findTooltipAt(double mouseX, double mouseY) {
        int top = bandTop() - 2;
        int bottom = bandBottom();
        for (ModernOption option : this.options) {
            if (inBand(option, top, bottom) && !option.tooltip.getString().isEmpty()
                    && option.isHovered((int) mouseX, (int) mouseY)) {
                return option;
            }
        }
        return null;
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
            // 【P0-2026-10-30 界面帧率】1.20.1 的 GuiGraphics.fill/drawString 每次末尾都 flushIfUnmanaged
            //   ⇒ 婉月皮肤（圆角按半径展开 3+4r 次 fill）每帧上千次 GL 批次提交（实机 fps 57→1）。
            //   drawManaged 把整帧按 RenderType 只提交 1~2 次。⚠ 包裹体必须自带 try/catch：
            //   drawManaged 无 try/finally，异常逃出会让 managed 永久 true ⇒ 整屏不再 flush。
            graphics.drawManaged(() -> {
                try {
                    renderWanyue(graphics, mouseX, mouseY, partialTick);
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("BaneConfigScreen.renderWanyue", t);
                }
            });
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

    /** 【20261226】保存并提示失败/冲突；返回是否保存成功。非界面路径仍走 BaneConfig.save() 原行为。 */
    private boolean saveWithNotice() {
        boolean ok = false;
        try {
            ok = BaneConfig.save();
            if (!ok && this.minecraft != null && this.minecraft.player != null) {
                String note = "";
                try {
                    note = com.terminalbane.core.BaneConfigIO.lastUiConflict();
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("BaneConfigScreen.lastUiConflict", t);
                }
                String msg = (note != null && note.length() > 0)
                        ? ("§c[TB] 配置未保存：磁盘上这些键在配置页打开后被外部改动（" + note
                           + "）；已保留磁盘值，请重新打开配置页再改。")
                        : "§c[TB] 配置保存失败：本次改动不会保留（详见日志）";
                this.minecraft.player.displayClientMessage(
                        net.minecraft.network.chat.Component.literal(msg), false);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("BaneConfigScreen.saveWithNotice", t);
        }
        return ok;
    }

    @Override
    public void onClose() {
        // 【审查 P1-2】关闭界面必须落盘（原来只 flush AgentBridge，BaneConfig 的文本/开关改动会丢）
        try {
            saveWithNotice();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("BaneConfigScreen.onClose", t);
        } finally {
            // 【20261226】结束 UI baseline 会话（之后其它路径的普通保存恢复原行为）
            try {
                com.terminalbane.core.BaneConfigIO.endUiBaseline();
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("BaneConfigScreen.endUiBaseline", t);
            }
        }
        // 【修1215】退出编辑态：save() 已刷新基线，守卫从下一轮起恢复正常比对
        try {
            com.terminalbane.core.ConfigDriftGuard.setUiEditing(false);
        } catch (Throwable ignored) {
        }
        AgentBridge.flush();
        super.onClose();
    }

    @Override
    public void removed() {
        // 【20261226】翻页/刷新会 setScreen 新界面（不一定走 onClose）：旧界面被移除时务必结束 baseline，避免泄漏到别的保存路径
        try {
            com.terminalbane.core.BaneConfigIO.endUiBaseline();
            super.removed();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("BaneConfigScreen.removed", t);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}