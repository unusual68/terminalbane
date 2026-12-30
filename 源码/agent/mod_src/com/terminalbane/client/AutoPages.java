package com.terminalbane.client;

import com.terminalbane.client.ModernOptions.BooleanOption;
import com.terminalbane.client.ModernOptions.CategoryOption;
import com.terminalbane.client.ModernOptions.DoubleSliderOption;
import com.terminalbane.client.ModernOptions.LabelOption;
import com.terminalbane.client.ModernOptions.StringOption;
import com.terminalbane.core.BaneConfig;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 【车45BG ·修551】**补全页**：把「配置文件里能改、界面却没有入口」的开关批量搬进界面。
 *
 * <p>体检结论（车45BF）：agent 侧 81 键里约 53 键界面改不了（含 {@code callFixes}）；mod 侧约 67 个
 * {@code BaneConfig} 字段没有页面入口。与其一个个手写，这里**用反射枚举字段**生成行：
 * <ul>
 *   <li>agent 页：布尔/整型/长整型/字符串键 → {@link AgentBridge}（布尔走 setBool=写令牌+热生效；其余落盘+10s 热重载）；</li>
 *   <li>mod 页：{@code BaneConfig} 的 public static 布尔字段 → 反射读写 + {@code BaneConfig.save()}；</li>
 *   <li>【车45EC ·修593】补漏：agent 侧 long 键（9 个）＋ mod 侧「无手写入口」的 16 个数值键 → 补齐滑块（保守范围表见 {@link #MOD_RANGE}）。</li>
 * </ul>
 * 任何反射失败都只跳过该项，绝不让控制台开不出来。
 */
public final class AutoPages {

    /** 【修626-BN · 合并】隐藏名单：这些键不再出现在"全部开关"页里。
     *  A 类 = 等于原版 /gamerule（用命令改即可）；B 类 = 已由「特效档位 fxLevel」统一控制。 */
    private static final java.util.Set<String> HIDDEN = new java.util.HashSet<String>(java.util.Arrays.asList(
            // A.（已删除：sys* 十个 gamerule 重复键，改用原版 /gamerule）
            // B. 已合并进"特效档位 fxLevel"（画面 → 数值页）
            "critEffect", "critParticles", "hitParticles", "blockParticles", "clearOrbs",
            "swordGlint", "swordBeamFx", "swordShardFx", "swordHoverArc", "swordSpace",
            "fancySword", "fancyUi", "uiSmooth", "tooltipCosmic", "lightningColor",
            "shaderLazyLoad", "screenFlashGuard", "swapOverlay", "superForceRender",
            // 【20261222 审查】历史死开关（当前运行时零读取；字段/读写保留仅兼容旧配置，界面不再显示）
            "sneakReleaseSweep", "swordParryPulse", "swordYaHoldPurge"
    ));

    private AutoPages() {
    }

    // ================================================================== 数值键范围表
    //
    // 【CR88n · 2026-10-27】清理死代码：buildAgentAllPart / buildModAllPart 及其常量
    //   AGENT_BOOL_PARTS / MOD_BOOL_PARTS 一并删除。
    //   证据：全树 grep 无任何引用（页表 BaneConfigScreen.PAGE_TABLE 只用 buildAgentGroup /
    //   buildModGroup 语义分组版）；626-CQ 只删了它们的 *_AllPage 兄弟，漏了 *_AllPart。
    //   保留 parseInt / parseLong / MOD_RANGE —— 仍被 buildAgentGroup / buildModNumeric 使用。

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s == null ? "0" : s.trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 【车45EC ·修593】长整型解析（毫秒参数用；失败=0）。 */
    private static long parseLong(String s) {
        try {
            return Long.parseLong(s == null ? "0" : s.trim());
        } catch (Throwable t) {
            return 0L;
        }
    }

    // ================================================================== mod 全键页

    /**
     * 【车45EC ·修593】「数值键补入口」保守范围表：键 → {min, max, step}。
     * <p>只收录「界面核查确认无任何手写入口」的 16 个非布尔键；范围取保守值，改动立即保存。
     */
    private static final Map<String, double[]> MOD_RANGE = new LinkedHashMap<String, double[]>();

    static {
        // 【修626-BN · 合并】特效档位：把 ~20 个"纯观感"键合成这一个（-1=不干预）
        MOD_RANGE.put("fxLevel", new double[]{-1.0D, 3.0D, 1.0D});
        MOD_RANGE.put("allReturnLevel", new double[]{1.0D, 4.0D, 1.0D});
        MOD_RANGE.put("counterLevel", new double[]{0.0D, 3.0D, 1.0D});
        MOD_RANGE.put("hitLightningCount", new double[]{1.0D, 8.0D, 1.0D});
        MOD_RANGE.put("hitLightningFlashes", new double[]{0.0D, 60.0D, 1.0D});
        MOD_RANGE.put("hitLightningUseType", new double[]{0.0D, 4.0D, 1.0D});
        MOD_RANGE.put("killFinishHoldMs", new double[]{0.0D, 3600000.0D, 60000.0D});
        MOD_RANGE.put("reachBonus", new double[]{0.0D, 64.0D, 0.5D});
        MOD_RANGE.put("slayLightningBurstCount", new double[]{1.0D, 12.0D, 1.0D});
        MOD_RANGE.put("speedBonus", new double[]{0.0D, 10.0D, 0.05D});
        MOD_RANGE.put("suppressSeconds", new double[]{0.0D, 600.0D, 1.0D});
        MOD_RANGE.put("sweepLimit", new double[]{0.0D, 4096.0D, 1.0D});
        MOD_RANGE.put("swordDropMultiplier", new double[]{1.0D, 5.0D, 1.0D});
        MOD_RANGE.put("swordParryJustSeconds", new double[]{0.0D, 5.0D, 0.05D});
        // 【20261222 审查】swordYaHoldPurgeLimit 随“按住右键逐 tick 全清”死功能一起隐藏（字段保留兼容）
        MOD_RANGE.put("voidPlatformRadius", new double[]{0.0D, 64.0D, 1.0D});
    }

    /** 兼容旧入口（= 分区 1）。 */
// [626-CQ] removed unreachable page builder: buildModAllPage (0 options, superseded by the *Part pages)



    // ================================================================== 2026-10-21 语义分组
    //  原来「底层键①…⑦ / 设置①…⑫」是**按行数切片**，页名只有数字，用户找不到东西。
    //  现在按“域 + 前缀”分成人话页；未命中的进「其他开关」，数值键单独一页。

    /** mod 布尔键的语义分组：{页名, 逗号分隔的前缀}；最后一组是兜底。 */
    private static final String[][] MOD_GROUPS = {
            {"剑与攻击", "sword,attack,hit,kill,chain,left,right,sneak,sweep,slay,death,assault,domain,reach,crit,combat,suppress,stubborn,semantic,allreturn,killfinish,pursuit,typehunt,special,combo,lethal,atk,deep"},
            {"防御保命", "immune,defense,holder,ward,shield,regen,clear,fall,fire,voiddescent,voidrescue,respawn,life,lifesteal,hunger,halo,buff,armor,inv,guard,damage,safe,lab,second,totem,heal,bare,golden,body,immortal,pick,kick,swallow,annihilate"},
            {"世界修复", "void,world,chunk,block,fix,gamerule,teleport,position,entity,spawn,drop,item,container,light,warden,fake,puppet,ghost,track,pickup,zero,boundary,slot,inventory,memory,sys,dummy,nbt,anchor,force,stall"},
            {"对抗容器", "mixin,counter,klass,field,store,thread,freeze,lock,no,server,client,packet,sync,data,attr,ability,mode,player,config,anti,cross,outbound,payload,command,bytecode,tccl,watchdog,native,ref,restore,trust,tech,break,load,writer,custom,vanilla,echo,nullifier,event,capability,tag,bridge,execution,seal,class,on,boss,truth,heavy,access"},
            {"观测自检", "guardpulse,self,lag,log,trace,audit,killtrace,heart,report,stats,diag,probe,sentinel,watch,ledger,action,agent,move,pos,state,suspect,qos,archive,exterminate,read,idle,resource,iteration,identity,entry,session"},
            {"界面视觉", "fancy,ui,tooltip,color,lightning,fx,cosmic,render,renderer,shader,screen,swap,super,camera,hud,blade,model,particle,sound,mute,visual,theme,font,key,input,wanyue,hide"},
            {"其他·mod", ""}
    };

    /** agent 布尔键的语义分组：{页名, 逗号分隔的前缀}；最后一组是兜底。 */
    private static final String[][] AGENT_GROUPS = {
            {"封印规则", "seal,extra,drill,opaque,vanillahost,allreturn,structural,tablesilence,guardword,containerword,restore,reverter,mixin,noseal,autoseal,proposal,approved,denied,render,shared,global,mod,entity,block,autoWrap,pseudo,retrofit,rebuild,held,reentry,safeMode,protect,onlyDrill,preReady,startup,never"},
            {"调用点", "call,patch,strip,overwrite,inject,transform,byte,class,jar,preseal,verify,fingerprint,selfattach,selfjump,selfproof,offset,reflect,indy,lambda,field,static,access,vanilla,hidden,coremod,combo,transformer,pipeline"},
            {"线程原生", "thread,native,exit,instrument,attach,kill,freeze,loop,tick,watchdog,stall,bus,hook,boot,launch,hb,keepalive,lastgasp,ffm,jvmti"},
            {"观测日志", "log,trace,audit,stats,report,diag,probe,ledger,dump,heartbeat,service,silence,rules,digest,state,path,err,crash,path,self,verbose,quiet,learn,watch,sentinel,manual"},
            {"性能保护", "max,min,budget,rate,throttle,limit,timeout,ms,cap,buffer,queue,load,shed,churn,idle,resource"},
            {"其他·agent", ""}
    };

    private static boolean startsAny(String name, String prefixes) {
        if (name == null) {
            return false;
        }
        String n = name.toLowerCase(Locale.ROOT);
        if (prefixes == null || prefixes.isEmpty()) {
            return true; // 兜底组
        }
        for (String p : prefixes.split(",")) {
            String s = p.trim();
            if (!s.isEmpty() && n.startsWith(s)) {
                return true;
            }
        }
        return false;
    }

    private static int groupOf(String name, String[][] groups) {
        for (int i = 0; i < groups.length - 1; i++) {
            if (startsAny(name, groups[i][1])) {
                return i;
            }
        }
        return groups.length - 1;
    }

    private static java.util.List<Field> modBools() {
        java.util.List<Field> out = new ArrayList<>();
        try {
            for (Field f : BaneConfig.class.getFields()) {
                if (Modifier.isStatic(f.getModifiers()) && f.getType() == boolean.class && !HIDDEN.contains(f.getName())) {
                    out.add(f);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：反射枚举失败时返回已收集项（界面不能因此打不开） */
        }
        out.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }

    private static java.util.List<Field> agentFields() {
        java.util.List<Field> out = new ArrayList<>();
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.AgentConfig", false, ClassLoader.getSystemClassLoader());
            for (Field f : c.getFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    out.add(f);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：反射枚举失败时返回已收集项（界面不能因此打不开） */
        }
        out.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }

    /** mod 高级开关：按语义组枚举布尔键；页名是人话，替代原来的「设置①…⑫」。 */
    public static void buildModGroup(BaneConfigScreen host, int index) {
        final int idx = Math.max(0, Math.min(MOD_GROUPS.length - 1, index));
        final String name = MOD_GROUPS[idx][0];
        host.add(new LabelOption("§7mod §f高级开关§7 · §f" + name
                + "§7（自动枚举；原键名在每行 tooltip；改动立即保存）"));
        java.util.List<Field> all = modBools();
        java.util.List<Field> show = new ArrayList<>();
        for (Field f : all) {
            if (groupOf(f.getName(), MOD_GROUPS) == idx) {
                show.add(f);
            }
        }
        if (show.isEmpty()) {
            host.add(new LabelOption("§8本组暂无开关（键可能被归到其它组）"));
            return;
        }
        host.add(new CategoryOption("◆" + name + "（" + show.size() + "）"));
        String sub = "";
        for (Field f : show) {
            String g = groupOf(f.getName(), MOD_GROUPS) == idx ? prefixOf(f.getName()) : "其他";
            if (!g.equals(sub)) {
                sub = g;
                host.add(new CategoryOption("§8·" + g + "…"));
            }
            host.add(new BooleanOption(KeyNames.cn(f.getName()), "原键名：" + f.getName() + "｜" + KeyNames.desc(f.getName()) + "（mod 侧开关，改动立即保存）", () -> getModBool(f), v -> setModBool(f, v)));
        }
    }

    /** mod 数值键（原「设置⑫」）：单独一页，避免和语义开关混在一起。 */
    public static void buildModNumeric(BaneConfigScreen host) {
        host.add(new LabelOption("§7mod §f高级开关§7 · §f数值与阈值§7（补入口；改动立即保存）"));
        java.util.List<Field> nums = new ArrayList<>();
        for (Field f : BaneConfig.class.getFields()) {
            if (Modifier.isStatic(f.getModifiers()) && MOD_RANGE.containsKey(f.getName())) {
                nums.add(f);
            }
        }
        nums.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        if (nums.isEmpty()) {
            host.add(new LabelOption("§8本组暂无数值键"));
            return;
        }
        host.add(new CategoryOption("◆数值与阈值（" + nums.size() + "）"));
        for (Field f : nums) {
            final Field ff = f;
            final double[] r = MOD_RANGE.get(f.getName());
            boolean intLike = (ff.getType() != float.class && ff.getType() != double.class);
            String rng = (r[2] >= 1.0D)
                    ? ((long) r[0]) + "~" + ((long) r[1])
                    : r[0] + "~" + r[1];
            host.add(new DoubleSliderOption(KeyNames.cn(ff.getName()), "原键名：" + ff.getName() + "｜" + KeyNames.desc(ff.getName())
                            + "（保守范围" + rng + "；改动立即保存）", () -> readNum(ff), v -> writeNum(ff, v), r[0], r[1], r[2], intLike));
        }
    }

    /** agent 高级开关：按语义组枚举布尔键；页名是人话，替代原来的「底层键①…⑦」。 */
    public static void buildAgentGroup(BaneConfigScreen host, int index) {
        final int idx = Math.max(0, Math.min(AGENT_GROUPS.length - 1, index));
        final String name = AGENT_GROUPS[idx][0];
        host.add(new LabelOption("§7agent §f高级开关§7 · §f" + name
                + "§7（自动枚举；改动立即热生效；原键名在 tooltip）"));
        java.util.List<Field> all = agentFields();
        if (all.isEmpty()) {
            host.add(new LabelOption("§c读不到 agent 类（agent 未加载？）"));
            return;
        }
        java.util.List<Field> show = new ArrayList<>();
        for (Field f : all) {
            if (f.getType() == boolean.class && groupOf(f.getName(), AGENT_GROUPS) == idx) {
                show.add(f);
            }
        }
        if (show.isEmpty()) {
            host.add(new LabelOption("§8本组暂无开关（键可能被归到其它组）"));
            return;
        }
        host.add(new CategoryOption("◆" + name + "（" + show.size() + "）"));
        String sub = "";
        for (Field f : show) {
            String key = f.getName();
            String g = prefixOf(key);
            if (!g.equals(sub)) {
                sub = g;
                host.add(new CategoryOption("§8·" + g + "…"));
            }
            host.add(new BooleanOption(KeyNames.cn(key), "原键名：" + key + "｜" + KeyNames.desc(key) + "｜改动立即生效（并写守卫令牌）", () -> AgentBridge.getBool(key, true), v -> AgentBridge.setBool(key, v)));
        }
    }

    /** agent 名单/规则文本（原「底层键⑥」）。 */
    public static void buildAgentStrings(BaneConfigScreen host) {
        host.add(new LabelOption("§7agent §f高级开关§7 · §f名单 / 规则 / 路径文本§7（原键名在 tooltip；名单类多数用逗号或 ~ 分隔）"));
        java.util.List<Field> paths = new ArrayList<>();
        java.util.List<Field> lists = new ArrayList<>();
        for (Field f : agentFields()) {
            if (f.getType() != String.class || "guardToken".equals(f.getName())) {
                continue;
            }
            String key = f.getName();
            boolean pathLike = key.endsWith("File") || key.endsWith("Dir") || key.endsWith("Path") || "structuralMode".equals(key);
            (pathLike ? paths : lists).add(f);
        }
        if (paths.isEmpty() && lists.isEmpty()) {
            host.add(new LabelOption("§8本组暂无数值/文本键"));
            return;
        }
        if (!paths.isEmpty()) {
            host.add(new CategoryOption("◆路径 / 模式（" + paths.size() + "）"));
            for (Field f : paths) {
                String key = f.getName();
                host.add(new StringOption(KeyNames.cn(key),
                        "原键名：" + key + "｜" + KeyNames.desc(key) + "（路径 / 模式参数，按原样填写；留空可能使对应功能失效）",
                        () -> AgentBridge.get(key, ""), v -> AgentBridge.setString(key, v), "按原样填写"));
            }
        }
        if (!lists.isEmpty()) {
            host.add(new CategoryOption("◆名单 / 规则（" + lists.size() + "）"));
            for (Field f : lists) {
                String key = f.getName();
                host.add(new StringOption(KeyNames.cn(key),
                        "原键名：" + key + "｜" + KeyNames.desc(key) + "（分隔符照原文件：多数是逗号或 ~；留空 = 不用）",
                        () -> AgentBridge.get(key, ""), v -> AgentBridge.setString(key, v), "空 = 不用"));
            }
        }
    }


    /** agent 数值参数（原「底层键⑦」）。 */
    public static void buildAgentNumeric(BaneConfigScreen host) {
        host.add(new LabelOption("§7agent §f高级开关§7 · §f数值参数§7（落盘后 agent 10 秒内热重载）"));
        java.util.List<Field> nums = new ArrayList<>();
        for (Field f : agentFields()) {
            if (f.getType() == int.class || f.getType() == long.class) {
                nums.add(f);
            }
        }
        if (nums.isEmpty()) {
            host.add(new LabelOption("§8本组暂无数值键"));
            return;
        }
        host.add(new CategoryOption("◆数值参数（" + nums.size() + "）"));
        for (Field f : nums) {
            final String key = f.getName();
            double max;
            double step;
            switch (key) {
                case "logMaxLines": max = 20000.0D; step = 100.0D; break;
                case "interceptionTier": max = 2.0D; step = 1.0D; break;
                case "heartbeatIntervalMs":
                case "heartbeatQuickMs": max = 60000.0D; step = 500.0D; break;
                case "injectSweepIntervalMs":
                case "nativeAuditIntervalMs": max = 600000.0D; step = 1000.0D; break;
                case "noSealTtlHours": max = 168.0D; step = 1.0D; break;
                case "noSealStrikes": max = 20.0D; step = 1.0D; break;
                case "tableSilenceMax":
                case "renderSilenceMax":
                case "patcherSilenceMax":
                case "crashRecentMax": max = 512.0D; step = 1.0D; break;
                default:
                    boolean big = key.toLowerCase(Locale.ROOT).contains("ms");
                    max = big ? 600000.0D : 512.0D;
                    step = big ? 1000.0D : 1.0D;
                    break;
            }
            host.add(new DoubleSliderOption(KeyNames.cn(key), "原键名：" + key + "｜" + KeyNames.desc(key) + "（0~" + (int) max
                            + "；落盘后 agent 10 秒内热重载）", () -> (double) parseInt(AgentBridge.get(key, "0")), v -> AgentBridge.setString(key, Integer.toString((int) Math.round(v))), 0.0D, max, step, true));
        }
    }


    /** 首段小写前缀（给组内小标题用）。 */
    private static String prefixOf(String name) {
        if (name == null) {
            return "其他";
        }
        int i = 0;
        while (i < name.length() && Character.isLowerCase(name.charAt(i))) {
            i++;
        }
        return i == 0 ? "其他" : name.substring(0, i);
    }

    /** 取「前缀组」：首个大写字母前的小写串（swordRefill → sword；guardX → guard）。 */
    private static String groupOf(String name) {
        int i = 0;
        while (i < name.length() && Character.isLowerCase(name.charAt(i))) {
            i++;
        }
        return i == 0 ? "其他" : name.substring(0, i);
    }

    private static boolean getModBool(Field f) {
        try {
            return f.getBoolean(null);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setModBool(Field f, boolean v) {
        try {
            f.setBoolean(null, v);
            com.terminalbane.core.ConfigWriteMark.note(f.getName(), Boolean.valueOf(v));
            BaneConfig.save(); // 与其它页面一致：改完立即落盘
        } catch (Throwable ignored) {
            /* 允许：反射枚举失败时返回已收集项（界面不能因此打不开） */
        }
    }

    /** 【车45EC ·修593】读一个静态数值字段（失败=0）。 */
    private static double readNum(Field f) {
        try {
            Object v = f.get(null);
            return v instanceof Number ? ((Number) v).doubleValue() : 0.0D;
        } catch (Throwable t) {
            return 0.0D;
        }
    }

    /** 【车45EC ·修593】写一个静态数值字段（按字段类型回写）＋立即落盘。 */
    private static void writeNum(Field f, double v) {
        try {
            Class<?> t = f.getType();
            if (t == int.class) {
                f.setInt(null, (int) Math.round(v));
            } else if (t == long.class) {
                f.setLong(null, Math.round(v));
            } else if (t == float.class) {
                f.setFloat(null, (float) v);
            } else {
                f.setDouble(null, v);
            }
            // 【修1090】自写标记：数值页改阈值/档位后，字段哨兵不当成外部改写。
            com.terminalbane.core.ConfigWriteMark.note(f.getName());
            BaneConfig.save();
        } catch (Throwable ignored) {
            /* 允许：反射枚举失败时返回已收集项（界面不能因此打不开） */
        }
    }
}
