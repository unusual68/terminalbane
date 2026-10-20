package com.terminalbane.agent;
/** 【修626-BF】单测：禁封名单必须命中"实体初始化/注册"方法，且**不能**误伤行为方法。 */
public class TestSealShield3 {
    public static void main(String[] a) {
        String[] must = {"m_8099_", "defineSynchedData", "m_142109_", "createAttributes", "applyAttributes",
                         "registerAbilities", "m_21153_", "setHealth", "m_7378_", "readAdditionalSaveData",
                         "<init>", "<clinit>", "m_135381_", "defineId", "m_276349_"};
        String[] mustNot = {"yukari$preventHurt", "tick", "m_8119_", "hurt", "m_6469_", "setupAnim", "die", "m_6667_"};
        int bad = 0;
        for (String m : must) { if (!SealShield.forbidden(m)) { System.out.println("✗ 该禁却未禁：" + m); bad++; } }
        for (String m : mustNot) { if (SealShield.forbidden(m)) { System.out.println("✗ 误伤：" + m); bad++; } }
        System.out.println("禁封名单单测：" + (bad == 0 ? "全部通过（" + must.length + " 条必须禁 + "
                + mustNot.length + " 条不许禁）" : bad + " 项失败"));
    }
}
