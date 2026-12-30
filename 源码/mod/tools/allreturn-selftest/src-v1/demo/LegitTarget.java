package demo;

/** 自测夹具：档 4 合法全返回（重写方法回退父类/接口默认实现，独有方法保持原样）。 */
public class LegitTarget extends BaseTarget implements DefaultApi {
    public static int INIT_RAN;

    static {
        INIT_RAN = 42;
    }

    public int ownField = 1;

    @Override
    public int baseValue() {
        return 999;
    }

    @Override
    public String baseName() {
        return "legit";
    }

    @Override
    public long baseNum() {
        return 777L;
    }

    @Override
    public void baseAct() {
    }

    @Override
    public int apiValue() {
        return 88;
    }

    public int ownOnly() {
        return 123;
    }
}
