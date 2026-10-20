package com.terminalbane.agent;
public class TestAnatomy {
    public static void main(String[] a) {
        long t0 = System.currentTimeMillis();
        JarAnatomy.run();
        System.out.println("耗时 ms = " + (System.currentTimeMillis() - t0));
    }
}
