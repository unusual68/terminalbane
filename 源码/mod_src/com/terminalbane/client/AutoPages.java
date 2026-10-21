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
            "bladeObjModel", "shaderLazyLoad", "screenFlashGuard", "swapOverlay", "superForceRender"
    ));

    private AutoPages() {
    }

    // ================================================================== agent 全键页

    /** 【车45EX ·修614】agent「全部键」拆成多少页来放布尔开关（每页 ≈20 行 ⇒ 不用滑）。 */
    private static final int AGENT_BOOL_PARTS = 5;

    /** 【车45EX ·修614】mod「全部开关」拆成多少页（203 个布尔键，每页 ≈19 行）。 */
    private static final int MOD_BOOL_PARTS = 11;

    /** 兼容旧入口（= 分区 1）。 */
// [626-CQ] removed unreachable page builder: buildAgentAllPage (0 options, superseded by the *Part pages)


    /**
     * 【车45EX · 修614】**agent 全部键 · 分区页**（用户反馈“一页塞太多、滑动很麻烦” ⇒ 按行数切片）。
     * <p>分区：1..{@link #AGENT_BOOL_PARTS} = 布尔开关分片（按前缀分组、组不跨页拆开顺序不变）；
     * 然后 ①名单/规则文本 ②数值参数（int/long）。
     * <p>切片按**行数**（不是语义）——保证每页都在一屏内；想找某个键用顶部页片 + 每行 tooltip 里的原键名。
     */
    public static void buildAgentAllPart(BaneConfigScreen host, int part) {
        final int p = Math.max(1, part);
        List<String> bools = new ArrayList<>();
        List<String> strings = new ArrayList<>();
        List<String> ints = new ArrayList<>();
        List<String> longs = new ArrayList<>();
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.AgentConfig", false, ClassLoader.getSystemClassLoader());
            for (Field f : c.getFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                String n = f.getName();
                if (f.getType() == boolean.class) {
                    bools.add(n);
                } else if (f.getType() == int.class) {
                    ints.add(n);
                } else if (f.getType() == long.class) {
                    longs.add(n); // 【车45EC ·修593】长整型补入口（原 AutoPages 遗漏 long）
                } else if (f.getType() == String.class && !"guardToken".equals(n)) {
                    strings.add(n);
                }
            }
        } catch (Throwable t) {
            host.add(new LabelOption("§c读不到 agent 类（agent 未加载？）：" + t.getClass().getSimpleName()));
        }
        Collections.sort(bools);
        Collections.sort(strings);
        Collections.sort(ints);
        Collections.sort(longs);

        final int totalPages = AGENT_BOOL_PARTS + 2;
        if (p <= AGENT_BOOL_PARTS) {
            // —— 布尔开关分片 ——
            final int total = bools.size();
            final int per = Math.max(1, (int) Math.ceil(total / (double) AGENT_BOOL_PARTS));
            int from = (p - 1) * per;
            int to = Math.min(total, from + per);
            host.add(new LabelOption("§7agent §f全部键§7 · 分区 §f" + p + "§7/§f" + totalPages
                    + "§7（布尔开关分片；改动立即热生效，原键名在每行 tooltip）。"));
            if (from >= total) {
                host.add(new LabelOption("§8本区无内容（agent 布尔键共" + total + " 项 ⇒ 分区 " + p + " 为空）。"));
                return;
            }
            host.add(new CategoryOption("agent · 布尔开关（第" + (from + 1) + "~" + to + " 项 / 共 " + total + "）"));
            String group = "";
            for (int i = from; i < to; i++) {
                String k = bools.get(i);
                // 【车45EF ·修596】与「全开」页对齐：布尔大列表按前缀 ◆ 分组（原 95 项平铺）
                String g = groupOf(k);
                if (!g.equals(group)) {
                    group = g;
                    host.add(new CategoryOption("◆" + group));
                }
                // 【车45BH ·修552】显示中文人话，原键名放 tooltip（看得懂 + 还能对上配置）
                host.add(new BooleanOption(KeyNames.cn(k),
                        "原键名：" + k + "｜" + KeyNames.desc(k) + "｜改动立即生效（并写守卫令牌）",
                        () -> AgentBridge.getBool(k, true), v -> AgentBridge.setBool(k, v)));
            }
            return;
        }
        if (p == AGENT_BOOL_PARTS + 1) {
            // —— 名单/规则文本 ——
            host.add(new LabelOption("§7agent §f全部键§7 · 分区 §f" + p + "§7/§f" + totalPages
                    + "§7（名单 / 规则文本）。"));
            host.add(new CategoryOption("agent · 名单/规则文本（" + strings.size() + "）"));
            for (String k : strings) {
                host.add(new StringOption(KeyNames.cn(k),
                        "原键名：" + k + "｜" + KeyNames.desc(k) + "（分隔符照原文件：多数是逗号或 ~；留空 = 不用）",
                        () -> AgentBridge.get(k, ""), v -> AgentBridge.setString(k, v), "空 = 不用"));
            }
            host.add(new LabelOption("§8提示：callFixes / sealMethods 这类名单键就在上面文本框里（单行滚动显示；"
                    + "改完翻页或关闭界面即落盘）。"));
            return;
        }
        if (p == AGENT_BOOL_PARTS + 2) {
            // —— 数值参数（int / long） ——
            host.add(new LabelOption("§7agent §f全部键§7 · 分区 §f" + p + "§7/§f" + totalPages
                    + "§7（数值参数；落盘后 agent 10 秒内热重载）。"));
            host.add(new CategoryOption("agent · 数值参数（" + (ints.size() + longs.size()) + "）"));
            for (String k : ints) {
                final String key = k;
                boolean big = k.toLowerCase(Locale.ROOT).contains("ms");
                double max = big ? 600000.0D : 512.0D;
                double step = big ? 1000.0D : 1.0D;
                host.add(new DoubleSliderOption(KeyNames.cn(k),
                        "原键名：" + k + "｜" + KeyNames.desc(k) + "（0~" + (int) max
                                + "；落盘后 agent 10 秒内热重载）",
                        () -> (double) parseInt(AgentBridge.get(key, "0")),
                        v -> AgentBridge.setString(key, Integer.toString((int) Math.round(v))),
                        0.0D, max, step, true));
            }
            // 【车45EC ·修593】长整型（毫秒参数）——原 AutoPages 只覆盖 boolean/int/String，这里补齐
            for (String k : longs) {
                final String key = k;
                boolean big = k.toLowerCase(Locale.ROOT).contains("ms");
                double max = big ? 1200000.0D : 512.0D;
                double step = big ? 1000.0D : 1.0D;
                host.add(new DoubleSliderOption(KeyNames.cn(k),
                        "原键名：" + k + "｜" + KeyNames.desc(k) + "（0~" + (long) max
                                + "；长整型毫秒参数；落盘后 agent 10 秒内热重载）",
                        () -> (double) parseLong(AgentBridge.get(key, "0")),
                        v -> AgentBridge.setString(key, Long.toString(Math.round(v))),
                        0.0D, max, step, true));
            }
            return;
        }
        host.add(new LabelOption("§8分区超界（p=" + p + "）：用顶部页片在 1~" + totalPages + " 之间选。"));
    }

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
        MOD_RANGE.put("swordYaHoldPurgeInterval", new double[]{1.0D, 20.0D, 1.0D});
        MOD_RANGE.put("swordYaHoldPurgeLimit", new double[]{0.0D, 2000.0D, 1.0D});
        MOD_RANGE.put("voidPlatformRadius", new double[]{0.0D, 64.0D, 1.0D});
    }

    /** 兼容旧入口（= 分区 1）。 */
// [626-CQ] removed unreachable page builder: buildModAllPage (0 options, superseded by the *Part pages)


    /**
     * 【车45EX · 修614】**mod 全部开关 · 分区页**（203 个布尔键 ⇒ 原来一页要滑很久）。
     * <p>分区 1..{@link #MOD_BOOL_PARTS} = 布尔开关按行数分片（保持前缀分组顺序）；最后一区 = 数值参数。
     */
    public static void buildModAllPart(BaneConfigScreen host, int part) {
        final int p = Math.max(1, part);
        List<Field> bools = new ArrayList<>();
        List<Field> nums = new ArrayList<>();
        try {
            for (Field f : BaneConfig.class.getFields()) {
                if (!Modifier.isStatic(f.getModifiers()) || HIDDEN.contains(f.getName())) {
                    continue;   // 【修626-BN】隐藏：等同原版 gamerule / 已并入特效档位
                }
                if (f.getType() == boolean.class) {
                    bools.add(f);
                } else if ((f.getType() == int.class || f.getType() == long.class
                        || f.getType() == float.class || f.getType() == double.class)
                        && MOD_RANGE.containsKey(f.getName())) {
                    // 【车45EC ·修593】只收「核查确认无手写入口」的数值键（保守名单，见 MOD_RANGE）
                    nums.add(f);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：反射枚举失败时返回已收集项（界面不能因此打不开） */
        }
        bools.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        nums.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        final int totalPages = MOD_BOOL_PARTS + 1;

        if (p <= MOD_BOOL_PARTS) {
            final int total = bools.size();
            final int per = Math.max(1, (int) Math.ceil(total / (double) MOD_BOOL_PARTS));
            int from = (p - 1) * per;
            int to = Math.min(total, from + per);
            host.add(new LabelOption("§7mod §f全部开关§7 · 分区 §f" + p + "§7/§f" + totalPages
                    + "§7（改动立即保存；原键名在每行 tooltip）。"));
            if (from >= total) {
                host.add(new LabelOption("§8本区无内容（mod 布尔键共" + total + " 项 ⇒ 分区 " + p + " 为空）。"));
                return;
            }
            host.add(new CategoryOption("mod · 全部开关（第" + (from + 1) + "~" + to + " 项 / 共 " + total + "）"));
            String group = "";
            for (int i = from; i < to; i++) {
                Field f = bools.get(i);
                String g = groupOf(f.getName());
                if (!g.equals(group)) {
                    group = g;
                    host.add(new CategoryOption("◆" + group));
                }
                host.add(new BooleanOption(KeyNames.cn(f.getName()),
                        "原键名：" + f.getName() + "｜" + KeyNames.desc(f.getName()) + "（mod 侧开关，改动立即保存）",
                        () -> getModBool(f), v -> setModBool(f, v)));
            }
            if (bools.isEmpty()) {
                host.add(new LabelOption("§c一个布尔字段也没枚举到（反射调用失败？）"));
            }
            return;
        }
        if (p == MOD_BOOL_PARTS + 1) {
            host.add(new LabelOption("§7mod §f全部开关§7 · 分区 §f" + p + "§7/§f" + totalPages
                    + "§7（数值参数·补入口；改动立即保存）。"));
            if (nums.isEmpty()) {
                host.add(new LabelOption("§8本区无内容（没有需要补入口的数值键）。"));
                return;
            }
            host.add(new CategoryOption("mod · 数值参数·补入口（" + nums.size() + "）"));
            for (Field f : nums) {
                final Field ff = f;
                final double[] r = MOD_RANGE.get(f.getName());
                boolean intLike = (ff.getType() != float.class && ff.getType() != double.class);
                String rng = (r[2] >= 1.0D)
                        ? ((long) r[0]) + "~" + ((long) r[1])
                        : r[0] + "~" + r[1];
                host.add(new DoubleSliderOption(KeyNames.cn(ff.getName()),
                        "原键名：" + ff.getName() + "｜" + KeyNames.desc(ff.getName())
                                + "（保守范围 " + rng + "；改动立即保存）",
                        () -> readNum(ff), v -> writeNum(ff, v),
                        r[0], r[1], r[2], intLike));
            }
            return;
        }
        host.add(new LabelOption("§8分区超界（p=" + p + "）：用顶部页片在 1~" + totalPages + " 之间选。"));
    }

    // ================================================================== 2026-10-21 语义分组
    //  原来「底层键①…⑦ / 设置①…⑫」是**按行数切片**，页名只有数字，用户找不到东西。
    //  现在按“域 + 前缀”分成人话页；未命中的进「其他开关」，数值键单独一页。

    /** mod 布尔键的语义分组：{页名, 逗号分隔的前缀}；最后一组是兜底。 */
    private static final String[][] MOD_GROUPS = {
            {"剑与攻击", "sword,attack,hit,kill,chain,left,right,sneak,sweep,slay,death,assault,domain,reach,crit,combat,suppress,stubborn,semantic,allreturn,killfinish,pursuit,typehunt,special,combo,lethal"},
            {"防御与保命", "immune,defense,holder,ward,shield,regen,clear,fall,fire,voiddescent,voidrescue,respawn,life,lifesteal,hunger,halo,buff,armor,inv,guard,damage,safe,lab,second,totem,heal"},
            {"世界与修复", "void,world,chunk,block,fix,gamerule,teleport,position,entity,spawn,drop,item,container,light,warden,fake,puppet,ghost,track,pickup,zero,boundary,slot,inventory,memory"},
            {"对抗与容器", "mixin,counter,klass,field,store,thread,freeze,lock,no,server,client,packet,sync,data,attr,ability,mode,player,config,anti,cross,outbound,payload,command,bytecode,tccl,watchdog,native,ref,restore,trust,tech,break,load,writer,custom,vanilla"},
            {"观测与自检", "guardpulse,self,lag,log,trace,audit,killtrace,heart,report,stats,diag,probe,sentinel,watch,ledger,action,agent,move,pos,state,suspect,qos,archive,exterminate"},
            {"界面与视觉", "fancy,ui,tooltip,color,lightning,fx,cosmic,render,renderer,shader,screen,swap,super,camera,hud,blade,model,particle,sound,mute,visual,theme,font,key,input"},
            {"其他开关", ""}
    };

    /** agent 布尔键的语义分组：{页名, 逗号分隔的前缀}；最后一组是兜底。 */
    private static final String[][] AGENT_GROUPS = {
            {"封印规则", "seal,extra,drill,opaque,vanillahost,allreturn,structural,tablesilence,guardword,containerword,restore,reverter,mixin,noseal,autoseal,proposal,approved,denied"},
            {"调用点", "call,patch,strip,overwrite,inject,transform,byte,class,jar,preseal,verify,fingerprint,selfattach,selfjump,selfproof,offset,reflect"},
            {"线程原生", "thread,native,exit,instrument,attach,kill,freeze,loop,tick,watchdog,stall,bus,hook,boot,launch,hb,keepalive,lastgasp"},
            {"观测日志", "log,trace,audit,stats,report,diag,probe,ledger,dump,heartbeat,service,silence,rules,digest,state,path,err,crash,path,self"},
            {"性能保护", "max,min,budget,rate,throttle,limit,timeout,ms,cap,buffer,queue,load,shed,churn,idle,resource"},
            {"其他开关", ""}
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
                host.add(new CategoryOption("§8· " + g + "…"));
            }
            host.add(new BooleanOption(KeyNames.cn(f.getName()),
                    "原键名：" + f.getName() + "｜" + KeyNames.desc(f.getName()) + "（mod 侧开关，改动立即保存）",
                    () -> getModBool(f), v -> setModBool(f, v)));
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
            host.add(new DoubleSliderOption(KeyNames.cn(ff.getName()),
                    "原键名：" + ff.getName() + "｜" + KeyNames.desc(ff.getName())
                            + "（保守范围 " + rng + "；改动立即保存）",
                    () -> readNum(ff), v -> writeNum(ff, v),
                    r[0], r[1], r[2], intLike));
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
                host.add(new CategoryOption("§8· " + g + "…"));
            }
            host.add(new BooleanOption(KeyNames.cn(key),
                    "原键名：" + key + "｜" + KeyNames.desc(key) + "｜改动立即生效（并写守卫令牌）",
                    () -> AgentBridge.getBool(key, true), v -> AgentBridge.setBool(key, v)));
        }
    }

    /** agent 名单/规则文本（原「底层键⑥」）。 */
    public static void buildAgentStrings(BaneConfigScreen host) {
        host.add(new LabelOption("§7agent §f高级开关§7 · §f名单/规则文本§7（原键名在 tooltip；多数用逗号或 ~ 分隔）"));
        java.util.List<Field> strs = new ArrayList<>();
        for (Field f : agentFields()) {
            if (f.getType() == String.class && !"guardToken".equals(f.getName())) {
                strs.add(f);
            }
        }
        if (strs.isEmpty()) {
            host.add(new LabelOption("§8本组暂无数值/文本键"));
            return;
        }
        host.add(new CategoryOption("◆名单/规则文本（" + strs.size() + "）"));
        for (Field f : strs) {
            String key = f.getName();
            host.add(new StringOption(KeyNames.cn(key),
                    "原键名：" + key + "｜" + KeyNames.desc(key) + "（分隔符照原文件：多数是逗号或 ~；留空 = 不用）",
                    () -> AgentBridge.get(key, ""), v -> AgentBridge.setString(key, v), "空 = 不用"));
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
            boolean big = key.toLowerCase(Locale.ROOT).contains("ms");
            double max = big ? 600000.0D : 512.0D;
            double step = big ? 1000.0D : 1.0D;
            host.add(new DoubleSliderOption(KeyNames.cn(key),
                    "原键名：" + key + "｜" + KeyNames.desc(key) + "（0~" + (int) max
                            + "；落盘后 agent 10 秒内热重载）",
                    () -> (double) parseInt(AgentBridge.get(key, "0")),
                    v -> AgentBridge.setString(key, Integer.toString((int) Math.round(v))),
                    0.0D, max, step, true));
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
            BaneConfig.save();
        } catch (Throwable ignored) {
            /* 允许：反射枚举失败时返回已收集项（界面不能因此打不开） */
        }
    }
}
