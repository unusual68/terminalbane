package tbtest.reglife;

import java.util.UUID;
import net.minecraft.world.damagesource.DamageSource;

/** 假生命态：alive/health/maxHealth/damage/setHealth/kill + visual.hurtTime（测试用）。 */
public class State {
    private final UUID id;
    private float health;
    private final float maxHealth = 1024.0F;
    private boolean alive = true;
    private final Visual visual = new Visual();
    public int damageCalls;
    public int hurtBlocked;

    public State(UUID id) {
        this.id = id;
        this.health = 1024.0F;
    }

    public UUID id() {
        return id;
    }

    public boolean alive() {
        return alive;
    }

    public float health() {
        return health;
    }

    public float maxHealth() {
        return maxHealth;
    }

    public Visual visual() {
        return visual;
    }

    /** 生命入口：受击窗口内免疫、单次封顶 50。 */
    public void damage(float amount, DamageSource src) {
        if (!alive) {
            return;
        }
        if (visual.hurtTime > 0) {
            hurtBlocked++;
            return;
        }
        damageCalls++;
        visual.hurtTime = 10;
        health -= Math.min(50.0F, amount);
        if (health <= 0.0F) {
            health = 0.0F;
            alive = false;
        }
    }

    public void setHealth(float h) {
        this.health = h;
        if (h <= 0.0F) {
            this.alive = false;
        }
    }

    public void kill() {
        this.health = 0.0F;
        this.alive = false;
    }
}
