package com.terminalbane.core;
public final class SilentWatch {
    public static int notes = 0;
    public static void note(String where, Throwable t) { notes++; }
    public static void count(String where) { notes++; }
    public static void count(String where, Throwable t) { notes++; }
}
