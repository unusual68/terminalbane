package com.terminalbane.agent;
/** 【修626-BF】单测：禁封名单必须命中"实体初始化/注册"方法，且**不能**误伤行为方法。 */
public class TestSealShield3 {
    public static void main(String[] a) {
        String[] must = {"m_8099_", "defineSynchedData", "m_142109_", "createAttributes", "applyAttributes",
                         "onEntityAttributeCreation", "getDefaultAttributes", "createLivingAttributes",
                         "registerAbilities", "m_21153_", "setHealth", "m_7378_", "readAdditionalSaveData",
                         "<init>", "<clinit>", "m_135381_", "defineId", "m_276349_"};
        String[] mustNot = {"yukari$preventHurt", "tick", "m_8119_", "hurt", "m_6469_", "setupAnim", "die", "m_6667_"};
        int bad = 0;
        for (String m : must) { if (!SealShield.forbidden(m)) { System.out.println("✗ 该禁却未禁：" + m); bad++; } }
        for (String m : mustNot) { if (SealShield.forbidden(m)) { System.out.println("✗ 误伤：" + m); bad++; } }
        // 返回 AttributeSupplier 的方法即使名字陌生也必须放行（Yukari 无 attributes 的根因）
        try {
            AgentConfig cfg = new AgentConfig();
            InterventionPolicy.Decision d = InterventionPolicy.decideMethod(
                    cfg, "net/minecraft/FantasyBoundary/entity/yukari/Yukari", "someAttrHook",
                    "()Lnet/minecraft/world/entity/ai/attributes/AttributeSupplier;");
            if (d.act != InterventionPolicy.Act.DO_NOT_TOUCH) {
                System.out.println("✗ AttributeSupplier 返回方法仍可被封印：" + d.act);
                bad++;
            }
        } catch (Throwable t) {
            System.out.println("✗ 属性裁决测试异常：" + t);
            bad++;
        }
        System.out.println("禁封名单单测：" + (bad == 0 ? "全部通过（" + must.length + " 条必须禁 + "
                + mustNot.length + " 条不许禁）" : bad + " 项失败"));
    }
}
