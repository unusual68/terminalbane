package com.terminalbane.core;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR88d · K7】**Capability 审计**：只读记录谁在往实体/物品上挂 capability。
 *
 * <p>为什么需要它：对手可以把“免伤/免死/自定义血量”挂在 Forge capability 上，
 * 绕开我们基于字段/方法/事件的清扫；现有代码里没有 {@code AttachCapabilitiesEvent} 消费者，
 * 这类“旁路状态”在日志里完全不可见。
 *
 * <p>做法：监听 {@code AttachCapabilitiesEvent<Entity>} 与 {@code AttachCapabilitiesEvent<ItemStack>}，
 * 记录对象类 + capability 的 {@link ResourceLocation} + provider 类名；只记账，不取消、不修改。
 * 每个“对象类|能力名”30 秒最多一条，避免刷屏。
 *
 * <p>开关：{@code capabilityAudit}（默认开）。
 */
public final class CapabilityAudit {

    private static final AtomicLong TOTAL = new AtomicLong();
    private static final Map<String, Long> LAST = new java.util.concurrent.ConcurrentHashMap<String, Long>();

    private CapabilityAudit() {
    }

    @SubscribeEvent
    public static void onAttachEntity(AttachCapabilitiesEvent<Entity> event) {
        audit(event, event == null ? null : event.getObject());
    }

    @SubscribeEvent
    public static void onAttachItem(AttachCapabilitiesEvent<ItemStack> event) {
        audit(event, event == null ? null : event.getObject());
    }

    @SubscribeEvent
    public static void onAttachChunk(AttachCapabilitiesEvent<LevelChunk> event) {
        audit(event, event == null ? null : event.getObject());
    }

    @SubscribeEvent
    public static void onAttachBlockEntity(AttachCapabilitiesEvent<BlockEntity> event) {
        audit(event, event == null ? null : event.getObject());
    }

    private static void audit(AttachCapabilitiesEvent<?> event, Object target) {
        try {
            if (!BaneConfig.capabilityAudit || event == null || target == null) {
                return;
            }
            Map<ResourceLocation, ?> caps = event.getCapabilities();
            if (caps == null || caps.isEmpty()) {
                return;
            }
            String owner = target.getClass().getName();
            for (Map.Entry<ResourceLocation, ?> en : caps.entrySet()) {
                if (en == null || en.getKey() == null) {
                    continue;
                }
                String key = owner + "|" + en.getKey();
                long now = TrustedClock.monoMillis();
                Long last = LAST.get(key);
                if (last != null && now - last.longValue() < 30_000L) {
                    continue;
                }
                LAST.put(key, Long.valueOf(now));
                TOTAL.incrementAndGet();
                String provider = en.getValue() == null ? "null" : en.getValue().getClass().getName();
                String msg = "[CR88d Capability] " + owner + " 挂载 " + en.getKey() + "（provider=" + provider + "）";
                GuardEvents.reportThrottled("cap:" + key, msg);
                ActionLedger.record("capability", msg);
            }
        } catch (Throwable t) {
            SilentWatch.note("CapabilityAudit.audit", t);
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "Capability=记" + TOTAL.get() + "/种" + LAST.size();
    }

    /** 清空统计（测试隔离用）。 */
    public static void reset() {
        TOTAL.set(0L);
        LAST.clear();
    }
}
