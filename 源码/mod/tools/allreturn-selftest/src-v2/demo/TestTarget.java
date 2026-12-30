package demo;

/** 自测夹具 v2（"运行期被 Mixin 加过字段"的那份）：比 v1 多一个 {@code extra} 字段。 */
public class TestTarget {
    public static int INIT_RAN;

    static {
        INIT_RAN = 42;
    }

    public int intField = 5;
    public String refField;
    public long extra = 123L;

    public void act() {
    }

    public boolean flag() {
        return true;
    }

    public String name() {
        return "x";
    }

    public long num() {
        return 7L;
    }

    public int getInt() {
        return intField + 1;
    }
}
