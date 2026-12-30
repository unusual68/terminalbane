package com.terminalbane.core;

import tbtest.attached.Fixtures;

/** 【20261227】AttachedStateProbe 离线自测：直接/嵌套/字段-only/群组保留，不依赖游戏启动。 */
public class AttachedStateSelfTest {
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

    public static void main(String[] args) {
        Fixtures.Holder h = new Fixtures.Holder();
        Object found = AttachedStateProbe.findInHolder(h);
        check("finds direct attached state", found == h.direct);
        int n = AttachedStateProbe.suppressHolder(h, null, null);
        check("suppresses first live candidate", n == 1);
        check("candidate dead after suppress", !h.direct.live && h.direct.hp <= 0.0F);
        check("second candidate still alive", h.setter.live);

        Fixtures.NestedHolder nh = new Fixtures.NestedHolder();
        Object nf = AttachedStateProbe.findInHolder(nh);
        check("finds nested attached state", nf == nh.wrapped.nested);
        int nn = AttachedStateProbe.suppressHolder(nh, null, null);
        check("suppresses nested state", nn == 1 && !nh.wrapped.nested.live);

        Fixtures.PlainHolder ph = new Fixtures.PlainHolder();
        int zw = AttachedStateProbe.zeroNestedInHolder(ph);
        check("nested graph zeroes plain health field",
                zw == 1 && ((Fixtures.PlainState) ph.box).health == 0.0F);

        java.util.UUID id = AttachedStateProbe.identityOf(new Fixtures.UuidState());
        check("reads generic UUID identity from attached state",
                id != null && "00000000-0000-0000-0000-000000000123".equals(id.toString()));

        System.out.println("RESULT PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
