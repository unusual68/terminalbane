/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.minecraft;

import java.awt.Color;
import net.minecraft.ChatFormatting;

public final class Text {
    public static String rainbow(String string) {
        StringBuilder stringBuilder = new StringBuilder(string.length() * 5);
        long l = System.currentTimeMillis();
        int n = string.length();
        int n2 = n / 2;
        for (int i = 0; i < n; ++i) {
            int n3 = Math.abs(i - n2);
            float f = ((float)(l % 3000L) / 3000.0f + (float)n3 * 0.02f) % 1.0f;
            int n4 = Color.HSBtoRGB(f, 1.0f, 1.0f);
            int n5 = n4 >> 16 & 0xFF;
            int n6 = n4 >> 8 & 0xFF;
            int n7 = n4 & 0xFF;
            ChatFormatting chatFormatting = Text.nearestColor(n5, n6, n7);
            stringBuilder.append(chatFormatting.toString());
            stringBuilder.append(string.charAt(i));
        }
        stringBuilder.append(ChatFormatting.RESET.toString());
        return stringBuilder.toString();
    }

    public static String rainbow2(String string) {
        StringBuilder stringBuilder = new StringBuilder(string.length() * 5);
        long l = System.currentTimeMillis();
        for (int i = 0; i < string.length(); ++i) {
            float f = ((float)(l % 3000L) / 3000.0f + (float)i * 0.01f) % 1.0f;
            int n = Color.HSBtoRGB(f, 1.0f, 1.0f);
            int n2 = n >> 16 & 0xFF;
            int n3 = n >> 8 & 0xFF;
            int n4 = n & 0xFF;
            ChatFormatting chatFormatting = Text.nearestColor(n2, n3, n4);
            stringBuilder.append(chatFormatting.toString());
            stringBuilder.append(string.charAt(i));
        }
        stringBuilder.append(ChatFormatting.RESET.toString());
        return stringBuilder.toString();
    }

    public static String rainbowMulti(String string) {
        StringBuilder stringBuilder = new StringBuilder(string.length() * 5);
        long l = System.currentTimeMillis();
        int n = (int)(l / 5000L % 4L);
        int n2 = string.length();
        int n3 = n2 / 2;
        switch (n) {
            case 0: {
                for (int i = 0; i < n2; ++i) {
                    int n4 = Math.abs(i - n3);
                    float f = ((float)(l % 3000L) / 3000.0f - (float)n4 * 0.02f) % 1.0f;
                    int n5 = Color.HSBtoRGB(f, 1.0f, 1.0f);
                    int n6 = n5 >> 16 & 0xFF;
                    int n7 = n5 >> 8 & 0xFF;
                    int n8 = n5 & 0xFF;
                    ChatFormatting chatFormatting = Text.nearestColor(n6, n7, n8);
                    stringBuilder.append(chatFormatting);
                    stringBuilder.append(string.charAt(i));
                }
                break;
            }
            case 1: {
                for (int i = 0; i < n2; ++i) {
                    float f = ((float)(l % 3000L) / 3000.0f - (float)i * 0.01f) % 1.0f;
                    int n9 = Color.HSBtoRGB(f, 1.0f, 1.0f);
                    int n10 = n9 >> 16 & 0xFF;
                    int n11 = n9 >> 8 & 0xFF;
                    int n12 = n9 & 0xFF;
                    ChatFormatting chatFormatting = Text.nearestColor(n10, n11, n12);
                    stringBuilder.append(chatFormatting);
                    stringBuilder.append(string.charAt(i));
                }
                break;
            }
            case 2: {
                for (int i = 0; i < n2; ++i) {
                    float f = ((float)(l % 3000L) / 3000.0f - (float)i * 0.01f) % 1.0f;
                    int n13 = Color.HSBtoRGB(f, 1.0f, 1.0f);
                    int n14 = n13 >> 16 & 0xFF;
                    int n15 = n13 >> 8 & 0xFF;
                    int n16 = n13 & 0xFF;
                    ChatFormatting chatFormatting = Text.nearestColor(n14, n15, n16);
                    stringBuilder.append(chatFormatting);
                    stringBuilder.append(ChatFormatting.BOLD);
                    stringBuilder.append(string.charAt(i));
                    stringBuilder.append(ChatFormatting.RESET);
                }
                break;
            }
            case 3: {
                for (int i = 0; i < n2; ++i) {
                    float f = ((float)(l % 3000L) / 3000.0f - (float)i * 0.01f) % 1.0f;
                    int n17 = Color.HSBtoRGB(f, 1.0f, 1.0f);
                    int n18 = n17 >> 16 & 0xFF;
                    int n19 = n17 >> 8 & 0xFF;
                    int n20 = n17 & 0xFF;
                    ChatFormatting chatFormatting = Text.nearestColor(n18, n19, n20);
                    stringBuilder.append(chatFormatting);
                    stringBuilder.append(ChatFormatting.OBFUSCATED);
                    stringBuilder.append(string.charAt(i));
                    stringBuilder.append(ChatFormatting.RESET);
                }
                break;
            }
        }
        stringBuilder.append(ChatFormatting.RESET);
        return stringBuilder.toString();
    }

    private static final ChatFormatting nearestColor(int n, int n2, int n3) {
        ChatFormatting[] chatFormattingArray = new ChatFormatting[]{ChatFormatting.BLACK, ChatFormatting.DARK_BLUE, ChatFormatting.DARK_GREEN, ChatFormatting.DARK_AQUA, ChatFormatting.DARK_RED, ChatFormatting.DARK_PURPLE, ChatFormatting.GOLD, ChatFormatting.GRAY, ChatFormatting.DARK_GRAY, ChatFormatting.BLUE, ChatFormatting.GREEN, ChatFormatting.AQUA, ChatFormatting.RED, ChatFormatting.LIGHT_PURPLE, ChatFormatting.YELLOW, ChatFormatting.WHITE};
        int[] nArray = new int[]{0, 170, 43520, 43690, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA, 0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};
        ChatFormatting chatFormatting = ChatFormatting.WHITE;
        double d = Double.MAX_VALUE;
        for (int i = 0; i < chatFormattingArray.length; ++i) {
            int n4 = nArray[i];
            int n5 = n4 >> 16 & 0xFF;
            int n6 = n4 >> 8 & 0xFF;
            int n7 = n4 & 0xFF;
            double d2 = (n - n5) * (n - n5) + (n2 - n6) * (n2 - n6) + (n3 - n7) * (n3 - n7);
            if (!(d2 < d)) continue;
            d = d2;
            chatFormatting = chatFormattingArray[i];
        }
        return chatFormatting;
    }
}

