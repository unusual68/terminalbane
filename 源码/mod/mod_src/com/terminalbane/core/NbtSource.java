package com.terminalbane.core;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * 【修662 · 2026-11-04】**无限 NBT 获取器**的内核 —— 把"任意注册名 + 任意 SNBT"变成一件真物品。
 *
 * <h3>它做什么</h3>
 * 给定 {@code 注册名}（如 {@code minecraft:diamond_sword} 或 {@code terminalbane:bane_sword}）
 * 与可选的 {@code SNBT}（如 {@code {Damage:0,display:{Name:'"测试"'}}}），产出物品并放进背包。
 * 这是"研究台"该有的能力：**任何 mod 的物品、任何 NBT 组合**，不必翻创造栏找、不必记指令语法。
 *
 * <h3>为什么把内核放在 core、把输入界面放在 client</h3>
 * <ul>
 *   <li>内核只依赖服务端类（{@code BuiltInRegistries} / {@code TagParser} / {@code ServerPlayer}）⇒
 *       专用服务器也能编译/加载；</li>
 *   <li>界面（{@code client/NbtSourceScreen}）引用 {@code Minecraft/GuiGraphics} ⇒ **只能在客户端**。
 *       两侧分开，才不会重演"服务端加载客户端类直接崩"那类事故。</li>
 * </ul>
 *
 * <h3>边界（别把它当无限刷物品的后门）</h3>
 * <ul>
 *   <li>只在**服务端主线程**执行（调用方负责切线程）；</li>
 *   <li>受 {@link BaneConfig#nbtSourceEnabled} 与 {@link BaneConfig#nbtSourceMaxCount} 约束；</li>
 *   <li>物品放不下时**掉在脚下**而不是凭空消失（并如实报告）；</li>
 *   <li>解析失败一律回一句话说明原因，**不静默**（静默失败是本工程最贵的故障模式）。</li>
 * </ul>
 */
public final class NbtSource {

    /** 【审查修复 P1-6】SNBT 字符上限（原无限）。 */
    private static final int MAX_SNBT_CHARS = 64 * 1024;
    /** 【审查修复 P1-6】SNBT 嵌套深度上限。 */
    private static final int MAX_SNBT_DEPTH = 32;

    /**
     * 【审查修复 P1-6】廉价深度估算：只数 `{`/`[` 的净嵌套，不做语法解析。
     * 宁可多拦（错杀一段正常 SNBT），也不让解析器去递归几十万层。
     */
    private static int depthOf(String s) {
        int depth = 0;
        int max = 0;
        boolean inStr = false;
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    inStr = false;
                }
                continue;
            }
            if (c == '\'' || c == '"') {
                inStr = true;
                quote = c;
            } else if (c == '{' || c == '[') {
                depth++;
                if (depth > max) {
                    max = depth;
                }
            } else if (c == '}' || c == ']') {
                depth--;
            }
        }
        return max;
    }

    private NbtSource() {
    }

    /** 一次发放的结果：成功与否 + 给人看的一句话。 */
    public static final class Result {
        public final boolean ok;
        public final String message;

        Result(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    private static Result fail(String why) {
        return new Result(false, why);
    }

    /**
     * 解析注册名。支持三种写法：{@code minecraft:foo}、{@code modid:foo}、裸 {@code foo}（默认 minecraft）。
     *
     * @return 物品；找不到返回 null
     */
    public static Item resolveItem(String id) {
        try {
            if (id == null) {
                return null;
            }
            String t = id.trim();
            if (t.isEmpty()) {
                return null;
            }
            // 允许直接粘贴带命名空间的 id；也允许只写路径（补 minecraft:）
            ResourceLocation rl = t.contains(":")
                    ? ResourceLocation.tryParse(t)
                    : ResourceLocation.tryParse("minecraft:" + t);
            if (rl == null) {
                return null;
            }
            Item found = BuiltInRegistries.ITEM.get(rl);
            // Forge/vanilla registry 查询未知 key 会回退到 AIR；不能把"查不到"误报成成功给空气。
            return found == null || found == Items.AIR ? null : found;
        } catch (Throwable t) {
            SilentWatch.count("NbtSource.resolveItem", t);
            return null;
        }
    }

    /**
     * 发放一件物品。
     *
     * @param player 收件人（服务端玩家）
     * @param itemId 注册名
     * @param snbt   可选的 SNBT（空/null = 不带 NBT）
     * @param count  数量（会被夹到 1..{@link BaneConfig#nbtSourceMaxCount}）
     */
    public static Result grant(ServerPlayer player, String itemId, String snbt, int count) {
        try {
            if (!BaneConfig.nbtSourceEnabled) {
                return fail("获取器已被配置关闭（nbtSourceEnabled=false）");
            }
            if (player == null) {
                return fail("拿不到服务端玩家对象（请重进世界再试）");
            }
            // 【审查修复 P1-6 · 2026-12-01】权限闸：这是"任意 SNBT 造物"的入口，旧实现**只判配置开关**
            //   ⇒ 任何玩家（无需 op / 无需创造）都能给自己发任意 NBT 物品（含属性修饰符、成书、刷怪蛋）。
            //   现在要求：OP(2) 或创造模式，且仍需 nbtSourceEnabled。
            try {
                boolean op = player.hasPermissions(2);
                boolean creative = player.isCreative();
                if (!op && !creative) {
                    return fail("需要 OP 或创造模式才能使用 NBT 获取器");
                }
            } catch (Throwable t) {
                return fail("权限判定失败，已拒绝");
            }
            Item item = resolveItem(itemId);
            if (item == null) {
                return fail("找不到物品：" + itemId + "（写成 命名空间:路径，例如 minecraft:diamond_sword）");
            }
            int n = Math.max(1, Math.min(Math.max(1, BaneConfig.nbtSourceMaxCount), count));
            ItemStack stack = new ItemStack(item, n);
            if (snbt != null && !snbt.trim().isEmpty()) {
                // 【审查修复 P1-6】SNBT 大小/深度上限：TagParser 对深嵌套会递归解析，
                //   一段几十万层的 [ [ [ … 就能把服务端线程钉死（甚至 StackOverflowError）。
                String trimmed = snbt.trim();
                if (trimmed.length() > MAX_SNBT_CHARS) {
                    return fail("SNBT 过长（" + trimmed.length() + " > " + MAX_SNBT_CHARS + " 字符）");
                }
                if (depthOf(trimmed) > MAX_SNBT_DEPTH) {
                    return fail("SNBT 嵌套过深（>" + MAX_SNBT_DEPTH + " 层）");
                }
                CompoundTag tag;
                try {
                    tag = TagParser.parseTag(trimmed);
                    // 兼容从 ItemStack.save() 粘贴的完整外壳 {id,Count,tag:{...}}；
                    // 也兼容直接粘贴物品 tag {Damage:0,display:{...}}。
                    if ((tag.contains("id") || tag.contains("Count") || tag.contains("count"))
                            && tag.get("tag") instanceof CompoundTag) {
                        tag = tag.getCompound("tag");
                    }
                } catch (Throwable t) {
                    return fail("SNBT 解析失败：" + t.getMessage());
                }
                stack.setTag(tag);
            }
            final String name = stack.getHoverName().getString();
            int remaining = stack.getCount();
            int delivered = 0;
            boolean dropped = false;
            int maxPerStack = Math.max(1, item.getMaxStackSize());
            while (remaining > 0) {
                int piece = Math.min(remaining, maxPerStack);
                ItemStack part = stack.copy();
                part.setCount(piece);
                boolean pieceOk = false;
                try {
                    pieceOk = player.getInventory().add(part);
                } catch (Throwable t) {
                    SilentWatch.count("NbtSource.grant.inv", t);
                }
                if (!pieceOk && part.isEmpty()) {
                    pieceOk = true;   // add() 已吸收整堆（部分实现返回 false 但栈已空）
                }
                if (!pieceOk && !part.isEmpty()) {
                    try {
                        boolean droppedThis = player.drop(part, false) != null;
                        dropped |= droppedThis;
                        pieceOk = droppedThis;
                    } catch (Throwable t) {
                        SilentWatch.count("NbtSource.grant.drop", t);
                    }
                }
                if (pieceOk) {
                    delivered += piece;
                }
                remaining -= piece;
            }
            String tail = delivered > 0
                    ? (dropped ? "背包部分已满 ⇒ 剩余已掉在脚下" : "已放进背包")
                    : "发放失败（背包满且掉落被拒）";
            try {
                ActionLedger.record("nbtSource", "发放 " + itemId + "×" + n
                        + (snbt == null || snbt.trim().isEmpty() ? "" : "（含 NBT）") + " ⇒ " + tail);
            } catch (Throwable t) {
                SilentWatch.count("NbtSource.grant.ledger", t);
            }
            return new Result(delivered > 0,
                    "已获取 " + name + "×" + delivered + "（请求 " + n + "）：" + tail);
        } catch (Throwable t) {
            SilentWatch.count("NbtSource.grant", t);
            return fail("发放异常：" + t);
        }
    }

    /** 把一件现成物品（含全部 NBT）复制一份给同一个玩家。 */
    public static Result duplicate(ServerPlayer player, ItemStack source) {
        try {
            if (!BaneConfig.nbtSourceEnabled) {
                return fail("获取器已被配置关闭（nbtSourceEnabled=false）");
            }
            if (player == null || source == null || source.isEmpty()) {
                return fail("主手没有物品");
            }
            if (source.getItem() instanceof com.terminalbane.item.NbtSourceItem) {
                return fail("不能复制获取器本身；请把它换到另一只手");
            }
            ItemStack copy = source.copy();
            CompoundTag tag = copy.getTag();
            String snbt = tag == null ? "" : tag.toString();
            ResourceLocation rl = BuiltInRegistries.ITEM.getKey(copy.getItem());
            String id = rl == null ? "?" : rl.toString();
            return grant(player, id, snbt, copy.getCount());
        } catch (Throwable t) {
            SilentWatch.count("NbtSource.duplicate", t);
            return fail("复制异常：" + t);
        }
    }

    /** 一行自证。 */
    public static String line() {
        return "NBT 获取器=" + (BaneConfig.nbtSourceEnabled ? "开" : "关")
                + "（上限 " + BaneConfig.nbtSourceMaxCount + "）";
    }
}
