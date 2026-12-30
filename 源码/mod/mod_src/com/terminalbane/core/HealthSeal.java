package com.terminalbane.core;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【某状态模组 可学点 1/5】**血量状态封印（MAC + 版本）**。
 *
 * <p>动机来自 某状态模组-1.1.3 的 {@code AbstractTruthEntity.truthCipher}：对手可以直写血量字段，
 * 也可以改 getter；只把"真值"藏在另一个字段仍然会被同一条路径找到。某状态模组 的做法是
 * 把"血值 + 上限 + 存活"编码成一段带 MAC 的字符串，读的时候先验 MAC，验不过就回退/自愈。
 *
 * <p>本类只做一件事：给"刚判死、应钉 0 血"的目标生成一条带 HMAC 的封印，并在复核时验证：
 * <ul>
 *   <li>MAC 不匹配 ⇒ 目标状态被第三方改过（或封印被伪造）；</li>
 *   <li>值不匹配 ⇒ 血量被改回 &gt;0（诈尸）；</li>
 *   <li>没有封印 ⇒ 不是本类钉的目标，不误判。</li>
 * </ul>
 *
 * <p>纪律：只用 JDK；不依赖 Minecraft；不写实体字段；密钥只在本 JVM 内存里。
 * 计数进 {@link #line()}，供自证行/回归判读。
 */
public final class HealthSeal {

    private static final int KEY_BYTES = 32;
    private static final byte[] KEY = new byte[KEY_BYTES];
    private static final com.terminalbane.core.CanonicalMap<Seal> SEALS = new com.terminalbane.core.CanonicalMap<Seal>();
    private static final int MAX_SEALS = 256;

    public static final AtomicLong SEALED = new AtomicLong();
    public static final AtomicLong VERIFIED = new AtomicLong();
    public static final AtomicLong TAMPERED = new AtomicLong();
    public static final AtomicLong MISSING = new AtomicLong();
    public static final AtomicLong FORGOTTEN = new AtomicLong();

    static {
        try {
            SecureRandom r = new SecureRandom();
            r.nextBytes(KEY);
        } catch (Throwable ignored) {
            // 极端环境下也要能跑：退化为按 identityHashCode 派生的密钥（不引入依赖）
            String s = "terminalbane-health-seal-" + System.identityHashCode(HealthSeal.class);
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            System.arraycopy(b, 0, KEY, 0, Math.min(b.length, KEY.length));
        }
    }

    private HealthSeal() {
    }

    private static final class Seal {
        final float value;
        final long nonce;
        final byte[] mac;
        final long born;

        Seal(float value, long nonce, byte[] mac) {
            this.value = value;
            this.nonce = nonce;
            this.mac = mac;
            this.born = System.currentTimeMillis();
        }
    }

    /** 给 UUID 封一条"应等于 value"的状态。value 必须是有限数。 */
    public static boolean seal(UUID id, float value) {
        if (id == null || !Float.isFinite(value)) {
            return false;
        }
        try {
            if (SEALS.size() >= MAX_SEALS && !SEALS.containsKey(id)) {
                return false;
            }
            long nonce = System.nanoTime() ^ ((long) id.hashCode() << 32) ^ SEALED.get();
            byte[] mac = hmac(id, value, nonce);
            SEALS.put(id, new Seal(value, nonce, mac));
            SEALED.incrementAndGet();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 封印是否仍与 (id, value) 一致。没有封印返回 false（不误判旧账）。 */
    public static boolean verify(UUID id, float value) {
        if (id == null || !Float.isFinite(value)) {
            return false;
        }
        Seal s = SEALS.get(id);
        if (s == null) {
            MISSING.incrementAndGet();
            return false;
        }
        try {
            boolean sameValue = Float.floatToIntBits(s.value) == Float.floatToIntBits(value);
            byte[] expect = hmac(id, s.value, s.nonce);
            boolean sameMac = MessageDigest.isEqual(expect, s.mac);
            if (sameValue && sameMac) {
                VERIFIED.incrementAndGet();
                return true;
            }
            TAMPERED.incrementAndGet();
            return false;
        } catch (Throwable ignored) {
            TAMPERED.incrementAndGet();
            return false;
        }
    }

    /**
     * 复核时用：封印存在但不匹配 ⇒ true（调用方应重钉）。
     * 没有封印 ⇒ false（不是本类钉的目标，不额外写）。
     */
    public static boolean shouldRepin(UUID id, float current) {
        if (id == null) {
            return false;
        }
        if (!SEALS.containsKey(id)) {
            return false;
        }
        return !verify(id, current);
    }

    public static void forget(UUID id) {
        if (id != null && SEALS.remove(id) != null) {
            FORGOTTEN.incrementAndGet();
        }
    }

    public static int sealed() {
        return SEALS.size();
    }

    /** 测试/诊断用：清空并重置计数。 */
    public static void resetForTest() {
        SEALS.clear();
        SEALED.set(0L);
        VERIFIED.set(0L);
        TAMPERED.set(0L);
        MISSING.set(0L);
        FORGOTTEN.set(0L);
    }

    public static String line() {
        return "血量封印=封" + SEALED.get() + "/核" + VERIFIED.get() + "/篡" + TAMPERED.get()
                + "/失" + MISSING.get() + "/忘" + FORGOTTEN.get();
    }

    private static byte[] hmac(UUID id, float value, long nonce) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
            mac.update(id.toString().getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            int bits = Float.floatToIntBits(value);
            mac.update((byte) (bits >>> 24));
            mac.update((byte) (bits >>> 16));
            mac.update((byte) (bits >>> 8));
            mac.update((byte) bits);
            for (int i = 7; i >= 0; --i) {
                mac.update((byte) (nonce >>> (i * 8)));
            }
            return mac.doFinal();
        } catch (Throwable t) {
            // 极端情况下退化为 SHA-256（仍比裸字段强，且绝不抛）
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                md.update(KEY);
                md.update(id.toString().getBytes(StandardCharsets.UTF_8));
                md.update(Long.toString(nonce).getBytes(StandardCharsets.UTF_8));
                return md.digest();
            } catch (Throwable ignored) {
                return new byte[0];
            }
        }
    }
}
