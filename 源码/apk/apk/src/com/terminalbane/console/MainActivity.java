package com.terminalbane.console;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TerminalBane Console 主界面。
 *
 * <p>八个页：状态 / 体检 / 注入 / 配置 / 日志 / 遥控 / 悬浮窗 / 帮助。
 * 全部控件用代码搭（不用 XML 布局），保证 aapt2 只需要 resources + manifest。
 */
public class MainActivity extends Activity {

    /** 【修781】tab 名走 strings.xml（i18n 起步；取不到时回退中文常量）。 */
    private static final int[] TAB_RES = {
            R.string.nav_state, R.string.nav_diag, R.string.nav_inject, R.string.nav_config,
            R.string.nav_mixins, R.string.nav_suspects, R.string.nav_metrics, R.string.nav_presets,
            R.string.nav_logs, R.string.nav_remote, R.string.nav_overlay, R.string.nav_agent,
            R.string.nav_tools, R.string.nav_help
    };
    private static final String[] TAB_FALLBACK = {
            "状态", "体检", "注入", "配置", "注入点", "嫌疑板",
            "指标", "预设", "日志", "遥控", "悬浮窗", "agent", "工具", "帮助"
    };

    private String[] tabs() {
        String[] out = new String[TAB_FALLBACK.length];
        for (int i = 0; i < out.length; i++) {
            String v = i < TAB_RES.length ? S.str(this, TAB_RES[i]) : "";
            out[i] = v.length() > 0 ? v : (i < TAB_FALLBACK.length ? TAB_FALLBACK[i] : "");
        }
        return out;
    }

    private LinearLayout root;
    private LinearLayout content;
    private TextView statusBar;
    private View tabScroll;
    private LinearLayout tabHost;
    private int tab = 0;

    // 日志页状态
    private String logSource = "agent.log";
    private String logKeyword = "";

    // 命令历史
    private static final List<String> HISTORY = new ArrayList<String>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ensureStoragePermission();
        NotifCompat.ensureChannel(this);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        // 【修1233 主界面美化】纯色底 → 顶部微蓝到深色的纵向渐变，增加层次（不影响任何逻辑）
        android.graphics.drawable.GradientDrawable rootBg =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{Skin.blend(Skin.CYAN, Ui.BG, 8), Ui.BG,
                                Skin.blend(Skin.VIOLET, Ui.BG, 6)});
        root.setBackground(rootBg);
        root.setPadding(Skin.dp(this, 10), Skin.dp(this, 8), Skin.dp(this, 10), 0);

        root.addView(Skin.header(this, "TerminalBane", "控制台 " + versionName(),
                Skin.CYAN, Ui.chip(this, "体检", 0xFF3949AB, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        tab = 1;
                        rebuild();
                    }
                })));

        statusBar = Skin.badge(this, "…", Ui.DIM);
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbp.topMargin = Skin.dp(this, 8);
        sbp.bottomMargin = Skin.dp(this, 2);
        root.addView(statusBar, sbp);

        tabHost = new LinearLayout(this);
        tabHost.setOrientation(LinearLayout.VERTICAL);
        root.addView(tabHost);
        refreshTabBar();

        content = Skin.column(this);
        content.setBackgroundColor(Ui.BG);
        root.addView(Skin.scroll(this, content), new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        rebuild();
        refreshStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
        // 【修1025-APK】K7：退后台停掉了事件流轮询，回前台且仍在该页时重启。
        if (tab == 8 && "事件流".equals(logSource)) {
            buildLogTab();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 【修1025-APK】K7：旧版没有 onPause/onStop，退后台仍每秒打桥 + runOnUiThread 持有 Activity。
        stopEventPoll();
    }

    @Override
    protected void onDestroy() {
        // 【修1025-APK】K7：Activity 销毁时确保轮询 handler 清干净（防泄漏）。
        stopEventPoll();
        super.onDestroy();
    }

    /**
     * tab 条：**多行网格**（每行 5 个），不用 HorizontalScrollView。
     *
     * <p>【修772】原来用横向滚动条，实测在这台机器上视口只给了一个 tab 的宽度
     * （截图里只剩「状」一个字，其余全被裁），横向也滑不动。改成网格后每个 tab 有固定权重，
     * 不依赖任何滚动容器的测量。
     */
    /** 重建 tab 条（高亮跟随当前页）。 */
    private void refreshTabBar() {
        if (tabHost == null) {
            return;
        }
        tabHost.removeAllViews();
        tabHost.addView(buildTabBar());
    }

    /** 【修1082-UI】tab 图标（与 TAB_FALLBACK 一一对应；资源串缺失时图标仍对得上顺序）。 */
    private static final String[] TAB_ICONS = {
            "📊", "🩺", "💉", "⚙", "🧩", "🚨",
            "📈", "🎛", "📜", "🎮", "🫧", "🤖",
            "🧰", "❓"
    };

    private View buildTabBar() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        // 【修1233】tab 网格加圆角底衬 + 淡描边，14 个页签聚拢成一块面板
        android.graphics.drawable.GradientDrawable tabPlate =
                new android.graphics.drawable.GradientDrawable();
        tabPlate.setColor(Skin.blend(Skin.CYAN, Skin.CARD, 92));
        tabPlate.setCornerRadius(Skin.dp(this, 14));
        tabPlate.setStroke(Math.max(1, Skin.dp(this, 1)), Skin.blend(Skin.CYAN, Skin.LINE, 82));
        wrap.setBackground(tabPlate);
        wrap.setPadding(Skin.dp(this, 7), Skin.dp(this, 5), Skin.dp(this, 3), Skin.dp(this, 5));
        int per = 5;
        LinearLayout row = null;
        final String[] tabs = tabs();
        for (int i = 0; i < tabs.length; i++) {
            if (i % per == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                rp.topMargin = Skin.dp(this, 4);
                wrap.addView(row, rp);
            }
            final int idx = i;
            boolean on = i == tab;
            // 【修1082-UI】图标 + 文字；选中档亮青、未选深灰胶囊（原纯文字辨识度差）。
            String icon = i < TAB_ICONS.length ? TAB_ICONS[i] + " " : "";
            TextView chip = Skin.pill(this, icon + tabs[i], on, on ? Skin.CYAN : 0xFF232B38,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            tab = idx;
                            rebuild();
                        }
                    });
            chip.setTextSize(on ? 12 : 11);
            chip.setSingleLine(true);
            // 【修1233】选中页加青色发光 + 加粗，一眼定位当前页；未选保持低调
            if (on) {
                chip.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                chip.setShadowLayer(9f, 0f, 0f, Skin.blend(Skin.CYAN, 0xFF000000, 45));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = Skin.dp(this, 4);
            row.addView(chip, lp);
        }
        tabScroll = wrap;
        return wrap;
    }

    // ------------------------------------------------------------------ 状态

    private void refreshStatus() {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final BridgeClient.State st = BridgeClient.state();
                final FclInjector.Status inj = FclInjector.status();
                // 【修1025-APK】P2-3：非 2xx 的 "HTTP 4xx" 响应体不是"桥通"，用解析结果判断。
                final String line = (st.ok ? "● 桥通"
                        : (st.raw == null ? "○ 桥断" : "○ 桥异常"))
                        + (st.ok ? (" v" + st.proto + (st.protoMatch() ? "" : " ⚠协议不一致")
                        + (st.trusted() ? "" : " ⚠身份未固定")) : "")
                        + " · " + (inj.agentInjected ? "注入开" : "注入关")
                        + " · agent " + shortMd5(TbPaths.agentJar())
                        + " · mod " + shortMd5(TbPaths.modJar());
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        statusBar.setText(line);
                        statusBar.setTextColor(st.ok ? Ui.GOOD : Ui.BAD);
                        if (tab == 0) {
                            buildStatusTab(st, inj);
                        }
                    }
                });
            }
        });
    }

    private void buildStatusTab(BridgeClient.State st, FclInjector.Status inj) {
        content.removeAllViews();

        // 【修1082-UI】首屏仪表：桥 / 对抗阶段 / 注入 / agent 告警，四块一眼全局。
        String escShort = "—";
        int escColor = Skin.DIM;
        if (st.escalation != null && st.escalation.length() > 0) {
            escShort = st.escalation;
            escColor = Skin.escalationColor(st.escalation);
        }
        String agentBig = TbPaths.agentJar().isFile() ? "在位" : "缺失";
        boolean agentOk = TbPaths.agentJar().isFile();
        LinearLayout dash = Skin.card(this, content, Skin.VIOLET);
        dash.addView(Skin.section(this, "总览"));
        Skin.statGrid(dash, this, new View[]{
                Skin.statTile(this, st.ok ? "在线" : "断开", "桥 · proto"
                        + (st.ok ? String.valueOf(st.proto) : "—"), st.ok ? Skin.GOOD : Skin.BAD, !st.ok),
                Skin.statTile(this, escShort, "对抗阶段", escColor, escShort.equals("—")),
                Skin.statTile(this, inj.agentInjected ? "已注入" : "未注入", "agent 注入",
                        inj.agentInjected ? Skin.CYAN : Skin.WARN, !inj.agentInjected),
                Skin.statTile(this, agentBig, "agent.jar", agentOk ? Skin.GOOD : Skin.BAD, !agentOk),
        }, 2);

        LinearLayout c1 = Skin.card(this, content);
        c1.addView(Skin.section(this, "产物"));
        Skin.kv(this, c1, "FCL", TbPaths.fclRoot().getAbsolutePath(), Ui.DIM);
        Skin.kv(this, c1, "实例", TbPaths.instanceName(), Ui.DIM);
        // 【修1025-APK】K4：装机版本自证（PackageManager 元数据，不靠日志硬编码）。
        Skin.kv(this, c1, "APK", versionName() + "(" + versionCode() + ") 安装于 "
                + fmtUpdTime(), Ui.DIM);
        java.io.File[] vers = TbPaths.versionsDir().listFiles();
        if (vers != null && vers.length > 1) {
            LinearLayout vrow = Skin.row(this);
            for (final java.io.File vd : vers) {
                if (!vd.isDirectory()) {
                    continue;
                }
                boolean cur = vd.getName().equals(TbPaths.instanceName());
                vrow.addView(Ui.chip(this, vd.getName(), cur ? 0xFF2E7D32 : 0xFF2B3340,
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View view) {
                                Store.put("instance", vd.getName());
                                Ui.toast(MainActivity.this, "实例 → " + vd.getName());
                                rebuild();
                                refreshStatus();
                            }
                        }), instChipParams());
            }
            c1.addView(Skin.chips(this, vrow));
        }
        Skin.kv(this, c1, "agent", fileInfo(TbPaths.agentJar()) + "  " + shortMd5(TbPaths.agentJar()),
                Ui.colorOf(TbPaths.agentJar().isFile()));
        Skin.kv(this, c1, "mod", fileInfo(TbPaths.modJar()) + "  " + shortMd5(TbPaths.modJar()),
                Ui.colorOf(TbPaths.modJar().isFile()));

        LinearLayout c2 = Skin.card(this, content);
        c2.addView(Skin.section(this, "注入（版本 json）"));
        Skin.kv(this, c2, "json", inj.jsonExists ? "存在" : "缺失", Ui.colorOf(inj.jsonExists));
        Skin.kv(this, c2, "解析", inj.parsed ? "OK（jvm " + inj.jvmArgCount + " 条）" : inj.error,
                Ui.colorOf(inj.parsed));
        Skin.kv(this, c2, "本项", inj.agentInjected ? "已注入" : "未注入", Ui.colorOf(inj.agentInjected));
        Skin.kv(this, c2, "artemis", inj.artemisPresent ? "有（不动它）" : "无", Ui.DIM);

        LinearLayout c3 = Skin.card(this, content);
        c3.addView(Skin.section(this, "桥（BaneBridge）"));
        c3.addView(Skin.dot(this, st.ok, st.ok ? st.toString()
                : (st.raw == null ? "断：连不上 " + BridgeClient.baseUrl()
                : "桥异常：" + BridgeClient.failText(st.raw))));
        // 【修1030-APK】K5：mod 修1029 响应签名（X-TB-RTs/X-TB-RSig）遥测——桥断时也显示，
        //   无头 = 旧 mod 只告警不阻断；有头但无效 = 红色（数据可能被篡改）。
        String rsigNow = st.respSig == BridgeSign.RSIG_OK ? "有效"
                : (st.respSig == BridgeSign.RSIG_BAD ? "⚠无效" : "未签名（旧 mod）");
        Skin.kv(this, c3, "响应签名",
                rsigNow + " ｜ 全量 有效 " + BridgeClient.rsigOk()
                        + " / 无效 " + BridgeClient.rsigBad()
                        + " / 无头 " + BridgeClient.rsigMissing(),
                st.respSig == BridgeSign.RSIG_BAD ? Ui.BAD
                        : (st.respSig == BridgeSign.RSIG_OK ? Ui.GOOD : Skin.WARN));
        // 【修1102 · 审查 P1-9】配对码：与 mod 自检行「配对码=xxxxxxxx」对比，一致即同密钥。
        //   换钥方式（无需改 App）：tb-console.conf 里写一行 bridge.secret=...
        boolean customSecret = !BridgeSign.SIG_SECRET.equals(BridgeSign.secret());
        Skin.kv(this, c3, "配对码",
                BridgeSign.pairCode() + " ｜ 密钥=" + (customSecret ? "自定义" : "内置默认"),
                customSecret ? Ui.GOOD : Skin.WARN);
        if (st.ok) {
            if (st.escalation.length() > 0) {
                Skin.kv(this, c3, "对抗阶段", st.escalation, Skin.VIOLET);
            }
            if (st.ghosts.length() > 0) {
                Skin.kv(this, c3, "幽灵巡检", st.ghosts, Skin.DIM);
            }
            // 【修1086】守护健康：结算独占 / 处决队列 / 语义摘除 / 引用校验 / 物品身份。
            //   健康行里出现「强行解除取消=N」「引用校验写回=N」说明对手在动手，但每条都被我们接住了。
            if (st.health != null && st.health.length() > 0) {
                Skin.kv(this, c3, "守护健康", st.health, Skin.DIM);
            }
            // 【修819】对抗总闸：四档一次切换（比逐个开六个开关清楚）
            // 【修1082-UI】当前档高亮：命中的档亮色填充，其余灰描边（此前四档全同色分不清）。
            if (st.escalation.length() > 0) {
                Skin.kv(this, c3, "对抗总闸", st.escalation, Skin.escalationColor(st.escalation));
                LinearLayout gateRow = Skin.row(this);
                String[] levels = {"观测", "防御", "反制", "清场"};
                String[] keys = {"observe", "defend", "counter", "purge"};
                for (int gi = 0; gi < levels.length; gi++) {
                    final String key = keys[gi];
                    boolean current = st.escalation.toLowerCase(java.util.Locale.ROOT)
                            .contains(key);
                    LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0,
                            LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    glp.rightMargin = Skin.dp(this, 4);
                    gateRow.addView(Skin.pill(this, levels[gi], current,
                            current ? Skin.escalationColor(key) : Skin.INNER,
                            new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    Threads.run(new Runnable() {
                                        @Override
                                        public void run() {
                                            String msg;
                                            try {
                                                msg = Api.escalate(key);
                                            } catch (Throwable t) {
                                                msg = "失败：" + t.getMessage();
                                            }
                                            final String f = msg;
                                            runOnUiThread(new Runnable() {
                                                @Override
                                                public void run() {
                                                    Ui.toast(MainActivity.this, f);
                                                    rebuild();
                                                }
                                            });
                                        }
                                    });
                                }
                            }), glp);
                }
                c3.addView(gateRow);
            }
            if (st.proof.length() > 0 && !"-".equals(st.proof)) {
                boolean idle = st.proof.contains("空转");
                Skin.kv(this, c3, "能力自证", st.proof, idle ? Skin.WARN : Skin.GOOD);
            }
            // 【修807/809/810/811】四项对抗能力：状态 + 一键开关（全部默认关）
            reapRow(c3, "监听器清理", st.reaper, "listener");
            reapRow(c3, "插件清理", st.pluginReaper, "plugin");
            reapRow(c3, "对象执法", st.objectPurge, "object");
            if (st.tickStall.length() > 0) {
                Skin.kv(this, c3, "tick 归因", st.tickStall, Skin.DIM);
            }
            if (st.agentNotice.length() > 0) {
                boolean warn = st.agentNotice.indexOf("无告警") < 0;
                Skin.kv(this, c3, "agent 桥", st.agentNotice, warn ? Skin.WARN : Skin.DIM);
            }
            if (st.nativeLibs.length() > 0) {
                boolean danger = st.nativeLibs.indexOf("无") < 0;
                Skin.kv(this, c3, "native 库", st.nativeLibs, danger ? Skin.BAD : Skin.DIM);
            }
            Skin.kv(this, c3, "协议", "v" + st.proto + (st.protoMatch() ? "（匹配）" : "（与 APK 期望 v"
                    + Proto.EXPECT + " 不一致）"), st.protoMatch() ? Ui.GOOD : Ui.BAD);
            // 【修990】三件指纹 + 签名强制状态：不一致/未强制时标黄，避免"装了哪份"靠人记
            if (st.modHash.length() > 0 || st.agentHash.length() > 0) {
                Skin.kv(this, c3, "三件指纹",
                        "mod " + (st.modHash.length() > 0 ? st.modHash : "?")
                                + " ｜ agent " + (st.agentHash.length() > 0 ? st.agentHash : "?")
                                + " ｜ APK " + versionName(),
                        (st.protoMatch() && st.sigEnforced) ? Ui.GOOD : Skin.WARN);
            }
            // 【修1025-APK】K3：COMPAT 承诺的签名遥测（旧版完全没解析，操作者看不到被拒/告警）。
            Skin.kv(this, c3, "签名遥测", "拒 " + st.sigDenied + " / 警 " + st.sigWarn
                            + (st.sigEnforced ? "（强制开）" : "（强制关，只 warn）"),
                    st.sigDenied > 0 ? Ui.BAD : (st.sigWarn > 0 ? Skin.WARN : Ui.GOOD));
            // 【修1025-APK】K5：TOFU 固定的 mod/agent 指纹（变化=可能换了应答来源）。
            // 【修1053-APK】指纹变化时给显式"接受"入口：旧实现第二次轮询就自动变回"已固定一致"，
            //   警告活不过 3 秒；现在持续告警，合法换 jar 由用户点一下确认。
            if (st.trust.indexOf("指纹变化") >= 0) {
                Skin.kv(this, c3, "桥身份", st.trust, Skin.WARN);
                c3.addView(Ui.button(this, "接受当前指纹（确认是本人换的 jar）",
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                boolean ok = BridgeTrust.accept(st.modHash, st.agentHash);
                                Ui.toast(MainActivity.this, ok
                                        ? "已把当前指纹设为基线" : "写不进私有目录，未改动");
                                refreshStatus();
                            }
                        }));
            } else {
                Skin.kv(this, c3, "桥身份", st.trust.length() == 0 ? "未校验（老 mod 无指纹）" : st.trust,
                        st.trusted() ? Ui.GOOD : Skin.WARN);
            }
            Skin.kv(this, c3, "服务端", st.server ? "就绪" : "未就绪（没进世界）", Ui.colorOf(st.server));
            Skin.kv(this, c3, "档位", String.valueOf(st.counterLevel), Ui.DIM);
            Skin.kv(this, c3, "安全模式", st.safeMode ? "开" : "关", st.safeMode ? Ui.WARN : Ui.DIM);
            Skin.kv(this, c3, "执行/队列", st.executed + " / " + st.queue, Ui.DIM);
            if (st.err.length() > 0) {
                Skin.kv(this, c3, "桥错误", st.err, Ui.BAD);
            }
        } else {
            c3.addView(Skin.text(this, "排查顺序：① 游戏是否已重启（换 jar 必须重启）"
                    + "② /tb bridge 看桥自报 ③ 本页「体检」一键看断点", Ui.WARN, 11));
        }

        LinearLayout c4 = Skin.card(this, content);
        c4.addView(Skin.section(this, "取证文件"));
        Skin.kv(this, c4, "agent.log", fileInfo(TbPaths.agentLog()), Ui.DIM);
        Skin.kv(this, c4, "suspects", fileInfo(TbPaths.suspects()), Ui.DIM);
        Skin.kv(this, c4, "crash-capture", countFiles(TbPaths.crashDir()) + " 个文件", Ui.DIM);
        Skin.kv(this, c4, "latest_game", fileInfo(TbPaths.gameLog()), Ui.DIM);

        Ui.buttonRow(this, content, new String[]{"刷新", "看日志", "去体检"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                refreshStatus();
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                tab = 8;
                                rebuild();
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                tab = 1;
                                rebuild();
                            }
                        }
                });
    }

    // ------------------------------------------------------------------ 体检

    private void buildDiagTab() {
        content.removeAllViews();
        content.addView(Ui.title(this, "一键体检"));
        content.addView(Skin.text(this, "逐项看桥断在哪一步；每项都带证据（文件/大小/md5/端口返回）。", Ui.DIM, 11));
        final LinearLayout box = Skin.card(this, content);
        box.addView(Skin.text(this, "检查中…", Ui.DIM, 12));
        final Button copy = Ui.button(this, "复制报告", null);
        content.addView(copy);

        Threads.run(new Runnable() {
            @Override
            public void run() {
                final List<Diag.Item> items = Diag.run(MainActivity.this);
                final String report = Diag.render(items);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        box.removeAllViews();
                        for (Diag.Item i : items) {
                            TextView row = Skin.text(MainActivity.this,
                                    (i.ok ? "✔ " : "✘ ") + i.name, i.ok ? Ui.GOOD : Ui.BAD, 12);
                            box.addView(row);
                            box.addView(Skin.text(MainActivity.this, "   " + i.detail,
                                    i.ok ? Ui.DIM : 0xFFFFCDD2, 11));
                        }
                        copy.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                copyToClipboard(MainActivity.this, report);
                            }
                        });
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ 注入

    /** 【修811】一行"能力状态 + 开关"。on 通过 mod 返回的状态字符串首字判断。 */
    private void reapRow(LinearLayout parent, String label, String state, final String what) {
        if (state == null || state.length() == 0) {
            return;
        }
        final boolean on = state.startsWith("开");
        Skin.kv(this, parent, label, state, on ? Skin.WARN : Skin.DIM);
        parent.addView(Skin.pill(this, on ? "关闭" + label : "开启" + label, true,
                on ? Skin.WARN : Skin.INNER, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Threads.run(new Runnable() {
                            @Override
                            public void run() {
                                String msg;
                                try {
                                    msg = Api.reap(what, !on);
                                } catch (Throwable t) {
                                    msg = "失败：" + t.getMessage();
                                }
                                final String fmsg = msg;
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        Ui.toast(MainActivity.this, fmsg);
                                        rebuild();
                                    }
                                });
                            }
                        });
                    }
                }), LayoutKit.matchWidth());
    }

    /** 【修814】事件流轮询：只在"事件流"来源激活时跑，离开页面自动停。 */
    private void startEventPoll(final LinearLayout list) {
        stopEventPoll();
        list.addView(Ui.text(this, "拉取事件流…（1 秒一次，只取增量）", Ui.DIM, 11));
        eventPolling = true;
        Threads.run(new Runnable() {
            @Override
            public void run() {
                String raw = null;
                String err = null;
                try {
                    raw = Api.events(eventSeq);
                } catch (Throwable t) {
                    err = String.valueOf(t.getMessage());
                }
                final String fraw = raw;
                final String ferr = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        list.removeAllViews();
                        if (ferr != null) {
                            list.addView(Ui.text(MainActivity.this, "事件流拉取失败：" + ferr, Ui.BAD, 11));
                        } else {
                            renderEvents(list, fraw);
                        }
                        if (eventPolling && "事件流".equals(logSource)) {
                            eventHandler.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    startEventPoll(list);
                                }
                            }, 1000L);
                        }
                    }
                });
            }
        });
    }

    private void stopEventPoll() {
        eventPolling = false;
        try {
            eventHandler.removeCallbacksAndMessages(null);
        } catch (Throwable ignored) {
            /* 允许：停止轮询失败无副作用 */
        }
    }

    /** 渲染一页事件（增量累加序号）。 */
    private void renderEvents(LinearLayout list, String raw) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(raw);
            long seq = o.optLong("seq", eventSeq);
            long lost = o.optLong("lost", 0);
            org.json.JSONArray items = o.optJSONArray("items");
            int n = items == null ? 0 : items.length();
            list.addView(Ui.text(this, "序号 " + seq + " ｜ 新增 " + n
                    + (lost > 0 ? " ｜ ⚠ 丢失 " + lost + " 条（缓冲冲掉了）" : ""), Ui.DIM, 11));
            if (n == 0) {
                list.addView(Ui.text(this, "（暂无新事件）", Ui.DIM, 11));
            }
            for (int i = 0; i < n; i++) {
                org.json.JSONObject it = items.optJSONObject(i);
                if (it == null) {
                    continue;
                }
                String tag = it.optString("tag", "");
                String detail = it.optString("detail", "");
                long ts = it.optLong("ts", 0);
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm:ss",
                        java.util.Locale.US);
                list.addView(Ui.mono(this, f.format(new java.util.Date(ts)) + " " + tag
                        + "｜ " + detail, Skin.CYAN));
            }
            eventSeq = seq;
        } catch (Throwable t) {
            list.addView(Ui.text(this, "事件流解析失败：" + t, Ui.BAD, 11));
        }
    }

    private void buildInjectTab() {
        content.removeAllViews();
        final FclInjector.Status st = FclInjector.status();

        LinearLayout c = Skin.card(this, content);
        c.addView(Skin.section(this, "当前状态"));
        Skin.kv(this, c, "文件", TbPaths.versionJson().getAbsolutePath(), Ui.DIM);
        Skin.kv(this, c, "本项", st.agentInjected ? "已注入" : "未注入", Ui.colorOf(st.agentInjected));
        Skin.kv(this, c, "jvm 条数", String.valueOf(st.jvmArgCount), Ui.DIM);
        Skin.kv(this, c, "artemis", st.artemisPresent ? "保留（不动）" : "无", Ui.DIM);
        if (st.error.length() > 0) {
            c.addView(Skin.text(this, st.error, Ui.BAD, 11));
        }
        c.addView(Skin.text(this, "每次改动都留 .bak_tbconsole-<时间戳>，可在下面点『还原』。", Ui.WARN, 11));

        final LinearLayout previewBox = Skin.card(this, content);
        previewBox.addView(Skin.text(this, "点「预览」看改前/改后（只读，不写文件）", Ui.DIM, 11));
        content.addView(Ui.button(this, "预览差异", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Threads.run(new Runnable() {
                    @Override
                    public void run() {
                        final String txt = FclInjector.preview(!FclInjector.status().agentInjected);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                previewBox.removeAllViews();
                                previewBox.addView(Skin.section(MainActivity.this, "注入差异预览"));
                                for (String line : txt.split("\\n")) {
                                    previewBox.addView(Skin.mono(MainActivity.this, line,
                                            line.startsWith("  +") ? Ui.GOOD
                                                    : (line.startsWith("  -") ? Ui.BAD : 0xFF9AA4B2)));
                                }
                            }
                        });
                    }
                });
            }
        }));

        Ui.buttonRow(this, content, new String[]{"注入", "取消注入", "刷新"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                doInject(true);
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                doInject(false);
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                rebuild();
                            }
                        }
                });

        LinearLayout b = Skin.card(this, content);
        b.addView(Skin.section(this, "最近备份（点一下还原）"));
        File dir = TbPaths.versionJson().getParentFile();
        File[] fs = dir == null ? null : dir.listFiles();
        int n = 0;
        if (fs != null) {
            java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    long x = a.lastModified();
                    long y = b.lastModified();
                    return x == y ? 0 : (x < y ? 1 : -1);
                }
            });
            for (final File f : fs) {
                if (f.getName().indexOf(".bak_tbconsole-") < 0) {
                    continue;
                }
                TextView row = Skin.text(this, "↺ " + f.getName() + "  (" + f.length() + " B)", Ui.ACCENT, 11);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        restoreJson(f);
                    }
                });
                b.addView(row);
                if (++n >= 10) {
                    break;
                }
            }
        }
        if (n == 0) {
            b.addView(Skin.text(this, "（还没有备份）", Ui.DIM, 11));
        }

        // 【修798/修1025-APK】启动期注入开关：只保留 JFR（低开销诊断）。
        //   K7：JDWP（无认证、写入后永不失效）已从 APK 移除，由操作者手工临时加/删。
        LinearLayout extra = Skin.card(this, content);
        extra.addView(Skin.section(this, "启动期注入（改 jvm 参数）"));
        extra.addView(Skin.text(this, "都是改版本 json 的 arguments.jvm，**重启游戏生效**；改前自动备份。", Ui.DIM, 11));

        final boolean jfrOn = FclInjector.hasArg("-XX:StartFlightRecording");
        LinearLayout jfrRow = Skin.row(this);
        jfrRow.addView(Skin.text(this, "JFR 飞行记录", Ui.TXT, 12),
                LayoutKit.weight(1f));
        jfrRow.addView(Skin.pill(this, jfrOn ? "开 · ON" : "关 · OFF", true,
                jfrOn ? Skin.GOOD : Skin.INNER, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        final boolean on = !FclInjector.hasArg("-XX:StartFlightRecording");
                        Threads.run(new Runnable() {
                            @Override
                            public void run() {
                                final String r = FclInjector.setArg("-XX:StartFlightRecording",
                                        FclInjector.jfrArg(), on);
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        Ui.toast(MainActivity.this, r);
                                        buildInjectTab();
                                    }
                                });
                            }
                        });
                    }
                }));
        extra.addView(jfrRow);
        extra.addView(Skin.text(this, "录到 JVM 退出，落在 FCL 目录下的 tb.jfr；开销约 1~2%。"
                + "【修1025-APK】P2-16：已加 maxsize=64m/maxage=2h 上限，不会无限增长。", Ui.DIM, 11));

        // 【修1025-APK】K7：JDWP（127.0.0.1:5005、无认证、写入版本 json 后永久生效）
        //   已从 APK 移除；需要时要操作者自己临时加参数，用完手动删。

        // 【修799/修1025-APK】开关是否真的生效，别靠猜：JFR 文件状态放后台读（文件 IO/大文件）。
        final LinearLayout eff = Skin.column(this);
        eff.addView(Skin.text(this, "生效状态", Ui.DIM, 11));
        final TextView jfrLine = Skin.text(this, "JFR 文件：读取中…", Ui.TXT, 11);
        eff.addView(jfrLine);
        extra.addView(Skin.btn(this, "重新探测", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                buildInjectTab();
            }
        }), LayoutKit.matchWidth());
        extra.addView(eff);
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String txt = Diag.jfrState();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        jfrLine.setText("JFR 文件：" + txt);
                    }
                });
            }
        });
    }

    private void doInject(final boolean enable) {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String r = FclInjector.setInjected(enable);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Ui.toast(MainActivity.this, r);
                        buildInjectTab();
                        refreshStatus();
                    }
                });
            }
        });
    }

    private void restoreJson(final File backup) {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String r = restoreFile(backup, TbPaths.versionJson());
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Ui.toast(MainActivity.this, r);
                        rebuild();
                        refreshStatus();
                    }
                });
            }
        });
    }

    static String restoreFile(File src, File dst) {
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            String ts = String.valueOf(System.currentTimeMillis());
            File safe = new File(dst.getParentFile(), dst.getName() + ".bak_tbconsole-" + ts);
            if (dst.isFile()) {
                copy(dst, safe);
            }
            in = new FileInputStream(src);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            return "已还原（原文件另存 " + safe.getName() + "）";
        } catch (Throwable t) {
            return "还原失败：" + t;
        } finally {
            Store.close(in);
            Store.close(out);
        }
    }

    static void copy(File src, File dst) throws Exception {
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
        } finally {
            Store.close(in);
            Store.close(out);
        }
    }

    // ------------------------------------------------------------------ 配置

    private void buildConfigTab(final String filter) {
        content.removeAllViews();
        content.addView(Ui.title(this, "agent 配置"));
        content.addView(Skin.text(this, "改的是文件里第一处 key= 行（注释保留）；"
                + "游戏运行中改可能被 antiPurge 写回。", Ui.WARN, 11));

        // 【修759 B8】桥配置（schema 驱动）：桥通时直接列出 mod 的全部字段并可切 bool。
        final LinearLayout schemaBox = Skin.card(this, content);
        schemaBox.addView(Skin.section(this, "桥配置（/tb/schema）"));
        schemaBox.addView(Skin.text(this, "读取中…（游戏里桥通才有）", Ui.DIM, 11));
        Threads.run(new Runnable() {
            @Override
            public void run() {
                String err = null;
                List<Api.Field> fields = new ArrayList<Api.Field>();
                try {
                    fields = Api.schema();
                } catch (Throwable t) {
                    err = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage());
                }
                final String ferr = err;
                final List<Api.Field> list = fields;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        schemaBox.removeAllViews();
                        schemaBox.addView(Skin.section(MainActivity.this, "桥配置（/tb/schema）"));
                        if (ferr != null) {
                            schemaBox.addView(Skin.text(MainActivity.this, ferr, Ui.BAD, 11));
                            return;
                        }
                        schemaBox.addView(Skin.text(MainActivity.this,
                                "共 " + list.size() + " 个字段（bool/int/num/string；final 只读）", Ui.DIM, 11));
                        int shown = 0;
                        for (final Api.Field f : list) {
                            if (!"bool".equals(f.type) || f.readonly) {
                                continue;
                            }
                            // 【修1025-APK】K2：mod 修952/修1021 会拒写封条/危险/防御类键，
                            //   旧版把这类键画成可点 chip ⇒ 点了没生效却提示"key → 值"。
                            // 【修1030-APK】K2：优先用 mod 修1029 自报的 schema.toggleAllowed；
                            //   旧 mod 无该字段（null）时才回退 GuardKeys 本地镜像。
                            String blocked;
                            if (f.toggleAllowed != null) {
                                if (f.toggleAllowed.booleanValue()) {
                                    blocked = null;
                                } else {
                                    String local = GuardKeys.reason(f.name);
                                    blocked = "mod schema 判不可写" + (local != null ? "：" + local : "");
                                }
                            } else {
                                blocked = GuardKeys.reason(f.name);
                            }
                            if (blocked != null) {
                                LinearLayout ro = Skin.row(MainActivity.this);
                                TextView rn = Skin.text(MainActivity.this,
                                        f.name + " = " + f.value, Ui.DIM, 11);
                                rn.setWidth(Skin.dp(MainActivity.this, 210));
                                ro.addView(rn);
                                ro.addView(Skin.text(MainActivity.this, "只读·" + blocked,
                                        Skin.WARN, 10));
                                schemaBox.addView(ro);
                                if (++shown >= 40) {
                                    schemaBox.addView(Skin.text(MainActivity.this,
                                            "…（只显示前 40 个 bool；其余用文件编辑）", Ui.DIM, 10));
                                    break;
                                }
                                continue;
                            }
                            boolean on = "true".equalsIgnoreCase(f.value);
                            LinearLayout row = Skin.row(MainActivity.this);
                            TextView name = Skin.text(MainActivity.this, f.name, Ui.TXT, 11);
                            name.setWidth(Skin.dp(MainActivity.this, 210));
                            row.addView(name);
                            row.addView(Ui.chip(MainActivity.this, on ? "ON" : "OFF",
                                    on ? 0xFF2E7D32 : 0xFF5D4037,
                                    new View.OnClickListener() {
                                        @Override
                                        public void onClick(View v) {
                                            bridgeToggle(f.name, !"true".equalsIgnoreCase(f.value));
                                        }
                                    }));
                            schemaBox.addView(row);
                            if (++shown >= 40) {
                                schemaBox.addView(Skin.text(MainActivity.this,
                                        "…（只显示前 40 个 bool；其余用文件编辑）", Ui.DIM, 10));
                                break;
                            }
                        }
                        if (shown == 0) {
                            schemaBox.addView(Skin.text(MainActivity.this, "（没有可写的 bool 字段）", Ui.DIM, 11));
                        }
                    }
                });
            }
        });

        final LinkedHashMap<String, String> cur = AgentProps.read();
        if (cur.size() == 0) {
            content.addView(Skin.text(this, "读不到 agent 配置文件（存储权限？）", Ui.BAD, 12));
            return;
        }

        // 【修1053-APK】把"签名/写回"两件事说在前面：旧版改完不重签，agent 下次启动会判篡改并回滚。
        content.addView(Skin.text(this,
                "改完自动重签（末行 #tb-sig2 会更新），不需要手删签名行；"
                        + "游戏运行中改会被 antiPurge 写回，建议退出游戏后改、再启动。",
                Ui.DIM, 11));

        final EditText kw = Ui.input(this, "过滤键名，如 mixin / safe / counter");
        content.addView(kw);
        Ui.buttonRow(this, content, new String[]{"过滤", "清空"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                buildConfigTab(String.valueOf(kw.getText()).trim());
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                buildConfigTab("");
                            }
                        }
                });

        LinearLayout c = Skin.card(this, content);
        c.addView(Skin.section(this, "常用开关（点一下翻）"));
        int shown = 0;
        for (final String key : AgentProps.BOOL_KEYS) {
            final String v = cur.get(key);
            if (v == null) {
                continue;
            }
            if (filter != null && filter.length() > 0
                    && key.toLowerCase().indexOf(filter.toLowerCase()) < 0) {
                continue;
            }
            boolean on = "true".equalsIgnoreCase(v) || "1".equals(v);
            LinearLayout row = Skin.row(this);
            TextView k = Skin.text(this, key, Ui.TXT, 12);
            k.setWidth(Skin.dp(this, 200));
            row.addView(k);
            row.addView(Ui.chip(this, on ? "ON" : "OFF", on ? 0xFF2E7D32 : 0xFF5D4037,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View view) {
                            String now = AgentProps.read().get(key);
                            boolean b = "true".equalsIgnoreCase(String.valueOf(now)) || "1".equals(String.valueOf(now));
                            String bk = AgentProps.setKey(key, b ? "false" : "true");
                            Ui.toast(MainActivity.this, key + " → " + (b ? "false" : "true")
                                    + (bk == null ? "（未写入：备份或重签失败，已还原）" : "，备份 " + bk));
                            buildConfigTab(filter);
                        }
                    }));
            c.addView(row);
            shown++;
        }
        if (shown == 0) {
            c.addView(Skin.text(this, "（没有匹配的键）", Ui.DIM, 11));
        }

        // 【修1025-APK】K9：counterLevel 是 int 档位（0 观测/1 防御/2 标准/3 锁定），
        //   旧版混进 BOOL_KEYS 会写 true/false ⇒ agent parseInt 失败回退默认档。
        LinearLayout intCard = Skin.card(this, content);
        intCard.addView(Skin.section(this, "数字键（改完需重启游戏生效）"));
        int intShown = 0;
        for (final String key : AgentProps.INT_KEYS) {
            final String v = cur.get(key);
            if (v == null) {
                continue;
            }
            int[] range = AgentProps.intRange(key);
            LinearLayout row = Skin.row(this);
            TextView k = Skin.text(this, key, Ui.TXT, 12);
            k.setWidth(Skin.dp(this, 150));
            row.addView(k);
            final EditText num = Ui.input(this, range[0] + ".." + range[1]);
            num.setText(v);
            row.addView(num, LayoutKit.weight(1f));
            row.addView(Ui.button(this, "保存", new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    int nv;
                    try {
                        nv = Integer.parseInt(String.valueOf(num.getText()).trim());
                    } catch (Throwable t) {
                        Ui.toast(MainActivity.this, "不是数字");
                        return;
                    }
                    int[] rg = AgentProps.intRange(key);
                    if (nv < rg[0] || nv > rg[1]) {
                        Ui.toast(MainActivity.this, key + " 需在 " + rg[0] + ".." + rg[1]);
                        return;
                    }
                    String bk = AgentProps.setKey(key, String.valueOf(nv));
                    Ui.toast(MainActivity.this, key + " → " + nv
                            + (bk == null ? "（未写入：备份或重签失败，已还原）" : "，备份 " + bk));
                    buildConfigTab(filter);
                }
            }));
            intCard.addView(row);
            intShown++;
        }
        if (intShown == 0) {
            intCard.addView(Skin.text(this, "（配置里没有这些键）", Ui.DIM, 11));
        }

        LinearLayout all = Skin.card(this, content);
        all.addView(Skin.section(this, "全部有效键（只读，" + cur.size() + " 个）"));
        int n = 0;
        for (Map.Entry<String, String> e : cur.entrySet()) {
            if (filter != null && filter.length() > 0
                    && e.getKey().toLowerCase().indexOf(filter.toLowerCase()) < 0) {
                continue;
            }
            all.addView(Skin.mono(this, e.getKey() + " = " + e.getValue(), 0xFF9AA4B2));
            if (++n >= 120) {
                all.addView(Skin.text(this, "…（还有 " + (cur.size() - n) + " 个，缩小过滤词）", Ui.DIM, 10));
                break;
            }
        }
    }

    // ------------------------------------------------------------------ 日志

    private void buildLogTab() {
        content.removeAllViews();
        content.addView(Ui.title(this, "日志与取证"));

        LinearLayout src = Skin.card(this, content);
        src.addView(Skin.section(this, "来源"));
        String[] labels = {"agent.log", "suspects", "game", "crash", "时间线", "事件流"};
        LinearLayout r1 = Skin.row(this);
        for (final String s : labels) {
            boolean on = s.equals(logSource);
            r1.addView(Ui.chip(this, s, on ? 0xFF1565C0 : 0xFF2B3340, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    logSource = s;
                    buildLogTab();
                }
            }), chipParams());
        }
        src.addView(r1);

        final EditText kw = Ui.input(this, "过滤关键字：修457 / WARN / 崩溃 / 桥");
        kw.setText(logKeyword);
        src.addView(kw);
        Ui.buttonRow(this, src, new String[]{"刷新", "复制可见"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                logKeyword = String.valueOf(kw.getText());
                                buildLogTab();
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                copyToClipboard(MainActivity.this, lastLogText);
                            }
                        }
                });

        LinearLayout list = Skin.card(this, content);
        list.addView(Skin.section(this, logSource));

        // 【修814】事件流：带 since 拉增量（mod 侧环形缓冲 240 条），1 秒轮询
        if ("事件流".equals(logSource)) {
            startEventPoll(list);
            return;
        }
        // 【修789】跨源时间线：三份日志按时间合并（只在读侧合并，不动任何写入点）
        if ("时间线".equals(logSource)) {
            // 【修1081-A2】三份日志 merge 是本页最大的 FUSE 读，挪后台；回 UI 线程渲染。
            final LinearLayout flist = list;
            Threads.run(new Runnable() {
                @Override
                public void run() {
                    final List<Timeline.Entry> merged = Timeline.merge(220, 420);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            flist.addView(Ui.text(MainActivity.this, Timeline.summary(merged), Ui.DIM, 11));
                            StringBuilder sb = new StringBuilder();
                            for (String[] r : Timeline.render(merged)) {
                                int color = "A".equals(r[0]) ? Skin.VIOLET : ("M".equals(r[0]) ? Skin.CYAN : 0xFF8B98A9);
                                String line = r[1] + " " + r[0] + "│ " + r[2];
                                sb.append(line).append('\n');
                                flist.addView(Ui.mono(MainActivity.this, line, color));
                            }
                            lastLogText = sb.toString();
                            if (merged.isEmpty()) {
                                flist.addView(Ui.text(MainActivity.this, "（三份日志都没有带时间戳的行）", Ui.BAD, 11));
                            }
                        }
                    });
                }
            });
            return;
        }
        List<String> lines;
        if ("crash".equals(logSource)) {
            lines = listDir(TbPaths.crashDir(), 60);
        } else if ("suspects".equals(logSource)) {
            lines = LogReader.filter(LogReader.tail(TbPaths.suspects(), 300), logKeyword);
        } else if ("game".equals(logSource)) {
            lines = LogReader.filter(LogReader.tail(TbPaths.gameLog(), 600), logKeyword);
        } else {
            lines = LogReader.filter(LogReader.tail(TbPaths.agentLog(), 600), logKeyword);
        }
        list.addView(Skin.text(this, "命中 " + lines.size() + " 行"
                + ("agent.log".equals(logSource)
                ? " ｜ WARN " + LogReader.count(lines, "[WARN]")
                + " ｜ 崩溃 " + LogReader.count(lines, "崩溃") : ""), Ui.DIM, 11));

        int from = Math.max(0, lines.size() - 150);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < lines.size(); i++) {
            String s = lines.get(i);
            sb.append(s).append('\n');
            int color = 0xFF9AA4B2;
            if (s.indexOf("[WARN]") >= 0 || s.indexOf("⚠") >= 0) {
                color = Ui.WARN;
            }
            if (s.indexOf("崩溃") >= 0 || s.indexOf("SIGSEGV") >= 0 || s.indexOf("[FAIL]") >= 0) {
                color = Ui.BAD;
            }
            if (s.indexOf("[桥]") >= 0) {
                color = Ui.ACCENT;
            }
            list.addView(Skin.mono(this, s, color));
        }
        if (lines.size() == 0) {
            list.addView(Skin.text(this, "（空 / 读不到）", Ui.BAD, 11));
        }
        lastLogText = sb.toString();
    }

    private static String lastLogText = "";
    private static String lastRegression = "";
    /** 【修814】事件流：上次序号 + 轮询开关。 */
    private long eventSeq = 0;
    private boolean eventPolling = false;
    private final android.os.Handler eventHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());

    private LinearLayout.LayoutParams instChipParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.rightMargin = Skin.dp(this, 4);
        return p;
    }

    private LinearLayout.LayoutParams chipParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.rightMargin = Skin.dp(this, 6);
        return p;
    }

    private List<String> listDir(File d, int max) {
        List<String> out = new ArrayList<String>();
        if (d == null || !d.isDirectory()) {
            return out;
        }
        File[] fs = d.listFiles();
        if (fs == null) {
            return out;
        }
        java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long x = a.lastModified();
                long y = b.lastModified();
                return x == y ? 0 : (x < y ? 1 : -1);
            }
        });
        for (File f : fs) {
            out.add(f.getName() + "   " + f.length() + " B");
            if (out.size() >= max) {
                break;
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 遥控

    private void buildRemoteTab() {
        content.removeAllViews();
        content.addView(Ui.title(this, "遥控"));

        LinearLayout c0 = Skin.card(this, content);
        c0.addView(Skin.section(this, "桥"));
        // 【修1025-APK】P1-7/K8：桥状态与台账都移到后台线程取，主线程不再做阻塞 HTTP；
        //   桥通判定用解析结果 st.ok，不再用 "raw != null"（"HTTP 403 …" 也算通了）。
        final TextView bridgeDot = Skin.dot(this, false, "读取中…");
        c0.addView(bridgeDot);
        final EditText port = Ui.input(this, "端口（1-65535）");
        port.setText(String.valueOf(BridgeClient.port()));
        c0.addView(port);
        Ui.buttonRow(this, c0, new String[]{"保存端口", "刷新"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                // 【修1025-APK】P2-1：端口必须 1-65535，旧版任意整数都存。
                                int p;
                                try {
                                    p = Integer.parseInt(String.valueOf(port.getText()).trim());
                                } catch (Throwable t) {
                                    Ui.toast(MainActivity.this, "端口不是数字");
                                    return;
                                }
                                if (p < 1 || p > 65535) {
                                    Ui.toast(MainActivity.this, "端口需在 1-65535");
                                    return;
                                }
                                Store.putInt("bridgePort", p);
                                Ui.toast(MainActivity.this, "已保存");
                                refreshStatus();
                                buildRemoteTab();
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                buildRemoteTab();
                            }
                        }
                });
        // 【修1025-APK】P2-6：token 不当"随手一点就进剪贴板"的普通文本——要求长按并提示风险。
        TextView tokenHint = Skin.mono(this, "长按 3 秒复制 token（同机应用可读，勿外传）", 0xFF6B7280);
        tokenHint.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                copySensitive(MainActivity.this, "TerminalBane bridge token", BridgeClient.token());
                return true;
            }
        });
        c0.addView(tokenHint);

        LinearLayout c1 = Skin.card(this, content);
        c1.addView(Skin.section(this, "档位（counterLevel）"));
        final LinearLayout tierRow = Skin.row(this);
        // 【修1082-UI】tierRow 此前只声明未填充（空卡片）。补三档 pill；
        //   当前档从 state 拉回来后高亮（后台线程，回 UI 填充）。
        c1.addView(tierRow);
        c1.addView(Skin.text(this, "0 只记账 / 1 只挡关键动作 / 2 全开。改的是 BaneConfig 并落盘。", Ui.DIM, 11));
        Threads.run(new Runnable() {
            @Override
            public void run() {
                int cur = -1;
                try {
                    cur = BridgeClient.state().counterLevel;
                } catch (Throwable ignored) {
                    /* 允许：拉不到就全灰 */
                }
                final int fCur = cur;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (tierRow.getChildCount() > 0) {
                            return;   // 已被其它轮询填过
                        }
                        String[] names = {"0 记账", "1 关键", "2 全开"};
                        for (int ti = 0; ti < names.length; ti++) {
                            final String val = String.valueOf(ti);
                            boolean on = ti == fCur;
                            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                            lp.rightMargin = ti == names.length - 1 ? 0 : Skin.dp(MainActivity.this, 4);
                            tierRow.addView(Skin.pill(MainActivity.this, names[ti], on,
                                    on ? Skin.CYAN : Skin.INNER, new View.OnClickListener() {
                                        @Override
                                        public void onClick(View v) {
                                            // 【修1082-UI】带值 toggle（flip 会把 int 档位翻成非法值）。
                                            Threads.run(new Runnable() {
                                                @Override
                                                public void run() {
                                                    final String r = BridgeClient.toggle("counterLevel", val);
                                                    runOnUiThread(new Runnable() {
                                                        @Override
                                                        public void run() {
                                                            Ui.toast(MainActivity.this,
                                                                    BridgeClient.okTrue(r)
                                                                            ? ("counterLevel → " + val)
                                                                            : ("未生效：" + BridgeClient.failText(r)));
                                                            refreshStatus();
                                                        }
                                                    });
                                                }
                                            });
                                        }
                                    }), lp);
                        }
                    }
                });
            }
        });

        LinearLayout c2 = Skin.card(this, content);
        c2.addView(Skin.section(this, "快捷动作"));
        // 【修1082-UI】原 6 个动作一列平铺（每行动作名+灰色命令占两行高度，页面很长）；
        //   改为分组两列网格（emoji 图标 + 动作名），命令面按桥 exec 白名单扩充。
        //   三元组：{图标, 名称, 命令}。
        String[][][] groups = {
                {{"☀", "白天", "raw:time set day"}, {"🌙", "黑夜", "raw:time set night"},
                        {"🚫", "停雨", "raw:weather clear"}, {"🌧", "下雨", "raw:weather rain"}},
                {{"❤", "回血", "raw:effect give @s minecraft:instant_health 1 5"},
                        {"🧹", "清包", "clear"},
                        {"⚔", "获得剑", "give @s terminalbane:bane_sword"},
                        {"🗡", "剑×3", "give @s terminalbane:bane_sword 3"}},
                {{"💀", "秒杀全部", "kill"}, {"🎯", "范围处决 16", "spawn"},
                        {"📋", "类型清除", "tbk type"}, {"📊", "处决状态", "tbk status"}},
        };
        for (String[][] g : groups) {
            LinearLayout grow = Skin.row(this);
            for (int gi = 0; gi < g.length; gi++) {
                final String cmd = g[gi][2];
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                lp.rightMargin = gi == g.length - 1 ? 0 : Skin.dp(this, 6);
                lp.bottomMargin = Skin.dp(this, 6);
                grow.addView(Skin.iconBtn(this, g[gi][0], g[gi][1], new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        exec(cmd);
                    }
                }), lp);
            }
            c2.addView(grow);
        }
        c2.addView(Skin.text(this, "动作按桥 exec 白名单执行（tbk/mode/time/weather/clear @s/"
                + "effect give @s/give @s terminalbane:）；白名单外一律被 mod 拒。", Ui.DIM, 10));

        LinearLayout c3 = Skin.card(this, content);
        c3.addView(Skin.section(this, "开关（/tb/toggle 白名单）"));
        String[] keys = {"mixinDefense", "clientHooks", "lagLedger", "counterFloorOff"};
        for (final String k : keys) {
            LinearLayout row = Skin.row(this);
            TextView name = Skin.text(this, k, Ui.TXT, 12);
            name.setWidth(Skin.dp(this, 200));
            row.addView(name);
            // 【修1025-APK】K2：封条/危险键画成只读，不再给"切"按钮（点了必被 mod 拒）。
            String blocked = GuardKeys.reason(k);
            if (blocked != null) {
                row.addView(Skin.text(this, "只读·" + blocked, Skin.WARN, 10));
            } else {
                row.addView(Ui.chip(this, "切", 0xFF37474F, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        toggle(k);
                    }
                }));
            }
            c3.addView(row);
        }

        LinearLayout c4 = Skin.card(this, content);
        c4.addView(Skin.section(this, "自定义命令"));
        final EditText cmd = Ui.input(this, "短名 / raw:命令 / mode N");
        c4.addView(cmd);
        Ui.buttonRow(this, c4, new String[]{"发送", "清历史"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                String s = String.valueOf(cmd.getText()).trim();
                                if (s.length() > 0) {
                                    HISTORY.add(0, s);
                                    exec(s);
                                }
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                HISTORY.clear();
                                buildRemoteTab();
                            }
                        }
                });
        if (!HISTORY.isEmpty()) {
            c4.addView(Skin.text(this, "最近发送：", Ui.DIM, 11));
            for (int i = 0; i < Math.min(5, HISTORY.size()); i++) {
                final String h = HISTORY.get(i);
                TextView row = Skin.mono(this, "↺ " + h, Ui.ACCENT);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        exec(h);
                    }
                });
                c4.addView(row);
            }
        }

        LinearLayout c5 = Skin.card(this, content);
        c5.addView(Skin.section(this, "动作台账（尾 15 行）"));
        final LinearLayout ledgerBox = Skin.column(this);
        c5.addView(ledgerBox);
        ledgerBox.addView(Skin.text(this, "读取中…", Ui.DIM, 11));

        Threads.run(new Runnable() {
            @Override
            public void run() {
                final BridgeClient.State st = BridgeClient.state();
                final String raw = BridgeClient.ledger(15);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (st.ok) {
                            bridgeDot.setText(st.toString());
                            bridgeDot.setTextColor(Ui.GOOD);
                        } else {
                            bridgeDot.setText(st.raw == null
                                    ? "断：连不上 " + BridgeClient.baseUrl()
                                    : "桥异常：" + BridgeClient.failText(st.raw));
                            bridgeDot.setTextColor(Ui.BAD);
                        }
                        tierRow.removeAllViews();
                        for (int i = 0; i <= 2; i++) {
                            final int m = i;
                            boolean cur = st.counterLevel == m;
                            String label = m == 0 ? "观测" : (m == 1 ? "防御" : "标准");
                            tierRow.addView(Ui.chip(MainActivity.this, label + " " + m,
                                    cur ? 0xFF2E7D32 : 0xFF2B3340, new View.OnClickListener() {
                                        @Override
                                        public void onClick(View v) {
                                            exec("mode " + m);
                                        }
                                    }), chipParams());
                        }
                        ledgerBox.removeAllViews();
                        if (raw == null) {
                            ledgerBox.addView(Skin.text(MainActivity.this, "桥没连通", Ui.BAD, 11));
                            return;
                        }
                        try {
                            JSONObject o = new JSONObject(raw);
                            JSONArray arr = o.optJSONArray("lines");
                            if (arr == null || arr.length() == 0) {
                                ledgerBox.addView(Skin.text(MainActivity.this,
                                        "（空）" + o.optString("err", ""), Ui.WARN, 11));
                            } else {
                                for (int i = arr.length() - 1; i >= 0; i--) {
                                    ledgerBox.addView(Skin.mono(MainActivity.this,
                                            String.valueOf(arr.opt(i)), 0xFF9AA4B2));
                                }
                            }
                        } catch (Throwable t) {
                            ledgerBox.addView(Skin.mono(MainActivity.this, raw, 0xFF9AA4B2));
                        }
                    }
                });
            }
        });
    }

    /** 【修900】给玩家发我方物品（只走白名单内的 `give @s terminalbane:` 前缀）。 */
    private void giveSword(final int n) {
        final String cmd = "give @s terminalbane:bane_sword " + Math.max(1, n);
        Trace.log("tools", "一键给剑 " + cmd);
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final String r = BridgeClient.exec(cmd);
                final boolean ok = BridgeClient.okTrue(r);
                final String why = ok ? "" : BridgeClient.failText(r);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        // 【修1025-APK】K8：旧版 r != null 就报"已发送"，403 也算成功。
                        Ui.toast(MainActivity.this, r == null
                                ? "桥没连通（先进世界 / 看状态页）"
                                : (ok ? "已发送：给剑 ×" + Math.max(1, n)
                                : "未发送：" + why));
                    }
                });
            }
        });
    }

    private void exec(final String cmd) {
        Trace.log("main", "点击动作 " + cmd);
        Threads.run(new Runnable() {
            @Override
            public void run() {
                // 【修831】同样先展开，否则会被 exec 白名单拒
                final String real = Api.expandShort(cmd);
                // 【修1025-APK】K8/P2-2：请求前记台账基线，回执只认"新增行"，且失败不当成功。
                final String baseRaw = Api.ledgerBaseline();
                final int base = Api.countNeedle(real, baseRaw);
                final String r = BridgeClient.exec(real);
                final boolean ok = BridgeClient.okTrue(r);
                String receipt = null;
                if (ok) {
                    receipt = Api.waitReceipt(cmd, 2600, base);
                }
                final String frec = receipt;
                final String why = ok ? "" : BridgeClient.failText(r);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (r == null) {
                            Ui.toast(MainActivity.this, "桥没连通");
                        } else if (!ok) {
                            // 【修1025-APK】K8：403 exec-denied 必须明示，旧版报"已入队"。
                            Ui.toast(MainActivity.this, "未执行：" + why);
                        } else if (frec != null) {
                            Ui.toast(MainActivity.this, "已执行：" + real);
                        } else {
                            Ui.toast(MainActivity.this, "已入队，但 2.6s 内台账没出现"
                                    + "（可能服务端未就绪）");
                        }
                        if (tab == 9) {
                            buildRemoteTab();
                        }
                    }
                });
            }
        });
    }

    /** 走 /tb/toggle 改一个桥侧配置（schema 驱动的 bool 用）。 */
    private void bridgeToggle(final String key, final boolean on) {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                // 【修1025-APK】K2/K8：走 Api.toggle，mod 封条/危险键拒绝时显示原因，不再固定报"key → on"。
                String err = null;
                try {
                    Api.toggle(key, String.valueOf(on));
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.toString() : t.getMessage();
                }
                final String e = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Ui.toast(MainActivity.this, e == null
                                ? (key + " → " + (on ? "ON" : "OFF"))
                                : ("未生效：" + key + "｜" + e));
                        if (tab == 3) {
                            buildConfigTab("");
                        }
                    }
                });
            }
        });
    }

    private void toggle(final String key) {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                // 【修953】让 mod 侧取反；【修1025-APK】K2/K8：拒写要显示原因（旧版直接 toast 原始 JSON）。
                final String r = BridgeClient.toggle(key, "flip");
                final boolean ok = BridgeClient.okTrue(r);
                final String msg = ok ? (key + " 已切换")
                        : ("未生效：" + key + "｜" + BridgeClient.failText(r));
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Ui.toast(MainActivity.this, r == null ? "桥没连通" : msg);
                        if (tab == 9) {
                            buildRemoteTab();
                        }
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ 悬浮窗

    private void buildOverlayTab() {
        content.removeAllViews();
        content.addView(Ui.title(this, "悬浮窗"));

        LinearLayout c = Skin.card(this, content);
        boolean can = Diag.canOverlay(this);
        c.addView(Skin.dot(this, can, "悬浮权限：" + (can ? "已授权" : "未授权")));
        if (!can) {
            c.addView(Ui.button(this, "去系统设置授权", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        Intent i = new Intent("android.settings.action.MANAGE_OVERLAY_PERMISSION");
                        i.setData(android.net.Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Throwable t) {
                        Ui.toast(MainActivity.this, "没有这个设置页，请到「应用-特殊权限」里开");
                    }
                }
            }));
        }
        LinearLayout ovRow = Skin.row(this);
        ovRow.addView(Skin.pill(this, "开启悬浮", true, Skin.CYAN, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Trace.log("main", "点击开启悬浮，canOverlay="
                            + Diag.canOverlay(MainActivity.this));
                    startService(new Intent(MainActivity.this, OverlayService.class));
                    Ui.toast(MainActivity.this, "已请求启动（看下方运行日志）");
                } catch (Throwable t) {
                    Trace.error("main.startService", t);
                    Ui.toast(MainActivity.this, "启动失败：" + t);
                }
                buildOverlayTab();
            }
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams offLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        offLp.leftMargin = Skin.dp(this, 6);
        ovRow.addView(Skin.pill(this, "关闭悬浮", false, Skin.DIM, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopService(new Intent(MainActivity.this, OverlayService.class));
                Ui.toast(MainActivity.this, "已关闭");
            }
        }), offLp);
        c.addView(ovRow);

        LinearLayout s = Skin.card(this, content);
        s.addView(Skin.section(this, "面板外观"));
        s.addView(Skin.text(this, "宽度档（重启悬浮生效）", Ui.DIM, 11));
        LinearLayout wr = Skin.row(this);
        final String[] sizes = {"小", "中", "大"};
        for (int i = 0; i < sizes.length; i++) {
            final int idx = i;
            boolean on = Store.getInt("overlaySize", 1) == i;
            wr.addView(Ui.chip(this, sizes[i], on ? Skin.CYAN : 0xFF2B3340,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            Store.putInt("overlaySize", idx);
                            Ui.toast(MainActivity.this, "已设为「" + sizes[idx] + "」，重开悬浮生效");
                            buildOverlayTab();
                        }
                    }), chipParams());
        }
        s.addView(wr);

        s.addView(Skin.text(this, "面板刷新间隔（秒）", Ui.DIM, 11));
        final EditText sec = Ui.input(this, "2");
        sec.setText(String.valueOf(Store.getInt("overlayPoll", 3)));
        s.addView(sec);
        s.addView(Ui.button(this, "保存", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    int n = Integer.parseInt(String.valueOf(sec.getText()).trim());
                    Store.putInt("overlayPoll", Math.max(1, Math.min(30, n)));
                    Ui.toast(MainActivity.this, "已保存");
                } catch (Throwable t) {
                    Ui.toast(MainActivity.this, "不是数字");
                }
            }
        }));

        LinearLayout al = Skin.card(this, content);
        al.addView(Skin.section(this, "告警通知"));
        final boolean alertOn = Store.getInt("alertNotify", 1) == 1;
        al.addView(Skin.dot(this, alertOn, "日志命中 SIGSEGV / 崩溃 / 修457 抗摘 时发通知"));
        al.addView(Ui.button(this, alertOn ? "关闭告警" : "打开告警", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Store.putInt("alertNotify", alertOn ? 0 : 1);
                buildOverlayTab();
            }
        }));

        LinearLayout runLog = Skin.card(this, content);
        runLog.addView(Skin.section(this, "运行日志（tb-console.log）"));
        runLog.addView(Skin.mono(this, Trace.tail(24), 0xFF9AA4B2));
        Ui.buttonRow(this, runLog, new String[]{"刷新", "复制"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                buildOverlayTab();
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                copyToClipboard(MainActivity.this, Trace.tail(200));
                            }
                        }
                });

        content.addView(Skin.text(this, "用法：悬浮球可拖；点一下展开面板（状态 + 档位 + 动作 + 开关 + 台账）；"
                + "再点收起。面板在游戏内有效，不需要切出游戏。", Ui.WARN, 11));
    }

    // ------------------------------------------------------------------ agent

    private void buildAgentTab() {
        content.removeAllViews();
        content.addView(Ui.title(this, "agent 侧（javaagent）"));
        content.addView(Skin.text(this, "状态/告警走只读文件通道；命令走桥 POST /tb/agent-cmd"
                + "（同 JVM + token + HMAC，见 COMPAT proto2）。"
                + "【修1025-APK】K6：桥不可用时不再回退写未签名的 /sdcard 命令文件。", Ui.DIM, 11));
        // 【修1081-A2】state(64KB+JSON)/alert/anatomy(≤128KB)/ruleHits 都是 FUSE 大读，挪后台线程；
        //   读完后回 UI 线程一次性构页（构页逻辑原样，只是数据预取）。
        content.addView(Skin.text(this, "读取中（后台）…", Ui.DIM, 12));
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final AgentHub.State fSt = AgentHub.state();
                final String fAlert = AgentHub.alertText();
                final String fAnatomy = AgentHub.anatomy();
                final List<String> fHits = AgentHub.ruleHits(20);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        buildAgentTabData(fSt, fAlert, fAnatomy, fHits);
                    }
                });
            }
        });
    }

    private void buildAgentTabData(AgentHub.State st, String alert, String anatomyText, List<String> hits) {
        content.removeAllViews();
        content.addView(Ui.title(this, "agent 侧（javaagent）"));
        content.addView(Skin.text(this, "状态/告警走只读文件通道；命令走桥 POST /tb/agent-cmd"
                + "（同 JVM + token + HMAC，见 COMPAT proto2）。"
                + "【修1025-APK】K6：桥不可用时不再回退写未签名的 /sdcard 命令文件。", Ui.DIM, 11));

        LinearLayout health = Skin.card(this, content);
        health.addView(Skin.section(this, "健康"));
        int lv = st.level();
        String head = lv == 0 ? "● 正常" : (lv == 1 ? "● 有告警" : "● 异常/无快照");
        health.addView(Skin.text(this, head, lv == 0 ? Ui.GOOD : (lv == 1 ? Ui.WARN : Ui.BAD), 14));
        if (!st.ok) {
            health.addView(Skin.text(this, st.err.length() > 0 ? st.err : "（无数据）", Ui.BAD, 11));
        } else {
            Skin.kv(this, health, "快照年龄", String.format(java.util.Locale.US, "%.0f 秒前", st.ageSec),
                    st.ageSec > 30 ? Ui.WARN : Ui.DIM);
            Skin.kv(this, health, "transformer", String.valueOf(st.trafo), Ui.TXT);
            Skin.kv(this, health, "selfMiss", String.valueOf(st.selfMiss),
                    st.selfMiss > 0 ? Ui.BAD : Ui.GOOD);
            Skin.kv(this, health, "自检", st.selfTest == 1 ? "未命中" : (st.selfTest == 0 ? "命中" : "未跑"),
                    st.selfTest == 1 ? Ui.BAD : Ui.GOOD);
            Skin.kv(this, health, "JVMTI 轮次", String.valueOf(st.jvmtiRounds), Ui.DIM);
            Skin.kv(this, health, "CFLH 无响应", String.valueOf(st.cflhDead),
                    st.cflhDead > 0 ? Ui.BAD : Ui.GOOD);
            Skin.kv(this, health, "能力丢失", String.valueOf(st.capLost),
                    st.capLost > 0 ? Ui.BAD : Ui.GOOD);
            Skin.kv(this, health, "配置修正", String.valueOf(st.cfgFixed), Ui.DIM);
            if (st.trafoLine.length() > 0) {
                health.addView(Skin.mono(this, st.trafoLine, 0xFF8B98A9));
            }
        }
        Ui.buttonRow(this, health, new String[]{"刷新", "复制 JSON"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                buildAgentTab();
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                // 【修1081-A2】64KB 状态读挪后台（复制走剪贴板在 UI 线程）。
                                Threads.run(new Runnable() {
                                    @Override
                                    public void run() {
                                        String json = "";
                                        try {
                                            json = AgentHub.readAll(new File(AgentHub.STATE), 65536);
                                        } catch (Throwable t) {
                                            json = "";
                                        }
                                        final String fJson = json;
                                        runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                if (fJson.length() == 0) {
                                                    Ui.toast(MainActivity.this, "读不到状态文件");
                                                } else {
                                                    copyToClipboard(MainActivity.this, fJson);
                                                }
                                            }
                                        });
                                    }
                                });
                            }
                        }
                });

        // 【修1082-UI】agent 留言（note:）：agent-cmd 四命令里唯一没有 UI 入口的一个。
        //   留言直接进 agent 日志（AgentLog.info），排障时把"我在手机上做了什么"写进时间线。
        LinearLayout note = Skin.card(this, content, Skin.VIOLET);
        note.addView(Skin.section(this, "给 agent 留言（note:）"));
        final android.widget.EditText noteIn = Ui.input(this, "如：正在测试 L2 注入，先别 rearm");
        note.addView(noteIn);
        note.addView(Ui.button(this, "发送留言", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String text = String.valueOf(noteIn.getText()).trim();
                if (text.length() == 0) {
                    Ui.toast(MainActivity.this, "先写点什么");
                    return;
                }
                Threads.run(new Runnable() {
                    @Override
                    public void run() {
                        final String r = AgentHub.sendCmd("note:" + text);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                Ui.toast(MainActivity.this, r);
                                noteIn.setText("");
                            }
                        });
                    }
                });
            }
        }));

        LinearLayout al = Skin.card(this, content);
        al.addView(Skin.section(this, "告警"));
        // 【修1081-A2】alert 由 buildAgentTab 后台预读（参数 alert 传入）。
        if (alert.length() == 0) {
            al.addView(Skin.text(this, "（没有告警文件）", Ui.GOOD, 12));
        } else {
            al.addView(Skin.mono(this, alert, Ui.BAD));
            al.addView(Ui.button(this, "清除告警", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    AgentHub.clearAlert();
                    buildAgentTab();
                }
            }));
        }

        LinearLayout dis = Skin.card(this, content);
        dis.addView(Skin.section(this, "止血（disarm）"));
        boolean armed = AgentHub.disarmed();
        dis.addView(Skin.dot(this, !armed, armed ? "已止血：打断类动作只记账不动手" : "正常运行"));
        // 【修1081-H7】disarm/rearm 走后台线程发 HTTP：onClick 直接 sendCmd ⇒ NetworkOnMainThreadException
        //   被 requestRaw 的 catch(Throwable) 吞掉 ⇒ 两按钮恒失败还误报"mod 版本旧"。与下方"发送 set"同款。
        Ui.buttonRow(this, dis, new String[]{"disarm", "rearm"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                Ui.toast(MainActivity.this, "发送 disarm…");
                                Threads.run(new Runnable() {
                                    @Override
                                    public void run() {
                                        final String r = AgentHub.sendCmd("disarm");
                                        runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                Ui.toast(MainActivity.this, r);
                                                buildAgentTab();
                                            }
                                        });
                                    }
                                });
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                Ui.toast(MainActivity.this, "发送 rearm…");
                                Threads.run(new Runnable() {
                                    @Override
                                    public void run() {
                                        final String r = AgentHub.sendCmd("rearm");
                                        runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                Ui.toast(MainActivity.this, r);
                                                buildAgentTab();
                                            }
                                        });
                                    }
                                });
                            }
                        }
                });
        dis.addView(Skin.text(this, "disarm/rearm 只走 /tb/agent-cmd（nointerrupt 语义由 agent 侧落地）；"
                + "桥不可用时明示失败。"
                + "【修1025-APK】K6：不再写 terminalbane-agent-cmd.txt（旧文件通道已废弃/零鉴权）。", Ui.DIM, 10));

        LinearLayout cfg = Skin.card(this, content);
        cfg.addView(Skin.section(this, "运行中改 agent 配置"));
        cfg.addView(Skin.text(this, "格式 key=value；只允许已存在的键（拼错会被拒，不会静默无效）。"
                + "安全键（enabled/manualEditTrust 等）会被 agent 拒绝。"
                + "counterLevel 建议用下方数字输入（0..3），别写 true/false。"
                + "agent 自己写盘不会被 antiPurge 写回，但**重启游戏才生效**。", Ui.DIM, 11));
        final android.widget.EditText kv = Ui.input(this, "如 counterLevel=2");
        cfg.addView(kv);
        cfg.addView(Ui.button(this, "发送 set", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String text = String.valueOf(kv.getText()).trim();
                if (text.length() == 0) {
                    Ui.toast(MainActivity.this, "先填 key=value");
                    return;
                }
                Threads.run(new Runnable() {
                    @Override
                    public void run() {
                        final String r = AgentHub.sendCmd("set " + text);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                Ui.toast(MainActivity.this, r);
                                buildAgentTab();
                            }
                        });
                    }
                });
            }
        }));

        LinearLayout ana = Skin.card(this, content);
        ana.addView(Skin.section(this, "anatomy 热重载"));
        final android.widget.EditText ed = Skin.multiline(this, "terminalbane-anatomy.txt 内容");
        // 【修1081-A2】anatomy（≤128KB）由后台预读（参数 anatomyText 传入）。
        ed.setText(anatomyText);
        ana.addView(ed);
        Ui.buttonRow(this, ana, new String[]{"保存（触发重扫）", "重读"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                boolean ok = AgentHub.saveAnatomy(String.valueOf(ed.getText()));
                                Ui.toast(MainActivity.this, ok ? "已保存，agent 5 秒内重扫" : "保存失败");
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                buildAgentTab();
                            }
                        }
                });

        LinearLayout rules = Skin.card(this, content);
        rules.addView(Skin.section(this, "规则命中（尾 20 行）"));
        // 【修1081-A2】ruleHits 由后台预读（参数 hits 传入）。
        if (hits.isEmpty()) {
            rules.addView(Skin.text(this, "（没有 terminalbane-rule-hits.txt）", Ui.DIM, 11));
        } else {
            for (String h : hits) {
                rules.addView(Skin.mono(this, h, 0xFF8B98A9));
            }
        }
    }

    // ------------------------------------------------------------------ 工具

    private void buildToolsTab() {
        content.removeAllViews();
        content.addView(Ui.title(this, "工具"));

        // 【修900】一键给剑：走本地桥下发 `give @s terminalbane:bane_sword`（服务端执行，直接进背包）。
        //   桥的白名单只放了 `give @s terminalbane:` 前缀 ⇒ 这个按钮拿不到"任意物品"能力。
        LinearLayout giveCard = Skin.card(this, content);
        giveCard.addView(Skin.section(this, "一键给剑"));
        giveCard.addView(Skin.text(this, "点一下 = /give @s terminalbane:bane_sword；长按 = 3 把。"
                + "要先进世界、桥已连通（状态页能看到 token）。", Ui.DIM, 11));
        LinearLayout giveRow = Skin.row(this);
        TextView giveBtn = Skin.pill(this, "获得剑", true, Skin.GOOD, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                giveSword(1);
            }
        });
        giveBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                giveSword(3);
                return true;
            }
        });
        giveRow.addView(giveBtn);
        giveRow.addView(Skin.text(this, "长按=×3", Ui.DIM, 11));
        giveCard.addView(giveRow);

        // 【修818】每局摘要：两局对比就能看出对手强度变化
        LinearLayout sess = Skin.card(this, content);
        sess.addView(Skin.section(this, "最近的局（tb-sessions）"));
        List<Sessions.Item> recent = Sessions.list(6);
        if (recent.isEmpty()) {
            sess.addView(Skin.text(this, "还没有摘要（要跑完一局并正常停服才会生成）", Ui.DIM, 11));
        } else {
            java.text.SimpleDateFormat sf = new java.text.SimpleDateFormat("MM-dd HH:mm",
                    java.util.Locale.US);
            for (final Sessions.Item it : recent) {
                LinearLayout row = Skin.row(this);
                row.addView(Skin.text(this, it.name + "  " + (it.size / 1024L) + "KB  "
                        + sf.format(new java.util.Date(it.mtime)), Ui.TXT, 11), LayoutKit.weight(1f));
                row.addView(Skin.btn(this, "看", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String txt = Sessions.read(it.name);
                        Ui.toast(MainActivity.this, txt == null ? "读取失败" : txt.substring(0,
                                Math.min(180, txt.length())));
                    }
                }));
                sess.addView(row);
            }
        }

        LinearLayout reg = Skin.card(this, content);
        reg.addView(Skin.section(this, "实机回归自检"));
        reg.addView(Skin.text(this, "一次跑完：文件 / 注入 / 桥 ping / 协议 / schema / 指标 / 剑界面页 / "
                + "agent 快照 / disarm / 命令丢弃 / 悬浮权限。带 * 的是致命项。", Ui.DIM, 11));
        final LinearLayout regBox = new LinearLayout(this);
        regBox.setOrientation(LinearLayout.VERTICAL);
        reg.addView(regBox);
        Ui.buttonRow(this, reg, new String[]{"跑一遍", "复制结果"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                regBox.removeAllViews();
                                regBox.addView(Skin.text(MainActivity.this, "检查中（约 3~6 秒）…", Ui.DIM, 11));
                                Threads.run(new Runnable() {
                                    @Override
                                    public void run() {
                                        final List<Regression.Item> items = Regression.run(MainActivity.this);
                                        final String text = Regression.render(items);
                                        runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                regBox.removeAllViews();
                                                int[] sm = Regression.summary(items);
                                                regBox.addView(Skin.dot(MainActivity.this, sm[1] == 0,
                                                        sm[0] == 0 ? "全部通过" : (sm[0] + " 项失败（致命 "
                                                                + sm[1] + "）")));
                                                for (Regression.Item it : items) {
                                                    TextView row = Skin.text(MainActivity.this,
                                                            (it.ok ? "✔ " : (it.fatal ? "✘* " : "✘ ")) + it.name,
                                                            it.ok ? Ui.GOOD : (it.fatal ? Ui.BAD : Ui.WARN), 12);
                                                    regBox.addView(row);
                                                    regBox.addView(Skin.text(MainActivity.this,
                                                            "   " + it.detail, it.ok ? Ui.DIM : 0xFFFFCDD2, 11));
                                                }
                                                lastRegression = text;
                                            }
                                        });
                                    }
                                });
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                copyToClipboard(MainActivity.this,
                                        lastRegression.length() > 0 ? lastRegression : "（还没跑过）");
                            }
                        }
                });

        // 【修1025-APK】P1-7/K4：三件套核对会读桥（collect 内含 /tb/state），移到后台线程；
        //   旧版在主线程做 MD5 两个 jar + 阻塞 HTTP。
        LinearLayout ver = Skin.card(this, content);
        ver.addView(Skin.section(this, "三件套"));
        final LinearLayout verBody = Skin.column(this);
        verBody.addView(Skin.text(this, "读取中…", Ui.DIM, 11));
        ver.addView(verBody);
        Ui.buttonRow(this, ver, new String[]{"刷新", "查更新"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                buildToolsTab();
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                // 【修1025-APK】K4：逐 APK 解析 versionCode+签名，放后台线程。
                                Threads.run(new Runnable() {
                                    @Override
                                    public void run() {
                                        final String msg = VersionCheck.checkNewer(MainActivity.this);
                                        runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                Ui.toast(MainActivity.this, msg);
                                            }
                                        });
                                    }
                                });
                            }
                        }
                });
        Threads.run(new Runnable() {
            @Override
            public void run() {
                final VersionCheck.Info vi = VersionCheck.collect(MainActivity.this);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        verBody.removeAllViews();
                        verBody.addView(Skin.dot(MainActivity.this, vi.consistent,
                                "APK " + vi.apkVersion + "(" + vi.apkVersionCode + ")"
                                        + " ｜ mod " + vi.modVer + " ｜ agent " + vi.agentVer));
                        Skin.kv(MainActivity.this, verBody, "mod md5", vi.modMd5,
                                vi.modMd5.startsWith("----") ? Ui.BAD : Ui.DIM);
                        Skin.kv(MainActivity.this, verBody, "agent md5", vi.agentMd5,
                                vi.agentMd5.startsWith("----") ? Ui.BAD : Ui.DIM);
                        Skin.kv(MainActivity.this, verBody, "运行指纹",
                                vi.runtimeMatch.length() == 0 ? "（未取到）" : vi.runtimeMatch,
                                vi.consistent ? Ui.GOOD : Skin.WARN);
                        if (vi.hint.length() > 0) {
                            verBody.addView(Skin.text(MainActivity.this, vi.hint, Ui.WARN, 11));
                        }
                    }
                });
            }
        });

        LinearLayout pan = Skin.card(this, content);
        pan.addView(Skin.section(this, "panic（一键止血）"));
        pan.addView(Skin.text(this, "把会动世界的东西全关：safeMode=true、mixinAttack=false、"
                + "clientHooks=false、档位 0、agent disarm。"
                + "注意：前三个键受 mod 封条/危险键保护，桥会拒绝（修952/修1021），"
                + "结果会如实显示 —— 需要时请用游戏内 K 界面。", Ui.DIM, 11));
        pan.addView(Ui.button(this, "⚡ 执行 panic", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Threads.run(new Runnable() {
                    @Override
                    public void run() {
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
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                // 【修1025-APK】K2/K8：被 mod 封条拒绝的步骤要显示出来，
                                //   不再固定 toast"panic 已执行"。
                                copyToClipboard(MainActivity.this, r);
                                Ui.toast(MainActivity.this, "panic：" + fok + "/" + ftotal
                                        + " 步生效" + (fok < ftotal
                                        ? "（其余被拒，明细已复制）" : "（结果已复制）"));
                                buildToolsTab();
                            }
                        });
                    }
                });
            }
        }));

        LinearLayout snap = Skin.card(this, content);
        snap.addView(Skin.section(this, "配置快照 / 回滚"));
        snap.addView(Skin.text(this, "存一份当前全部可写配置；出问题一键写回。", Ui.DIM, 11));
        final android.widget.EditText label = Ui.input(this, "标签（可空），如 before-test");
        snap.addView(label);
        Ui.buttonRow(this, snap, new String[]{"存快照", "刷新列表"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                Threads.run(new Runnable() {
                                    @Override
                                    public void run() {
                                        final String r = Snapshots.save(String.valueOf(label.getText()).trim());
                                        runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                Ui.toast(MainActivity.this, r);
                                                buildToolsTab();
                                            }
                                        });
                                    }
                                });
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                buildToolsTab();
                            }
                        }
                });
        java.util.List<Snapshots.Item> items = Snapshots.list();
        if (items.isEmpty()) {
            snap.addView(Skin.text(this, "（还没有快照）", Ui.DIM, 11));
        }
        for (final Snapshots.Item it : items) {
            LinearLayout row = Skin.row(this);
            TextView name = Skin.text(this, it.label + "  (" + it.fields + " 字段)", Ui.TXT, 11);
            name.setWidth(Skin.dp(this, 210));
            row.addView(name);
            row.addView(Ui.chip(this, "恢复", 0xFF5D4037, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Threads.run(new Runnable() {
                        @Override
                        public void run() {
                            final String r = Snapshots.restore(it.file);
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    Ui.toast(MainActivity.this, r);
                                    buildToolsTab();
                                }
                            });
                        }
                    });
                }
            }));
            snap.addView(row);
        }

        LinearLayout diag = Skin.card(this, content);
        diag.addView(Skin.section(this, "诊断包"));
        diag.addView(Skin.text(this, "把三件套 md5、agent 状态、告警、桥状态、APK 日志、agent 日志"
                + "打成一份 txt 放到 Download/DSH-Go/。", Ui.DIM, 11));
        diag.addView(Ui.button(this, "导出诊断包", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Threads.run(new Runnable() {
                    @Override
                    public void run() {
                        final String path = VersionCheck.exportDiag(MainActivity.this);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                copyToClipboard(MainActivity.this, path);
                                Ui.toast(MainActivity.this, "已导出：\n" + path);
                            }
                        });
                    }
                });
            }
        }));
    }

    // ------------------------------------------------------------------ 帮助

    private void buildHelpTab() {
        content.removeAllViews();
        content.addView(Ui.title(this, "使用与排障"));

        LinearLayout c = Skin.card(this, content);
        c.addView(Skin.section(this, "起步四步"));
        c.addView(Skin.text(this, "1. 「注入」页点『注入』（写版本 json，留备份）\n"
                + "2. 启动 FCL 的 1.20.1-Forge580（换过 jar 必须重启游戏）\n"
                + "3. 「悬浮窗」授权并开启；回游戏点 TB 球\n"
                + "4. 球上状态绿 = 桥通；红 = 看「体检」页断在哪", Ui.TXT, 12));

        LinearLayout p = Skin.card(this, content);
        p.addView(Skin.section(this, "协议速查（proto=2）"));
        p.addView(Skin.mono(this, "GET  /tb/ping\nGET  /tb/state\nGET  /tb/ledger?n=30\n"
                + "POST /tb/toggle?key=&value=（封条/危险键会被拒）\n"
                + "POST /tb/exec   body=clear|kill|spawn|mode N|raw:<cmd>\n"
                + "POST /tb/agent-cmd  body=disarm|rearm|set k=v|note:<文本>（强制签名）\n"
                + "GET  /tb/schema\nGET  /tb/mixins\nPOST /tb/mixin?id=&on=\n"
                + "GET  /tb/suspects?n=50\nGET  /tb/metrics\nGET  /tb/forensics\n"
                + "（/tb/ui/set 已被 mod 永久关闭：ui-set-disabled）", Ui.DIM));
        p.addView(Skin.text(this, "头：X-TB-Token；写面另带 X-TB-Ts + X-TB-Sig"
                + "（HMAC-SHA256，规范串 METHOD\\npath(不含 query)\\nbody\\nts）", Ui.DIM, 11));

        LinearLayout r = Skin.card(this, content);
        r.addView(Skin.section(this, "桥断/写面被拒的常见原因"));
        r.addView(Skin.text(this, "· 写面被拒（key-not-allowed / ui-set-disabled）⇒ mod 封条，需游戏内改\n"
                + "· 签名告警（sigWarn>0）⇒ bridgeSigEnforce 已开但请求签名不符，看状态页「签名遥测」\n"
                + "· 换了 mod jar 没重启游戏 ⇒ 老进程里没有桥\n"
                + "· 游戏没进世界 ⇒ server 未就绪（命令只排队）\n"
                + "· terminalbane-bridge.properties 的 enabled=false\n"
                + "· FCL 的 JRE 缺 jdk.httpserver ⇒ 日志 [桥] 启动失败\n"
                + "· 端口被占 / APK 里端口与文件不一致", Ui.WARN, 11));

        LinearLayout a = Skin.card(this, content);
        a.addView(Skin.section(this, "关于"));
        a.addView(Skin.text(this, "TerminalBane Console " + versionName() + "(" + versionCode()
                + ") 安装于 " + fmtUpdTime() + "\n"
                + "包名 com.terminalbane.console ｜ targetSdk 28 ｜ minSdk 21\n"
                + "与 TerminalBane mod 的 BaneBridge 配对使用（只走 127.0.0.1）", Ui.DIM, 11));
        a.addView(Ui.button(this, "复制诊断信息（版本+日志尾）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyToClipboard(MainActivity.this, "version=" + versionName()
                        + "(" + versionCode() + ") lastUpdate=" + lastUpdateTime()
                        + "\nlog=" + Trace.tail(40));
            }
        }));
        a.addView(Ui.button(this, "复制体检报告", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Threads.run(new Runnable() {
                    @Override
                    public void run() {
                        final String rep = Diag.render(Diag.run(MainActivity.this));
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                copyToClipboard(MainActivity.this, rep);
                            }
                        });
                    }
                });
            }
        }));
    }

    // ------------------------------------------------------------------ 注入点

    private void buildMixinsTab(final String filter) {
        content.removeAllViews();
        content.addView(Ui.title(this, "注入点矩阵"));
        content.addView(Skin.text(this, "关掉某一项 = 它回到原版语义（写 mixinGateOff），其余照旧。"
                + "改完立即生效，不用重启。", Ui.DIM, 11));

        final EditText kw = Ui.input(this, "过滤 id，如 add / health / chunk");
        kw.setText(filter == null ? "" : filter);
        content.addView(kw);
        Ui.buttonRow(this, content, new String[]{"过滤", "全部打开", "刷新"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                buildMixinsTab(String.valueOf(kw.getText()).trim());
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                bulkMixinOn();
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                buildMixinsTab(filter);
                            }
                        }
                });

        final LinearLayout box = Skin.card(this, content);
        box.addView(Skin.text(this, "读取中…", Ui.DIM, 11));
        Threads.run(new Runnable() {
            @Override
            public void run() {
                String err = null;
                List<Api.Mixin> items = new ArrayList<Api.Mixin>();
                try {
                    items = Api.mixins();
                } catch (Throwable t) {
                    err = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage());
                }
                final String ferr = err;
                final List<Api.Mixin> list = items;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        box.removeAllViews();
                        if (ferr != null) {
                            box.addView(Skin.text(MainActivity.this, ferr, Ui.BAD, 12));
                            return;
                        }
                        String f = filter == null ? "" : filter.toLowerCase();
                        int shown = 0;
                        for (final Api.Mixin m : list) {
                            if (f.length() > 0 && m.id.toLowerCase().indexOf(f) < 0) {
                                continue;
                            }
                            LinearLayout row = Skin.row(MainActivity.this);
                            TextView id = Skin.text(MainActivity.this, m.id, m.off ? Ui.DIM : Ui.TXT, 11);
                            id.setWidth(Skin.dp(MainActivity.this, 210));
                            row.addView(id);
                            row.addView(Ui.chip(MainActivity.this, m.off ? "关闭" : "开启",
                                    m.off ? 0xFF5D4037 : 0xFF2E7D32,
                                    new View.OnClickListener() {
                                        @Override
                                        public void onClick(View v) {
                                            setMixin(m.id, m.off);
                                        }
                                    }));
                            box.addView(row);
                            shown++;
                        }
                        box.addView(Skin.text(MainActivity.this, "显示 " + shown + " / " + list.size(),
                                Ui.DIM, 10));
                    }
                });
            }
        });
    }

    private void setMixin(final String id, final boolean currentlyOff) {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                try {
                    Api.setMixin(id, currentlyOff);
                    final String now = id + " → " + (currentlyOff ? "开启" : "关闭");
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Ui.toast(MainActivity.this, now);
                            buildMixinsTab("");
                        }
                    });
                } catch (Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Ui.toast(MainActivity.this, "失败：" + t.getMessage());
                        }
                    });
                }
            }
        });
    }

    private void bulkMixinOn() {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                try {
                    List<Api.Mixin> items = Api.mixins();
                    int n = 0;
                    for (Api.Mixin m : items) {
                        if (m.off) {
                            Api.setMixin(m.id, true);
                            n++;
                        }
                    }
                    final int done = n;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Ui.toast(MainActivity.this, "已打开 " + done + " 项");
                            buildMixinsTab("");
                        }
                    });
                } catch (Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Ui.toast(MainActivity.this, "失败：" + t.getMessage());
                        }
                    });
                }
            }
        });
    }

    // ------------------------------------------------------------------ 嫌疑板

    private void buildSuspectsTab() {
        content.removeAllViews();
        content.addView(Ui.title(this, "嫌疑板"));
        content.addView(Skin.text(this, "来自 agent 探针与写入者取证（terminalbane-suspects.txt），"
                + "按 source+root 去重。", Ui.DIM, 11));
        final LinearLayout box = Skin.card(this, content);
        box.addView(Skin.text(this, "读取中…", Ui.DIM, 11));
        content.addView(Ui.button(this, "刷新", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                buildSuspectsTab();
            }
        }));

        Threads.run(new Runnable() {
            @Override
            public void run() {
                String err = null;
                List<Api.Suspect> list = new ArrayList<Api.Suspect>();
                try {
                    list = Api.suspects(60);
                } catch (Throwable t) {
                    err = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage());
                }
                final String ferr = err;
                final List<Api.Suspect> items = list;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        box.removeAllViews();
                        if (ferr != null) {
                            box.addView(Skin.text(MainActivity.this, ferr, Ui.BAD, 12));
                            return;
                        }
                        if (items.isEmpty()) {
                            box.addView(Skin.text(MainActivity.this, "（空）", Ui.DIM, 11));
                            return;
                        }
                        for (Api.Suspect s : items) {
                            box.addView(Skin.text(MainActivity.this, "● " + s.source, Ui.WARN, 12));
                            box.addView(Skin.mono(MainActivity.this, "  " + s.root, 0xFFB0BEC5));
                            if (s.detail.length() > 0) {
                                box.addView(Skin.mono(MainActivity.this, "  " + s.detail, 0xFF78909C));
                            }
                        }
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ 指标

    private void buildMetricsTab() {
        content.removeAllViews();
        content.addView(Ui.title(this, "指标"));
        final LinearLayout box = Skin.card(this, content);
        box.addView(Skin.text(this, "读取中…", Ui.DIM, 11));
        Ui.buttonRow(this, content, new String[]{"刷新", "抓取证包"},
                new View.OnClickListener[]{
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                buildMetricsTab();
                            }
                        },
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                packForensics();
                            }
                        }
                });

        Threads.run(new Runnable() {
            @Override
            public void run() {
                String err = null;
                Api.Metrics m = null;
                try {
                    m = Api.metrics();
                } catch (Throwable t) {
                    err = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage());
                }
                final String ferr = err;
                final Api.Metrics mm = m;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        box.removeAllViews();
                        if (ferr != null) {
                            box.addView(Skin.text(MainActivity.this, ferr, Ui.BAD, 12));
                            return;
                        }
                        LinearLayout big = Skin.row(MainActivity.this);
                        big.addView(Skin.text(MainActivity.this, String.valueOf(mm.fps), Ui.ACCENT, 30));
                        big.addView(Skin.text(MainActivity.this, " fps", Ui.DIM, 12));
                        big.addView(Skin.text(MainActivity.this, "   tps ", Ui.DIM, 12));
                        big.addView(Skin.text(MainActivity.this, mm.tps < 0 ? "?" : String.format(java.util.Locale.US, "%.1f", mm.tps),
                                Ui.ACCENT, 22));
                        box.addView(big);
                        Skin.kv(MainActivity.this, box, "实体", String.valueOf(mm.entities), Ui.TXT);
                        Skin.kv(MainActivity.this, box, "玩家", String.valueOf(mm.players), Ui.TXT);
                        Skin.kv(MainActivity.this, box, "tick", String.valueOf(mm.tick), Ui.TXT);
                        Skin.kv(MainActivity.this, box, "内存", mm.memUsed + " / " + mm.memMax + " MB", Ui.TXT);
                        Skin.kv(MainActivity.this, box, "服务端", mm.server ? "就绪" : "未就绪",
                                Ui.colorOf(mm.server));
                        try {
                            Api.Combat cb = Api.combat();
                            Skin.kv(MainActivity.this, box, "战斗", "击杀 " + cb.kills
                                    + " ｜ 欠伤 " + cb.owed + " ｜ 已还 " + cb.paid
                                    + " ｜ 致死 " + cb.dead + " ｜ 待补 " + cb.pending, Ui.TXT);
                        } catch (Throwable ignored) {
                            /* 允许：老 mod 没有 /tb/combat */
                        }
                        try {
                            java.util.List<Api.RadarItem> rs = Api.radar();
                            if (!rs.isEmpty()) {
                                box.addView(Skin.section(MainActivity.this, "雷达（最近 12 个）"));
                                for (int i = 0; i < Math.min(12, rs.size()); i++) {
                                    Api.RadarItem r = rs.get(i);
                                    box.addView(Skin.mono(MainActivity.this,
                                            String.format(java.util.Locale.US,
                                                    "%5.1fm  %-18s %4.1f/%-4.1f%s",
                                                    r.dist, r.name, r.hp, r.max,
                                                    r.player ? "  [玩家]" : ""),
                                            r.player ? Ui.ACCENT : 0xFF8B98A9));
                                }
                            }
                        } catch (Throwable ignored) {
                            /* 允许：没有雷达端点时跳过 */
                        }
                    }
                });
            }
        });
    }

    private void packForensics() {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                try {
                    final String path = Api.forensics();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            copyToClipboard(MainActivity.this, path);
                            Ui.toast(MainActivity.this, "已生成并复制路径：" + path);
                        }
                    });
                } catch (Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Ui.toast(MainActivity.this, "取证失败：" + t.getMessage());
                        }
                    });
                }
            }
        });
    }

    // ------------------------------------------------------------------ 预设

    private static final String[][] PRESETS = {
            {"观测模式", "0", "false", "false"},
            {"极限防御", "2", "true", "true"},
            {"回滚安全", "0", "true", "false"},
    };

    private void buildPresetsTab() {
        content.removeAllViews();
        content.addView(Ui.title(this, "配置预设"));
        // 【修1025-APK】P2-6：旧版文案声称"会备份 agent 配置"，实际从没读写 properties；
        //   现在如实说明：全部走 /tb/toggle，逐步显示结果，被封条拒绝的键会明确报出来。
        content.addView(Skin.text(this, "每个预设 = 一次批量改（全部走 /tb/toggle，逐键显示结果）。"
                + "被 mod 封条/危险键保护的项目会被拒并显示原因（改它们请用游戏内 K 界面）。", Ui.DIM, 11));
        for (final String[] p : PRESETS) {
            LinearLayout c = Skin.card(this, content);
            c.addView(Skin.section(this, p[0]));
            c.addView(Skin.text(this, "counterLevel=" + p[1] + " ｜ mixinDefense=" + p[2]
                    + " ｜ clientHooks=" + p[3], Ui.DIM, 11));
            c.addView(Ui.button(this, "应用「" + p[0] + "」", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applyPreset(p[0], p[1], p[2], p[3]);
                }
            }));
        }
        LinearLayout c = Skin.card(this, content);
        c.addView(Skin.section(this, "宏（一串命令）"));
        String[][] macros = {
                {"开局三连", "clear|mode 2|raw:weather clear"},
                {"秒杀+清包", "kill|clear"},
                {"收尾", "mode 0|raw:time set day"},
        };
        for (final String[] mac : macros) {
            c.addView(Skin.text(this, mac[0] + "：" + mac[1].replace("|", "  →  "), Ui.TXT, 11));
            c.addView(Ui.button(this, "跑「" + mac[0] + "」", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    runMacro(mac[0], mac[1]);
                }
            }));
        }
    }

    private void applyPreset(final String name, final String level, final String mixinDefense,
                             final String clientHooks) {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                StringBuilder log = new StringBuilder();
                int ok = 0;
                int total = 0;
                String[][] steps = {
                        {"counterLevel", level},
                        {"mixinDefense", mixinDefense},
                        {"clientHooks", clientHooks},
                };
                for (String[] st : steps) {
                    total++;
                    String r = BridgeClient.toggle(st[0], st[1]);
                    boolean good = BridgeClient.okTrue(r);
                    if (good) {
                        ok++;
                    }
                    log.append(st[0]).append('=').append(st[1])
                            .append(good ? " ✓" : " ✗ " + BridgeClient.failText(r)).append('\n');
                }
                final String detail = log.toString();
                final int fok = ok;
                final int ftotal = total;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        // 【修1025-APK】K2：不再固定报"已应用"——按真实成功数提示，明细复制到剪贴板。
                        copyToClipboard(MainActivity.this, detail);
                        Ui.toast(MainActivity.this, "预设「" + name + "」：" + fok + "/" + ftotal
                                + " 步生效" + (fok < ftotal ? "（其余被 mod 封条拒绝，明细已复制）" : ""));
                        if (tab == 7) {
                            buildPresetsTab();
                        }
                    }
                });
            }
        });
    }

    private void runMacro(final String name, final String spec) {
        Threads.run(new Runnable() {
            @Override
            public void run() {
                StringBuilder sb = new StringBuilder();
                for (String cmd : spec.split("\\|")) {
                    String c = cmd.trim();
                    if (c.length() == 0) {
                        continue;
                    }
                    String r = BridgeClient.exec(c);
                    sb.append(c).append(" → ").append(r == null ? "（桥没连通）" : r).append('\n');
                }
                final String r = sb.toString();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Ui.toast(MainActivity.this, "宏「" + name + "」已发");
                        copyToClipboard(MainActivity.this, r);
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ 公共

    private void rebuild() {
        try {
            stopEventPoll();
        } catch (Throwable ignored) {
            /* 允许：停止轮询失败不影响重建 */
        }
        switch (tab) {
            case 0:
                content.removeAllViews();
                content.addView(Skin.text(this, "读取中…", Ui.DIM, 12));
                refreshStatus();
                break;
            case 1:
                buildDiagTab();
                break;
            case 2:
                buildInjectTab();
                break;
            case 3:
                buildConfigTab("");
                break;
            case 4:
                buildMixinsTab("");
                break;
            case 5:
                buildSuspectsTab();
                break;
            case 6:
                buildMetricsTab();
                break;
            case 7:
                buildPresetsTab();
                break;
            case 8:
                buildLogTab();
                break;
            case 9:
                buildRemoteTab();
                break;
            case 10:
                buildOverlayTab();
                break;
            case 11:
                buildAgentTab();
                break;
            case 12:
                buildToolsTab();
                break;
            default:
                buildHelpTab();
                break;
        }
        // 【修773】每次切页重建 tab 条：原来只在 onCreate 建一次，点了 tab 内容变了但高亮不变。
        refreshTabBar();
    }

    private void ensureStoragePermission() {
        if (Build.VERSION.SDK_INT < 23) {
            return;
        }
        try {
            int r = checkCallingOrSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE");
            if (r == 0) {
                return;
            }
            java.lang.reflect.Method m = Activity.class.getMethod("requestPermissions",
                    String[].class, int.class);
            m.invoke(this, new String[]{
                    "android.permission.WRITE_EXTERNAL_STORAGE",
                    "android.permission.READ_EXTERNAL_STORAGE"}, Integer.valueOf(1));
        } catch (Throwable ignored) {
            /* 允许：老系统不需要 */
        }
    }

    /** 当前安装的版本号（帮助页显示，用来确认"你装的到底是哪一版"）。 */
    String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?(" + t + ")";
        }
    }

    /** 【修1025-APK】K4：真实 versionCode（读不到返回 -1）。 */
    int versionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 【修1025-APK】K4：系统安装/更新时间（版本自证的权威锚点）。 */
    long lastUpdateTime() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
        } catch (Throwable t) {
            return -1L;
        }
    }

    /** 安装时间格式化（自证用）。 */
    String fmtUpdTime() {
        long t = lastUpdateTime();
        if (t <= 0) {
            return "未知";
        }
        return new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                .format(new java.util.Date(t));
    }

    static String fileInfo(File f) {
        if (f == null || !f.isFile()) {
            return "缺失";
        }
        return f.length() + " B";
    }

    static int countFiles(File d) {
        if (d == null || !d.isDirectory()) {
            return 0;
        }
        String[] l = d.list();
        return l == null ? 0 : l.length;
    }

    static String shortMd5(File f) {
        String m = md5(f);
        return m.length() >= 8 ? m.substring(0, 8) : m;
    }

    public static String md5(File f) {
        if (f == null || !f.isFile()) {
            return "----";
        }
        FileInputStream in = null;
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            in = new FileInputStream(f);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte x : d) {
                String h = Integer.toHexString(x & 0xFF);
                if (h.length() == 1) {
                    sb.append('0');
                }
                sb.append(h);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "----";
        } finally {
            Store.close(in);
        }
    }

    /**
     * 【修1025-APK】P2-6：复制敏感内容（token）——用 ClipData 标记 + 明确风险提示；
     * 旧版一点就把 token 塞进剪贴板且无任何提示。
     */
    static void copySensitive(Activity a, String label, String text) {
        if (text == null || text.length() == 0) {
            Ui.toast(a, "没有可复制的内容（token 未就绪）");
            return;
        }
        try {
            Object cm = a.getSystemService(Activity.CLIPBOARD_SERVICE);
            Class<?> cmCls = Class.forName("android.content.ClipboardManager");
            Class<?> dataCls = Class.forName("android.content.ClipData");
            Object data = dataCls.getMethod("newPlainText", CharSequence.class, CharSequence.class)
                    .invoke(null, label, text);
            cmCls.getMethod("setPrimaryClip", dataCls).invoke(cm, data);
            Ui.toast(a, label + " 已复制：" + text.length() + " 字符（同机应用可读，勿外传）");
        } catch (Throwable t) {
            copyToClipboard(a, text);
        }
    }

    static void copyToClipboard(Activity a, String text) {
        if (text == null || text.length() == 0) {
            Ui.toast(a, "没有可复制的内容");
            return;
        }
        try {
            Object cm = a.getSystemService(Activity.CLIPBOARD_SERVICE);
            Class<?> cls = Class.forName("android.content.ClipboardManager");
            cls.getMethod("setText", CharSequence.class).invoke(cm, text);
            Ui.toast(a, "已复制 " + text.length() + " 字符");
        } catch (Throwable t) {
            Ui.toast(a, "复制失败：" + t);
        }
    }

    /** 给悬浮窗读的捷径：当前端口。 */
    public static int bridgePort() {
        return BridgeClient.port();
    }
}
