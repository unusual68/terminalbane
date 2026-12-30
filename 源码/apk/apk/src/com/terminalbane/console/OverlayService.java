package com.terminalbane.console;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 悬浮球 + 面板（两个独立窗口）。
 *
 * <p>1.3.7 的一次性收口：分段档位 / 危险动作用红底+二次确认 / 开关显示 ON-OFF /
 * tab 分「快速·剑界面·台账」/ 状态行合并 fps·实体 / fps 迷你折线 /
 * 面板位置记忆 / 30s 无操作自动收起 / 球展开时让位 / 长按开 App、双击切视图。
 */
public class OverlayService extends Service {

    private static final int TYPE_OVERLAY = 2038;
    private static final int TYPE_PHONE = 2002;
    private static final int TAB_QUICK = 0;
    private static final int TAB_SWORD = 1;
    /** 【修1201】攻防调节页：走 /tb/tune 受控通道（仅本 APK 可写）。 */
    private static final int TAB_TUNE = 2;
    /** 【修1212】态势页：威胁名单 / 雷达 / 战报 / 注入自检 / 事件流 / 取证。 */
    private static final int TAB_SITUATION = 3;
    private static final int TAB_LEDGER = 4;
    /** 【修1221】对抗态势页：栈净化/撤防/包审计/实体表异常。 */
    private static final int TAB_WARFARE = 5;

    private WindowManager wm;
    private final Handler handler = new Handler();

    private View ballView;
    private WindowManager.LayoutParams ballParams;
    private int ballHomeX;
    private int ballHomeY;
    private boolean ballMoved;

    private View panelRoot;
    /** 【修828】Service 收不到 onConfigurationChanged，必须注册 ComponentCallbacks。 */
    private final android.content.ComponentCallbacks2 configCallbacks =
            new android.content.ComponentCallbacks2() {
                @Override
                public void onConfigurationChanged(android.content.res.Configuration newConfig) {
                    relayoutForOrientation();
                }

                @Override
                public void onLowMemory() {
                    /* 允许：不关心低内存 */
                }

                @Override
                public void onTrimMemory(int level) {
                    /* 允许：不关心 */
                }
            };
    private WindowManager.LayoutParams panelParams;
    private LinearLayout contentBox;
    private LinearLayout tabRow;
    /** 【修980】顶部固定条：状态行 + 止损 + 诊断三排，不随内容滚动（出事时要永远点得到）。 */
    private LinearLayout fixedBar;
    private TextView statusLine;
    private Spark spark;
    private final List<Float> fpsHistory = new ArrayList<Float>();
    private boolean panelShown;

    private boolean ticking;
    private int rounds;
    private long lastAlertMs;
    private long lastTouchMs;
    // 【修1025-APK】P2-9/K7：快捷页增量刷新 + 单飞（避免每 2s 全量重建/线程池堆积）
    private boolean quickBuilt;
    private volatile boolean quickRefreshing;
    /** 【修1213】快速页 4 格遥测（FPS/TPS/实体/玩家）与最近一次 metrics。 */
    private final TextView[] quickTiles = new TextView[4];
    private Api.Metrics lastMetrics;
    private TextView fixedSummary;
    // 【修1025-APK】K7：搜索框临时把面板窗口切成可聚焦（默认 FLAG_NOT_FOCUSABLE 拿不到 IME）
    private boolean panelImeFocus;
    private long lastClickMs;
    /** 【修1223】球连击计数：三击触发一键诊断。 */
    private int ballTapCount;
    private long ballTapWindowMs;
    private long lastCoordToastMs;
    private long downMs;
    private boolean longFired;

    private int tab = TAB_QUICK;
    private int uiPage;
    private boolean uiInitialized;
    private LinearLayout banner;
    private LinearLayout uiBarBox;
    private LinearLayout uiListBox;
    private List<Api.Page> uiPages = new ArrayList<Api.Page>();
    private final Map<String, String> schemaValues = new HashMap<String, String>();
    /**
     * 【修1030-APK】K2：mod 修1029 起 schema 每项带 toggleAllowed（桥实际是否可写）。
     * 已知 false 的键不再发 toggle（面板上点了只会被 403；旧 mod 无该字段 ⇒ 不动）。
     */
    private final java.util.Map<String, Boolean> schemaAllowed =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();
    private boolean ledgerOpen;
    private String ledgerRaw;
    private String armedDanger;
    private long armedAt;
    /** 【修1210】调节项清单（来自 mod /tb/tune/schema）；空 ⇒ 回退 {@link #TUNE_ITEMS}。 */
    private final List<TuneItem> tuneItems = new ArrayList<TuneItem>();
    /** 折叠中的组（搜索时忽略折叠，避免"搜到了却被藏住"）。 */
    /**
     * 【修1286】**默认收起**：改成"已展开"集合 —— 空集合 = 全部分组折叠（只留 ▶ 组行），
     * 用户点开的组才进这里。原来记的是"已折叠"，默认空 = 全部展开，199 项一次铺满，
     * 面板长到看不见下面的东西（用户要求：像面板默认那样收起来）。
     */
    private final java.util.Set<String> tuneExpanded = new java.util.HashSet<String>();
    private LinearLayout tuneListBox;
    private String tuneQuery = "";
    private long tuneSchemaAt;
    /** 【修1211】攻击模式预设（打击模式 M / 攻击形态 F），来自 schema。 */
    private final List<PresetItem> tunePresets = new ArrayList<PresetItem>();
    /** 当前打击模式（LeftClickMode 名）与最近应用的形态预设名，用于按钮高亮。 */
    private String tuneMode = "";
    private String tunePresetName = "";

    // ===== 【修1212】态势页缓存 =====
    private Api.Combat sitCombat;
    private Api.Metrics sitMetrics;
    private final List<Api.RadarItem> sitRadar = new ArrayList<Api.RadarItem>();
    private final List<Api.Suspect> sitSuspects = new ArrayList<Api.Suspect>();
    private final List<Api.Mixin> sitMixins = new ArrayList<Api.Mixin>();
    private final List<String> sitEvents = new ArrayList<String>();
    private long sitEventSeq;
    private RadarView sitRadarView;
    private TextView[] sitTiles;
    private TextView[] sitTiles2;
    private LinearLayout sitThreatBox;
    private LinearLayout sitMixinBox;
    private LinearLayout sitEventBox;
    /** 【修1212】态势页在飞标志：桥慢时防止 3 秒 ticker 叠任务把线程池占满。 */
    private boolean sitBusy;
    /** 【修1213】态势页有未读事件（不在该页时收到新事件 ⇒ tab 上点一个红点）。 */
    private boolean sitUnread;

    // ===== 【修1212】二档：方案槽 / 收藏 / 撤销 =====
    private final java.util.Set<String> tuneFav = new java.util.LinkedHashSet<String>();
    private String lastUndoKey;
    private String lastUndoValue;
    private boolean undoing;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!ticking) {
                return;
            }
            refreshBallColor();
            if (panelShown) {
                if (System.currentTimeMillis() - lastTouchMs > 30000L) {
                    Trace.log("overlay", "30s 无操作 ⇒ 自动收起");
                    hidePanel();
                } else if (tab == TAB_QUICK) {
                    refreshQuick();
                } else if (tab == TAB_WARFARE) {
                    refreshWarfare();
                } else if (tab == TAB_SITUATION) {
                    // 【修1212】态势页每轮只刷数值/雷达/事件（不重建整页，避免滚动位置被重置）
                    refreshSituationLive();
                }
            }
            rounds++;
            if (rounds % 4 == 0) {
                checkAlerts();
            }
            // 【修1076 桥失败退避】旧版固定周期硬打：游戏没开/桥挂掉时每 overlayPoll 秒
            //   发一轮注定失败的请求，白耗电也刷桥日志。现在 ping 连续失败按 ×2/×4/×8 退避
            //   （封顶 8 倍基础周期），ping 恢复立即回基础周期。面板开着（用户在操作）不退避。
            long base = Math.max(1, Store.getInt("overlayPoll", 3)) * 1000L;
            long delay = base;
            if (bridgeFailStreak > 0 && !panelShown) {
                long backoff = 1L << Math.min(bridgeFailStreak, 3);
                delay = Math.min(base * backoff, base * 8L);
            }
            handler.postDelayed(this, delay);
        }
    };

    /** 【修1076】桥连续失败轮数（refreshBallColor 的 ping 结果回填）。 */
    private volatile int bridgeFailStreak = 0;

    @Override
    public void onCreate() {
        super.onCreate();
        // 【修1025-APK】K4：打真实版本（旧版硬编码 v1.3.7，日志无法自证装机版本）。
        Trace.log("overlay", "onCreate v" + apkVersion() + "(" + apkVersionCode()
                + ") sdk=" + Build.VERSION.SDK_INT);
        try {
            NotifCompat.ensureChannel(this);
            try {
                startForeground(NotifCompat.ID, NotifCompat.build(this, "TerminalBane", "悬浮球运行中"));
            } catch (Throwable t) {
                Trace.error("overlay.startForeground", t);
            }
            wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            addBall();
            ticking = true;
            handler.postDelayed(ticker, 700);
            try {
            registerComponentCallbacks(configCallbacks);   // 【修828】横竖屏切换重排
        } catch (Throwable ignored) {
            /* 允许：注册失败只失去自动重排 */
        }
        Trace.log("overlay", "onCreate 完成");
        } catch (Throwable t) {
            Trace.error("overlay.onCreate", t);
            Ui.toast(this, "悬浮球启动失败：" + t);
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(NotifCompat.ID, NotifCompat.build(this, "TerminalBane", "悬浮球运行中"));
        } catch (Throwable ignored) {
            /* 允许：低版本无前台服务概念 */
        }
        return START_STICKY;
    }

    // ------------------------------------------------------------------ 球

    private int type() {
        return (Build.VERSION.SDK_INT >= 26) ? TYPE_OVERLAY : TYPE_PHONE;
    }

    /**
     * 【修1213】悬浮球背景：外圈半透明光晕 + 内层双色渐变 + 白色细描边。
     *
     * <p>比原来"实心块 + 3dp 粗红边"更干净：桥断时整圈转红，桥通时转青，状态一眼可辨。
     */
    private android.graphics.drawable.Drawable ballBg(boolean ok) {
        int accent = ok ? Skin.CYAN : Skin.BAD;
        GradientDrawable glow = new GradientDrawable();
        glow.setShape(GradientDrawable.OVAL);
        glow.setColor((accent & 0x00FFFFFF) | 0x40000000);
        GradientDrawable core = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{accent, Skin.VIOLET});
        core.setShape(GradientDrawable.OVAL);
        core.setStroke(Math.max(1, Skin.dp(this, 1)), 0x66FFFFFF);
        android.graphics.drawable.LayerDrawable ld =
                new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[]{glow, core});
        int in = Skin.dp(this, 3);
        ld.setLayerInset(1, in, in, in, in);
        return ld;
    }

    private void addBall() {
        TextView t = new TextView(this);
        t.setText("TB");
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(15);
        t.setGravity(Gravity.CENTER);
        t.setShadowLayer(6f, 0f, 1f, 0x99000000);
        t.setBackground(ballBg(true));
        ballView = t;

        // 【修796】球尺寸可缩放（双指捏合），并存盘
        // 【修828】球尺寸按屏幕**短边**比例存（横竖屏视觉大小一致）；老值（绝对值）仍兼容
        int ballSize = ballSizePx();
        ballParams = new WindowManager.LayoutParams(
                ballSize, ballSize, type(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.graphics.PixelFormat.TRANSLUCENT);
        ballParams.gravity = Gravity.TOP | Gravity.START;
        ballParams.x = Store.getInt("overlayX", Skin.dp(this, 10));
        ballParams.y = Store.getInt("overlayY", Skin.dp(this, 150));
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            ballParams.x = Math.max(0, Math.min(ballParams.x, dm.widthPixels - Skin.dp(this, 60)));
            ballParams.y = Math.max(Skin.dp(this, 40),
                    Math.min(ballParams.y, dm.heightPixels - Skin.dp(this, 100)));
        } catch (Throwable t2) {
            Trace.error("overlay.ballPos", t2);
        }
        ballHomeX = ballParams.x;
        ballHomeY = ballParams.y;
        t.setOnTouchListener(new BallTouch());
        try {
            wm.addView(ballView, ballParams);
            Trace.log("overlay", "球已添加 " + ballParams.x + "," + ballParams.y);
        } catch (Throwable ex) {
            Trace.error("overlay.addBall", ex);
            Ui.toast(this, "悬浮球加不上（检查「显示在其他应用上层」）：" + ex);
        }
    }

    private void refreshBallColor() {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final boolean ok = BridgeClient.ping();
                // 【修1076】失败轮数回填给 ticker 做退避；成功即清零（下次轮询回基础周期）。
                if (ok) {
                    bridgeFailStreak = 0;
                } else {
                    bridgeFailStreak++;
                }
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            ballView.setBackground(ballBg(ok));
                            // 【修1212】球上顺带显示当前打击模式
                            if (ballView instanceof TextView) {
                                TextView bt = (TextView) ballView;
                                String m = ballModeText();
                                bt.setText(m);
                                bt.setTextSize(m.length() > 2 ? 11 : 15);
                            }
                        } catch (Throwable ignored) {
                            /* 允许：改色失败不影响功能 */
                        }
                    }
                });
            }
        });
    }

    private void parkBall() {
        if (ballMoved) {
            return;
        }
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            ballParams.x = dm.widthPixels - Skin.dp(this, 68);
            ballParams.y = dm.heightPixels - Skin.dp(this, 96);
            wm.updateViewLayout(ballView, ballParams);
            ballMoved = true;
            Trace.log("overlay", "球让位 " + ballParams.x + "," + ballParams.y);
        } catch (Throwable t) {
            Trace.error("overlay.parkBall", t);
        }
    }

    private void unparkBall() {
        if (!ballMoved) {
            return;
        }
        try {
            ballParams.x = ballHomeX;
            ballParams.y = ballHomeY;
            wm.updateViewLayout(ballView, ballParams);
            ballMoved = false;
        } catch (Throwable t) {
            Trace.error("overlay.unparkBall", t);
        }
    }

    // ------------------------------------------------------------------ 面板

    /** 【修828】球直径：优先按短边千分比（横竖屏一致），回退到旧的绝对值。 */
    private int ballSizePx() {
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int shortSide = Math.min(dm.widthPixels, dm.heightPixels);
            int permille = Store.getInt("ballSizePermille", 0);
            int px = permille > 0 ? shortSide * permille / 1000 : Store.getInt("ballSize", Skin.dp(this, 56));
            return Math.max(Skin.dp(this, 40), Math.min(Skin.dp(this, 120), px));
        } catch (Throwable t) {
            return Skin.dp(this, 56);
        }
    }

    /**
     * 【修828】横竖屏切换后重排：球与面板都按新屏幕重算尺寸并钳回屏内。
     *
     * <p>以前切屏什么都不做：面板还是旧宽高（横屏 0.86 / 竖屏 0.56 不会互换），球可能落到屏外。
     */
    private void relayoutForOrientation() {
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            boolean land = dm.widthPixels > dm.heightPixels;
            Trace.log("overlay", "屏幕方向变化 → " + (land ? "横屏" : "竖屏")
                    + " " + dm.widthPixels + "x" + dm.heightPixels + "，重算尺寸");
            if (ballView != null && ballParams != null) {
                int sz = ballSizePx();
                ballParams.width = sz;
                ballParams.height = sz;
                ballParams.x = Math.max(0, Math.min(ballParams.x, dm.widthPixels - sz));
                ballParams.y = Math.max(0, Math.min(ballParams.y, dm.heightPixels - sz));
                try {
                    wm.updateViewLayout(ballView, ballParams);
                } catch (Throwable ignored) {
                    /* 允许：窗口重建瞬间忽略 */
                }
            }
            if (panelShown && panelRoot != null && panelParams != null) {
                int pw = panelWidthPx();
                int ph = panelHeightPx();
                panelParams.width = pw;
                panelParams.height = ph;
                panelParams.x = Math.max(0, Math.min(panelParams.x, dm.widthPixels - pw));
                panelParams.y = Math.max(0, Math.min(panelParams.y, dm.heightPixels - ph));
                try {
                    wm.updateViewLayout(panelRoot, panelParams);
                } catch (Throwable ignored) {
                    /* 允许：同上 */
                }
                Trace.log("overlay", "面板重排 " + pw + "x" + ph + "@" + panelParams.x + "," + panelParams.y);
            }
        } catch (Throwable t) {
            Trace.error("overlay.relayout", t);
        }
    }

    private boolean landscape() {
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            return dm.widthPixels > dm.heightPixels;
        } catch (Throwable t) {
            return false;
        }
    }

    // ================= 【修991】固定条折叠 / 版本 / 配色 =================

    /**
     * 固定条是否收起：**默认收起**（竖屏也一样），用户手动改过就按用户的。
     * <p>【修1286】原来是"横屏收起 / 竖屏展开"，竖屏时状态行 + 两排按钮把内容区压掉一大截；
     * 截图确认的默认形态是只留一行「▸ 固定条（停攻 / 血条 / 现场）」，点一下再展开。
     */
    private boolean fixedCollapsed() {
        try {
            String v = Store.get("fixedBarCollapsed", "");
            if (v == null || v.length() == 0) {
                return true;
            }
            return "1".equals(v);
        } catch (Throwable t) {
            return true;
        }
    }

    private void setFixedCollapsed(boolean collapsed) {
        try {
            Store.put("fixedBarCollapsed", collapsed ? "1" : "0");
        } catch (Throwable ignored) {
            /* 允许：存不下来下次按横竖屏默认 */
        }
    }

    /** 真·APK 版本名（固定条里别再手写 1.8.7）。 */
    private String apkVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 【修1025-APK】K4：真实 versionCode（读不到返回 -1，不伪造）。 */
    private int apkVersionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 往 Spannable 里追加一段带颜色的文字（原生 TextView 不认 § 色码）。 */
    private static void appendColored(android.text.SpannableStringBuilder sb, String s, int color) {
        if (sb == null || s == null) {
            return;
        }
        int start = sb.length();
        sb.append(s);
        sb.setSpan(new android.text.style.ForegroundColorSpan(color), start, sb.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /**
     * 面板宽度。
     *
     * <p>【修775】横屏按屏宽比例给（0.42），竖屏仍按 240/300/340 三档 ——
     * 横屏 2460px 宽时 300dp(825px) 只占 1/3，内容挤成一列看不全。
     */
    private int panelWidthPx() {
        int px;
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            // 【修796】用户拖拽过的宽度优先（千分比，横竖屏都合理）
            int permille = Store.getInt("panelWPermille", 0);
            if (permille > 0) {
                return Math.max(Skin.dp(this, 260),
                        Math.min(dm.widthPixels - Skin.dp(this, 12), dm.widthPixels * permille / 1000));
            }
            if (dm.widthPixels > dm.heightPixels) {
                px = Math.max(Skin.dp(this, 340), (int) (dm.widthPixels * 0.42f));
                px = Math.min(px, dm.widthPixels - Skin.dp(this, 24));
            } else {
                int s = Store.getInt("overlaySize", 1);
                int dpv = s == 0 ? 240 : (s == 2 ? 340 : 300);
                px = Math.min(Skin.dp(this, dpv), dm.widthPixels - Skin.dp(this, 16));
            }
        } catch (Throwable t) {
            px = Skin.dp(this, 300);
        }
        return px;
    }

    /**
     * 面板高度。
     *
     * <p>【修775】原来固定 0.56 屏高：横屏 1080 高只有 605px，扣掉标题/状态/折线/tab/底栏
     * 之后内容区几乎为 0 —— 这就是"横屏界面不全"。横屏给到 0.86 屏高，竖屏保持 0.56。
     */
    private int panelHeightPx() {
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int hp = Store.getInt("panelHPermille", 0);
            if (hp > 0) {
                return Math.max(Skin.dp(this, 300),
                        Math.min(dm.heightPixels - Skin.dp(this, 12), dm.heightPixels * hp / 1000));
            }
            boolean land = dm.widthPixels > dm.heightPixels;
            float ratio = land ? 0.86f : 0.56f;
            int h = (int) (dm.heightPixels * ratio);
            return Math.min(h, dm.heightPixels - Skin.dp(this, 16));
        } catch (Throwable t) {
            return Skin.dp(this, 380);
        }
    }

    private void showPanel() {
        if (panelShown) {
            return;
        }
        // 【修1025-APK】P2-9：新面板从"未构建"开始；IME 焦点复位。
        quickBuilt = false;
        panelImeFocus = false;
        try {
            panelRoot = buildPanel();
            int pw = panelWidthPx();
            int ph = panelHeightPx();
            panelParams = new WindowManager.LayoutParams(
                    pw, ph, type(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    android.graphics.PixelFormat.TRANSLUCENT);
            panelParams.gravity = Gravity.TOP | Gravity.START;
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int x = Store.getInt("panelX", -1);
            int y = Store.getInt("panelY", -1);
            if (x < 0 || y < 0 || x + pw > dm.widthPixels || y + ph > dm.heightPixels) {
                x = ballParams.x + Skin.dp(this, 60);
                if (x + pw > dm.widthPixels) {
                    x = ballParams.x - pw - Skin.dp(this, 6);
                }
                if (x < 0) {
                    x = Math.max(0, (dm.widthPixels - pw) / 2);
                }
                y = Math.min(ballParams.y, Math.max(0, dm.heightPixels - ph - Skin.dp(this, 8)));
            }
            panelParams.x = x;
            panelParams.y = y;
            wm.addView(panelRoot, panelParams);
            panelShown = true;
            lastTouchMs = System.currentTimeMillis();
            // 【修1213】入场动画：0.965 → 1 + 淡入，避免"啪"地整块出现
            panelRoot.setAlpha(0f);
            panelRoot.setScaleX(0.965f);
            panelRoot.setScaleY(0.965f);
            panelRoot.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(150)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .start();
            // 兜底：万一 animator 被窗口 attach 时序吞掉，400ms 后强制回到不透明
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (panelRoot != null) {
                        panelRoot.setAlpha(1f);
                        panelRoot.setScaleX(1f);
                        panelRoot.setScaleY(1f);
                    }
                }
            }, 400L);
            parkBall();
            Trace.log("overlay", "面板已添加 " + pw + "x" + ph + " @" + x + "," + y
                    + (landscape() ? "（横屏）" : "（竖屏）"));
            if (tab == TAB_QUICK) {
                renderQuick(new BridgeClient.State(), null);
                refreshQuick();
            } else if (tab == TAB_SWORD) {
                loadUiPages();
            } else if (tab == TAB_TUNE) {
                renderTune();
            } else if (tab == TAB_SITUATION) {
                renderSituation();
            } else if (tab == TAB_WARFARE) {
                renderWarfare();
            } else {
                loadLedger();
            }
            panelRoot.post(new Runnable() {
                @Override
                public void run() {
                    Trace.log("overlay", "面板测量 panel=" + panelRoot.getWidth() + "x"
                            + panelRoot.getHeight() + " contentBox=" + contentBox.getHeight()
                            + " 子=" + contentBox.getChildCount());
                }
            });
        } catch (Throwable t) {
            Trace.error("overlay.showPanel", t);
            Ui.toast(this, "面板打不开：" + t);
        }
    }

    private void hidePanel() {
        try {
            if (panelRoot != null) {
                wm.removeView(panelRoot);
            }
        } catch (Throwable ignored) {
            /* 允许：已被系统移除 */
        }
        panelRoot = null;
        panelShown = false;
        contentBox = null;
        statusLine = null;
        tabRow = null;
        spark = null;
        fixedSummary = null;
        quickBuilt = false;
        panelImeFocus = false;
        unparkBall();
        Trace.log("overlay", "面板已移除");
    }

    private View buildPanel() {
        // 【修1025-APK】K7：PanelRoot 在 dispatchTouchEvent 打点——子控件（按钮/chip）消费掉的
        //   点击也会刷新 lastTouchMs，修掉"正常操作 30s 后被自动收起"的误触发。
        LinearLayout root = new PanelRoot();
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF1D2635, 0xFF0B0E14, 0xFF121019});
        g.setCornerRadius(Skin.dp(this, 16));
        g.setStroke(Skin.dp(this, 1), Skin.blend(Skin.CYAN, Skin.LINE, 20));
        root.setBackground(g);
        root.setPadding(Skin.dp(this, 10), Skin.dp(this, 8), Skin.dp(this, 10), Skin.dp(this, 8));

        // 【修1213】标题行：渐变品牌卡（logo + 标题 + 副题）+ 右侧 App / 关闭
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable hg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Skin.blend(Skin.CYAN, 0xFF1B2430, 24), 0xFF12161E});
        hg.setCornerRadius(Skin.dp(this, 16));
        hg.setStroke(Skin.dp(this, 1), Skin.blend(Skin.CYAN, Skin.LINE, 42));
        head.setBackground(hg);
        head.setPadding(Skin.dp(this, 9), Skin.dp(this, 7), Skin.dp(this, 8), Skin.dp(this, 7));

        head.addView(Skin.tile(this, "TB", Skin.CYAN, 34, 11));

        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        TextView title = Skin.text(this, "TerminalBane", Skin.TXT, 15);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setLetterSpacing(0.04f);
        title.setPadding(0, 0, 0, 0);
        brand.addView(title);
        TextView bsub = Skin.text(this, "攻击链 · 防御链 · 战术台",
                Skin.blend(Skin.CYAN, Skin.DIM, 42), 10);
        bsub.setPadding(0, 0, 0, 0);
        brand.addView(bsub);
        LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        brandLp.leftMargin = Skin.dp(this, 9);
        head.addView(brand, brandLp);

        TextView appBtn = Skin.pill(this, "App", false, Skin.CYAN, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openApp();
            }
        });
        appBtn.setTextSize(11);
        head.addView(appBtn);
        TextView xBtn = Skin.pill(this, "✕", false, Skin.DIM, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hidePanel();
            }
        });
        xBtn.setTextSize(12);
        LinearLayout.LayoutParams xp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Skin.dp(this, 30));
        xp.leftMargin = Skin.dp(this, 5);
        xBtn.setGravity(Gravity.CENTER);
        xBtn.setPadding(Skin.dp(this, 10), 0, Skin.dp(this, 10), 0);
        head.addView(xBtn, xp);
        head.setOnTouchListener(new PanelDrag());
        LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        headLp.bottomMargin = Skin.dp(this, 2);
        root.addView(head, headLp);

        // 【修782】disarm 横幅：命令"执行了却没效果"最常见的原因，必须一眼看到并能一键恢复
        banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = Skin.round(this, 0x33F87171, 10);
        bg.setStroke(Skin.dp(this, 1), Skin.BAD);
        banner.setBackground(bg);
        banner.setPadding(Skin.dp(this, 8), Skin.dp(this, 6), Skin.dp(this, 8), Skin.dp(this, 6));
        banner.addView(Skin.text(this, "⚠ agent 已 disarm：命令只记账不动手", Skin.BAD, 11),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        banner.addView(Skin.btn(this, "rearm", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Threads.run(new Runnable() {
                    @Override
                    public void run() {
                        final String r = AgentHub.sendCmd("rearm");
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                Ui.toast(OverlayService.this, "rearm： " + r);
                                refreshQuick();
                            }
                        });
                    }
                });
            }
        }));
        banner.setVisibility(View.GONE);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Skin.dp(this, 6);
        root.addView(banner, blp);

        // 状态行（桥 + fps + 实体）
        statusLine = Skin.text(this, "读取中…", Skin.DIM, 12);
        statusLine.setSingleLine(true);
        statusLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusLine.setPadding(Skin.dp(this, 9), Skin.dp(this, 6), Skin.dp(this, 9), Skin.dp(this, 6));
        statusLine.setBackground(Skin.round(this, 0xFF10141B, 10));
        // 【修991】横屏把这条重复的状态行藏掉（固定条里已有同信息），把高度还给滚动区
        statusLine.setVisibility(landscape() ? View.GONE : View.VISIBLE);
        root.addView(statusLine, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // fps 迷你折线
        spark = new Spark(this, Skin.CYAN, 30);
        spark.setBackground(Skin.round(this, 0xFF0F131A, 10));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Skin.dp(this, landscape() ? 26 : 40));
        sp.topMargin = Skin.dp(this, 4);
        sp.bottomMargin = Skin.dp(this, 2);
        root.addView(spark, sp);

        // tab 行
        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(0, Skin.dp(this, 6), 0, Skin.dp(this, 2));
        buildTabs();
        root.addView(tabRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        fixedBar = new LinearLayout(this);
        fixedBar.setOrientation(LinearLayout.VERTICAL);
        fixedBar.setPadding(0, Skin.dp(this, 2), 0, Skin.dp(this, 2));
        root.addView(fixedBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        contentBox = new LinearLayout(this);
        contentBox.setOrientation(LinearLayout.VERTICAL);
        contentBox.setPadding(0, Skin.dp(this, 2), 0, Skin.dp(this, 8));
        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(true);
        sc.setScrollbarFadingEnabled(true);
        sc.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sc.setFillViewport(true);
        sc.addView(contentBox, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(sc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // 【修769】底部固定快捷栏：任何 tab 下都在（清包 / 秒杀 / 回血 / panic）
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER_VERTICAL);
        dock.setPadding(Skin.dp(this, 6), Skin.dp(this, 6), Skin.dp(this, 6), Skin.dp(this, 6));
        // 【修1213】玻璃槽：底槽 + 细描边，让四个键像"一体式控制条"而不是散落按钮
        GradientDrawable dockBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF141A24, 0xFF0E1218});
        dockBg.setCornerRadius(Skin.dp(this, 16));
        dockBg.setStroke(Skin.dp(this, 1), Skin.blend(Skin.CYAN, Skin.LINE, 22));
        dock.setBackground(dockBg);
        dock.addView(Skin.btn(this, "清包", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("clear");
            }
        }), weight(0, 4, true));
        dock.addView(Skin.danger(this, "秒杀", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDanger("kill", "秒杀");
            }
        }), weight(1, 4, true));
        dock.addView(Skin.btn(this, "回血", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("heal");
            }
        }), weight(2, 4, true));
        // 【修838】panic 是"急刹+熄火"（会连护体一起关），必须二次确认
        dock.addView(Skin.danger(this, armed("panic", "panic"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmPanic();
            }
        }), weight(3, 4, false));

        LinearLayout.LayoutParams dockLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dockLp.topMargin = Skin.dp(this, 6);
        root.addView(dock, dockLp);

        // 【修1232】内容区触摸只用于保活（刷新 lastTouchMs，避免 30s 自动收起）；
        //   不再"左右滑动切 tab"——误触太频繁，切页统一走顶部页签点击。
        sc.setOnTouchListener(new TouchKeepAlive());
        // 【修796】外面包一层 FrameLayout：右下角放缩放手柄（按住拖动 = 改面板宽高）
        FrameLayout shell = new FrameLayout(this);
        shell.addView(root, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        shell.addView(ResizeGrip.create(this, gripHost()), ResizeGrip.layoutParams(this));
        return shell;
    }

    /** 【修805】手柄已抽到 {@link ResizeGrip}；这里只提供宿主能力。 */
    private ResizeGrip.GripHost gripHost() {
        return new ResizeGrip.GripHost() {
            @Override
            public WindowManager wm() {
                return OverlayService.this.wm;
            }

            @Override
            public WindowManager.LayoutParams params() {
                return panelParams;
            }

            @Override
            public View panelRoot() {
                return panelRoot;
            }

            @Override
            public void onResized(int wPx, int hPx) {
                try {
                    DisplayMetrics dm = getResources().getDisplayMetrics();
                    Store.putInt("panelWPermille", wPx * 1000 / Math.max(1, dm.widthPixels));
                    Store.putInt("panelHPermille", hPx * 1000 / Math.max(1, dm.heightPixels));
                    Trace.log("overlay", "面板缩放到 " + wPx + "x" + hPx + "（已存）");
                } catch (Throwable ignored) {
                    /* 允许：存盘失败不影响手势 */
                }
            }
        };
    }

    /**
     * 【修1211】tab 栏美化：图标+文字、选中态渐变底 + 发光 + 底部指示条，四等分。
     * 未选中只留灰字，避免四个都带框显得噪。
     */
    private void buildTabs() {
        if (tabRow == null) {
            return;
        }
        tabRow.removeAllViews();
        String[] labels = {"快速", "剑界面", "调节", "态势", "台账", "对抗"};
        String[] icons = {"⚡", "⚔", "⚙", "◎", "☰", "🛡"};
        int[] accents = {Skin.CYAN, Skin.CYAN, Skin.VIOLET, Skin.GOOD, Skin.DIM, Skin.BAD};
        for (int i = 0; i < labels.length; i++) {
            final int t = i;
            final boolean on = tab == i;
            final int accent = accents[i];

            LinearLayout one = new LinearLayout(this);
            one.setOrientation(LinearLayout.VERTICAL);
            one.setGravity(Gravity.CENTER);
            // 【修1232】去掉横滑后切页全靠点按：加大垂直点击热区（6→9dp），手指更易点中
            one.setPadding(0, Skin.dp(this, 9), 0, Skin.dp(this, 2));
            if (on) {
                GradientDrawable tg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{Skin.blend(accent, Skin.CARD, 26), Skin.blend(accent, Skin.CARD, 6)});
                tg.setCornerRadius(Skin.dp(this, 11));
                tg.setStroke(Skin.dp(this, 1), Skin.blend(accent, Skin.LINE, 55));
                one.setBackground(tg);
            } else {
                one.setBackground(Skin.round(this, 0x0FFFFFFF, 11));
            }
            Skin.press(one);

            // 【修1223】6 个 tab：图标上行 + 文字下行，避免横排挤成两行
            TextView iconTv = new TextView(this);
            iconTv.setText(icons[i]);
            // 【修1232】选中页图标更大 + 发光，未选中保持低调；一眼看清当前在哪一页
            iconTv.setTextSize(on ? 15 : 12);
            iconTv.setGravity(Gravity.CENTER);
            iconTv.setTextColor(on ? accent : Skin.DIM);
            if (on) {
                iconTv.setShadowLayer(10f, 0f, 0f, Skin.blend(accent, 0xFF000000, 40));
            }
            iconTv.setPadding(0, Skin.dp(this, 1), 0, 0);
            one.addView(iconTv);

            TextView tv = new TextView(this);
            String label = labels[i];
            if (t == TAB_SITUATION && sitUnread && !on) {
                android.text.SpannableString spn = new android.text.SpannableString(label + " ●");
                spn.setSpan(new android.text.style.ForegroundColorSpan(Skin.BAD),
                        spn.length() - 1, spn.length(),
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                tv.setText(spn);
            } else {
                tv.setText(label);
            }
            tv.setTextSize(10);
            tv.setSingleLine(true);
            tv.setTextColor(on ? accent : Skin.DIM);
            tv.setGravity(Gravity.CENTER);
            if (on) {
                tv.setShadowLayer(8f, 0f, 0f, Skin.blend(accent, 0xFF000000, 55));
            }
            one.addView(tv);

            View ind = new View(this);
            ind.setBackgroundColor(on ? accent : 0x00000000);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    Skin.dp(this, on ? 24 : 0), Math.max(2, Skin.dp(this, 2)));
            ilp.topMargin = Skin.dp(this, 4);
            one.addView(ind, ilp);

            one.setClickable(true);
            one.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tab = t;
                    buildTabs();
                    if (t == TAB_QUICK) {
                        renderQuick(new BridgeClient.State(), ledgerRaw);
                        refreshQuick();
                    } else if (t == TAB_SWORD) {
                        loadUiPages();
                    } else if (t == TAB_TUNE) {
                        renderTune();
                    } else if (t == TAB_SITUATION) {
                        sitUnread = false;
                        renderSituation();
                    } else if (t == TAB_WARFARE) {
                        renderWarfare();
                    } else {
                        loadLedger();
                    }
                }
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = i == 0 ? 0 : Skin.dp(this, 3);
            lp.rightMargin = i == labels.length - 1 ? 0 : Skin.dp(this, 3);
            tabRow.addView(one, lp);
        }
    }

    private void openApp() {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {
            /* 允许：打不开主界面不影响面板 */
        }
    }

    // ------------------------------------------------------------------ 快速

    private void refreshQuick() {
        // 【修1025-APK】P2-9：单飞。旧版每 overlayPoll 秒就排一个任务（每次 4 个 HTTP），
        //   桥半挂时 3 线程池会被越排越长；这里上一轮没回来就跳过本轮。
        if (quickRefreshing) {
            return;
        }
        quickRefreshing = true;
        Threads.run(new Runnable() {
            @Override
            public void run() {
                try {
                    refreshQuickOnce();
                } finally {
                    quickRefreshing = false;
                }
            }
        });
    }

    /** 【修1213】把最近一次 metrics 写进四格仪表（null / -1 显示 --）。 */
    private void paintQuickTiles(Api.Metrics m) {
        if (quickTiles[0] == null) {
            return;
        }
        quickTiles[0].setText(m != null && m.fps >= 0 ? String.valueOf(m.fps) : "--");
        quickTiles[1].setText(m != null && m.tps >= 0 ? two(m.tps) : "--");
        quickTiles[2].setText(m != null && m.entities >= 0 ? String.valueOf(m.entities) : "--");
        quickTiles[3].setText(m != null && m.players >= 0 ? String.valueOf(m.players) : "--");
    }

    /**
     * 【修1025-APK】P2-9：快速页增量更新（不再 removeAllViews 全量重建）。
     *
     * <p>只刷新"每次都变"的部分：状态行、固定条摘要、已注册开关的 ON/OFF。
     * 档位分段高亮等静态控件保持上次构建值（重开面板或切页时会重建）。
     */
    private void updateQuickLive(BridgeClient.State st) {
        if (statusLine != null) {
            statusLine.setText(statusText(st, null));
            statusLine.setTextColor(st.ok ? Skin.GOOD : Skin.BAD);
        }
        if (fixedSummary != null) {
            android.text.SpannableStringBuilder sp = new android.text.SpannableStringBuilder();
            appendColored(sp, st.ok ? "桥通" : "桥断", st.ok ? Skin.GOOD : Skin.BAD);
            appendColored(sp, " ｜ 战斗", Skin.DIM);
            boolean cm = schemaBool("combatMaster", true);
            appendColored(sp, cm ? "ON" : "OFF", cm ? Skin.GOOD : Skin.DIM);
            appendColored(sp, " ｜ 总攻", Skin.DIM);
            boolean pa = schemaBool("preemptAssault", true);
            appendColored(sp, pa ? "ON" : "OFF", pa ? Skin.GOOD : Skin.DIM);
            appendColored(sp, " ｜ 血条", Skin.DIM);
            boolean hb = schemaBool("healthBarOnAim", true);
            appendColored(sp, hb ? "ON" : "OFF", hb ? Skin.GOOD : Skin.DIM);
            if (st.safeMode) {
                appendColored(sp, " ｜ 安全模式", Skin.WARN);
            }
            fixedSummary.setText(sp);
        }
        if ((st.sigWarn > 0 || st.sigDenied > 0) && statusLine != null) {
            statusLine.append(" ｜ 签名 拒" + st.sigDenied + "/警" + st.sigWarn);
        }
        for (java.util.Map.Entry<String, TextView> e : quickToggleViews.entrySet()) {
            Boolean on = BOOL_CACHE.get(e.getKey());
            if (on != null) {
                Skin.paintToggle(e.getValue(), on.booleanValue());
            }
        }
    }

    /** 【修1025-APK】P2-9：一次快捷页刷新（4 个只读 GET，在后台线程）。 */
    private void refreshQuickOnce() {
        final BridgeClient.State st = BridgeClient.state();
        final String led = BridgeClient.ledger(8);
        Api.Metrics m = null;
        try {
            m = Api.metrics();
        } catch (Throwable ignored) {
            /* 允许：指标端点未起 */
        }
        Map<String, String> vals = null;
        Map<String, Boolean> allows = null;
        try {
            List<Api.Field> fs = Api.schema();
            vals = new HashMap<String, String>();
            allows = new HashMap<String, Boolean>();
            for (Api.Field f : fs) {
                vals.put(f.name, f.value);
                // 【修1030-APK】K2：null（旧 mod）= 不知道，保持原行为；false = 桥会拒写。
                if (f.toggleAllowed != null) {
                    allows.put(f.name, f.toggleAllowed);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：schema 不可用则开关显示未知 */
        }
        final Api.Metrics fm = m;
        final Map<String, String> fvals = vals;
        final Map<String, Boolean> fallows = allows;
        handler.post(new Runnable() {
            @Override
            public void run() {
                ledgerRaw = led;
                if (banner != null) {
                    banner.setVisibility(AgentHub.disarmed() ? View.VISIBLE : View.GONE);
                }
                if (statusLine != null) {
                    statusLine.setText(statusText(st, fm));
                    statusLine.setTextColor(st.ok ? Skin.GOOD : Skin.BAD);
                }
                if (spark != null && fm != null && fm.fps >= 0) {
                    spark.push(fm.fps);
                }
                lastMetrics = fm;
                paintQuickTiles(fm);
                if (fvals != null) {
                    schemaValues.clear();
                    schemaValues.putAll(fvals);
                }
                // 【修1030-APK】K2：同步 schema 自报的可写性（旧 mod 无字段 ⇒ 空表）。
                if (fallows != null) {
                    schemaAllowed.clear();
                    schemaAllowed.putAll(fallows);
                }
                if (tab == TAB_QUICK) {
                    if (quickBuilt) {
                        updateQuickLive(st);
                    } else {
                        renderQuick(st, led);
                    }
                }
            }
        });
    }

    private String statusText(BridgeClient.State st, Api.Metrics m) {
        StringBuilder sb = new StringBuilder();
        // 【修1025-APK】P2-3：非 2xx 响应（"HTTP 403 …"）不是"已连接"。
        sb.append(st.ok ? "● 桥已连接 " : "● 桥断开 ");
        if (st.ok) {
            sb.append("· 档 ").append(st.counterLevel < 0 ? "?" : String.valueOf(st.counterLevel));
            // 【修804】对抗阶段（mod 侧派生，只读）：观测 / 防御 / 反制 / 清场
            if (st.escalation != null && st.escalation.length() > 0) {
                sb.append(" · ").append(st.escalation);
            }
            if (m != null) {
                sb.append(" · ").append(m.fps).append("fps · 实体 ").append(m.entities);
            }
        } else {
            sb.append("· 游戏未开 / 未加载 TB / 端口不对");
        }
        // 【修779】agent 处于 disarm 时，命令会"执行但不动手" —— 必须在面板上明说，否则看着像没效果。
        try {
            if (AgentHub.disarmed()) {
                sb.append(" ｜ ⚠ 已 disarm（只记账不动手）");
            }
        } catch (Throwable ignored) {
            /* 允许：读不到就当没 disarm */
        }
        return sb.toString();
    }

    /** 【修977】读一个布尔配置值（schemaValues 里是字符串；缺省走 fallback）。 */
    private boolean schemaBool(String key, boolean fallback) {
        try {
            String v = schemaValues.get(key);
            if (v == null) {
                return fallback;
            }
            return "true".equalsIgnoreCase(v) || "1".equals(v);
        } catch (Throwable t) {
            return fallback;
        }
    }

    private void renderQuick(BridgeClient.State st, String ledgerText) {
        if (contentBox == null) {
            return;
        }
        uiBarBox = null;
        uiListBox = null;
        fixedSummary = null;
        contentBox.removeAllViews();
        // 【修1025-APK】P2-9：标记"快速页已构建"，此后 refreshQuick 走增量更新，不再全量重建。
        quickBuilt = true;
        final BridgeClient.State state = st == null ? new BridgeClient.State() : st;

        // 【修991】固定条重建：**可折叠** + Spannable 配色 + 横屏单排六键。
        //   用户反馈（2026-11-28，横屏）：状态行 + 两排按钮常驻把滚动区压成一条缝，滑不动；
        //   另外 §a/§c 是 Minecraft 色码，原生 TextView 不认 ⇒ 之前显示成 "Sc桥断Sr"（截图实证）。
        if (fixedBar != null) {
            fixedBar.removeAllViews();
        }
        final LinearLayout fixedBody = new LinearLayout(this);
        fixedBody.setOrientation(LinearLayout.VERTICAL);
        try {
            boolean collapsed = fixedCollapsed();
            final boolean[] state991 = new boolean[]{collapsed};
            final TextView fold = Skin.text(this,
                    collapsed ? "▸ 固定条（停攻 / 血条 / 现场）" : "▾ 收起固定条", Skin.CYAN, 12);
            fold.setPadding(Skin.dp(this, 6), Skin.dp(this, 2), Skin.dp(this, 6), Skin.dp(this, 2));
            fold.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    state991[0] = !state991[0];
                    fixedBody.setVisibility(state991[0] ? View.GONE : View.VISIBLE);
                    fold.setText(state991[0] ? "▸ 固定条（停攻 / 血条 / 现场）" : "▾ 收起固定条");
                    setFixedCollapsed(state991[0]);
                }
            });
            addFixed(fold);

            // —— 状态摘要：Spannable 真彩色（不再用 § 码）——
            LinearLayout statusRow = new LinearLayout(this);
            statusRow.setOrientation(LinearLayout.HORIZONTAL);
            statusRow.setGravity(Gravity.CENTER_VERTICAL);
            android.text.SpannableStringBuilder sp = new android.text.SpannableStringBuilder();
            appendColored(sp, state.ok ? "桥通" : "桥断", state.ok ? Skin.GOOD : Skin.BAD);
            appendColored(sp, " ｜ 战斗", Skin.DIM);
            boolean cm = schemaBool("combatMaster", true);
            appendColored(sp, cm ? "ON" : "OFF", cm ? Skin.GOOD : Skin.DIM);
            appendColored(sp, " ｜ 总攻", Skin.DIM);
            boolean pa = schemaBool("preemptAssault", true);
            appendColored(sp, pa ? "ON" : "OFF", pa ? Skin.GOOD : Skin.DIM);
            appendColored(sp, " ｜ 血条", Skin.DIM);
            boolean hb = schemaBool("healthBarOnAim", true);
            appendColored(sp, hb ? "ON" : "OFF", hb ? Skin.GOOD : Skin.DIM);
            if (state.safeMode) {
                appendColored(sp, " ｜ 安全模式", Skin.WARN);
            }
            String lcm = schemaValues.get("leftClickMode");
            if (lcm != null && lcm.length() > 0) {
                appendColored(sp, " ｜ " + modeLabel(lcm), Skin.DIM);
            }
            fixedSummary = Skin.text(this, "", Skin.TXT, 12);
            fixedSummary.setText(sp);
            fixedSummary.setSingleLine(true);
            fixedSummary.setEllipsize(android.text.TextUtils.TruncateAt.END);
            statusRow.addView(fixedSummary, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            fixedBody.addView(statusRow, rowLp());

            String ver = "APK " + apkVersion() + " ｜ 桥协议 " + state.proto
                    + (state.ok && !state.protoMatch() ? "（与 mod 不匹配）" : "");
            fixedBody.addView(Skin.text(this, ver, state.ok && !state.protoMatch() ? Skin.BAD : Skin.DIM, 11),
                    rowLp());

            // —— 六个固定键：横屏一排（省一整行高度），竖屏两排三列 ——
            View b1 = toggleButton("\uD83D\uDEAB", "停攻", "combatMaster", true);
            View b2 = toggleButton("\uD83E\uDDE0", "关总攻", "preemptAssault", true);
            View b3 = Skin.iconBtn(this, "\uD83E\uDE78", "清血条", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    exec("raw:tbk barburst");
                }
            });
            View b4 = toggleButton("\uD83D\uDC41", "我方血条", "healthBarOnAim", true);
            View b5 = Skin.iconBtn(this, "\uD83D\uDCCB", "现场", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    exec("raw:tbk scene");
                }
            });
            View b6 = Skin.iconBtn(this, "\uD83D\uDCE6", "取证包", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    exec("raw:tbk case");
                }
            });
            // 【修1116】一键屏蔽所有模组生物渲染（客户端；玩家与我方召唤物不受影响）
            View b7 = toggleButton("\uD83D\uDE48", "隐模组", "hideModMobRender", false);
            View[] seven = new View[]{b1, b2, b3, b4, b5, b6, b7};
            if (landscape()) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int i = 0; i < seven.length; i++) {
                    row.addView(seven[i], weight(i, seven.length, i + 1 < seven.length));
                }
                fixedBody.addView(row, rowLp());
            } else {
                // 竖屏 4 + 3 两排（七键不能整除 3 列，避免最后一行只剩一个孤键）
                int[][] rows = new int[][]{{0, 1, 2, 3}, {4, 5, 6}};
                for (int r = 0; r < rows.length; r++) {
                    LinearLayout row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    int[] cols = rows[r];
                    for (int c = 0; c < cols.length; c++) {
                        row.addView(seven[cols[c]], weight(c, cols.length, c + 1 < cols.length));
                    }
                    fixedBody.addView(row, rowLp());
                }
            }
            fixedBody.setVisibility(collapsed ? View.GONE : View.VISIBLE);
            addFixed(fixedBody);
        } catch (Throwable ignored) {
            /* 允许：摘要失败不影响面板 */
        }

        // 【修1213】遥测条：FPS / TPS / 实体 / 玩家，四个仪表块并排
        LinearLayout tRow = new LinearLayout(this);
        tRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] labs = {"FPS", "TPS", "实体", "玩家"};
        int[] tAcc = {Skin.CYAN, Skin.VIOLET, Skin.GOOD, Skin.WARN};
        for (int i = 0; i < 4; i++) {
            LinearLayout tile = Skin.statTile(this, "--", labs[i], tAcc[i], false);
            if (tile.getChildCount() > 0 && tile.getChildAt(0) instanceof TextView) {
                quickTiles[i] = (TextView) tile.getChildAt(0);
            }
            tRow.addView(tile, weight(i, 4, i < 3));
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Skin.dp(this, 6);
        contentBox.addView(tRow, tlp);
        paintQuickTiles(lastMetrics);

        // 【修1213】档位：玻璃卡片（卡头 + 分段）
        LinearLayout tierCard = Skin.glass(this, contentBox, Skin.CYAN);
        tierCard.addView(Skin.cardHead(this, "对抗档位", "观测 / 防御 / 标准", Skin.CYAN,
                Skin.tag(this, "当前", state.counterLevel < 0 ? "?" : String.valueOf(state.counterLevel),
                        Skin.GOOD)));
        String[] tiers = {"观测 0", "防御 1", "标准 2"};
        View.OnClickListener[] tls = new View.OnClickListener[3];
        for (int i = 0; i < 3; i++) {
            final int m = i;
            tls[i] = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    exec("mode " + m);
                }
            };
        }
        tierCard.addView(Skin.seg(this, tiers, state.counterLevel, Skin.GOOD, tls));


        // 【修1213】动作：玻璃卡片，危险动作在卡头右侧单独标注
        LinearLayout actionCard = Skin.glass(this, contentBox, Skin.WARN);
        actionCard.addView(Skin.cardHead(this, "动作", "处决 / 清理 / 环境 / 假人", Skin.WARN,
                Skin.tag(this, "危险", "二次确认", Skin.BAD)));
        // 注意：按钮是下面手写的三行 row1/row2/row3；这个数组只是历史遗留，**改了不生效**。
        // （修833 踩过：往这里加两项，界面上什么都没变。）
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.addView(Skin.danger(this, "💀 " + armed("kill", "秒杀"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDanger("kill", "秒杀");
            }
        }), weight(0, 3, true));
        row1.addView(Skin.btn(this, "🧹 清包", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("clear");
            }
        }), weight(1, 3, true));
        row1.addView(Skin.btn(this, "📦 范围处决", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("spawn");
            }
        }), weight(2, 3, false));
        actionCard.addView(row1, rowLp());

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(Skin.iconBtn(this, "☀", "白天", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("raw:time set day");
            }
        }), weight(0, 3, true));
        row2.addView(Skin.iconBtn(this, "🌧", "放晴", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("raw:weather clear");
            }
        }), weight(1, 3, true));
        row2.addView(Skin.iconBtn(this, "❤", "回血", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("heal");
            }
        }), weight(2, 3, false));
        actionCard.addView(row2, rowLp());

        // 【修833】第三行：假玩家测试（生成无防御假玩家 / 查看他的防御态）
        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        // 【修836】改成三列，和各行的 1/3 宽度一致（原来两个按钮各占一半，显得特别大）
        row3.addView(Skin.iconBtn(this, "\uD83E\uDDCD", "裸假人", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("raw:tbk fake bare");
            }
        }), weight(0, 3, true));
        row3.addView(Skin.iconBtn(this, "\uD83D\uDCCB", "假人状态", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("raw:tbk fake info");
            }
        }), weight(1, 3, true));
        row3.addView(Skin.iconBtn(this, "\uD83E\uDDF9", "清假人", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("raw:tbk fake clear");
            }
        }), weight(2, 3, false));
        actionCard.addView(row3, rowLp());

        // 【修847】J 键的两个功能搬到面板：清屏 / 清屏+隐藏原版 HUD
        LinearLayout row4 = new LinearLayout(this);
        row4.setOrientation(LinearLayout.HORIZONTAL);
        final boolean purgeOn = isOn("screenPurge");
        final boolean hideOn = isOn("screenPurgeHideHud");
        row4.addView(Skin.iconBtn(this, "\uD83E\uDDF9", purgeOn ? "清屏 ON" : "清屏", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggle("screenPurge", !purgeOn);
            }
        }), weight(0, 3, true));
        final boolean healthOnlyOn = isOn("swordHealthOnly");
        row4.addView(Skin.iconBtn(this, "\uD83D\uDE36", hideOn ? "隐藏HUD ON" : "隐藏HUD", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggle("screenPurgeHideHud", !hideOn);
            }
        }), weight(1, 3, true));
        // 【20261224】剑模式切换：改血 / 全链（旧“只改血/钉血”已合并为“改血”；旧键保留兼容）
        row4.addView(Skin.iconBtn(this, "\u2694", healthOnlyOn ? "改血 ON" : "全链", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggle("swordHealthOnly", !healthOnlyOn);
            }
        }), weight(2, 3, false));
        actionCard.addView(row4, rowLp());

        // 【修903】第五行：清黑名单（禁生成/类型连坐/幽灵/永久封杀 一次清 + 客户端渲染器还原）
        //              给剑（走白名单内的 give @s terminalbane:bane_sword）
        // 【2026-12-14】加"获得死亡物品"：give @s terminalbane:death_tick_item（同走 give 白名单前缀）
        LinearLayout row5 = new LinearLayout(this);
        row5.setOrientation(LinearLayout.HORIZONTAL);
        row5.addView(Skin.iconBtn(this, "\uD83D\uDD13", "清黑名单", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("raw:tbk unban");
            }
        }), weight(0, 3, true));
        row5.addView(Skin.iconBtn(this, "\u2694", "获得剑", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("raw:give @s terminalbane:bane_sword 1");
            }
        }), weight(1, 3, true));
        row5.addView(Skin.iconBtn(this, "\uD83D\uDC80", "死亡物品", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 死亡物品放背包里每 tick 把持有者自己打进死亡链；右键切换开关。
                exec("raw:give @s terminalbane:death_tick_item 1");
            }
        }), weight(2, 3, false));
        actionCard.addView(row5, rowLp());

        // 【修931】重要按钮全部挪到"动作"区：处决 / 清场 / 攻击对象 / 硬手段开关
        LinearLayout row6 = new LinearLayout(this);
        row6.setOrientation(LinearLayout.HORIZONTAL);
        row6.addView(Skin.iconBtn(this, "\uD83C\uDFAF", "瞄准处决", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("raw:tbk aim");
            }
        }), weight(0, 3, true));
        row6.addView(Skin.iconBtn(this, "\uD83D\uDCA5", "范围32", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("raw:tbk radius 32");
            }
        }), weight(1, 3, true));
        row6.addView(Skin.iconBtn(this, "\uD83C\uDF0D", "全维度", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exec("raw:tbk all");
            }
        }), weight(2, 3, false));
        actionCard.addView(row6, rowLp());

        LinearLayout row7 = new LinearLayout(this);
        row7.setOrientation(LinearLayout.HORIZONTAL);
        row7.addView(toggleButton("\uD83D\uDC64", "真玩家", "attackRealPlayers", false), weight(0, 3, true));
        row7.addView(toggleButton("\uD83E\uDD16", "我方生物", "attackOwnEntities", false), weight(1, 3, true));
        row7.addView(toggleButton("\uD83D\uDD00", "全返回", "allReturnEnabled", false), weight(2, 3, false));
        actionCard.addView(row7, rowLp());

        LinearLayout row8 = new LinearLayout(this);
        row8.setOrientation(LinearLayout.HORIZONTAL);
        row8.addView(toggleButton("\u23F8", "时停", "swordStall", true), weight(0, 3, true));
        row8.addView(toggleButton("\uD83D\uDD3D", "降级换类", "classDowngrade", true), weight(1, 3, true));
        row8.addView(toggleButton("\uD83D\uDD00", "孪生替换", "classTwinSwap", true), weight(2, 3, false));
        actionCard.addView(row8, rowLp());


        // 【修1213】开关：玻璃卡片
        LinearLayout switchCard = Skin.glass(this, contentBox, Skin.VIOLET);
        switchCard.addView(Skin.cardHead(this, "总开关", "防御 / 客户端 / 账本 / 地板", Skin.VIOLET, null));
        String[] keys = {"mixinDefense", "clientHooks", "lagLedger", "counterFloorOff"};
        String[] names = {"防御", "客户端", "卡顿账本", "地板"};
        LinearLayout sw = new LinearLayout(this);
        sw.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < keys.length; i++) {
            final String k = keys[i];
            String v = schemaValues.get(k);
            final boolean on = v != null && ("true".equalsIgnoreCase(v) || "1".equals(v));
            LinearLayout one = new LinearLayout(this);
            one.setOrientation(LinearLayout.VERTICAL);
            one.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView label = Skin.text(this, names[i], on ? Skin.TXT : Skin.DIM, 11);
            one.addView(label);
            one.addView(Skin.sliderSwitch(this, on, new View.OnClickListener() {
                @Override
                public void onClick(View v2) {
                    if (!schemaToggleAllowed(k)) {
                        Ui.toast(OverlayService.this,
                                k + " 被 mod 封条/防御键拒绝（schema toggleAllowed=false）");
                        return;
                    }
                    toggle(k, !isOn(k));
                }
            }));
            sw.addView(one, weight(i, keys.length, i < keys.length - 1));
        }
        switchCard.addView(sw, rowLp());

        // 【修1213】台账：玻璃卡片（点卡头或正文都能展开/收起）
        LinearLayout ledgerCard = Skin.glass(this, contentBox, Skin.DIM);
        View.OnClickListener foldLedger = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ledgerOpen = !ledgerOpen;
                renderQuick(new BridgeClient.State(), ledgerRaw);
            }
        };
        TextView ledgerTag = Skin.tag(this, "日志", ledgerOpen ? "收起" : "展开", Skin.CYAN);
        ledgerTag.setOnClickListener(foldLedger);
        ledgerCard.addView(Skin.cardHead(this, "战斗台账", "最近流水 · 点开看细节", Skin.DIM, ledgerTag));
        View ledgerView = Skin.mono(this, ledgerOpen ? renderLedger(ledgerText, 8)
                : oneLine(ledgerText), Skin.DIM);
        ledgerView.setOnClickListener(foldLedger);
        ledgerCard.addView(ledgerView, rowLp());

        TextView foldPanel = Skin.text(this, "▾ 收起面板", Skin.DIM, 11);
        foldPanel.setGravity(Gravity.CENTER);
        foldPanel.setPadding(0, Skin.dp(this, 10), 0, Skin.dp(this, 6));
        foldPanel.setClickable(true);
        Skin.press(foldPanel);
        foldPanel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hidePanel();
            }
        });
        contentBox.addView(foldPanel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    /** 【修837】动作区行间距（上下 3dp）：原来行贴行，视觉上挤成一坨。 */
    /** 【修980】把视图加进顶部固定条（fixedBar 为 null 时静默忽略）。 */
    /** 【修981】把一整行加进固定条（fixedBar 没建时回退到内容区顶部）。 */
    private void addFixedRow(LinearLayout row) {
        try {
            if (row == null) {
                return;
            }
            if (fixedBar != null && fixedBar.getParent() != null) {
                fixedBar.addView(row, rowLp());
                return;
            }
            if (contentBox != null) {
                contentBox.addView(row, rowLp());
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    private void addFixed(View v) {
        try {
            if (v == null) {
                return;
            }
            if (fixedBar != null && fixedBar.getParent() != null) {
                fixedBar.addView(v);
                return;
            }
            // 【修981】回退：fixedBar 还没建（renderQuick 先跑）时**绝不能把按钮丢掉**
            if (contentBox != null) {
                contentBox.addView(v);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    private LinearLayout.LayoutParams rowLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Skin.dp(this, 3);
        return lp;
    }

    private LinearLayout.LayoutParams weight(int i, int n, boolean marginRight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        if (marginRight) {
            lp.rightMargin = Skin.dp(this, 5);   // 【修837】按钮之间留一点缝
        }
        return lp;
    }

    private boolean isOn(String key) {
        String v = schemaValues.get(key);
        return v != null && ("true".equalsIgnoreCase(v) || "1".equals(v));
    }

    private String armed(String cmd, String label) {
        if (cmd.equals(armedDanger) && System.currentTimeMillis() - armedAt < 4000L) {
            return "确认" + label + "?";
        }
        return label;
    }

    /** 【修966】快捷开关的 View 表：点击/桥回执时只重绘颜色，不重建整页。 */
    private final java.util.Map<String, TextView> quickToggleViews =
            new java.util.concurrent.ConcurrentHashMap<String, TextView>();

    /** 快捷开关按钮：初始颜色读 schema/缓存，点击立即变色，桥拒绝时回滚。 */
    private TextView toggleButton(String icon, String label, final String key, final boolean fallback) {
        final boolean on = isToggleOn(key, fallback);
        final TextView b = Skin.toggleIconBtn(this, icon, label, on, null);
        quickToggleViews.put(key, b);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 【修1030-APK】K2：mod 自报 toggleAllowed=false ⇒ 直接说明，别发必被 403 的请求。
                if (!schemaToggleAllowed(key)) {
                    Ui.toast(OverlayService.this,
                            key + " 被 mod 封条/防御键拒绝（schema toggleAllowed=false）");
                    return;
                }
                boolean next = !isToggleOn(key, fallback);
                Skin.paintToggle(b, next);       // 点击即时变色
                toggleKey(key, next);
            }
        });
        return b;
    }

    /** 【修1030-APK】K2：schema.toggleAllowed=false 时返回 false；未知（旧 mod）返回 true。 */
    private boolean schemaToggleAllowed(String key) {
        Boolean allow = schemaAllowed.get(key);
        return allow == null || allow.booleanValue();
    }

    private boolean isToggleOn(String key, boolean fallback) {
        // schema 是桥每次刷新后的真值；缓存只用于“点击后、刷新前”的即时反馈。
        String v = schemaValues.get(key);
        if (v != null) {
            return "true".equalsIgnoreCase(v) || "1".equals(v);
        }
        Boolean c = BOOL_CACHE.get(key);
        if (c != null) {
            return c.booleanValue();
        }
        return fallback;
    }

    /** 【修931】通过桥切一个配置键（带 UI 回执）。 */
    private void toggleKey(final String key, final boolean value) {
        Trace.log("panel", "切换 " + key + "=" + value);
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String r = BridgeClient.toggle(key, Boolean.toString(value));
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (r == null) {
                            Ui.toast(OverlayService.this, "桥没连通：" + key);
                        } else if (!BridgeClient.okTrue(r)) {
                            // 【修964/修1025-APK】桥拒绝（key-not-allowed/封条）不能当成功。
                            Ui.toast(OverlayService.this, "切换失败：" + key + "｜"
                                    + BridgeClient.failText(r));
                            Skin.paintToggle(quickToggleViews.get(key), !value);
                        } else {
                            BOOL_CACHE.put(key, Boolean.valueOf(value));
                            schemaValues.put(key, Boolean.toString(value));
                            Skin.paintToggle(quickToggleViews.get(key), value);
                            Ui.toast(OverlayService.this, key + " ⇒ " + (value ? "ON" : "OFF"));
                        }
                        if (tab == TAB_QUICK) {
                            refreshQuick();
                        }
                    }
                });
            }
        });
    }

    /**
     * 【修1210】攻防调节页：从 mod 的 {@code /tb/tune/schema} 拉全量手段，按攻击链/防御链/剑技/
     * 压制/总闸分组，可折叠 + 搜索。布尔用开关、数值用 ± 步进、枚举用分段。
     *
     * <p>为什么改成 schema 驱动：可调键已扩到 199 项且会继续长，写死在 APK 里必然与 mod 漂移。
     * 旧 mod 没有该路由 ⇒ 自动回退 {@link #TUNE_ITEMS} 的 28 项基础集。
     */
    // ==================================================================
    // 【修1212】态势页：威胁名单 / 战斗雷达 / 本局战报 / 注入自检 / 事件流 / 取证
    //
    // 数据全部来自 mod 已有端点（/tb/combat /tb/metrics /tb/radar /tb/suspects
    // /tb/mixins /tb/events /tb/forensics），本页只负责呈现，不改任何判据。
    // ==================================================================

    /** 构建整页（首次进入 / 点刷新 / 从别的 tab 切回）。 */
    // ------------------------------------------------------------------ 对抗态势（修1221）
    private TextView warStack, warDisarm, warPacket, warTable;
    private LinearLayout warEventBox;
    private volatile boolean warBusy;
    private String warRaw;

    /** 对抗态势页：栈净化/撤防/包审计/实体表异常，四个仪表 + 事件流。 */
    private void renderWarfare() {
        if (contentBox == null) {
            return;
        }
        uiBarBox = null;
        uiListBox = null;
        fixedSummary = null;
        contentBox.removeAllViews();

        LinearLayout warActions = Skin.row(this);
        TextView diagBtn = Skin.pill(this, "诊断", false, Skin.CYAN, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyDiag();
            }
        });
        TextView refresh = Skin.pill(this, "↻ 刷新", false, Skin.BAD,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        requestWarfare();
                    }
                });
        warActions.addView(diagBtn);
        TextView snapBtn = Skin.pill(this, "存快照", false, Skin.GOOD, new View.OnClickListener() {
            @Override public void onClick(View v) { saveConfigSnapshot(); }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = Skin.dp(OverlayService.this, 5);
        warActions.addView(snapBtn, slp);
        TextView diffBtn = Skin.pill(this, "对比", false, Skin.WARN, new View.OnClickListener() {
            @Override public void onClick(View v) { diffConfigSnapshot(); }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = Skin.dp(OverlayService.this, 5);
        warActions.addView(diffBtn, dlp);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = Skin.dp(this, 5);
        warActions.addView(refresh, rlp);
        contentBox.addView(Skin.header(this, "对抗态势", "栈净化 · 撤防 · 包 · 实体表",
                Skin.BAD, warActions),
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout card = Skin.glass(this, contentBox, Skin.BAD);
        card.addView(Skin.cardHead(this, "对抗计数", "对手在动手的实时证据", Skin.BAD, null));
        warStack = warTile(card, 0, "栈净化", Skin.VIOLET);
        warDisarm = warTile(card, 1, "撤防", Skin.BAD);
        warPacket = warTile(card, 2, "对手包", Skin.WARN);
        warTable = warTile(card, 3, "表异常", Skin.CYAN);

        LinearLayout eCard = Skin.glass(this, contentBox, Skin.WARN);
        eCard.addView(Skin.cardHead(this, "对抗事件流", "新 → 旧 · 最近 64 条", Skin.WARN, null));
        warEventBox = new LinearLayout(this);
        warEventBox.setOrientation(LinearLayout.VERTICAL);
        eCard.addView(warEventBox, rowLp());

        requestWarfare();
    }

    /** 造一个仪表块并登记值 TextView。 */
    private TextView warTile(LinearLayout parent, int idx, String label, int accent) {
        LinearLayout tile = Skin.statTile(this, "0", label, accent, false);
        TextView v = (TextView) tile.getChildAt(0);
        if (idx == 0) warStack = v;
        else if (idx == 1) warDisarm = v;
        else if (idx == 2) warPacket = v;
        else if (idx == 3) warTable = v;
        parent.addView(tile, weight(idx, 4, idx < 3));
        return v;
    }

    /** 【修1223】保存当前配置快照到 Store（key=value 逐行）。 */
    private void saveConfigSnapshot() {
        try {
            StringBuilder sb = new StringBuilder();
            for (java.util.Map.Entry<String, String> e : schemaValues.entrySet()) {
                sb.append(e.getKey()).append('=').append(e.getValue() == null ? "" : e.getValue()).append('\n');
            }
            Store.put("cfg.snapshot", sb.toString());
            Ui.toast(this, "已存快照（" + schemaValues.size() + " 项）");
        } catch (Throwable t) {
            Ui.toast(this, "快照保存失败");
        }
    }

    /** 【修1223】对比当前配置与快照，弹窗显示差异行。 */
    private void diffConfigSnapshot() {
        try {
            String saved = Store.get("cfg.snapshot", "");
            if (saved == null || saved.length() == 0) {
                Ui.toast(this, "还没存快照");
                return;
            }
            java.util.Map<String, String> old = new java.util.HashMap<String, String>();
            for (String line : saved.split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0) old.put(line.substring(0, eq), line.substring(eq + 1));
            }
            StringBuilder diff = new StringBuilder();
            int n = 0;
            for (java.util.Map.Entry<String, String> e : schemaValues.entrySet()) {
                String ov = old.get(e.getKey());
                String nv = e.getValue() == null ? "" : e.getValue();
                if (!nv.equals(ov)) {
                    diff.append(e.getKey()).append(": ").append(ov == null ? "<无>" : ov)
                        .append(" → ").append(nv).append('\n');
                    n++;
                }
            }
            // 渲染到对抗页事件流（Service 里不能弹普通 Dialog：无窗口 token 会 BadTokenException）
            if (warEventBox != null) {
                warEventBox.removeAllViews();
                warEventBox.addView(Skin.text(this, "配置差异（" + n + " 项）：", Skin.WARN, 12));
            }
            if (n == 0) {
                if (warEventBox != null) {
                    warEventBox.addView(Skin.text(this, "与快照一致 ✓", Skin.GOOD, 11));
                }
                Ui.toast(this, "与快照一致");
            } else {
                String[] lines = diff.toString().split("\n");
                for (String ln : lines) {
                    if (warEventBox != null) {
                        TextView t = Skin.mono(this, ln, Skin.WARN);
                        t.setSingleLine(true);
                        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                        warEventBox.addView(t);
                    }
                }
                android.content.ClipboardManager cm = (android.content.ClipboardManager)
                        getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("配置差异", diff.toString()));
                }
                Ui.toast(this, "差异 " + n + " 项（已复制）");
            }
        } catch (Throwable t) {
            Ui.toast(this, "对比失败");
        }
    }

    /** 【修1222】一键诊断：拉 /tb/diag，把自检行复制到剪贴板并提示。 */
    private void copyDiag() {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String raw = BridgeClient.diag();
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (raw == null) {
                            Ui.toast(OverlayService.this, "诊断失败：桥未连接");
                            return;
                        }
                        try {
                            StringBuilder sb = new StringBuilder("[TerminalBane 诊断]\n");
                            JSONArray arr = new JSONObject(raw).optJSONArray("lines");
                            if (arr != null) {
                                for (int i = 0; i < arr.length(); i++) {
                                    sb.append(arr.optString(i, "")).append('\n');
                                }
                            }
                            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                    getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                        "TerminalBane 诊断", sb.toString()));
                                Ui.toast(OverlayService.this, "诊断已复制（" + (arr == null ? 0 : arr.length()) + " 行）");
                            } else {
                                Ui.toast(OverlayService.this, "剪贴板不可用");
                            }
                        } catch (Throwable t) {
                            Ui.toast(OverlayService.this, "诊断解析失败");
                        }
                    }
                });
            }
        });
    }

    /** 后台拉 /tb/warfare（单飞，失败降频）。 */
    private void requestWarfare() {
        if (warBusy) {
            return;
        }
        warBusy = true;
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String raw = BridgeClient.warfare();
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        warBusy = false;
                        warRaw = raw;
                        paintWarfare(raw);
                    }
                });
            }
        });
    }

    /** 增量刷新（ticker 调用，不重建整页）。 */
    private void refreshWarfare() {
        requestWarfare();
    }

    /** 把 JSON 填进仪表与事件流。 */
    private void paintWarfare(String raw) {
        if (raw == null || warStack == null) {
            return;
        }
        try {
            JSONObject o = new JSONObject(raw);
            warStack.setText(String.valueOf(o.optInt("stackTamper", 0)));
            warDisarm.setText(String.valueOf(o.optInt("disarm", 0)));
            warPacket.setText(String.valueOf(o.optInt("packets", 0)));
            warTable.setText(String.valueOf(o.optInt("entityTable", 0)));
            if (warEventBox != null) {
                warEventBox.removeAllViews();
                JSONArray arr = o.optJSONArray("events");
                if (arr != null) {
                    int n = Math.min(24, arr.length());
                    for (int i = 0; i < n; i++) {
                        JSONObject e = arr.optJSONObject(i);
                        if (e == null) continue;
                        String line = "[" + e.optString("type", "?") + "] " + e.optString("detail", "");
                        TextView t = Skin.mono(this, line, Skin.DIM);
                        t.setSingleLine(true);
                        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                        warEventBox.addView(t);
                    }
                    if (arr.length() == 0) {
                        warEventBox.addView(Skin.text(this, "暂无对抗事件（防线正常）", Skin.GOOD, 11));
                    }
                }
            }
        } catch (Throwable t) {
            Ui.toast(this, "对抗态势读取失败");
        }
    }

    private void renderSituation() {
        if (contentBox == null) {
            return;
        }
        uiBarBox = null;
        uiListBox = null;
        fixedSummary = null;
        contentBox.removeAllViews();

        TextView refresh = Skin.pill(this, "↻ 刷新", false, Skin.GOOD,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        requestSituation(true);
                    }
                });
        contentBox.addView(Skin.header(this, "态势总览", "谁在动我 · 我现在什么状态",
                        Skin.GOOD, refresh),
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));

        // —— 本局战报 ——
        LinearLayout c1 = Skin.glass(this, contentBox, Skin.CYAN);
        c1.addView(Skin.cardHead(this, "本局战报", "击杀 / 受伤 / 结算 / 死亡",
                Skin.CYAN, null));
        sitTiles = new TextView[4];
        Skin.statGrid(c1, this, new View[]{
                sitTile(sitTiles, 0, "击杀", Skin.CYAN),
                sitTile(sitTiles, 1, "受伤", Skin.WARN),
                sitTile(sitTiles, 2, "已结算", Skin.GOOD),
                sitTile(sitTiles, 3, "死亡", Skin.BAD)
        }, 4);
        c1.addView(Skin.text(this, "受伤=挨了多少次伤害判定，已结算=成功抹掉的血量",
                Skin.DIM, 10));

        // —— 运行指标 ——
        LinearLayout c2 = Skin.glass(this, contentBox, Skin.DIM);
        c2.addView(Skin.cardHead(this, "运行指标", "帧率 / TPS / 实体 / 玩家",
                Skin.DIM, null));
        sitTiles2 = new TextView[4];
        Skin.statGrid(c2, this, new View[]{
                sitTile(sitTiles2, 0, "FPS", Skin.CYAN),
                sitTile(sitTiles2, 1, "TPS", Skin.GOOD),
                sitTile(sitTiles2, 2, "实体", Skin.VIOLET),
                sitTile(sitTiles2, 3, "玩家", Skin.WARN)
        }, 4);

        // —— 雷达 ——
        LinearLayout c3 = Skin.glass(this, contentBox, Skin.VIOLET);
        c3.addView(Skin.cardHead(this, "战斗雷达", "俯视图 · 上 = 正前",
                Skin.VIOLET, null));
        sitRadarView = new RadarView();
        c3.addView(sitRadarView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Skin.dp(this, 196)));
        c3.addView(Skin.text(this, "黄=玩家  灰=生物  离得越远越靠外环（满环 48 格）",
                Skin.DIM, 10));

        // —— 威胁名单 ——
        LinearLayout c4 = Skin.glass(this, contentBox, Skin.WARN);
        c4.addView(Skin.cardHead(this, "威胁名单", "最近 5 分钟 · 谁在动我",
                Skin.WARN, null));
        sitThreatBox = new LinearLayout(this);
        sitThreatBox.setOrientation(LinearLayout.VERTICAL);
        c4.addView(sitThreatBox);

        // —— 注入自检 ——
        LinearLayout c5 = Skin.glass(this, contentBox, Skin.GOOD);
        c5.addView(Skin.cardHead(this, "注入自检", "客户端混入 · 服务端生效",
                Skin.GOOD, null));
        sitMixinBox = new LinearLayout(this);
        sitMixinBox.setOrientation(LinearLayout.VERTICAL);
        c5.addView(sitMixinBox);

        // —— 事件流 ——
        LinearLayout c6 = Skin.glass(this, contentBox, Skin.CYAN);
        c6.addView(Skin.cardHead(this, "事件流", "实时推送 · 最新在下",
                Skin.CYAN, null));
        sitEventBox = new LinearLayout(this);
        sitEventBox.setOrientation(LinearLayout.VERTICAL);
        c6.addView(sitEventBox);
        // 切回来时把已有事件回填，避免"切一趟就清空"
        for (String e : sitEvents) {
            sitEventBox.addView(Skin.mono(this, e, 0xFF8B98A9));
        }

        // —— 取证 ——
        LinearLayout c7 = Skin.glass(this, contentBox, Skin.BAD);
        c7.addView(Skin.cardHead(this, "现场取证", "一键导出诊断包",
                Skin.BAD, null));
        c7.addView(Skin.text(this, "打包最近日志/台账/嫌疑板成一个 zip，直接分享给开发者。",
                Skin.DIM, 10));
        c7.addView(Skin.btn(this, "📦 打包现场取证", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                takeForensics();
            }
        }), rowLp());

        requestSituation(true);
    }

    /**
     * 拉数据。{@code full=true} 连威胁名单与注入清单一起拉（较慢，只在前几次与手动刷新时做）；
     * false 只拉战报/指标/雷达/事件（ticker 每轮用）。
     */
    private void loadSituation(final boolean full) {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                Api.Combat combat = null;
                Api.Metrics metrics = null;
                List<Api.RadarItem> radar = null;
                List<Api.Suspect> sus = null;
                List<Api.Mixin> mix = null;
                try {
                    combat = Api.combat();
                } catch (Throwable ignored) {
                    /* 允许：旧 mod 无该端点时保持上一轮数值 */
                }
                try {
                    metrics = Api.metrics();
                } catch (Throwable ignored) {
                    /* 允许：同上 */
                }
                try {
                    radar = Api.radar();
                } catch (Throwable ignored) {
                    /* 允许：同上 */
                }
                if (full) {
                    try {
                        sus = Api.suspects(20);
                    } catch (Throwable ignored) {
                        /* 允许：同上 */
                    }
                    try {
                        mix = Api.mixins();
                    } catch (Throwable ignored) {
                        /* 允许：同上 */
                    }
                }
                final Api.Combat fc = combat;
                final Api.Metrics fm = metrics;
                final List<Api.RadarItem> fr = radar;
                final List<Api.Suspect> fs = sus;
                final List<Api.Mixin> fx = mix;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (fc != null) {
                            sitCombat = fc;
                        }
                        if (fm != null) {
                            sitMetrics = fm;
                        }
                        if (fr != null) {
                            sitRadar.clear();
                            sitRadar.addAll(fr);
                        }
                        if (fs != null) {
                            sitSuspects.clear();
                            sitSuspects.addAll(fs);
                        }
                        if (fx != null) {
                            sitMixins.clear();
                            sitMixins.addAll(fx);
                        }
                        if (tab == TAB_SITUATION) {
                            paintSituation();
                        }
                        sitBusy = false;
                        loadSituationEvents();
                    }
                });
            }
        });
    }

    /**
     * 【修1212】态势页统一入口：一次只允许一个在飞。
     *
     * <p>为什么：loadSituation 内部串行 4~5 个 HTTP，桥挂时单个最坏 3.7s，一轮能占到十几秒；
     * ticker 每 3 秒又投一轮，很快就把 3 线程的池占满，用户点别的按钮会排队。
     * 桥连续失败时再降一半频率（面板开着时不做长退避，免得数据太旧）。
     */
    private void requestSituation(boolean full) {
        if (sitBusy) {
            return;
        }
        if (!full && bridgeFailStreak > 0 && (System.currentTimeMillis() / 1000L) % 2L == 0L) {
            return;
        }
        sitBusy = true;
        loadSituation(full);
    }

    /** ticker 调用：只刷数值/雷达/事件，不重建整页。 */
    private void refreshSituationLive() {
        requestSituation(false);
    }

    /** 把缓存数据画到已有控件上（不新建卡片，避免闪烁与滚动跳动）。 */
    private void paintSituation() {
        if (sitTiles != null) {
            if (sitCombat == null) {
                for (int i = 0; i < sitTiles.length; i++) {
                    setTile(sitTiles, i, "—");
                }
            } else {
                setTile(sitTiles, 0, String.valueOf(sitCombat.kills));
                setTile(sitTiles, 1, String.valueOf(sitCombat.owed));
                setTile(sitTiles, 2, String.valueOf(sitCombat.paid));
                setTile(sitTiles, 3, sitCombat.pending > 0
                        ? sitCombat.dead + "+" + sitCombat.pending : String.valueOf(sitCombat.dead));
            }
        }
        if (sitTiles2 != null) {
            if (sitMetrics == null) {
                for (int i = 0; i < sitTiles2.length; i++) {
                    setTile(sitTiles2, i, "—");
                }
            } else {
                setTile(sitTiles2, 0, sitMetrics.fps < 0 ? "—" : String.valueOf(sitMetrics.fps));
                setTile(sitTiles2, 1, sitMetrics.tps < 0 ? "—" : two(sitMetrics.tps));
                setTile(sitTiles2, 2, sitMetrics.entities < 0 ? "—"
                        : String.valueOf(sitMetrics.entities));
                setTile(sitTiles2, 3, sitMetrics.players < 0 ? "—"
                        : String.valueOf(sitMetrics.players));
            }
        }
        if (sitRadarView != null) {
            sitRadarView.setItems(sitRadar);
        }
        paintThreats();
        paintMixins();
    }

    /** 威胁名单：谁 / 用了什么命令根 / 细节。空则明说"没动静"。 */
    private void paintThreats() {
        if (sitThreatBox == null) {
            return;
        }
        sitThreatBox.removeAllViews();
        if (sitSuspects.isEmpty()) {
            sitThreatBox.addView(Skin.text(this, "近 5 分钟没有可疑动作", Skin.DIM, 11));
            return;
        }
        int n = Math.min(10, sitSuspects.size());
        for (int i = 0; i < n; i++) {
            Api.Suspect sp = sitSuspects.get(i);
            LinearLayout row = Skin.row(this);
            String who = sp.source == null || sp.source.length() == 0 ? "?" : sp.source;
            TextView nm = Skin.text(this, who, Skin.WARN, 12);
            nm.setSingleLine(true);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(nm, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView cmd = Skin.mono(this, sp.root == null ? "" : sp.root, Skin.DIM);
            row.addView(cmd);
            sitThreatBox.addView(row, rowLp());
            if (sp.detail != null && sp.detail.length() > 0) {
                TextView d = Skin.text(this, sp.detail, 0xFF6B7280, 10);
                d.setMaxLines(2);
                d.setEllipsize(android.text.TextUtils.TruncateAt.END);
                sitThreatBox.addView(d);
            }
        }
        if (sitSuspects.size() > n) {
            sitThreatBox.addView(Skin.text(this, "还有 " + (sitSuspects.size() - n) + " 条…",
                    Skin.DIM, 10));
        }
    }

    /** 注入自检：先给一句总账，再只列被关掉的条目（全开时不占地方）。 */
    private void paintMixins() {
        if (sitMixinBox == null) {
            return;
        }
        sitMixinBox.removeAllViews();
        if (sitMixins.isEmpty()) {
            sitMixinBox.addView(Skin.text(this, "读不到注入清单（旧 mod 或服务端模式）",
                    Skin.DIM, 11));
            return;
        }
        int off = 0;
        for (int i = 0; i < sitMixins.size(); i++) {
            if (sitMixins.get(i).off) {
                off++;
            }
        }
        int total = sitMixins.size();
        sitMixinBox.addView(Skin.text(this,
                off == 0 ? ("全部 " + total + " 条在线") : (off + " / " + total + " 条被关"),
                off == 0 ? Skin.GOOD : Skin.BAD, 12));
        for (int i = 0; i < sitMixins.size(); i++) {
            Api.Mixin m = sitMixins.get(i);
            if (!m.off) {
                continue;
            }
            sitMixinBox.addView(Skin.dot(this, false, m.id), rowLp());
        }
        if (off == 0) {
            sitMixinBox.addView(Skin.text(this, "注入面完整，防御判据不会被绕过", Skin.DIM, 10));
        }
    }

    /** 增量拉事件（since=sitEventSeq），失败静默（不打断页面）。 */
    private void loadSituationEvents() {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                try {
                    String raw = Api.events(sitEventSeq);
                    JSONObject o = new JSONObject(raw);
                    final long seq = o.optLong("seq", sitEventSeq);
                    final long lost = o.optLong("lost", 0);
                    JSONArray arr = o.optJSONArray("items");
                    final List<String> add = new ArrayList<String>();
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            String line = formatEvent(arr.optJSONObject(i));
                            if (line.length() > 0) {
                                add.add(line);
                            }
                        }
                    }
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            sitEventSeq = seq;
                            if (sitEventBox == null) {
                                return;
                            }
                            if (lost > 0) {
                                appendEvent("… 丢了 " + lost + " 条（刷太快）");
                            }
                            for (int i = 0; i < add.size(); i++) {
                                appendEvent(add.get(i));
                            }
                        }
                    });
                } catch (Throwable ignored) {
                    /* 允许：事件流是锦上添花，拉不到不影响战斗 */
                }
            }
        });
    }

    /** 追加一条事件，最多留 60 条（超出从顶部丢）。 */
    private void appendEvent(String line) {
        if (sitEventBox == null) {
            return;
        }
        // 【修1213】不在态势页却来了新事件 ⇒ tab 上点红点（回到该页即清）
        if (tab != TAB_SITUATION && !sitUnread) {
            sitUnread = true;
            buildTabs();
        }
        sitEvents.add(line);
        while (sitEvents.size() > 60) {
            sitEvents.remove(0);
        }
        while (sitEventBox.getChildCount() >= 60) {
            sitEventBox.removeViewAt(0);
        }
        TextView t = Skin.mono(this, line, 0xFF9AA7B8);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sitEventBox.addView(t);
    }

    private String formatEvent(JSONObject o) {
        if (o == null) {
            return "";
        }
        long ts = o.optLong("ts", 0L);
        String tag = o.optString("tag", "-");
        String detail = o.optString("detail", "");
        String clock;
        try {
            clock = new SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                    .format(new Date(ts));
        } catch (Throwable t) {
            clock = "--:--:--";
        }
        return clock + " " + tag + " " + detail;
    }

    /** 打包取证（GET /tb/forensics 会真的写 zip，故只在按钮里触发）。 */
    private void takeForensics() {
        Ui.toast(this, "正在打包…");
        Threads.run(new Runnable() {
            @Override
            public void run() {
                String path = null;
                String err = null;
                try {
                    path = Api.forensics();
                } catch (Throwable t) {
                    err = t.getMessage() == null ? String.valueOf(t) : t.getMessage();
                }
                final String fp = path;
                final String fe = err;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (fp == null) {
                            Ui.toast(OverlayService.this, "取证失败：" + fe);
                        } else {
                            Ui.toast(OverlayService.this, "已打包：" + fp);
                            appendEvent("取证包 " + fp);
                        }
                    }
                });
            }
        });
    }

    /** 仪表块（与 Skin.statTile 同样式，但把大数字 TextView 存起来供增量更新）。 */
    private LinearLayout sitTile(TextView[] arr, int idx, String label, int accent) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        GradientDrawable g = Skin.gradient(this, Skin.blend(accent, Skin.CARD, 30), Skin.CARD, 14);
        g.setStroke(Math.max(1, Skin.dp(this, 1)), Skin.blend(accent, Skin.LINE, 40));
        box.setBackground(g);
        box.setPadding(Skin.dp(this, 6), Skin.dp(this, 9), Skin.dp(this, 6), Skin.dp(this, 9));

        TextView v = new TextView(this);
        v.setText("—");
        v.setTextColor(accent);
        v.setTextSize(17);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        box.addView(v);
        if (arr != null && idx >= 0 && idx < arr.length) {
            arr[idx] = v;
        }

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(Skin.DIM);
        l.setTextSize(10);
        l.setGravity(Gravity.CENTER);
        l.setSingleLine(true);
        l.setPadding(0, Skin.dp(this, 3), 0, 0);
        box.addView(l);
        return box;
    }

    private void setTile(TextView[] arr, int i, String s) {
        if (arr == null || i < 0 || i >= arr.length || arr[i] == null) {
            return;
        }
        arr[i].setText(s);
    }

    /** 保留 1 位小数（TPS）。 */
    private static String two(double v) {
        return String.format(java.util.Locale.US, "%.1f", v);
    }

    /**
     * 【修1212】方位雷达：自绘。上=正前，右=+90°，环距按最大 48 格归一。
     *
     * <p>用自绘而不是塞一堆 TextView：20 个点在 196dp 的方块里用绝对定位会互相压字，
     * 而且每轮刷新要新建 20 个 View。Canvas 一次 draw 就够。
     */
    private final class RadarView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<Api.RadarItem> items = new ArrayList<Api.RadarItem>();

        RadarView() {
            super(OverlayService.this);
        }

        void setItems(List<Api.RadarItem> l) {
            items.clear();
            if (l != null) {
                items.addAll(l);
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float cx = w / 2f;
            float cy = h / 2f;
            float r = Math.min(w, h) / 2f - Skin.dp(OverlayService.this, 14);
            if (r <= 0) {
                return;
            }

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, Skin.dp(OverlayService.this, 1)));
            paint.setColor(0xFF232B38);
            for (int i = 1; i <= 3; i++) {
                c.drawCircle(cx, cy, r * i / 3f, paint);
            }
            c.drawLine(cx, cy - r, cx, cy + r, paint);
            c.drawLine(cx - r, cy, cx + r, cy, paint);

            // 前方扇区（±55°）
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x1422D3EE);
            c.drawArc(new android.graphics.RectF(cx - r, cy - r, cx + r, cy + r),
                    -145f, 110f, true, paint);

            // 自己
            paint.setColor(0xFF22D3EE);
            c.drawCircle(cx, cy, Math.max(2f, Skin.dp(OverlayService.this, 3)), paint);

            float maxD = 16f;
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).dist > maxD) {
                    maxD = (float) items.get(i).dist;
                }
            }
            maxD = Math.min(48f, Math.max(16f, maxD));

            for (int i = 0; i < items.size(); i++) {
                Api.RadarItem it = items.get(i);
                double rad = Math.toRadians(it.yaw);
                float rr = (float) (Math.min(it.dist, maxD) / maxD) * r;
                float x = cx + (float) (Math.sin(rad) * rr);
                float y = cy - (float) (Math.cos(rad) * rr);
                boolean ply = it.player;
                paint.setColor(ply ? 0xFFFBBF24 : 0xFF8B98A9);
                c.drawCircle(x, y, Math.max(2f, Skin.dp(OverlayService.this, ply ? 4 : 2)), paint);
                if (ply) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setColor(0x66FBBF24);
                    c.drawCircle(x, y, Math.max(4f, Skin.dp(OverlayService.this, 7)), paint);
                    paint.setStyle(Paint.Style.FILL);
                }
            }

            paint.setColor(0xFF7D8A9B);
            paint.setTextSize(Skin.dp(OverlayService.this, 9));
            c.drawText("前", cx - Skin.dp(OverlayService.this, 5), cy - r + Skin.dp(OverlayService.this, 5), paint);
            c.drawText("后", cx - Skin.dp(OverlayService.this, 5), cy + r - Skin.dp(OverlayService.this, 2), paint);
            c.drawText("左", cx - r + Skin.dp(OverlayService.this, 2), cy + Skin.dp(OverlayService.this, 4), paint);
            c.drawText("右", cx + r - Skin.dp(OverlayService.this, 13), cy + Skin.dp(OverlayService.this, 4), paint);
        }
    }

    /**
     * 【修1211】攻防调节页（美化版）：渐变头部 + 攻击模式按钮卡 + 搜索 + 分组卡片。
     *
     * <p>数据仍由 {@code /tb/tune/schema} 驱动（199 项），这里只重排视觉：
     * 头部给"当前项数/生效方式"，中间是打击模式（3 选 1）与攻击形态（7 套组合），
     * 下面才是逐项微调——先给"一键到位"，再给"细调"，符合实战操作顺序。
     */
    private void renderTune() {
        if (contentBox == null) {
            return;
        }
        uiBarBox = null;
        uiListBox = null;
        fixedSummary = null;
        contentBox.removeAllViews();
        loadFav();

        TextView refresh = Skin.pill(this, "↻ 刷新", false, Skin.CYAN,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        tuneSchemaAt = 0L;
                        loadTuneSchema();
                    }
                });
        contentBox.addView(Skin.header(this, "剑 · 攻防调节",
                        tuneItems.isEmpty() ? "读取清单中…"
                                : ("共 " + tuneItems.size() + " 项 · 改完当帧生效"),
                        Skin.CYAN, refresh),
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));

        // 【修1212】方案槽 + 撤销
        buildTuneToolbar();
        // 攻击模式按钮（打击模式 + 攻击形态）
        buildPresetCard();
        // 【修1212】收藏置顶
        buildFavCard();
        // 【修1226】靶场：生成/清除可调防御靶子
        buildDummyCard();

        // 搜索
        final EditText se = new EditText(this);
        se.setSingleLine(true);
        se.setHint("🔍 搜索：攻击距离 / 护盾 / 时停…");
        se.setTextSize(12);
        se.setTextColor(Skin.TXT);
        se.setHintTextColor(Skin.DIM);
        se.setText(tuneQuery);
        se.setPadding(Skin.dp(this, 10), Skin.dp(this, 7), Skin.dp(this, 10), Skin.dp(this, 7));
        se.setBackground(Skin.outline(this, Skin.INNER, 12, Skin.LINE));
        se.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                tuneQuery = s == null ? "" : s.toString();
                renderTuneList();
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Skin.dp(this, 8);
        contentBox.addView(se, slp);

        tuneListBox = new LinearLayout(this);
        tuneListBox.setOrientation(LinearLayout.VERTICAL);
        contentBox.addView(tuneListBox);
        renderTuneList();

        // 首次进入（或刚点刷新）拉一次；失败就留在兜底项
        if (tuneItems.isEmpty() && System.currentTimeMillis() - tuneSchemaAt > 2500L) {
            tuneSchemaAt = System.currentTimeMillis();
            loadTuneSchema();
        }
    }

    /**
     * 【修1211】攻击模式按钮卡：M 组=打击模式（单选三态），F 组=攻击形态（一键组合）。
     * 选中项用主题色填充，点击即下发；失败/成功都有 toast。
     */
    /**
     * 【修1212】调节页工具条：方案 A/B/C（点=应用，长按=保存当前）+ 撤销上一步。
     *
     * <p>方案存在 {@link Store}（/FCL/tb-console.conf），不占 schema、不需要 mod 配合；
     * 应用走 {@code /tb/tune/bulk} 一次写完，避免 200 项逐条发请求的半成品状态。
     */
    /** 【修1226】靶场卡片：生成/清除靶子 + 防御参数快捷预设。防御滑杆在下方 H 组里调。 */
    private void buildDummyCard() {
        LinearLayout card = Skin.glass(this, contentBox, Skin.GOOD);
        card.addView(Skin.cardHead(this, "靶场 · 防御靶子",
                "打靶自动列伤害/统计；下方「靶场」组可调血量/护甲/免伤/免死", Skin.GOOD, null));
        LinearLayout row = Skin.row(this);
        TextView spawn = Skin.pill(this, "＋ 生成靶子", false, Skin.GOOD,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { runDummy("spawn"); }
                });
        row.addView(spawn, weight(0, 2, true));
        TextView clear = Skin.pill(this, "✕ 清除靶子", false, Skin.BAD,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { runDummy("clear"); }
                });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = Skin.dp(this, 6);
        row.addView(clear, lp);
        card.addView(row, rowLp());
        // 三个快捷防御预设
        LinearLayout row2 = Skin.row(this);
        String[] presets = {"脆皮", "标准", "无敌", "剑御"};
        int[] acc = {Skin.WARN, Skin.CYAN, Skin.BAD, Skin.VIOLET};
        for (int i = 0; i < presets.length; i++) {
            final String name = presets[i];
            TextView b = Skin.pill(this, name, false, acc[i], new View.OnClickListener() {
                @Override public void onClick(View v) { applyDummyPreset(name); }
            });
            row2.addView(b, weight(i, 4, i < 3));
        }
        card.addView(row2, rowLp());
    }

    /** 异步执行靶子生成/清除。 */
    private void runDummy(final String action) {
        Threads.run(new Runnable() {
            @Override public void run() {
                final String raw = BridgeClient.dummy(action);
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (raw != null && raw.contains("\"ok\":true")) {
                            Ui.toast(OverlayService.this,
                                    "spawn".equals(action) ? "靶子已生成（面前 2 格）" : "靶子已清除");
                        } else {
                            Ui.toast(OverlayService.this, "操作失败：桥未连接或无玩家在线");
                        }
                    }
                });
            }
        });
    }

    /** 靶子防御快捷预设：一次写多个 dummy* 键。 */
    private void applyDummyPreset(String name) {
        String hp, armor, inv, nodeath, regen;
        String ward;
        if ("脆皮".equals(name)) {
            hp = "1"; armor = "0"; inv = "0"; nodeath = "0"; regen = "0"; ward = "0";
        } else if ("无敌".equals(name)) {
            hp = "10000"; armor = "100"; inv = "1"; nodeath = "1"; regen = "100"; ward = "0";
        } else if ("剑御".equals(name)) {
            hp = "100"; armor = "0"; inv = "0"; nodeath = "0"; regen = "0"; ward = "1";
        } else {
            hp = "100"; armor = "0"; inv = "0"; nodeath = "0"; regen = "0"; ward = "0";
        }
        String body = "dummyHealth=" + hp + "&dummyArmor=" + armor
                + "&dummyInvulnerable=" + inv + "&dummyNoDeath=" + nodeath
                + "&dummyRegen=" + regen + "&dummySwordWard=" + ward;
       Threads.run(new Runnable() {
            @Override public void run() {
                final String raw = BridgeClient.tuneBulk(body);
                handler.post(new Runnable() {
                    @Override public void run() {
                        Ui.toast(OverlayService.this, "靶子预设「" + name + "」已应用");
                        renderTune();
                    }
                });
            }
        });
    }

        private void buildTuneToolbar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        final String[] slots = {"A", "B", "C"};
        for (int i = 0; i < slots.length; i++) {
            final String slot = slots[i];
            boolean has = Store.get("profile" + slot, "").length() > 0;
            TextView b = Skin.pill(this, "方案" + slot, has, Skin.VIOLET,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            applyProfile(slot);
                        }
                    });
            b.setLongClickable(true);
            b.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    saveProfile(slot);
                    return true;
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = Skin.dp(this, 4);
            bar.addView(b, lp);
        }
        if (lastUndoKey != null) {
            TextView u = Skin.pill(this, "↶ 撤销", false, Skin.WARN,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            if (lastUndoKey == null) {
                                return;
                            }
                            undoing = true;
                            tuneKey(lastUndoKey, lastUndoValue);
                            undoing = false;
                            lastUndoKey = null;
                            Ui.toast(OverlayService.this, "已撤销上一步");
                            renderTune();
                        }
                    });
            bar.addView(u);
        }
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Skin.dp(this, 6);
        contentBox.addView(bar, bp);
        contentBox.addView(Skin.text(this, "点=应用方案，长按=把当前配置存进该槽", Skin.DIM, 10));
    }

    /** 【修1212】收藏置顶：常用的 8 项钉在顶部，省得每次搜索。 */
    private void buildFavCard() {
        if (tuneFav.isEmpty()) {
            return;
        }
        LinearLayout card = Skin.glass(this, contentBox, Skin.WARN);
        card.addView(Skin.cardHead(this, "常用手段", "★ 长按行可移出", Skin.WARN, null));
        int n = 0;
        for (String k : tuneFav) {
            TuneItem it = findTune(k);
            if (it == null) {
                continue;
            }
            card.addView(buildTuneRow(it));
            n++;
        }
        if (n == 0) {
            card.addView(Skin.text(this, "收藏项在当前 mod 里找不到（可能已改名）", Skin.DIM, 10));
        }
    }

    private TuneItem findTune(String key) {
        if (key == null) {
            return null;
        }
        for (int i = 0; i < tuneItems.size(); i++) {
            if (key.equals(tuneItems.get(i).key)) {
                return tuneItems.get(i);
            }
        }
        for (int i = 0; i < TUNE_ITEMS.length; i++) {
            if (key.equals(TUNE_ITEMS[i].key)) {
                return TUNE_ITEMS[i];
            }
        }
        return null;
    }

    /** 从 Store 读收藏键（逗号分隔）。 */
    private void loadFav() {
        tuneFav.clear();
        String raw = Store.get("favKeys", "");
        if (raw.length() == 0) {
            return;
        }
        for (String k : raw.split(",")) {
            String t = k.trim();
            if (t.length() > 0) {
                tuneFav.add(t);
            }
        }
    }

    private void toggleFav(String key) {
        boolean add = !tuneFav.contains(key);
        if (add) {
            tuneFav.add(key);
        } else {
            tuneFav.remove(key);
        }
        StringBuilder sb = new StringBuilder();
        for (String k : tuneFav) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(k);
        }
        Store.put("favKeys", sb.toString());
        Ui.toast(this, add ? ("已收藏 " + key) : ("已移出 " + key));
        renderTune();
    }

    /** 把当前全部值（schema 201 项 + 打击模式）存进槽位。 */
    private void saveProfile(final String slot) {
        try {
            JSONObject o = new JSONObject();
            for (Map.Entry<String, String> e : schemaValues.entrySet()) {
                o.put(e.getKey(), e.getValue());
            }
            if (tuneMode != null && tuneMode.length() > 0) {
                o.put("leftClickMode", tuneMode);
            }
            Store.put("profile" + slot, o.toString());
            Ui.toast(this, "已保存方案" + slot + "（" + o.length() + " 项）");
            renderTune();
        } catch (Throwable t) {
            Ui.toast(this, "保存失败：" + t);
        }
    }

    /** 应用槽位：整包一次 bulk 写。 */
    private void applyProfile(final String slot) {
        String raw = Store.get("profile" + slot, "");
        if (raw.length() == 0) {
            Ui.toast(this, "方案" + slot + " 是空的：长按保存当前配置");
            return;
        }
        try {
            JSONObject o = new JSONObject(raw);
            final StringBuilder body = new StringBuilder();
            java.util.Iterator<String> it = o.keys();
            int n = 0;
            while (it.hasNext()) {
                String k = it.next();
                String v = o.optString(k, null);
                if (k.length() == 0 || v == null) {
                    continue;
                }
                if (body.length() > 0) {
                    body.append('&');
                }
                body.append(urlEnc(k)).append('=').append(urlEnc(v));
                n++;
            }
            if (n == 0) {
                Ui.toast(this, "方案" + slot + " 没有可写项");
                return;
            }
            Ui.toast(this, "应用方案" + slot + "（" + n + " 项）…");
            Threads.run(new Runnable() {
                @Override
                public void run() {
                    final String r = BridgeClient.tuneBulk(body.toString());
                    final boolean ok = BridgeClient.okTrue(r);
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (r == null) {
                                Ui.toast(OverlayService.this, "桥没连通，方案未应用");
                            } else if (!ok) {
                                Ui.toast(OverlayService.this,
                                        "方案" + slot + " 失败：" + BridgeClient.failText(r));
                            } else {
                                Ui.toast(OverlayService.this, "方案" + slot + " 已应用");
                                tuneSchemaAt = 0L;
                                loadTuneSchema();
                            }
                        }
                    });
                }
            });
        } catch (Throwable t) {
            Ui.toast(this, "方案读取失败：" + t);
        }
    }

    private static String urlEnc(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Throwable t) {
            return s == null ? "" : s;
        }
    }

    /** 【修1212】总闸组（会削掉整条防线）需要二次确认，避免误触。 */
    private boolean isDangerKey(String key) {
        if (key == null) {
            return false;
        }
        for (int i = 0; i < tuneItems.size(); i++) {
            TuneItem it = tuneItems.get(i);
            if (key.equals(it.key)) {
                return it.group != null && it.group.contains("总闸");
            }
        }
        return false;
    }

    /** 【20261224】模式显示名：只认“处决/改血”，兼容旧枚举名（HEALTH_ONLY/HEALTH_PIN）。 */
    private String modeLabel(String m) {
        if (m == null || m.length() == 0) {
            return "";
        }
        if (m.startsWith("EXECUTE")) {
            return "处决";
        }
        if (m.startsWith("HEALTH_")) {
            return "改血";
        }
        return m;
    }

    /** 【修1212】悬浮球上显示当前打击模式，不开面板也能一眼看出在「处决」还是「改血」。 */
    private String ballModeText() {
        String m = tuneMode == null ? "" : tuneMode;
        if (m.startsWith("EXECUTE")) {
            return "处决";
        }
        if (m.startsWith("HEALTH_")) {
            return "改血";
        }
        return "TB";
    }

    private void buildPresetCard() {
        if (tunePresets.isEmpty()) {
            return;
        }
        LinearLayout card = Skin.glass(this, contentBox, Skin.VIOLET);
        card.addView(Skin.cardHead(this, "打击模式", "单选 · 决定剑怎么结算",
                Skin.GOOD, null));

        LinearLayout mrow = new LinearLayout(this);
        mrow.setOrientation(LinearLayout.HORIZONTAL);
        int mn = 0;
        for (final PresetItem p : tunePresets) {
            if (!"M".equals(p.group)) {
                continue;
            }
            boolean on = p.mode.length() > 0 && p.mode.equalsIgnoreCase(tuneMode);
            TextView b = Skin.pill(this, p.label, on, Skin.GOOD,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            applyTunePreset(p.name, p.label);
                        }
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = Skin.dp(this, 4);
            mrow.addView(b, lp);
            mn++;
        }
        if (mn > 0) {
            card.addView(mrow);
        }

        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Skin.dp(this, 10);
        LinearLayout formHead = Skin.cardHead(this, "攻击形态", "一键组合 · 可再微调",
                Skin.VIOLET, null);
        card.addView(formHead, hlp);

        LinearLayout line = null;
        int idx = 0;
        for (final PresetItem p : tunePresets) {
            if (!"F".equals(p.group)) {
                continue;
            }
            if (idx % 4 == 0) {
                line = new LinearLayout(this);
                line.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                llp.topMargin = Skin.dp(this, 4);
                card.addView(line, llp);
            }
            boolean on = p.name.equals(tunePresetName);
            TextView b = Skin.pill(this, p.label, on, Skin.VIOLET,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            applyTunePreset(p.name, p.label);
                        }
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = Skin.dp(this, 4);
            line.addView(b, lp);
            idx++;
        }
        // 最后一行补空位，保持四个等宽
        while (line != null && idx % 4 != 0) {
            line.addView(new View(this), new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            idx++;
        }

        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = Skin.dp(this, 6);
        card.addView(Skin.text(this, "点一下写入整组参数，不必逐项调；下面的列表用于微调。",
                Skin.DIM, 10), nlp);
    }

    /** 【修1211】应用预设并刷新（成功后重新拉 schema，让开关与高亮同步）。 */
    private void applyTunePreset(final String name, final String label) {
        Trace.log("tune", "预设 " + name);
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String r = BridgeClient.tunePreset(name);
                final boolean ok = BridgeClient.okTrue(r);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (r == null) {
                            Ui.toast(OverlayService.this, "桥没连通：" + label);
                        } else if (!ok) {
                            Ui.toast(OverlayService.this,
                                    "预设失败：" + BridgeClient.failText(r));
                        } else {
                            Ui.toast(OverlayService.this, "已应用：" + label);
                            tunePresetName = name;
                            loadTuneSchema();
                        }
                    }
                });
            }
        });
    }

    /** 拉 /tb/tune/schema（只读，不需要签名；旧 mod 返回 null）。 */
    private void loadTuneSchema() {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String raw = BridgeClient.tuneSchema();
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (raw != null) {
                            parseTuneSchema(raw);
                        }
                        if (tab == TAB_TUNE) {
                            renderTune();
                        }
                    }
                });
            }
        });
    }

    /** 解析 mod 下发的清单；同时把当前值灌进 schemaValues（± 步进从真值起步）。 */
    private void parseTuneSchema(String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            if (!o.optBoolean("ok", false)) {
                return;
            }
            JSONObject gnames = new JSONObject();
            JSONArray gs = o.optJSONArray("groups");
            if (gs != null) {
                for (int i = 0; i < gs.length(); i++) {
                    JSONObject g = gs.optJSONObject(i);
                    if (g != null) {
                        gnames.put(g.optString("c"), g.optString("n"));
                    }
                }
            }
            JSONArray arr = o.optJSONArray("items");
            if (arr == null || arr.length() == 0) {
                return;
            }
            List<TuneItem> list = new ArrayList<TuneItem>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) {
                    continue;
                }
                String k = it.optString("k", "");
                if (k.length() == 0) {
                    continue;
                }
                String code = it.optString("g", "A");
                String kind = it.optString("kind", "b");
                char kc = kind.length() > 0 ? kind.charAt(0) : 'b';
                list.add(new TuneItem(k, it.optString("n", k),
                        gnames.optString(code, code), kc,
                        it.optDouble("step", 0), it.optDouble("min", 0), it.optDouble("max", 1)));
                String v = it.optString("v", "");
                schemaValues.put(k, v);
                BOOL_CACHE.put(k, "true".equalsIgnoreCase(v) || "1".equals(v));
            }
            tuneItems.clear();
            tuneItems.addAll(list);
            // 【修1211】预设与当前模式
            List<PresetItem> plist = new ArrayList<PresetItem>();
            JSONArray ps = o.optJSONArray("presets");
            if (ps != null) {
                for (int i = 0; i < ps.length(); i++) {
                    JSONObject p = ps.optJSONObject(i);
                    if (p == null) {
                        continue;
                    }
                    plist.add(new PresetItem(p.optString("g", ""), p.optString("n", ""),
                            p.optString("l", ""), p.optString("d", ""), p.optString("m", "")));
                }
            }
            tunePresets.clear();
            tunePresets.addAll(plist);
            tuneMode = o.optString("mode", "");
            tunePresetName = o.optString("preset", "");
            tuneSchemaAt = System.currentTimeMillis();
            Trace.log("tune", "schema 载入 " + list.size() + " 项");
        } catch (Throwable t) {
            Trace.log("tune", "schema 解析失败：" + t);
        }
    }

    /** 按组渲染（组头可点折叠；搜索命中时强制展开）。 */
    /** 【修1211】按组渲染：每组一张卡片（顶部色条 + 可折叠标题），搜索时强制展开。 */
    private void renderTuneList() {
        if (tuneListBox == null) {
            return;
        }
        tuneListBox.removeAllViews();
        List<TuneItem> src = tuneItems.isEmpty()
                ? java.util.Arrays.asList(TUNE_ITEMS) : tuneItems;
        String q = tuneQuery == null ? "" : tuneQuery.trim().toLowerCase(java.util.Locale.ROOT);
        java.util.LinkedHashMap<String, List<TuneItem>> groups =
                new java.util.LinkedHashMap<String, List<TuneItem>>();
        for (TuneItem it : src) {
            if (q.length() > 0
                    && !it.label.toLowerCase(java.util.Locale.ROOT).contains(q)
                    && !it.key.toLowerCase(java.util.Locale.ROOT).contains(q)) {
                continue;
            }
            List<TuneItem> l = groups.get(it.group);
            if (l == null) {
                l = new ArrayList<TuneItem>();
                groups.put(it.group, l);
            }
            l.add(it);
        }
        if (groups.isEmpty()) {
            tuneListBox.addView(Skin.text(this, "没有匹配的手段", Skin.DIM, 11));
            return;
        }
        for (Map.Entry<String, List<TuneItem>> e : groups.entrySet()) {
            final String g = e.getKey();
            final List<TuneItem> list = e.getValue();
            // 【修1286】默认折叠：搜索时强制展开（要找的东西直接露出来），否则只有点开过的组才展开
            final boolean folded = q.length() == 0 && !tuneExpanded.contains(g);
            int on = 0;
            int bools = 0;
            for (TuneItem it : list) {
                if (it.kind == 'b') {
                    bools++;
                    if (isToggleOn(it.key, true)) {
                        on++;
                    }
                }
            }
            int accent = groupColor(g);
            LinearLayout card = Skin.glass(this, tuneListBox, accent);

            String head = (folded ? "▶ " : "▼ ") + g
                    + (bools > 0 ? "  " + on + "/" + bools : "")
                    + "  ·" + list.size();
            TextView h = Skin.head(this, head, accent);
            h.setTextSize(12);
            h.setPadding(0, Skin.dp(this, 2), 0, Skin.dp(this, 4));
            h.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (tuneExpanded.contains(g)) {
                        tuneExpanded.remove(g);
                    } else {
                        tuneExpanded.add(g);
                    }
                    renderTuneList();
                }
            });
            card.addView(h);
            if (!folded) {
                for (TuneItem it : list) {
                    card.addView(buildTuneRow(it), rowLp());
                }
            }
        }
    }

    /** 组 → 强调色。 */
    private int groupColor(String g) {
        if (g == null) {
            return Skin.VIOLET;
        }
        if (g.contains("攻击")) {
            return Skin.CYAN;
        }
        if (g.contains("防御")) {
            return Skin.GOOD;
        }
        if (g.contains("剑技")) {
            return Skin.VIOLET;
        }
        if (g.contains("压制")) {
            return Skin.WARN;
        }
        if (g.contains("总闸")) {
            return Skin.BAD;
        }
        return Skin.VIOLET;
    }

    /** 构造一行调节控件（布尔 / 数值 / 枚举）。 */
    /** 【修1211】一行控件：布尔=胶囊开关，数值=圆形 ±，枚举=分段。 */
    /**
     * 【修1212】一行控件：布尔=胶囊开关，数值=± 与可展开滑块，枚举=分段。
     * 长按整行 = 收藏/移出（收藏项会置顶到「常用」卡）。
     */
    private View buildTuneRow(final TuneItem it) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Skin.dp(this, 3), 0, Skin.dp(this, 3));
        row.setLongClickable(true);
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                toggleFav(it.key);
                return true;
            }
        });

        if (it.kind == 'b') {
            TextView lbl = Skin.text(this, it.label, Skin.TXT, 12);
            row.addView(lbl, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            final boolean[] st = new boolean[]{isToggleOn(it.key, true)};
            final TextView sw = capsuleSwitch(st[0]);
            sw.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st[0] = !st[0];
                    paintCapsule(sw, st[0]);
                    BOOL_CACHE.put(it.key, st[0]);
                    tuneKey(it.key, Boolean.toString(st[0]));
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Skin.dp(this, 54), Skin.dp(this, 24));
            lp.leftMargin = Skin.dp(this, 6);
            row.addView(sw, lp);
            wrap.addView(row);
            return wrap;
        }

        if (it.kind == 'e') {
            TextView lbl = Skin.text(this, it.label, Skin.TXT, 12);
            row.addView(lbl, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            final int cur = (int) Math.round(parseD(schemaValues.get(it.key), it.min));
            final java.util.List<TextView> segs = new java.util.ArrayList<TextView>();
            for (int v = (int) it.min; v <= (int) it.max; v++) {
                final int val = v;
                TextView seg = Skin.btn(this, String.valueOf(v), new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        tuneKey(it.key, String.valueOf(val));
                        for (int i = 0; i < segs.size(); i++) {
                            boolean on = (i + (int) it.min) == val;
                            segs.get(i).setTextColor(on ? Skin.CYAN : Skin.DIM);
                            segs.get(i).setBackground(on
                                    ? Skin.outline(OverlayService.this, 0x3322D3EE, 10, Skin.CYAN)
                                    : Skin.outline(OverlayService.this, Skin.INNER, 10, Skin.LINE));
                        }
                    }
                });
                seg.setTextColor(v == cur ? Skin.CYAN : Skin.DIM);
                if (v == cur) {
                    seg.setBackground(Skin.outline(this, 0x3322D3EE, 10, Skin.CYAN));
                }
                segs.add(seg);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        Skin.dp(this, 34), LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.leftMargin = Skin.dp(this, 3);
                row.addView(seg, lp);
            }
            wrap.addView(row);
            return wrap;
        }

        // 数值： label（占宽）  [−]  值  [＋]；点「值」展开滑块做粗调
        TextView lbl = Skin.text(this, it.label, Skin.TXT, 12);
        row.addView(lbl, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final double[] st = new double[]{parseD(schemaValues.get(it.key), it.min)};
        final TextView val = Skin.text(this, fmtNum(st[0], it.step), Skin.CYAN, 12);
        val.setGravity(Gravity.CENTER);
        final SeekBar sb = new SeekBar(this);
        sb.setMax(1000);
        int prog = it.max > it.min
                ? (int) Math.round((st[0] - it.min) / (it.max - it.min) * 1000.0) : 0;
        sb.setProgress(Math.max(0, Math.min(1000, prog)));
        sb.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) {
            sb.setProgressTintList(android.content.res.ColorStateList.valueOf(Skin.CYAN));
            sb.setThumbTintList(android.content.res.ColorStateList.valueOf(Skin.CYAN));
        }
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                double v = it.min + (it.max - it.min) * (p / 1000.0);
                if (it.step >= 1.0) {
                    v = Math.round(v);
                } else if (it.step > 0) {
                    v = Math.round(v / it.step) * it.step;
                }
                st[0] = clampD(v, it.min, it.max);
                val.setText(fmtNum(st[0], it.step));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                tuneKey(it.key, numStr(st[0]));
            }
        });
        val.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean show = sb.getVisibility() != View.VISIBLE;
                sb.setVisibility(show ? View.VISIBLE : View.GONE);
                val.setTextColor(show ? Skin.WARN : Skin.CYAN);
            }
        });
        TextView mb = Skin.btn(this, "−", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                st[0] = clampD(st[0] - it.step, it.min, it.max);
                val.setText(fmtNum(st[0], it.step));
                sb.setProgress((int) Math.round((st[0] - it.min)
                        / Math.max(1e-9, it.max - it.min) * 1000.0));
                tuneKey(it.key, numStr(st[0]));
            }
        });
        TextView pb = Skin.btn(this, "＋", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                st[0] = clampD(st[0] + it.step, it.min, it.max);
                val.setText(fmtNum(st[0], it.step));
                sb.setProgress((int) Math.round((st[0] - it.min)
                        / Math.max(1e-9, it.max - it.min) * 1000.0));
                tuneKey(it.key, numStr(st[0]));
            }
        });
        mb.setBackground(Skin.outline(this, Skin.INNER, 18, Skin.LINE));
        pb.setBackground(Skin.outline(this, Skin.INNER, 18, Skin.LINE));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                Skin.dp(this, 34), Skin.dp(this, 34));
        blp.leftMargin = Skin.dp(this, 4);
        row.addView(mb, blp);
        row.addView(val, new LinearLayout.LayoutParams(
                Skin.dp(this, 70), LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                Skin.dp(this, 34), Skin.dp(this, 34));
        plp.leftMargin = Skin.dp(this, 4);
        row.addView(pb, plp);

        wrap.addView(row);
        wrap.addView(sb, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Skin.dp(this, 30)));
        return wrap;
    }

    /** 胶囊开关：ON 绿底深字，OFF 深底灰字。 */
    private TextView capsuleSwitch(boolean on) {
        TextView t = new TextView(this);
        t.setTextSize(10);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(Skin.dp(this, 52));
        t.setMinHeight(Skin.dp(this, 24));
        t.setClickable(true);
        paintCapsule(t, on);
        return t;
    }

    private void paintCapsule(TextView t, boolean on) {
        t.setText(on ? "ON" : "OFF");
        t.setTextColor(on ? 0xFF07120C : Skin.DIM);
        GradientDrawable g = Skin.round(this, on ? Skin.GOOD : Skin.INNER, 12);
        g.setStroke(Math.max(1, Skin.dp(this, 1)), on ? Skin.GOOD : Skin.LINE);
        t.setBackground(g);
    }

    /** 【修1201】调一个键（走 /tb/tune 受控通道，校验回执 ok:true）。 */
    private void tuneKey(final String key, final String value) {
        // 【修1212】总闸组二次确认（2500ms 内再点一次才真写）
        if (isDangerKey(key)) {
            long now = System.currentTimeMillis();
            if (!key.equals(armedDanger) || now - armedAt > 2500L) {
                armedDanger = key;
                armedAt = now;
                Ui.toast(this, "⚠ 总闸项，再点一次确认：" + key);
                return;
            }
        }
        armedDanger = null;
        // 【修1212】记旧值供撤销（批量/预设不走这里，只记单项）
        if (!undoing) {
            String before = schemaValues.get(key);
            if (before != null && !before.equals(value)) {
                lastUndoKey = key;
                lastUndoValue = before;
            }
        }
        Trace.log("tune", "调节 " + key + "=" + value);
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String r = BridgeClient.tune(key, value);
                final boolean ok = BridgeClient.okTrue(r);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (r == null) {
                            Ui.toast(OverlayService.this, "桥没连通：" + key);
                        } else if (!ok) {
                            Ui.toast(OverlayService.this,
                                    "调节失败：" + key + "｜" + BridgeClient.failText(r));
                        } else {
                            schemaValues.put(key, value);
                            Ui.toast(OverlayService.this, key + " ⇒ " + value);
                        }
                    }
                });
            }
        });
    }

    private static double parseD(String s, double def) {
        if (s == null) {
            return def;
        }
        try {
            return Double.parseDouble(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static double clampD(double v, double min, double max) {
        return v < min ? min : (v > max ? max : v);
    }

    private static String fmtNum(double v, double step) {
        if (step >= 1.0 && Math.abs(v - Math.round(v)) < 1e-6) {
            return String.valueOf(Math.round(v));
        }
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    private static String numStr(double v) {
        if (Math.abs(v - Math.round(v)) < 1e-6) {
            return String.valueOf(Math.round(v));
        }
        return String.valueOf(v);
    }

    /**
     * 【修1201】攻防调节项元数据：key 与 mod 的 {@code BaneBridgeCore.TUNE_KEYS} 一一对应。
     * kind：'b'=布尔开关，'d'=浮点数值，'i'=整型数值，'e'=枚举(0..max)。step=0 表示无步进。
     */
    /** 【修1211】攻击模式预设项（来自 schema.presets）。 */
    private static final class PresetItem {
        final String group;
        final String name;
        final String label;
        final String desc;
        final String mode;

        PresetItem(String group, String name, String label, String desc, String mode) {
            this.group = group;
            this.name = name;
            this.label = label;
            this.desc = desc;
            this.mode = mode;
        }
    }

    private static final class TuneItem {
        final String key;
        final String label;
        final String group;
        final char kind;
        final double step;
        final double min;
        final double max;

        TuneItem(String key, String label, String group, char kind,
                 double step, double min, double max) {
            this.key = key;
            this.label = label;
            this.group = group;
            this.kind = kind;
            this.step = step;
            this.min = min;
            this.max = max;
        }
    }

    private static final String G_ATK = "剑 · 攻击";
    private static final String G_DEF = "剑 · 防御";
    private static final String G_TECH = "技术手段";

    /** 【修1201】调节项清单（顺序即 UI 顺序）。 */
    private static final TuneItem[] TUNE_ITEMS = {
            // —— 剑的攻击 ——
            new TuneItem("combatMaster", "总攻开关", G_ATK, 'b', 0, 0, 1),
            new TuneItem("leftClickKill", "左键斩杀", G_ATK, 'b', 0, 0, 1),
            new TuneItem("preemptAssault", "先制打击", G_ATK, 'b', 0, 0, 1),
            new TuneItem("attackRange", "攻击距离", G_ATK, 'd', 1, 0, 256),
            new TuneItem("sweepRange", "横扫距离", G_ATK, 'd', 1, 0, 64),
            new TuneItem("swordTierDamage", "剑阶伤害", G_ATK, 'd', 1, 0, 1000),
            new TuneItem("chainKill", "连锁斩杀", G_ATK, 'b', 0, 0, 1),
            new TuneItem("chainRange", "连锁距离", G_ATK, 'd', 1, 0, 64),
            new TuneItem("lifesteal", "攻击吸血", G_ATK, 'b', 0, 0, 1),
            new TuneItem("zeroCooldown", "零冷却", G_ATK, 'b', 0, 0, 1),
            new TuneItem("swordSweep", "挥剑横扫", G_ATK, 'b', 0, 0, 1),
            new TuneItem("swordStall", "时停(定身)", G_ATK, 'b', 0, 0, 1),
            new TuneItem("swordRightClickAll", "右键群体", G_ATK, 'b', 0, 0, 1),
            new TuneItem("swordRightClickPower", "右键强度", G_ATK, 'i', 1, 0, 100),
            // —— 剑的防御 ——
            new TuneItem("damageMode", "伤害模式", G_DEF, 'e', 0, 0, 2),
            new TuneItem("goldenNoDeath", "金身不死", G_DEF, 'b', 0, 0, 1),
            new TuneItem("goldenTwinGuard", "金身双影子", G_DEF, 'b', 0, 0, 1),
            new TuneItem("bodyProofGuard", "函数体完整性", G_DEF, 'b', 0, 0, 1),
            new TuneItem("immuneDamage", "免伤", G_DEF, 'b', 0, 0, 1),
            new TuneItem("immuneDeath", "免死", G_DEF, 'b', 0, 0, 1),
            new TuneItem("shieldPoints", "护盾上限", G_DEF, 'd', 10, 0, 10000),
            new TuneItem("shieldRegen", "护盾回充", G_DEF, 'd', 1, 0, 1000),
            new TuneItem("swordPactSeconds", "剑契时长(秒)", G_DEF, 'd', 5, 0, 3600),
            new TuneItem("swordParry", "剑格挡", G_DEF, 'b', 0, 0, 1),
            new TuneItem("swordParryJustSeconds", "格挡窗口(秒)", G_DEF, 'd', 0.1, 0, 5),
            new TuneItem("regenPerTick", "每tick回血", G_DEF, 'd', 0.1, 0, 100),
            // —— 技术手段 ——
            new TuneItem("swordFlight", "持剑飞行", G_TECH, 'b', 0, 0, 1),
            new TuneItem("counterLevel", "反制等级", G_TECH, 'i', 1, 0, 4),
    };

    /** 开关状态缓存（UI 只做"点一下取反"，真实值以桥回执为准）。 */
    private static final java.util.Map<String, Boolean> BOOL_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();

    private static boolean readBoolCached(String key, boolean fallback) {
        Boolean v = BOOL_CACHE.get(key);
        return v == null ? fallback : v.booleanValue();
    }

    /** 危险动作二次确认：4 秒内再点一次才真发。 */
    private void confirmDanger(String cmd, String label) {
        if (cmd.equals(armedDanger) && System.currentTimeMillis() - armedAt < 4000L) {
            armedDanger = null;
            exec(cmd);
            return;
        }
        armedDanger = cmd;
        armedAt = System.currentTimeMillis();
        Trace.log("panel", "危险动作预备 " + cmd);
        Ui.toast(this, "再点一次确认「" + label + "」");
        if (tab == TAB_QUICK) {
            renderQuick(new BridgeClient.State(), ledgerRaw);
        }
    }

    /** 【修838】panic 的二次确认：4 秒内点两次才真执行。 */
    private void confirmPanic() {
        if ("panic".equals(armedDanger) && System.currentTimeMillis() - armedAt < 4000L) {
            armedDanger = null;
            Trace.log("panel", "panic 二次确认 → 执行");
            Threads.run(new Runnable() {
                @Override
                public void run() {
                    // 【修1025-APK】K2/K8：mod 封条会拒 safeMode/mixinAttack/clientHooks 三步，
                    //   旧版固定报"panic 已执行（全部停干预）"⇒ 假成功。现在按真实成功数提示。
                    final java.util.List<Panic.Step> steps = Panic.runSteps();
                    final String r = Panic.render(steps);
                    int ok = 0;
                    for (Panic.Step st : steps) {
                        if (st.ok) {
                            ok++;
                        }
                    }
                    final int fok = ok;
                    final int ftotal = steps.size();
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            Ui.toast(OverlayService.this, "panic：" + fok + "/" + ftotal
                                    + " 步生效" + (fok < ftotal ? "（其余被 mod 封条拒绝，详见日志）" : ""));
                            Trace.log("overlay", "panic: " + r.replace('\n', ' '));
                            if (panelShown) {
                                refreshQuick();
                            }
                        }
                    });
                }
            });
            return;
        }
        armedDanger = "panic";
        armedAt = System.currentTimeMillis();
        Trace.log("panel", "panic 预备（等第二次确认）");
        Ui.toast(this, "再点一次确认「panic · 全部停干预」");
        if (tab == TAB_QUICK) {
            renderQuick(new BridgeClient.State(), ledgerRaw);
        }
    }

    private String oneLine(String raw) {
        if (raw == null) {
            return "（读取中…）";
        }
        try {
            org.json.JSONArray arr = new org.json.JSONObject(raw).optJSONArray("lines");
            if (arr == null || arr.length() == 0) {
                return "（空）";
            }
            return String.valueOf(arr.opt(arr.length() - 1));
        } catch (Throwable t) {
            return "（读取失败）";
        }
    }

    // ------------------------------------------------------------------ 台账

    private void loadLedger() {
        if (contentBox == null) {
            return;
        }
        uiBarBox = null;
        uiListBox = null;
        contentBox.removeAllViews();
        contentBox.addView(Skin.text(this, "读取台账…", Skin.DIM, 11));
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String raw = BridgeClient.ledger(30);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (contentBox == null) {
                            return;
                        }
                        ledgerRaw = raw;
                        contentBox.removeAllViews();
                        contentBox.addView(Skin.section(OverlayService.this, "最近 30 条动作", Skin.CYAN));
                        contentBox.addView(Skin.mono(OverlayService.this, renderLedger(raw, 30), Skin.DIM));
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ 剑界面

    private void loadUiPages() {
        if (contentBox == null) {
            return;
        }
        contentBox.removeAllViews();
        // 【修778】先用手上的页清单立刻画出页签（桥断/慢也能翻页），再异步刷新
        if (!uiPages.isEmpty()) {
            buildPageGrid();
            loadUiPage(uiPage);
        } else {
            contentBox.addView(Skin.text(this, "读取页清单…", Skin.DIM, 11));
        }
        Threads.run(new Runnable() {
            @Override
            public void run() {
                String err = null;
                List<Api.Page> pages = new ArrayList<Api.Page>();
                try {
                    pages = Api.uiPages();
                } catch (Throwable t) {
                    err = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage());
                }
                final String ferr = err;
                final List<Api.Page> list = pages;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (contentBox == null) {
                            return;
                        }
                        uiPages = list;
                        if (!uiInitialized && list.size() > 0) {
                            uiInitialized = true;
                            for (Api.Page pg : list) {
                                String n = (pg.full + pg.shortName);
                                if (n.contains("剑")) {
                                    uiPage = pg.index;
                                    break;
                                }
                            }
                        }
                        contentBox.removeAllViews();
                        if (ferr != null) {
                            contentBox.addView(Skin.text(OverlayService.this, ferr, Skin.BAD, 11));
                            return;
                        }
                        buildPageGrid();
                        loadUiPage(uiPage);
                    }
                });
            }
        });
    }


    /**
     * 【修779】剑界面拆成"页签区 + 控件区"两块。
     *
     * <p>1.4.8 把页签画在 contentBox 顶层，而 `loadUiPage()` 开头 `contentBox.removeAllViews()`
     * 又把页签一起清掉了 —— 所以界面上只看得到控件、换不了页。
     */
    private void ensureSwordLayout() {
        if (contentBox == null) {
            return;
        }
        if (uiBarBox != null && uiBarBox.getParent() == contentBox) {
            return;
        }
        contentBox.removeAllViews();
        uiBarBox = new LinearLayout(this);
        uiBarBox.setOrientation(LinearLayout.VERTICAL);
        contentBox.addView(uiBarBox, LayoutKit.matchWidth());
        uiListBox = new LinearLayout(this);
        uiListBox.setOrientation(LinearLayout.VERTICAL);
        contentBox.addView(uiListBox, LayoutKit.matchWidth());
    }

    /** 用缓存的页清单重绘页签网格（不请求网络；切页时调用）。 */
    private void buildPageGrid() {
        if (contentBox == null) {
            return;
        }
        ensureSwordLayout();
        uiBarBox.removeAllViews();
        uiBarBox.addView(Skin.text(this, "共 " + uiPages.size() + " 页 ｜ 当前第 "
                + (uiPage + 1) + " 页（" + pageName(uiPages, uiPage) + "）", Skin.DIM, 11));
        // 【修1025-APK】K9/P2-4：mod 修952 起 /tb/ui/set 永久 403（ui-set-disabled），
        //   本页只读展示；写值请用游戏内 K 界面。旧版画成可点开关，点了必然失败。
        uiBarBox.addView(Skin.text(this,
                "只读：/tb/ui/set 已被 mod 关闭（ui-set-disabled），改值请用游戏内 K 界面",
                Skin.WARN, 10));
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        int per = 4;
        LinearLayout prow = null;
        for (int i = 0; i < uiPages.size(); i++) {
            if (i % per == 0) {
                prow = new LinearLayout(this);
                prow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                rp.topMargin = Skin.dp(this, 3);
                grid.addView(prow, rp);
            }
            final Api.Page pg = uiPages.get(i);
            boolean on = pg.index == uiPage;
            TextView b = Skin.btn(this, pg.shortName.length() > 0 ? pg.shortName : pg.full,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            Trace.log("sword", "切页 → " + pg.index + " " + pg.shortName);
                            uiPage = pg.index;
                            buildPageGrid();
                            loadUiPage(pg.index);
                        }
                    });
            b.setTextSize(11);
            b.setSingleLine(true);
            if (on) {
                b.setTextColor(Skin.VIOLET);
                GradientDrawable bg = Skin.gradient(this, 0x55A78BFA, 0x1FA78BFA, 10);
                bg.setStroke(Skin.dp(this, 1), Skin.VIOLET);
                b.setBackground(bg);
                b.setShadowLayer(6f, 0f, 0f, 0x66A78BFA);
            } else {
                b.setTextColor(Skin.DIM);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = Skin.dp(this, 3);
            prow.addView(b, lp);
        }
        uiBarBox.addView(grid);
    }

    static String pageName(List<Api.Page> list, int index) {
        for (Api.Page p : list) {
            if (p.index == index) {
                return p.shortName.length() > 0 ? p.shortName : p.full;
            }
        }
        return String.valueOf(index);
    }

    private void loadUiPage(final int page) {
        loadUiPage(page, "");
    }

    private void loadUiPage(final int page, final String keyword) {
        if (contentBox == null) {
            return;
        }
        ensureSwordLayout();
        uiListBox.removeAllViews();
        final android.widget.EditText kw = Skin.multiline(this, "在本页搜索控件名（如 剑 / 免伤 / 回血）");
        kw.setMinLines(1);
        kw.setSingleLine(true);
        kw.setText(keyword);
        // 【修1025-APK】K7：点输入框时把面板窗口临时切成可聚焦，否则 IME 永远弹不出来。
        kw.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPanelImeFocus(true);
            }
        });
        uiListBox.addView(kw, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Skin.dp(this, 44)));
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.addView(Skin.btn(this, "搜索本页", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String k = String.valueOf(kw.getText()).trim();
                setPanelImeFocus(false);
                loadUiPage(page, k);
            }
        }), LayoutKit.weight(1f));
        searchRow.addView(Skin.btn(this, "收起键盘", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPanelImeFocus(false);
            }
        }), LayoutKit.weight(1f));
        uiListBox.addView(searchRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        uiListBox.addView(Skin.text(this, "读取控件…", Skin.DIM, 11));
        Threads.run(new Runnable() {
            @Override
            public void run() {
                String err = null;
                List<Api.UiItem> items = new ArrayList<Api.UiItem>();
                try {
                    items = Api.uiDump(page);
                } catch (Throwable t) {
                    err = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage());
                }
                final String ferr = err;
                final List<Api.UiItem> list = items;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (contentBox == null) {
                            return;
                        }
                        uiListBox.removeAllViews();
                        if (ferr != null) {
                            uiListBox.addView(Skin.text(OverlayService.this, ferr, Skin.BAD, 11));
                            return;
                        }
                        String k = keyword == null ? "" : keyword.toLowerCase();
                        int shown = 0;
                        for (final Api.UiItem it : list) {
                            if (k.length() > 0 && it.name != null
                                    && it.name.toLowerCase().indexOf(k) < 0) {
                                continue;
                            }
                            uiListBox.addView(renderItem(page, it));
                            shown++;
                        }
                        uiListBox.addView(Skin.text(OverlayService.this,
                                "本页 " + list.size() + " 项，显示 " + shown + " 项", Skin.DIM, 10));
                        if (shown == 0) {
                            uiListBox.addView(Skin.text(OverlayService.this,
                                    "（没有匹配项；换个关键词或换一页）", Skin.WARN, 11));
                        }
                    }
                });
            }
        });
    }

    /** 【修783】去掉 § 颜色码（mod 界面里的颜色标记，APK 里显示成乱码/空白）。 */
    static String clean(String s) {
        if (s == null) {
            return "";
        }
        return s.replaceAll("\u00A7.", "").trim();
    }

    /**
     * 【修1025-APK】K9/P2-4：剑界面**只读**渲染。
     *
     * <p>mod 修952 起 `/tb/ui/set` 永久 403（ui-set-disabled，见 BaneBridge.java:451-457），
     * 旧版这里画成可点的开关/滑条/枚举，点了只会得到"改不动"。现在只展示值，
     * 不再提供任何写操作；写值请用游戏内 K 界面。
     */
    private View renderItem(final int page, final Api.UiItem it) {
        final String label = clean(it.name);
        if ("cat".equals(it.kind)) {
            return label.length() == 0 ? Skin.line(this) : Skin.section(this, label, Skin.VIOLET);
        }
        if ("label".equals(it.kind)) {
            // 空标签在 mod 里是分隔行 —— 在 APK 里画成细线，比留白更清楚
            return label.length() == 0 ? Skin.line(this) : Skin.text(this, label, Skin.DIM, 10);
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // 【修1213】每行给一层极淡底 + 内边距，长列表不再"白字漂浮"
        row.setPadding(Skin.dp(this, 8), Skin.dp(this, 6), Skin.dp(this, 8), Skin.dp(this, 6));
        row.setBackground(Skin.round(this, 0x0AFFFFFF, 8));
        TextView name = Skin.text(this, label, Skin.TXT, 12);
        name.setSingleLine(true);
        row.addView(name, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if ("bool".equals(it.kind)) {
            boolean on = "true".equalsIgnoreCase(it.value);
            TextView st = Skin.tag(this, "", on ? "开" : "关", on ? Skin.GOOD : Skin.DIM);
            row.addView(st);
            return row;
        }
        if ("slider".equals(it.kind) || "enum".equals(it.kind)) {
            row.addView(Skin.text(this, it.value, Skin.CYAN, 12));
            return row;
        }
        if ("string".equals(it.kind)) {
            row.addView(Skin.text(this, it.value.length() > 16
                    ? it.value.substring(0, 16) + "…" : it.value, Skin.DIM, 11));
            return row;
        }
        if ("button".equals(it.kind)) {
            // 只保留"这里原本有个按钮"的信息，不提供点击（写面已关闭）。
            row.addView(Skin.text(this, (it.text.length() > 0 ? it.text : "执行")
                    + "（只读）", Skin.DIM, 11));
            return row;
        }
        row.addView(Skin.text(this, it.value, Skin.DIM, 11));
        return row;
    }

    // ------------------------------------------------------------------ 动作

    private void exec(final String cmd) {
        Trace.log("panel", "点击动作 " + cmd);
        Threads.run(new Runnable() {
            @Override
            public void run() {
                // 【修831】统一走 expandShort：修830 之后 /tb/exec 有白名单，
                //   直接发 "clear"/"kill"/"spawn" 这些短名会被 403 拒掉。
                final String real = Api.expandShort(cmd);
                // 【修1025-APK】K8/P2-2：请求前记台账基线，回执只认"新增行"（旧版拿旧行当新回执）。
                final String baseRaw = Api.ledgerBaseline();
                final int base = Api.countNeedle(real, baseRaw);
                final String r = BridgeClient.exec(real);
                final boolean ok = BridgeClient.okTrue(r);
                String receipt = null;
                if (ok) {
                    receipt = Api.waitReceipt(real, 2000, base);
                }
                final String frec = receipt;
                final String why = ok ? "" : BridgeClient.failText(r);
                Trace.log("panel", "动作结果 " + cmd + " => "
                        + (r == null ? "桥没连通" : (ok
                        ? (frec != null ? "已执行" : "已入队")
                        : "被拒：" + why)));
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (r == null) {
                            Ui.toast(OverlayService.this, "桥没连通");
                        } else if (!ok) {
                            // 【修1025-APK】K8：403/白名单拒绝必须明示，不能报"已入队"。
                            Ui.toast(OverlayService.this, "未执行：" + why);
                        } else if (frec != null) {
                            Ui.toast(OverlayService.this, "已执行：" + Api.expandShort(real));
                        } else {
                            Ui.toast(OverlayService.this, "已入队，台账还没出现");
                        }
                        if (tab == TAB_QUICK) {
                            refreshQuick();
                        }
                    }
                });
            }
        });
    }

    private void toggle(final String key, final boolean on) {
        Trace.log("panel", "点击开关 " + key + " → " + on);
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String r = BridgeClient.toggle(key, String.valueOf(on));
                final boolean ok = BridgeClient.okTrue(r);
                // 【修1025-APK】K2：旧版固定 toast"key → on"，mod 封条拒写也显示成功。
                final String msg = ok ? (key + " → " + (on ? "ON" : "OFF"))
                        : "未生效：" + key + "｜" + BridgeClient.failText(r);
                Trace.log("panel", "开关结果 " + key + " => " + (r == null ? "桥没连通" : r));
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        Ui.toast(OverlayService.this, r == null ? "桥没连通" : msg);
                        if (tab == TAB_QUICK) {
                            refreshQuick();
                        }
                    }
                });
            }
        });
    }

    private void checkAlerts() {
        if (Store.getInt("alertNotify", 1) != 1) {
            return;
        }
        Threads.run(new Runnable() {
            @Override
            public void run() {
                List<String> tail = LogReader.tail(TbPaths.agentLog(), 120);
                String hit = null;
                String[] keys = {"SIGSEGV", "崩溃", "修457 抗摘", "[桥] 启动失败", "OutOfMemory"};
                for (String k : keys) {
                    String line = LogReader.last(tail, k);
                    if (line != null && line.length() > 0) {
                        hit = line;
                        break;
                    }
                }
                if (hit == null) {
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastAlertMs < 5 * 60 * 1000L) {
                    return;
                }
                lastAlertMs = now;
                final String msg = hit.length() > 90 ? hit.substring(0, 90) + "…" : hit;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        // 【修1025-APK】P2-8：告警通知可划掉、点击打开主界面（旧版 ongoing 划不掉）。
                        NotifCompat.notifyAlert(OverlayService.this, NotifCompat.ID + 1,
                                "TerminalBane 告警", msg);
                    }
                });
            }
        });
    }

    private String renderLedger(String raw, int lines) {
        if (raw == null) {
            return "（桥没连通）";
        }
        try {
            org.json.JSONArray arr = new org.json.JSONObject(raw).optJSONArray("lines");
            if (arr == null || arr.length() == 0) {
                return "（空）";
            }
            StringBuilder sb = new StringBuilder();
            int from = Math.max(0, arr.length() - lines);
            for (int i = arr.length() - 1; i >= from; i--) {
                String s = String.valueOf(arr.opt(i));
                if (s.length() > 40) {
                    s = s.substring(0, 40) + "…";
                }
                sb.append(s).append('\n');
            }
            return sb.toString().trim();
        } catch (Throwable t) {
            return raw.length() > 120 ? raw.substring(0, 120) : raw;
        }
    }

    // ------------------------------------------------------------------ 触摸

    /** 【修1025-APK】K7：整棵面板的触摸都会经过 dispatchTouchEvent（含被 child 消费的点击）。 */
    private final class PanelRoot extends LinearLayout {
        PanelRoot() {
            super(OverlayService.this);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            lastTouchMs = System.currentTimeMillis();
            return super.dispatchTouchEvent(ev);
        }
    }

    /**
     * 【修1025-APK】K7：面板默认 FLAG_NOT_FOCUSABLE（不抢游戏焦点），但搜索框要输入时必须
     * 临时变成可聚焦窗口，否则 EditText 拿不到 IME 焦点（旧版"搜索本页"永远输不进字）。
     */
    private void setPanelImeFocus(boolean on) {
        if (panelParams == null || panelRoot == null) {
            return;
        }
        try {
            panelParams.flags = on
                    ? WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                    : (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            panelParams.softInputMode = on
                    ? (WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                    : WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED;
            panelImeFocus = on;
            wm.updateViewLayout(panelRoot, panelParams);
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE);
            if (on) {
                panelRoot.requestFocus();
            } else if (imm != null) {
                imm.hideSoftInputFromWindow(panelRoot.getWindowToken(), 0);
            }
            Trace.log("panel", "搜索框 IME 焦点 → " + on);
        } catch (Throwable t) {
            Trace.error("panel.imeFocus", t);
        }
    }

    /**
     * 【修797】★必须惰性初始化★
     *
     * <p>崩溃实录（1.5.7）：`Unable to create service … NPE: Context.getResources() on a null object`。
     * 原因：Service 的**字段初始化**在 `attachBaseContext` 之前跑，那时 `this` 作为 Context 还没有
     * resources ⇒ `new ScaleGestureDetector(this, …)` 直接炸，整个服务起不来（=点开启悬浮就闪退）。
     * 所以改成 onCreate/首次触摸时再建。
     */
    private ScaleGestureDetector ballScale;

    private void ensureBallScale() {
        if (ballScale != null) {
            return;
        }
        ballScale = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(ScaleGestureDetector d) {
                    if (ballView == null || ballParams == null) {
                        return false;
                    }
                    int cur = ballParams.width;
                    int next = Math.max(Skin.dp(OverlayService.this, 40),
                            Math.min(Skin.dp(OverlayService.this, 120),
                                    (int) (cur * d.getScaleFactor())));
                    if (next != cur) {
                        ballParams.width = next;
                        ballParams.height = next;
                        try {
                            wm.updateViewLayout(ballView, ballParams);
                        } catch (Throwable ignored) {
                            /* 允许：窗口重建瞬间忽略 */
                        }
                    }
                    return true;
                }
            });
    }

    private final class BallTouch implements View.OnTouchListener {
        private float downRawX;
        private float downRawY;
        private int startX;
        private int startY;
        private boolean moved;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            ensureBallScale();
            ballScale.onTouchEvent(e);
            if (ballScale.isInProgress()) {
                handler.removeCallbacks(longPress);
                moved = true;
                return true;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX();
                    downRawY = e.getRawY();
                    startX = ballParams.x;
                    startY = ballParams.y;
                    moved = false;
                    longFired = false;
                    downMs = System.currentTimeMillis();
                    handler.postDelayed(longPress, 650);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int dx = (int) (e.getRawX() - downRawX);
                    int dy = (int) (e.getRawY() - downRawY);
                    if (Math.abs(dx) > Skin.dp(OverlayService.this, 6)
                            || Math.abs(dy) > Skin.dp(OverlayService.this, 6)) {
                        moved = true;
                        handler.removeCallbacks(longPress);
                    }
                    if (e.getPointerCount() > 1) {
                        return true;
                    }
                    // 【修1025-APK】P2-9：拖动时也夹取边界，避免球被拖出屏幕外只剩几个像素。
                    int nx = startX + dx;
                    int ny = startY + dy;
                    try {
                        DisplayMetrics dmDrag = getResources().getDisplayMetrics();
                        int sz = ballParams.width;
                        nx = Math.max(0, Math.min(nx, dmDrag.widthPixels - sz));
                        ny = Math.max(0, Math.min(ny, dmDrag.heightPixels - sz));
                    } catch (Throwable t) {
                        /* 允许：拿不到屏幕尺寸时按原坐标（不阻断拖动） */
                    }
                    ballParams.x = nx;
                    ballParams.y = ny;
                    // 【修1223】拖动时节流显示坐标（每 400ms 一条，松手即停）
                    long coordNow = System.currentTimeMillis();
                    if (coordNow - lastCoordToastMs > 400L) {
                        lastCoordToastMs = coordNow;
                        Ui.toast(OverlayService.this, "球坐标 " + nx + "," + ny);
                    }
                    try {
                        wm.updateViewLayout(ballView, ballParams);
                        if (panelShown) {
                            movePanel();
                        }
                    } catch (Throwable ignored) {
                        /* 允许：拖动中的瞬时失败 */
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    handler.removeCallbacks(longPress);
                    // 【修796/修1025-APK】P2-4：球尺寸 + 位置一次批量落盘（旧版拖一次写 2~3 次整文件）。
                    try {
                        java.util.Map<String, String> kv = new java.util.LinkedHashMap<String, String>();
                        kv.put("ballSize", String.valueOf(ballParams.width));
                        DisplayMetrics dm2 = getResources().getDisplayMetrics();
                        int shortSide = Math.min(dm2.widthPixels, dm2.heightPixels);
                        if (shortSide > 0) {
                            kv.put("ballSizePermille",
                                    String.valueOf(ballParams.width * 1000 / shortSide));
                        }
                        kv.put("overlayX", String.valueOf(ballParams.x));
                        kv.put("overlayY", String.valueOf(ballParams.y));
                        Store.putAll(kv);
                    } catch (Throwable ignored) {
                        /* 允许：存盘失败不影响手势 */
                    }
                    if (longFired) {
                        return true;
                    }
                    if (!moved) {
                        long now = System.currentTimeMillis();
                        // 【修1223】连击窗口：350ms 内累计次数，三击=诊断（优先），双击=切 tab，单击=显隐
                        if (now - ballTapWindowMs > 700L) {
                            ballTapCount = 0;
                            ballTapWindowMs = now;
                        }
                        ballTapCount++;
                        if (ballTapCount >= 3) {
                            ballTapCount = 0;
                            lastClickMs = 0;
                            Ui.toast(OverlayService.this, "三击：生成诊断报告");
                            copyDiag();
                        } else if (ballTapCount == 2 && now - lastClickMs < 350L) {
                            // 双击：切 tab
                            tab = (tab == TAB_SWORD) ? TAB_QUICK : TAB_SWORD;
                            lastClickMs = 0;
                            if (panelShown) {
                                buildTabs();
                                if (tab == TAB_SWORD) {
                                    loadUiPages();
                                } else {
                                    renderQuick(new BridgeClient.State(), ledgerRaw);
                                    refreshQuick();
                                }
                            } else {
                                showPanel();
                            }
                        } else {
                            lastClickMs = now;
                            if (panelShown) {
                                hidePanel();
                            } else {
                                showPanel();
                            }
                        }
                    } else {
                        ballHomeX = ballParams.x;
                        ballHomeY = ballParams.y;
                        // 位置已在 ACTION_UP 开头随尺寸一起批量落盘（见上）。
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(longPress);
                    return true;
                default:
                    return false;
            }
        }
    }

    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            longFired = true;
            Trace.log("overlay", "长按球 ⇒ 打开主界面");
            openApp();
        }
    };

    private void movePanel() {
        try {
            if (panelParams == null) {
                return;
            }
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int x = ballParams.x + Skin.dp(this, 60);
            if (x + panelParams.width > dm.widthPixels) {
                x = ballParams.x - panelParams.width - Skin.dp(this, 6);
            }
            if (x < 0) {
                x = 0;
            }
            int y = Math.min(ballParams.y,
                    Math.max(0, dm.heightPixels - panelParams.height - Skin.dp(this, 8)));
            panelParams.x = x;
            panelParams.y = y;
            wm.updateViewLayout(panelRoot, panelParams);
        } catch (Throwable t) {
            Trace.error("overlay.movePanel", t);
        }
    }

    /**
     * 【修1232】内容区触摸保活：只刷新 lastTouchMs（防止正常滚动/点击 30s 后被自动收起），
     * 不拦截、不消费任何手势——垂直滚动照常交给 ScrollView，左右滑动不再切 tab。
     * 切页统一走顶部页签点击，避免浏览内容时误触翻页。
     */
    private final class TouchKeepAlive implements View.OnTouchListener {
        @Override
        public boolean onTouch(View v, MotionEvent e) {
            lastTouchMs = System.currentTimeMillis();
            return false; // 不消费：让 ScrollView 正常处理滚动
        }
    }

    private final class PanelDrag implements View.OnTouchListener {
        private float downRawX;
        private float downRawY;
        private int startX;
        private int startY;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            lastTouchMs = System.currentTimeMillis();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX();
                    downRawY = e.getRawY();
                    startX = panelParams.x;
                    startY = panelParams.y;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    panelParams.x = startX + (int) (e.getRawX() - downRawX);
                    panelParams.y = startY + (int) (e.getRawY() - downRawY);
                    try {
                        wm.updateViewLayout(panelRoot, panelParams);
                    } catch (Throwable ignored) {
                        /* 允许：拖动中的瞬时失败 */
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    // 【修1025-APK】P2-4：x/y 一次批量落盘（旧版两次整文件重写）。
                    try {
                        java.util.Map<String, String> kv = new java.util.LinkedHashMap<String, String>();
                        kv.put("panelX", String.valueOf(panelParams.x));
                        kv.put("panelY", String.valueOf(panelParams.y));
                        Store.putAll(kv);
                    } catch (Throwable ignored) {
                        /* 允许：存盘失败下次按默认位置打开 */
                    }
                    return true;
                default:
                    return false;
            }
        }
    }

    @Override
    public void onDestroy() {
        ticking = false;
        handler.removeCallbacksAndMessages(null);
        hidePanel();
        // 【修1025-APK】K7：旧版漏注销 configCallbacks（每次启停泄漏 Service 实例）与
        //   stopForeground（通知残留）。
        try {
            unregisterComponentCallbacks(configCallbacks);
        } catch (Throwable ignored) {
            /* 允许：未注册/系统已回收时注销失败 */
        }
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
            /* 允许：低版本/已停止时 stopForeground 失败 */
        }
        try {
            if (wm != null && ballView != null) {
                wm.removeView(ballView);
            }
        } catch (Throwable ignored) {
            /* 允许：已被系统移除 */
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}