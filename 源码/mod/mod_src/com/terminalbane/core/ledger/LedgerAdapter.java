package com.terminalbane.core.ledger;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修914】**外置账本适配器**（通用接口）。
 *
 * <p>设计目标：处决/改血链路里**不再出现任何外部模组类名**。一个目标只要能通过
 * {@link ModuleIndex} 的**结构探测**被识别出下面任一种形状，就由对应适配器接管：
 * <ul>
 *   <li>静态 {@code Set/Map/Collection} 里存着实体 id ⇒ {@link GuardSetAdapter}（断守卫）；</li>
 *   <li>静态 {@code Map<Entity,Object[]>} + 账本对象上带钳制字段 ⇒ {@link KernelClampAdapter}（换上限再发一刀）；</li>
 *   <li>实体自己带 {@code float} 血量字段（hp/health/life/blood）⇒ {@link FieldMirrorAdapter}（两侧镜像写）。</li>
 * </ul>
 *
 * <p>纪律：只做 {@code setAccessible} 于目标自身 jar 的类；对 {@code java.*} 一律不碰；
 * 任何异常都由调用方记 {@code SilentWatch} 并**失败闭合**（同一实体本局不再重试）。
 */
public interface LedgerAdapter {

    /** 适配器名（日志用，禁止出现任何模组名）。 */
    String name();

    /** 优先级：数字越小越先试（守卫 > 真值 > 内核 > 字段）。 */
    int priority();

    /** 这个目标是否归我管（只读、快速、无副作用）。 */
    boolean applies(Entity target);

    /** 改血：把可见血量写/压到 value（不强制移除）。 */
    boolean writeHealth(Entity target, float value, Player actor);

    /** 处决：断守卫 / 杀真值 / 抑制回满 / 摘除。 */
    boolean kill(Entity target, Player actor);
}
