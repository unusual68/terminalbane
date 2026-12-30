package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.ChainLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 【修1079】**链图 · 拖拽编排屏**：把攻击链/防御链画成「从左到右一条链」的节点图，
 * 与 K 界面「链路与档位」页的开关表互补。
 *
 * <h3>交互</h3>
 * <ul>
 *   <li>左键<b>点击</b>节点 = 开/关该段（免死节点循环三态：金身→护盾池→关）</li>
 *   <li>左键<b>按住拖动</b> = 移动节点位置（位移 &gt; 5px 才算拖动，避免误触开关）；松手自动落盘
 *       {@code config/terminalbane-chain-layout.txt}</li>
 *   <li>金色节点 = 安全底线（收尾/回填），始终启用不可关</li>
 *   <li>停用节点显示「⊘」灰色，链条在该处画虚线；底部实时预览「将跳过」清单</li>
 *   <li>悬停节点在顶部显示该段职责说明；ESC 返回上一层</li>
 * </ul>
 *
 * <p>布局是纯客户端偏好（{@link ChainLayout}）；开关状态走 {@link BaneConfig} 主配置并立即
 * {@code save()}——与「链路与档位」页完全同源，两边改哪个都生效。四行默认布局：
 * 攻击链（5+5，行末折返）→ 防御链（5+3，行末折返）。
 */
public final class ChainFlowScreen extends Screen {

    /** 节点尺寸（屏幕逻辑像素）。 */
    private static final int NODE_W = 64;
    private static final int NODE_H = 22;
    /** 行间距基线：row0 从 y=52 起，每行 36px。 */
    private static final int ROW0_Y = 52;
    private static final int ROW_GAP = 36;
    /** 拖动判定阈值（位移像素和）。 */
    private static final int DRAG_THRESHOLD = 5;

    /** 节点种类：0=布尔开关 / 1=三态（防御总档）/ 2=锁定（安全底线）。 */
    private static final int K_BOOL = 0;
    private static final int K_TRI = 1;
    private static final int K_LOCK = 2;

    /** 屏幕节点。 */
    private static final class ChainNode {
        final String id;
        final String label;
        final String desc;
        final int kind;
        final int row;
        int x;
        int y;

        ChainNode(String id, String label, String desc, int kind, int row) {
            this.id = id;
            this.label = label;
            this.desc = desc;
            this.kind = kind;
            this.row = row;
        }
    }

    private final Screen parent;
    private final List<ChainNode> nodes = new ArrayList<ChainNode>();
    /** 正在抓取的节点（按下即抓，位移超阈值进入拖动）。 */
    private ChainNode grabbed;
    private int grabDx;
    private int grabDy;
    private int dragDist;
    private boolean dragging;
    /** 悬停节点（render 时更新）。 */
    private ChainNode hoverNode;
    /** 操作反馈（绿色，几秒后消失）。 */
    private String status = "";
    private long statusUntilMs = 0L;

    private ChainFlowScreen(Screen parent) {
        super(Component.literal("§b§l链图 · 拖拽编排"));
        this.parent = parent;
    }

    /** 打开编排屏（parent 记录当前屏，ESC 返回）。 */
    public static void open(Screen parent) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            mc.setScreen(new ChainFlowScreen(parent == null ? mc.screen : parent));
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ChainFlowScreen.open", t);
        }
    }

    // ------------------------------------------------------------------ 构建

    @Override
    protected void init() {
        nodes.clear();
        // —— 攻击链（row0/row1，执行顺序 = 添加顺序）——
        nodes.add(new ChainNode("armorBreak", "①拆甲",
                "拆甲窗口：让目标 isInvulnerableTo/isDeadOrDying 读取层失效 6 秒；关=保留对手的免伤甲", K_BOOL, 0));
        nodes.add(new ChainNode("deathCard", "②死卡",
                "死卡伤害（tb_death_card 全 bypass）：无敌/护甲/抗性/冷却全无视；关=改用原版 genericKill", K_BOOL, 0));
        nodes.add(new ChainNode("atkPeelShell", "③剥壳",
                "剥保命壳：setInvulnerable(false)+清全部效果+吸收归 0；关=保留无敌帧/药水/吸收", K_BOOL, 0));
        nodes.add(new ChainNode("atkWallBreak", "④破壁",
                "破壁：清自定义无敌墙（CustomDefenseBreaker）+面板外血量表（PanelHealthBreaker）；关=自定义体系不破", K_BOOL, 0));
        nodes.add(new ChainNode("atkTrueDamage", "⑤真伤",
                "真伤轮：hurt 20000 + ForceHurt 手搓扣血 + 伤害类型轮换；关=直接落到写血/死亡段", K_BOOL, 0));
        nodes.add(new ChainNode("atkHealthWrite", "⑥写血",
                "兜底写血：setHealth(0)+字段直写+钉血三通道；⑪深层覆盖(deepHealthCoverage)会再加 Var/Cap/持久三路写——覆盖血藏非标准位的Boss。关=血保持原样", K_BOOL, 1));
        nodes.add(new ChainNode("atkForceDeath", "⑦强死",
                "强制死亡：die() + SpecialDie 绕子类覆写；关=目标只靠真伤/写血走原版死亡流程", K_BOOL, 1));
        nodes.add(new ChainNode("atkForceErase", "⑧移除",
                "强制移除/底层除名：KillService.erase+掏存储+拆代理支柱；⑫深层覆盖(deepRemovalCoverage)再加全reason回调+fastutil槽删。关=不摘存储（移除包仍发）", K_BOOL, 1));
        nodes.add(new ChainNode("atkSuppressRegister", "⑨压制",
                "压制登记：漏网目标每 100ms 阶梯升级补刀；关=不补刀（观察它自己怎么复活）", K_BOOL, 1));
        nodes.add(new ChainNode("atkLedgerOwe", "⑩欠账",
                "欠账补刀（HurtLedger）：没打成的刀每 tick 记账，前 3 次重放真伤+写 0 血，之后硬摘；关=不再欠账追杀（A/B 对照必关）", K_BOOL, 1));
        nodes.add(new ChainNode("killFinish", "收尾",
                "收尾（KillFinish）：验证消失/掉落处理/同 UUID 清扫/复活粉碎登记——安全底线，始终执行", K_LOCK, 1));
        // —— 防御链（row2/row3，执行顺序 = 添加顺序）——
        nodes.add(new ChainNode("immortal", "免死",
                "防御总档（三态）：金身=血量恒满+免死 → 护盾池=" + (int) BaneConfig.shieldPoints + " 点盾+免死 → 关=只关免死干预，写血闸/回填仍在（血仍被锁住）（点击循环）", K_TRI, 2));
        nodes.add(new ChainNode("restore", "回填",
                "RESTORE 回填：免死后把真实血量/饥饿/经验回写——安全底线，始终启用", K_LOCK, 2));
        nodes.add(new ChainNode("defBadEffectsClear", "清效",
                "清压制效果：每 tick 清中毒/凋零/饥饿/失明/黑暗/缓慢/虚弱/挖掘减速/反胃/漂浮十种；关=效果照常生效", K_BOOL, 2));
        nodes.add(new ChainNode("defHeartbeat", "心跳",
                "防御心跳：事件链停摆时 driveEmergency 顶上周期体检；关=只靠事件链本身", K_BOOL, 2));
        nodes.add(new ChainNode("swordRefill", "补剑",
                "补剑：剑没了 5 tick 内自动回背包（防误补判据+空槽优先）；关=剑被拿走就真没了", K_BOOL, 2));
        nodes.add(new ChainNode("respawnCrusherEnabled", "复活粉碎",
                "复活粉碎：对手原地复活 2 秒内自动补刀（每坟 3 次/每轮 4 个/5 分钟过期）；关=复活不再追杀", K_BOOL, 3));
        nodes.add(new ChainNode("wipeSentinelEnabled", "哨兵",
                "全清哨兵：实体总数跌破高水位 30% ⇒ 点名 killAll 反击；关=不再监测骤降", K_BOOL, 3));
        nodes.add(new ChainNode("objectPurgeEnabled", "执法",
                "BlockEntity 执法：2 秒扫玩家周围点名前缀的方块实体并移除；注意与桥端点是「任一为真即执法」（双源或），半径 / 上限对应配置键 objectPurgeRadiusChunks / objectPurgeMaxPerRound", K_BOOL, 3));
        layoutNodes();
    }

    /** 每行节点均分排布；ChainLayout 有记录则覆盖（并钳回屏内）。 */
    private void layoutNodes() {
        int[] rowCount = new int[4];
        int[] idx = new int[4];
        int[] startX = new int[4];
        int[] stepX = new int[4];
        for (ChainNode n : nodes) {
            rowCount[n.row]++;
        }
        int margin = 8;
        int gap = 6;
        for (int row = 0; row < 4; row++) {
            int nInRow = Math.max(1, rowCount[row]);
            int avail = Math.max(NODE_W, this.width - 2 * margin);
            // 步长：放得下用标准 NODE_W+gap，放不下压缩成均分（窄窗口节点可贴紧，用户可拖开）
            stepX[row] = Math.max(NODE_W + gap, avail / nInRow);
            int lineWidth = (nInRow - 1) * stepX[row] + NODE_W;
            startX[row] = margin + Math.max(0, (avail - lineWidth) / 2);
        }
        for (ChainNode n : nodes) {
            int defX = startX[n.row] + idx[n.row] * stepX[n.row];
            int defY = rowY(n.row);
            int[] p = ChainLayout.get(n.id, defX, defY);
            n.x = Math.max(0, Math.min(p[0], Math.max(0, this.width - NODE_W)));
            n.y = Math.max(12, Math.min(p[1], Math.max(12, this.height - NODE_H - 14)));
            idx[n.row]++;
        }
    }

    private static int rowY(int row) {
        return ROW0_Y + row * ROW_GAP;
    }

    // ------------------------------------------------------------------ 状态读写

    /** 节点当前是否启用（三态节点：非「关」即亮）。 */
    private boolean enabledOf(ChainNode n) {
        switch (n.id) {
            case "armorBreak":
                return BaneConfig.armorBreak;
            case "deathCard":
                return BaneConfig.deathCard;
            case "atkPeelShell":
                return BaneConfig.atkPeelShell;
            case "atkWallBreak":
                return BaneConfig.atkWallBreak;
            case "atkTrueDamage":
                return BaneConfig.atkTrueDamage;
            case "atkHealthWrite":
                return BaneConfig.atkHealthWrite;
            case "atkForceDeath":
                return BaneConfig.atkForceDeath;
            case "atkForceErase":
                return BaneConfig.atkForceErase;
            case "atkSuppressRegister":
                return BaneConfig.atkSuppressRegister;
            case "atkLedgerOwe":
                return BaneConfig.atkLedgerOwe;
            case "defBadEffectsClear":
                return BaneConfig.defBadEffectsClear;
            case "defHeartbeat":
                return BaneConfig.defHeartbeat;
            case "swordRefill":
                return BaneConfig.swordRefill;
            case "respawnCrusherEnabled":
                return BaneConfig.respawnCrusherEnabled;
            case "wipeSentinelEnabled":
                return BaneConfig.wipeSentinelEnabled;
            case "objectPurgeEnabled":
                return BaneConfig.objectPurgeEnabled;
            case "immortal":
                return BaneConfig.damageMode != 2;
            default:
                return true;
        }
    }

    private void setBool(String id, boolean v) {
        switch (id) {
            case "armorBreak":
                BaneConfig.armorBreak = v;
                break;
            case "deathCard":
                BaneConfig.deathCard = v;
                break;
            case "atkPeelShell":
                BaneConfig.atkPeelShell = v;
                break;
            case "atkWallBreak":
                BaneConfig.atkWallBreak = v;
                break;
            case "atkTrueDamage":
                BaneConfig.atkTrueDamage = v;
                break;
            case "atkHealthWrite":
                BaneConfig.atkHealthWrite = v;
                break;
            case "atkForceDeath":
                BaneConfig.atkForceDeath = v;
                break;
            case "atkForceErase":
                BaneConfig.atkForceErase = v;
                break;
            case "atkSuppressRegister":
                BaneConfig.atkSuppressRegister = v;
                break;
            case "atkLedgerOwe":
                BaneConfig.atkLedgerOwe = v;
                break;
            case "defBadEffectsClear":
                BaneConfig.defBadEffectsClear = v;
                break;
            case "defHeartbeat":
                BaneConfig.defHeartbeat = v;
                break;
            case "swordRefill":
                BaneConfig.swordRefill = v;
                break;
            case "respawnCrusherEnabled":
                BaneConfig.respawnCrusherEnabled = v;
                break;
            case "wipeSentinelEnabled":
                BaneConfig.wipeSentinelEnabled = v;
                break;
            case "objectPurgeEnabled":
                BaneConfig.objectPurgeEnabled = v;
                break;
            default:
                break;
        }
    }

    /** 节点显示文字（停用加 ⊘；三态显示当前档）。 */
    private String displayLabel(ChainNode n) {
        if (n.kind == K_TRI) {
            String tier = BaneConfig.damageMode == 0 ? "金身" : BaneConfig.damageMode == 1 ? "护盾池" : "关";
            return "免死·" + tier;
        }
        if (n.kind == K_LOCK) {
            return n.label;
        }
        return (enabledOf(n) ? "" : "⊘") + n.label;
    }

    /** 点击节点（非拖动）：切换开关 / 循环三态 / 锁定提示。 */
    private void clickNode(ChainNode n) {
        if (n.kind == K_LOCK) {
            setStatus("「" + n.label + "」是安全底线，始终启用", 0xFFE9C46A);
            return;
        }
        if (n.kind == K_TRI) {
            String[] names = {"金身", "护盾池", "关"};
            BaneConfig.damageMode = (BaneConfig.damageMode + 1) % 3;
            BaneConfig.save();
            setStatus("防御总档 → " + names[BaneConfig.damageMode], 0xFF86EFAC);
            return;
        }
        boolean v = !enabledOf(n);
        setBool(n.id, v);
        BaneConfig.save();
        setStatus(n.label + " → " + (v ? "启用" : "停用"), v ? 0xFF86EFAC : 0xFFFCA5A5);
    }

    private void setStatus(String msg, int colorUnused) {
        this.status = msg;
        this.statusUntilMs = System.currentTimeMillis() + 4000L;
    }

    // ------------------------------------------------------------------ 交互

    private ChainNode nodeAt(int mx, int my) {
        for (ChainNode n : nodes) {
            if (mx >= n.x && mx < n.x + NODE_W && my >= n.y && my < n.y + NODE_H) {
                return n;
            }
        }
        return null;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0) {
            ChainNode n = nodeAt((int) mx, (int) my);
            if (n != null) {
                grabbed = n;
                grabDx = (int) mx - n.x;
                grabDy = (int) my - n.y;
                dragDist = 0;
                dragging = false;
                return true;
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (button == 0 && grabbed != null) {
            dragDist += (int) (Math.abs(dx) + Math.abs(dy));
            if (dragDist > DRAG_THRESHOLD) {
                dragging = true;
            }
            if (dragging) {
                grabbed.x = Math.max(0, Math.min((int) mx - grabDx, Math.max(0, this.width - NODE_W)));
                grabbed.y = Math.max(12, Math.min((int) my - grabDy, Math.max(12, this.height - NODE_H - 14)));
            }
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (button == 0 && grabbed != null) {
            if (dragging) {
                ChainLayout.set(grabbed.id, grabbed.x, grabbed.y);
                ChainLayout.flush();
                setStatus("「" + grabbed.label + "」位置已保存", 0xFF86EFAC);
            } else {
                clickNode(grabbed);
            }
            grabbed = null;
            dragging = false;
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == 256) { // ESC：回上一层（K 界面）
            this.minecraft.setScreen(this.parent);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        try {
            this.minecraft.setScreen(this.parent);
        } catch (Throwable ignored) {
            super.onClose();
        }
    }

    // ------------------------------------------------------------------ 渲染

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        this.renderBackground(g);
        // 标题
        g.drawCenteredString(this.font, "§b§l攻击链 · 从左到右", this.width / 2, 14, 0xFF38BDF8);
        g.drawCenteredString(this.font, "§b§l防御链 · 从左到右", this.width / 2, rowY(2) - 16, 0xFF38BDF8);
        // 悬停说明 / 操作反馈（顶部一行）
        this.hoverNode = nodeAt(mx, my);
        long now = System.currentTimeMillis();
        if (this.status.length() > 0 && now < this.statusUntilMs) {
            g.drawCenteredString(this.font, this.status, this.width / 2, 30, 0xFFFFFFFF);
        } else if (this.hoverNode != null) {
            g.drawCenteredString(this.font, "§7" + this.hoverNode.desc, this.width / 2, 30, 0xFFB8C4D0);
        }
        // 连线（先画线再画节点，节点盖住线头）
        drawLinks(g);
        // 节点
        for (ChainNode n : nodes) {
            drawNode(g, n, mx, my);
        }
        // 底部预览：两链各自「将跳过」清单 + 提示行（三行，间距 12px）
        g.drawCenteredString(this.font, attackSkipLine(), this.width / 2, this.height - 42, 0xFFC9D5E3);
        g.drawCenteredString(this.font, defenseSkipLine(), this.width / 2, this.height - 30, 0xFFC9D5E3);
        g.drawCenteredString(this.font, "§8左键点击=开/关 ｜ 按住拖动=移动位置（自动保存） ｜ ESC 返回",
                this.width / 2, this.height - 18, 0xFF6B7280);
    }

    /** 链条连线：同行相邻画横线，行尾折返画 ⌐ 形；停用段虚线灰。 */
    private void drawLinks(GuiGraphics g) {
        for (int i = 0; i + 1 < nodes.size(); i++) {
            ChainNode a = nodes.get(i);
            ChainNode b = nodes.get(i + 1);
            boolean on = enabledOf(a) && enabledOf(b);
            int col = on ? 0xFF22C55E : 0xFF525A66;
            if (a.row == b.row) {
                int midY = a.y + NODE_H / 2;
                if (on) {
                    g.fill(a.x + NODE_W, midY - 1, Math.max(a.x + NODE_W + 1, b.x), midY + 1, col);
                } else {
                    dashedH(g, a.x + NODE_W, midY, Math.max(a.x + NODE_W + 1, b.x), col);
                }
            } else {
                // 行折返：a = 上一行最后节点，b = 下一行首节点
                int x1 = a.x + NODE_W / 2;
                int x2 = b.x + NODE_W / 2;
                int y0 = a.y + NODE_H;
                int y1 = b.y;
                int midY = (y0 + y1) / 2;
                if (on) {
                    g.fill(x1 - 1, y0, x1 + 1, midY, col);
                    g.fill(Math.min(x1, x2), midY - 1, Math.max(x1, x2) + 1, midY + 1, col);
                    g.fill(x2 - 1, midY, x2 + 1, y1, col);
                } else {
                    dashedV(g, x1, y0, midY, col);
                    dashedH(g, Math.min(x1, x2), midY, Math.max(x1, x2) + 1, col);
                    dashedV(g, x2, midY, y1, col);
                }
            }
        }
    }

    private void dashedH(GuiGraphics g, int x1, int y, int x2, int color) {
        for (int x = x1; x < x2; x += 6) {
            g.fill(x, y - 1, Math.min(x + 3, x2), y + 1, color);
        }
    }

    private void dashedV(GuiGraphics g, int x, int y1, int y2, int color) {
        for (int y = y1; y < y2; y += 6) {
            g.fill(x - 1, y, x + 1, Math.min(y + 3, y2), color);
        }
    }

    private void drawNode(GuiGraphics g, ChainNode n, int mx, int my) {
        boolean en = enabledOf(n);
        boolean hov = mx >= n.x && mx < n.x + NODE_W && my >= n.y && my < n.y + NODE_H;
        int border;
        int bg;
        int fg;
        if (n.kind == K_LOCK) {
            border = 0xFFFFC53D;
            bg = 0xE05A3E0A;
            fg = 0xFFFFE9A8;
        } else if (en) {
            border = hov ? 0xFF7CF3A8 : 0xFF22C55E;
            bg = 0xE014532A;
            fg = 0xFFD1FAE5;
        } else {
            border = hov ? 0xFFCBD5E1 : 0xFF5A6472;
            bg = 0xE0262A30;
            fg = 0xFF9CA3AF;
        }
        g.fill(n.x - 1, n.y - 1, n.x + NODE_W + 1, n.y + NODE_H + 1, border);
        g.fill(n.x, n.y, n.x + NODE_W, n.y + NODE_H, bg);
        String label = displayLabel(n);
        int ty = n.y + (NODE_H - 8) / 2;
        g.drawCenteredString(this.font, label, n.x + NODE_W / 2, ty, fg);
    }

    /** 攻击链「将跳过」清单（预览行）。 */
    private String attackSkipLine() {
        StringBuilder sb = new StringBuilder(96);
        int atkCount = 0;
        int atkSkip = 0;
        for (ChainNode n : nodes) {
            if (n.row > 1) {
                continue;
            }
            atkCount++;
            if (n.kind != K_LOCK && !enabledOf(n)) {
                if (atkSkip > 0) {
                    sb.append('、');
                }
                sb.append(n.label.replace("⊘", ""));
                atkSkip++;
            }
        }
        if (atkSkip == 0) {
            return "§a攻击链：全部 " + atkCount + " 段启用";
        }
        return "§e攻击链将跳过：§f" + sb + "§7（其余段照常执行）";
    }

    /** 防御链「已停用」清单（预览行）。 */
    private String defenseSkipLine() {
        StringBuilder sb = new StringBuilder(96);
        int defCount = 0;
        int defSkip = 0;
        for (ChainNode n : nodes) {
            if (n.row < 2) {
                continue;
            }
            defCount++;
            if (n.kind != K_LOCK && !enabledOf(n)) {
                if (defSkip > 0) {
                    sb.append('、');
                }
                sb.append(n.label.replace("⊘", ""));
                defSkip++;
            }
        }
        if (defSkip == 0) {
            return "§a防御链：全部 " + defCount + " 线启用";
        }
        return "§e防御链已停用：§f" + sb;
    }

    @Override
    public boolean isPauseScreen() {
        return false; // 编排时游戏照常跑（与 K 界面一致）
    }
}
