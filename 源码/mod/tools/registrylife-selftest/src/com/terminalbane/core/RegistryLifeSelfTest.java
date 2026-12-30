package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import tbtest.reglife.Manager;
import tbtest.reglife.Shell;
import tbtest.reglife.State;

public class RegistryLifeSelfTest {
    private static int pass;
    private static int fail;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("PASS " + name);
        } else {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    public static void main(String[] args) throws Exception {
        UUID truthId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        UUID decoyId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        State state = new State(truthId);
        State decoy = new State(decoyId);
        Manager.ENTITIES.put(truthId, state);
        Manager.ENTITIES.put(decoyId, decoy);

        Shell shell = new Shell();
        shell.setOwnerId(truthId);

        Method locate = RegistryLifeProbe.class.getDeclaredMethod("locate", Object.class);
        locate.setAccessible(true);
        Object found = locate.invoke(null, shell);
        check("locate found via static manager", found != null);
        if (found != null) {
            Field sf = found.getClass().getDeclaredField("state");
            sf.setAccessible(true);
            check("matched by owner uuid (not decoy)", sf.get(found) == state);
            Field hf = found.getClass().getDeclaredField("how");
            hf.setAccessible(true);
            check("match how=uuid", "uuid".equals(hf.get(found)));
        }
        check("ownerIdOf reads generic ownerId", truthId.equals(RegistryLifeProbe.ownerIdOf(shell)));

        // 用假伤害源驱动“清受击窗口 + damage 循环”（等价真实路径里 sourceOf 拿到的 DamageSource）
        Field uf = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) uf.get(null);
        net.minecraft.world.damagesource.DamageSource src =
                (net.minecraft.world.damagesource.DamageSource) unsafe.allocateInstance(net.minecraft.world.damagesource.DamageSource.class);
        Method resetHurt = RegistryLifeProbe.class.getDeclaredMethod("resetHurt", Object.class);
        resetHurt.setAccessible(true);
        Method invokeDamage = RegistryLifeProbe.class.getDeclaredMethod("invokeDamage",
                Object.class, float.class, net.minecraft.world.damagesource.DamageSource.class, Object.class);
        invokeDamage.setAccessible(true);
        for (int i = 0; i < 30 && state.alive(); i++) {
            resetHurt.invoke(null, state);
            invokeDamage.invoke(null, state, 50.0F, src, shell);
        }
        check("state dead after damage loop", !state.alive() && state.health() <= 0.0F);
        check("damage hits many times despite hurtTime", state.damageCalls >= 20);
        check("hurt window reset between hits", state.damageCalls > state.hurtBlocked);

        Method kill = RegistryLifeProbe.class.getDeclaredMethod("killState", Object.class, Object.class);
        kill.setAccessible(true);
        Object dead = kill.invoke(null, state, shell);
        check("killState true (already dead)", Boolean.TRUE.equals(dead));
        check("decoy still alive", decoy.alive());

        Method unlink = RegistryLifeProbe.class.getDeclaredMethod("unlink",
                found.getClass(), Object.class, UUID.class);
        unlink.setAccessible(true);
        Object removed = unlink.invoke(null, found, shell, truthId);
        check("unlink removed container entry", !Manager.ENTITIES.containsKey(truthId));
        check("decoy untouched", Manager.ENTITIES.containsKey(decoyId) && decoy.alive());
        check("manager unregister called", Manager.unregisterCalls >= 1);
        check("target-class remove* called", Shell.removeForOwnerCalls >= 1 && Shell.removeClientForOwnerCalls >= 1);
        check("unlink count > 0", ((Integer) removed).intValue() > 0);

        System.out.println("RESULT PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
