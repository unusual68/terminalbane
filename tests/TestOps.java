package com.terminalbane.agent;
import java.lang.reflect.Field;
public class TestOps {
    public static void main(String[] a) throws Exception {
        Field f = JarAnatomy.class.getDeclaredField("OPS");
        f.setAccessible(true);
        String[] ops = (String[]) f.get(null);
        System.out.println("len=" + ops.length + " (应 202)");
        System.out.println("172=" + ops[172] + " 177=" + ops[177] + " 182=" + ops[182] + " 187=" + ops[187]);
    }
}
