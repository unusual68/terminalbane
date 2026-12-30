package tbtest.attached;

/** 通用附着状态自测夹具：刻意放在 tbtest 包，模拟第三方内容对象（非 com.terminalbane / MC / JDK）。 */
public final class Fixtures {
    private Fixtures() {
    }

    public static class FakeState {
        public float hp = 100.0F;
        public boolean live = true;
        public boolean alive() { return live; }
        public float health() { return hp; }
        public void damage(float amount) {
            hp = Math.max(0.0F, hp - Math.min(amount, 50.0F));
            if (hp <= 0.0F) live = false;
        }
    }

    public static class SetterState {
        public float hp = 50.0F;
        public boolean live = true;
        public boolean alive() { return live; }
        public float health() { return hp; }
        public void setHealth(float v) { hp = v; live = v > 0.0F; }
    }

    public static class Holder {
        public FakeState direct = new FakeState();
        public SetterState setter = new SetterState();
        public Integer number = Integer.valueOf(7);
    }

    public static class Wrapped {
        public FakeState nested = new FakeState();
    }

    public static class NestedHolder {
        public Wrapped wrapped = new Wrapped();
    }

    public static class PlainState {
        public float health = 77.0F;
        public String name = "x";
    }

    public static class PlainHolder {
        public Object box = new PlainState();
    }

    public static class UuidState {
        private final java.util.UUID uuid = java.util.UUID.fromString("00000000-0000-0000-0000-000000000123");
        public boolean alive() { return true; }
        public float health() { return 1.0F; }
        public java.util.UUID getUUID() { return uuid; }
    }
}
