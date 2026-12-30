package com.terminalbane.core.ledger;

import com.terminalbane.core.BaneCore;
import com.terminalbane.core.RegistryLifeProbe;
import com.terminalbane.core.SilentWatch;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【20261227 · 通用做法】登记生命态适配器：目标模块的静态管理器按 UUID 持有“生命态对象”时，
 * 改血/处决走该生命态自己的生命入口压灭它，并从登记表撤下（详见 {@link RegistryLifeProbe}）。
 * 不依赖任何第三方名称。
 */
public final class RegistryLifeAdapter implements LedgerAdapter {

    @Override
    public String name() {
        return "registry-life";
    }

    @Override
    public int priority() {
        // 在 guard-set（10）之后、其它结构适配器之前：先试“真正持有生命的地方”。
        return 15;
    }

    @Override
    public boolean applies(Entity target) {
        try {
            if (!LedgerRegistry.mayTouch(target)) {
                return false;
            }
            return RegistryLifeProbe.mightHave(target);
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeAdapter.applies", t);
            return false;
        }
    }

    @Override
    public boolean writeHealth(Entity target, float value, Player actor) {
        try {
            if (value <= 0.0F) {
                RegistryLifeProbe.suppress(target);
                return true;
            }
            return RegistryLifeProbe.setHealth(target, value);
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeAdapter.writeHealth", t);
            return false;
        }
    }

    @Override
    public boolean kill(Entity target, Player actor) {
        try {
            // 只压生命态并撤登记；外层 LedgerRegistry 会复核“目标是否真的离场/判死”，
            // 所以这里返回 false（不冒报成功、也不让失败闭合锁死本类后续重试）。
            RegistryLifeProbe.suppress(target);
            boolean gone = target.isRemoved() && !BaneCore.stillInLevel(target);
            boolean dead = target instanceof LivingEntity le && (le.isDeadOrDying()
                    || com.terminalbane.core.TrueHealth.health(le) <= 0.0F);
            return gone || dead;
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeAdapter.kill", t);
            return false;
        }
    }
}
