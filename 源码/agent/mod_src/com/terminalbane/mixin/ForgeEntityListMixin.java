package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.CommandSurface;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SilentWatch;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.registries.ForgeRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 【修1296】/forge entity list 自愈与兜底：
 * 先把「区段里有、按 ID 实体表里没有」的实体直插回原始实体表，
 * 再自行汇总输出（按 ID / 区段 AABB / getAll / 玩家列表 四路并集），
 * 即使对手改坏了 LevelEntityGetter，命令也不再误报“找不到实体”。
 */
@Mixin(targets = "net.minecraftforge.server.command.EntityCommand$EntityListCommand", remap = false)
public class ForgeEntityListMixin {

    @Inject(method = "execute", at = @At("HEAD"), cancellable = true, remap = false)
    private static void terminalbane$tbEntityList(CommandSourceStack source, String filter, ResourceKey<Level> dim,
                                                 CallbackInfoReturnable<Integer> cir) {
        if (!MixinGate.allow("ForgeEntityListMixin#execute")) {
            return;
        }
        AppliedMark.hit("ForgeEntityListMixin#execute");
        try {
            ServerLevel level = source.getServer().getLevel(dim);
            if (level == null) {
                return;
            }
            if (filter == null) {
                filter = "*";
            }
            Map<Integer, Entity> collected = new LinkedHashMap<>();
            Set<Integer> inAll = new HashSet<>();
            int[] raw = {0, 0, 0}; // getAll / AABB / 缺表
            try {
                for (Entity e : level.getEntities().getAll()) {
                    if (e == null) {
                        continue;
                    }
                    raw[0]++;
                    inAll.add(e.getId());
                    collected.putIfAbsent(e.getId(), e);
                }
            } catch (Throwable t) {
                SilentWatch.note("ForgeEntityListMixin#getAll", t);
            }
            try {
                AABB all = new AABB(-3.0E7D, -2048.0D, -3.0E7D, 3.0E7D, 2048.0D, 3.0E7D);
                level.getEntities().get(EntityTypeTest.forClass(Entity.class), all,
                        (AbortableIterationConsumer<Entity>) e -> {
                            if (e != null) {
                                raw[1]++;
                                if (!e.isRemoved()) {
                                    collected.putIfAbsent(e.getId(), e);
                                }
                            }
                            return AbortableIterationConsumer.Continuation.CONTINUE;
                        });
            } catch (Throwable t) {
                SilentWatch.note("ForgeEntityListMixin#box", t);
            }
            try {
                for (ServerPlayer sp : level.players()) {
                    if (sp != null) {
                        collected.putIfAbsent(sp.getId(), sp);
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("ForgeEntityListMixin#players", t);
            }
            // 自愈：区段/玩家列表里有、getAll(按ID表) 里没有 ⇒ 直插回原始实体表
            int healed = 0;
            for (Entity e : collected.values()) {
                if (e instanceof ServerPlayer || inAll.contains(e.getId())) {
                    continue;
                }
                raw[2]++;
                try {
                    if (CommandSurface.ensureVisible(level, e)) {
                        healed++;
                    }
                } catch (Throwable t) {
                    SilentWatch.note("ForgeEntityListMixin#heal", t);
                }
            }
            String clean = filter.replace("?", ".?").replace("*", ".*?");
            Pattern pat = Pattern.compile(clean);
            Set<String> names = new HashSet<>();
            try {
                for (ResourceLocation rl : ForgeRegistries.ENTITY_TYPES.getKeys()) {
                    if (pat.matcher(rl.toString()).matches()) {
                        names.add(rl.toString());
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("ForgeEntityListMixin#keys", t);
            }
            Map<String, Integer> totals = new HashMap<>();
            Map<String, Set<Long>> chunks = new HashMap<>();
            int badKey = 0;
            for (Entity e : collected.values()) {
                if (e == null) {
                    continue;
                }
                ResourceLocation rl = null;
                try {
                    if (e.getType() != null) {
                        rl = ForgeRegistries.ENTITY_TYPES.getKey(e.getType());
                        if (rl == null) {
                            rl = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.note("ForgeEntityListMixin#typeKey", t);
                }
                String key;
                if (rl == null) {
                    badKey++;
                    key = "?type/" + (e.getType() == null ? "null" : e.getType().getClass().getSimpleName());
                } else {
                    key = rl.toString();
                }
                boolean want = names.contains(key) || (key.startsWith("?type/") && pat.matcher(key).matches());
                if (!want) {
                    continue;
                }
                totals.merge(key, 1, Integer::sum);
                ChunkPos cp = new ChunkPos(e.blockPosition());
                chunks.computeIfAbsent(key, k -> new HashSet<>()).add(cp.toLong());
            }
            List<Map.Entry<String, Integer>> info = new ArrayList<>(totals.entrySet());
            info.sort(Comparator.comparingInt((Map.Entry<String, Integer> en) -> -en.getValue()));
            int sum = 0;
            for (Map.Entry<String, Integer> en : info) {
                sum += en.getValue();
            }
            final int totalCount = sum;
            final int bad = badKey;
            final int healedN = healed;
            final int miss = raw[2];
            if (badKey > 0 || miss > 0 || info.isEmpty()) {
                source.sendSuccess(() -> Component.literal("§7[实体列表·诊断] getAll=" + raw[0] + " 区段=" + raw[1]
                        + " 缺表=" + miss + " 已补=" + healedN + " 无注册键=" + bad
                        + " 候选类型=" + names.size() + " 匹配实体=" + totalCount), false);
            }
            if (info.isEmpty()) {
                source.sendFailure(Component.literal("找不到实体。"));
                cir.setReturnValue(0);
                return;
            }
            source.sendSuccess(() -> Component.literal("§6[实体列表] §f匹配 §e" + info.size()
                    + "§f 类 / 共 §e" + totalCount + "§f 只："), false);
            int shown = 0;
            for (Map.Entry<String, Integer> en : info) {
                final String key = en.getKey();
                final int n = en.getValue();
                final int chunkN = chunks.getOrDefault(key, Set.of()).size();
                source.sendSuccess(() -> Component.literal(" §e" + key + "§f ×" + n + " §7(" + chunkN + " 区块)"), false);
                if (++shown >= 20) {
                    source.sendSuccess(() -> Component.literal("§7……其余省略"), false);
                    break;
                }
            }
            cir.setReturnValue(info.size());
        } catch (Throwable t) {
            SilentWatch.note("ForgeEntityListMixin#execute", t);
        }
    }
}
