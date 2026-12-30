package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修662 · 2026-11-04】**盟友 mod 名单（mod 侧）** —— 用户点名"我方不要拦它"的 mod。
 *
 * <h3>它解决的问题</h3>
 * 本模组有一整套"来源判定"（{@link BaneModRegistry#fromThirdParty}、{@link PurgeKit#isForeign}、
 * {@link SlotRollback#isForeignItem} …）：**第三方 = 可打**。这对对练靶是对的，
 * 但对"和它一起玩的友军 mod"就是误伤 —— 它的实体被清场、方块被拆、界面被清屏、
 * 网络包被拒收、渲染被哑火。用户要的是一句话："这个 mod 是我的人。"
 *
 * <h3>判据只有一条</h3>
 * 类名/命名空间落在 {@link BaneConfig#allyMods} 的条目里 ⇒ 放行。三种匹配形态缺一不可
 * （配置一般写 modid，而类名在作者包下面）：
 * <ol>
 *   <li>以该前缀开头 —— {@code com.example.examplemod} 命中 {@code com.example.examplemod.mixin.X}；</li>
 *   <li>中间有 {@code .前缀.} 这一段 —— {@code examplemod} 命中 {@code com.example.examplemod.X}；</li>
 *   <li>以 {@code .前缀} 结尾（包名恰好到底）。</li>
 * </ol>
 *
 * <h3>为什么热路径要缓存</h3>
 * 这些判据挂在**每帧渲染**（渲染哑火）、**每 tick 实体扫描**（清场）、**每个网络包**（包闸）上。
 * 每帧 split 一次 CSV 是纯浪费（本工程有过"热路径每帧 new 字符串"的实测教训）。
 * 这里按**配置字符串**做缓存键：配置一改，键就变，自动重新解析 —— 不需要谁记得来刷新。
 *
 * <h3>边界</h3>
 * <ul>
 *   <li>默认空 ⇒ {@link #isAlly(String)} 恒 false ⇒ 与加这个键之前一字不差；</li>
 *   <li>自己人（{@code com.terminalbane.}）**永不**被算成盟友，也**不接受**把自己写进名单
 *       （那等于把整个 mod 关掉，这种配置错必须当场说出来）；</li>
 *   <li>本类只回答"是不是盟友"，**不改任何行为** —— 调用方自己决定放行什么。</li>
 * </ul>
 */
public final class AllyMods {

    // 不内置任何第三方包名；盟友命名空间只能来自用户显式配置。

    /** 放行次数（每个调用点一个计数，供自检行证明"判据被接线了"）。 */
    public static final AtomicLong SPARED = new AtomicLong();
    private static volatile String lastNote = "-";
    /** 【修698】私有缓存：键=封条字符串。原先放在 BaneConfig 的 public/package 字段里，
     *  第三方可以直接改 cache/键值绕过解析；现在只有本类能改。 */
    private static volatile String cacheKey = "__unset__";
    private static volatile String[] cache = new String[0];

    private AllyMods() {
    }

    /** 解析后的条目（小写、点号形式）。 */
    public static List<String> entries() {
        try {
            // 【修698】读封条：第三方写 BaneConfig.allyMods 不生效，只有 save/load 触发的 refresh 才更新。
            String csv = DefenseSeal.allyMods();
            String key = csv == null ? "" : csv;
            if (!key.equals(cacheKey) || cache == null) {
                List<String> out = new ArrayList<String>();
                for (String s : key.split("[,;\\s]+")) {
                    String t = s == null ? "" : s.trim();
                    if (t.length() < 4) {
                        continue;
                    }
                    String dot = t.replace('/', '.').toLowerCase(Locale.ROOT);
                    if (dot.contains("terminalbane")) {
                        continue;   // 自己人：不接受（写进去等于把 mod 关掉）
                    }
                    out.add(dot);
                }
                cache = out.toArray(new String[0]);
                cacheKey = key;
            }
            return java.util.Arrays.asList(cache);
        } catch (Throwable t) {
            SilentWatch.count("AllyMods.entries", t);
            return java.util.Collections.emptyList();
        }
    }

    /** 这个类/命名空间是不是盟友的（点号、斜杠、裸命名空间都认）。 */
    public static boolean isAlly(String dotOrSlash) {
        try {
            if (dotOrSlash == null || dotOrSlash.isEmpty()) {
                return false;
            }
            String current = DefenseSeal.allyMods() == null ? "" : DefenseSeal.allyMods();
            String[] arr = cache;
            if (arr == null || !current.equals(cacheKey)) {
                entries();   // 只在配置字符串变化时重解析；空名单也缓存，避免热路径反复 split
                arr = cache;
            }
            if (arr == null || arr.length == 0) {
                return false;
            }
            String n = dotOrSlash.replace('/', '.').toLowerCase(Locale.ROOT);
            for (int i = 0; i < arr.length; i++) {
                String p = arr[i];
                if (p == null || p.isEmpty()) {
                    continue;
                }
                if (n.startsWith(p) || n.contains("." + p + ".") || n.endsWith("." + p)) {
                    SPARED.incrementAndGet();
                    lastNote = n;
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("AllyMods.isAlly", t);
        }
        return false;
    }

    /** 物品是否属于盟友（按注册命名空间 + 物品类名双判据）。原版/我方一律 false。 */
    public static boolean isAllyItem(net.minecraft.world.item.ItemStack stack) {
        try {
            if (stack == null || stack.isEmpty()) {
                return false;
            }
            net.minecraft.world.item.Item item = stack.getItem();
            if (item == null) {
                return false;
            }
            net.minecraft.resources.ResourceLocation rl =
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
            if (rl != null && isAlly(rl.getNamespace())) {
                return true;
            }
            return isAlly(item.getClass().getName());
        } catch (Throwable t) {
            SilentWatch.count("AllyMods.isAllyItem", t);
            return false;
        }
    }

    /** 实体是否属于盟友（按类名；原版实体名里不会有配置的命名空间，所以天然不误伤）。 */
    public static boolean isAllyEntity(net.minecraft.world.entity.Entity entity) {
        try {
            return entity != null && isAlly(entity.getClass().getName());
        } catch (Throwable t) {
            SilentWatch.count("AllyMods.isAllyEntity", t);
            return false;
        }
    }

    /** 一行自证（0 也要显示：证明判据被接线了，而不是"这个键根本没被读"）。 */
    public static String line() {
        try {
            List<String> e = entries();
            String n = lastNote;
            if (n == null || n.length() == 0) {
                n = "-";
            } else if (n.length() > 48) {
                n = n.substring(0, 48) + "…";
            }
            return "盟友放行=" + SPARED.get() + "次/" + e.size() + "条" + (e.isEmpty() ? "" : e.toString())
                    + "（最近：" + n + "）";
        } catch (Throwable t) {
            return "盟友放行=异常";
        }
    }
}
