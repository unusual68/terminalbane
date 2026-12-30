package com.terminalbane.entity;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.level.Level;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;

/**
 * 【修1226/1227/1228 / 修1235】可调防御靶子（训练假人）。
 *
 * <p>【修1235】由 {@code Zombie}（敌对怪物）改为 {@link PathfinderMob}（中立生物）：
 * 不主动攻击、白天不燃烧、不被铁傀儡/村民当敌人；外观仍复用僵尸人形模型+原版贴图。
 * 所有防御/量化行为保持不变。
 *
 * <p>防御参数从 {@link com.terminalbane.core.BaneConfig} 的 dummy* 字段读取，
 * APK 悬浮窗经 /tb/tune 实时调节 ⇒ 下一 tick 生效。
 * <p>【修1227】剑御模式（dummySwordWard，默认关）：等价于持剑玩家的金身——
 * 血量锁定、免死、免伤、清死亡态；伤害记录（dummyDamageLog）右键靶子查看；
 * 死亡播报（dummyDeathBroadcast）全场广播。
 * <p>【修1228】量化攻击效果：受击自动播报（dummyHitBroadcast，默认开）在聊天栏
 * 逐条列出伤害；量化统计（dummyStats，默认开）附带本次会话的累计/最大一击/
 * 连击/DPS/用时，死亡播报追加击杀用时。间隔超过 3.5 秒视为新会话并清零统计。
 */
public class TestDummy extends PathfinderMob {

    /** 伤害记录环形缓冲（每项一条中文摘要）。 */
    private final java.util.List<String> damageLog =
            java.util.Collections.synchronizedList(new java.util.ArrayList<String>());
    private static final int LOG_MAX = 30;
    private long lastHurtMs;

    // ===== 【修1228】量化攻击统计（本次会话） =====
    private double sessionDamage;   // 本次会话累计原始伤害
    private float maxHit;           // 本次会话最大单次伤害
    private int comboCount;         // 本次会话连击数
    private long sessionStartMs;    // 本次会话起始时间
    /** 两次命中的间隔超过此值 ⇒ 视为新会话，统计清零。 */
    private static final long SESSION_GAP_MS = 3500L;

    // 【修1229】聊天播报全局去重：场上多个靶子同 tick 被击时，相同文本只发一条。
    private static String lastBroadcastText = "";
    private static long lastBroadcastMs = 0L;

    public TestDummy(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        this.setPersistenceRequired();
        this.xpReward = 0;
        this.setCustomNameVisible(true);
        this.setNoAi(true);
        this.setNoGravity(false);
    }

    public static AttributeSupplier.Builder createAttributes() {
        // 1.20.1 通用生物属性构建器（ LivingEntity.createLivingAttributes ）
        return LivingEntity.createLivingAttributes()
                .add(Attributes.MAX_HEALTH, 100.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.0D)
                .add(Attributes.FOLLOW_RANGE, 0.0D)
                .add(Attributes.ARMOR, 0.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D);
    }

    @Override
    protected void registerGoals() {
    }

    private static boolean cfgBool(String key, boolean dflt) {
        try {
            return com.terminalbane.core.BaneConfig.class.getField(key).getBoolean(null);
        } catch (Throwable t) { return dflt; }
    }
    private static int cfgInt(String key, int dflt) {
        try {
            return com.terminalbane.core.BaneConfig.class.getField(key).getInt(null);
        } catch (Throwable t) { return dflt; }
    }
    private static double cfgDouble(String key, double dflt) {
        try {
            return com.terminalbane.core.BaneConfig.class.getField(key).getDouble(null);
        } catch (Throwable t) { return dflt; }
    }

    /** 每 tick 同步配置 + 剑御模式维持 + 自动回血。 */
    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide()) {
            return;
        }
        try {
            int hpMax = cfgInt("dummyHealth", 100);
            int armor = cfgInt("dummyArmor", 0);
            boolean noDeath = cfgBool("dummyNoDeath", false);
            boolean invis = cfgBool("dummyInvisible", false);
            boolean kbProof = cfgBool("dummyKnockbackProof", true);
            double regen = cfgDouble("dummyRegen", 0.0D);
            boolean swordWard = cfgBool("dummySwordWard", false);

            var hpAttr = this.getAttribute(Attributes.MAX_HEALTH);
            if (hpAttr != null && hpAttr.getBaseValue() != hpMax) {
                hpAttr.setBaseValue(hpMax);
                this.setHealth(Math.min(this.getHealth(), hpMax));
            }
            var armorAttr = this.getAttribute(Attributes.ARMOR);
            if (armorAttr != null) armorAttr.setBaseValue(armor);
            var kbAttr = this.getAttribute(Attributes.KNOCKBACK_RESISTANCE);
            if (kbAttr != null) kbAttr.setBaseValue(kbProof || swordWard ? 1.0D : 0.0D);
            this.setInvisible(invis);

            if (regen > 0.0D && this.getHealth() < hpMax) {
                this.setHealth(Math.min(hpMax, this.getHealth() + (float) regen / 20.0F));
            }
            // 剑御模式：等价于持剑金身——血量按上限锁死 + 清死亡态
            if (swordWard) {
                // 【2026-12-14】登记进"数据/血量/移除三面守护"名单：
                //   让 SynchedEntityDataGuardMixin 的写闸（blockDataWrite）与读层锚定认这只靶子，
                //   防 attack 的 entity_data_health / traverse_modify / data_delete 直接改同步槽/NBT。
                //   WeakHashMap 弱引用 + 幂等，每 tick 登记无副作用。
                com.terminalbane.core.DefensePolicy.registerGuarded(this, "swordWardDummy");
                if (this.getHealth() < hpMax) this.setHealth(hpMax);
                // 【2026-12-14】字段级真值钉血：挡 attack 的 reflect_health/varhandle_health/
                //   blind_float_write 用反射/VarHandle 直写血量字段（绕过 setHealth 闸）。
                com.terminalbane.core.SwordWardDummyPin.pin(this, (float) hpMax);
                if (this.deathTime > 0) this.deathTime = 0;
                if (this.hurtTime > 0) this.hurtTime = 0;
            } else if (noDeath && this.getHealth() <= 1.0F) {
                this.setHealth(1.0F);
            }

            String tag = swordWard ? " §6[剑御]" : "";
            this.setCustomName(Component.literal("§b[靶子] §fHP=" + (int) this.getHealth()
                    + "/" + hpMax + " 甲=" + armor
                    + (cfgBool("dummyInvulnerable", false) ? " §c无敌" : "")
                    + (noDeath ? " §e免死" : "") + tag));
        } catch (Throwable ignored) {
        }
    }

    /** 更新本次会话的量化统计（累计/最大/连击），超时则开新会话。 */
    private void updateSession(float amount) {
        long now = System.currentTimeMillis();
        if (sessionStartMs == 0L || now - lastHurtMs > SESSION_GAP_MS) {
            sessionStartMs = now;
            sessionDamage = 0.0D;
            maxHit = 0.0F;
            comboCount = 0;
        }
        sessionDamage += (double) amount;
        if (amount > maxHit) maxHit = amount;
        comboCount++;
        lastHurtMs = now;
    }

    /** 记录一次伤害（右键可查的环形日志）。 */
    private void noteHit(float amount, DamageSource source, boolean blocked) {
        if (!cfgBool("dummyDamageLog", true)) return;
        String who = source.getEntity() == null ? source.getMsgId()
                : source.getEntity().getDisplayName().getString();
        String line = "§7[" + java.time.LocalTime.now().withNano(0) + "] §f"
                + who + " §7→ §c" + String.format("%.1f", amount)
                + (blocked ? " §7(免伤)" : "") + " §8[" + source.getMsgId() + "]";
        synchronized (damageLog) {
            damageLog.add(line);
            while (damageLog.size() > LOG_MAX) damageLog.remove(0);
        }
    }

    /** 【修1228】受击后把单条伤害 + 量化统计发到聊天栏。 */
    private void broadcastHit(DamageSource source, float amount, boolean blocked) {
        try {
            net.minecraft.server.MinecraftServer srv =
                    net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null) return;
            double sec = Math.max(0.1D, (double) (System.currentTimeMillis() - sessionStartMs) / 1000.0D);
            double dps = sessionDamage / sec;

            net.minecraft.world.entity.Entity attacker = source.getEntity();
            String who = attacker == null ? source.getMsgId()
                    : attacker.getDisplayName().getString();
            StringBuilder sb = new StringBuilder("§e[靶场] §f");
            sb.append(who).append(" §7→ §c").append(String.format("%.1f", amount))
              .append(" §8[").append(source.getMsgId()).append("]");
            if (blocked) sb.append(" §7(免伤)");
            if (cfgBool("dummyStats", true)) {
                sb.append(" §7| 累计§c").append(String.format("%.0f", sessionDamage));
                sb.append(" 最大§c").append(String.format("%.1f", maxHit));
                sb.append(" 连击§a").append(comboCount);
                sb.append(" DPS§b").append(String.format("%.0f", dps));
                sb.append(" 用时§9").append(String.format("%.1f", sec)).append("s");
            }
            String text = sb.toString();
            // 【修1229】去重：同一文本 150ms 内只发一条（多靶/双端重复）
            long nowMs = System.currentTimeMillis();
            synchronized (TestDummy.class) {
                if (text.equals(lastBroadcastText) && nowMs - lastBroadcastMs < 150L) {
                    return;
                }
                lastBroadcastText = text;
                lastBroadcastMs = nowMs;
            }
            Component msg = Component.literal(text);
            // 有玩家来源只发给攻击者本人（不刷别人屏）；环境伤害发全场
            if (attacker instanceof ServerPlayer) {
                ((ServerPlayer) attacker).sendSystemMessage(msg);
            } else {
                for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
                    sp.sendSystemMessage(msg);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 免伤判定：剑御模式或 dummyInvulnerable 都免伤。 */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        boolean invuln = cfgBool("dummyInvulnerable", false) || cfgBool("dummySwordWard", false);
        if (cfgBool("dummyHitBroadcast", true) || cfgBool("dummyDamageLog", true)
                || cfgBool("dummyStats", true)) {
            updateSession(amount);
        }
        noteHit(amount, source, invuln);
        if (cfgBool("dummyHitBroadcast", true)) {
            broadcastHit(source, amount, invuln);
        }
        if (invuln) {
            return false;
        }
        return super.hurt(source, amount);
    }

    /** 免死：剑御模式或 dummyNoDeath 时阻止死亡。 */
    @Override
    public void die(DamageSource source) {
        boolean noDeath = cfgBool("dummyNoDeath", false) || cfgBool("dummySwordWard", false);
        if (noDeath) {
            this.setHealth(1.0F);
            this.deathTime = 0;
            return;
        }
        // 死亡播报（含击杀用时）
        if (cfgBool("dummyDeathBroadcast", true)) {
            broadcastDeath(source);
        }
        super.die(source);
    }

    /** 死亡时向全场广播击杀者、伤害类型与本次会话击杀用时。 */
    private void broadcastDeath(DamageSource source) {
        try {
            net.minecraft.server.MinecraftServer srv =
                    net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null) return;
            String killerName = source.getEntity() == null ? source.getMsgId()
                    : source.getEntity().getDisplayName().getString();
            StringBuilder sb = new StringBuilder("§e[靶场] §b靶子 §7被 §c");
            sb.append(killerName).append(" §7以 §f").append(source.getMsgId()).append(" §7击杀");
            if (cfgBool("dummyStats", true) && sessionStartMs > 0L) {
                double sec = Math.max(0.1D,
                        (double) (System.currentTimeMillis() - sessionStartMs) / 1000.0D);
                sb.append(" §7| 击杀用时 §b").append(String.format("%.1f", sec)).append("s");
                sb.append(" 累计§c").append(String.format("%.0f", sessionDamage));
            }
            Component msg = Component.literal(sb.toString());
            for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
                sp.sendSystemMessage(msg);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【20261226 · 学 某外部实现 的类级删除契约】类层删除闸：直接 override {@code setRemoved}。
     *
     * <p>判据全部委托 {@link com.terminalbane.core.RemovalContract#shouldBlockSetRemoved}（逐条复用
     * EntityRemovedGuard/HolderWard/PlayerRemoveGuard 三道既有移除闸的语义；含 BeastWard /
     * FakeHolderWard.preventRemoval / HolderWard.puppetLock / 第三方 KILLED 等）。被拦就不调 super，
     * 实体不进移除态；未拦走 {@code super.setRemoved(reason)}（{@code reason==null} 也放行）。
     * 判据异常 fail-open 并留痕，避免把正常卸载/停服/死亡流程卡死。
     */
    @Override
    public void setRemoved(net.minecraft.world.entity.Entity.RemovalReason reason) {
        try {
            if (com.terminalbane.core.RemovalContract.shouldBlockSetRemoved(this, reason, "TestDummy.setRemoved")) {
                return;
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("entity:TestDummy.setRemoved", t);
        }
        super.setRemoved(reason);
    }

    /** 右键靶子：查看最近伤害记录（仅服务端玩家）。 */
    @Override
    public InteractionResult mobInteract(net.minecraft.world.entity.player.Player player, InteractionHand hand) {
        if (this.level().isClientSide() || !(player instanceof ServerPlayer)) {
            return InteractionResult.PASS;
        }
        java.util.List<String> snap;
        synchronized (damageLog) {
            snap = new java.util.ArrayList<String>(damageLog);
        }
        player.sendSystemMessage(Component.literal("§e[靶场] 最近伤害（" + snap.size() + " 条）："));
        if (snap.isEmpty()) {
            player.sendSystemMessage(Component.literal("§7  暂无记录——用剑打它再右键查看"));
        } else {
            int from = Math.max(0, snap.size() - 10);
            for (int i = snap.size() - 1; i >= from; i--) {
                player.sendSystemMessage(Component.literal("  " + snap.get(i)));
            }
        }
        return InteractionResult.CONSUME;
    }

    @Override
    public boolean doHurtTarget(net.minecraft.world.entity.Entity target) {
        return false;
    }
}
