/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.sound.sampled;

import javax.sound.sampled.AudioFormat;

public final class AudioFormats {
    private static boolean doMatch(int n, int n2) {
        return n == -1 || n2 == -1 || n == n2;
    }

    private static boolean doMatch(float f, float f2) {
        return f == -1.0f || f2 == -1.0f || (double)Math.abs(f - f2) < 1.0E-9;
    }

    public static boolean matches(AudioFormat audioFormat, AudioFormat audioFormat2) {
        return audioFormat.getEncoding().equals(audioFormat2.getEncoding()) && (audioFormat2.getSampleSizeInBits() <= 8 || audioFormat.getSampleSizeInBits() == -1 || audioFormat2.getSampleSizeInBits() == -1 || audioFormat.isBigEndian() == audioFormat2.isBigEndian()) && AudioFormats.doMatch(audioFormat.getChannels(), audioFormat2.getChannels()) && AudioFormats.doMatch(audioFormat.getSampleSizeInBits(), audioFormat2.getSampleSizeInBits()) && AudioFormats.doMatch(audioFormat.getFrameSize(), audioFormat2.getFrameSize()) && AudioFormats.doMatch(audioFormat.getSampleRate(), audioFormat2.getSampleRate()) && AudioFormats.doMatch(audioFormat.getFrameRate(), audioFormat2.getFrameRate());
    }
}

