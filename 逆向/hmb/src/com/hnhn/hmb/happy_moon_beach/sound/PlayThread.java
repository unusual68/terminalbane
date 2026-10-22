/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.sound;

import java.io.ByteArrayOutputStream;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;

public final class PlayThread {
    private final byte[] pcmData;
    private final AudioFormat format;
    private volatile boolean stop = false;

    public PlayThread(AudioInputStream audioInputStream) throws Exception {
        AudioFormat audioFormat = audioInputStream.getFormat();
        this.format = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, audioFormat.getSampleRate(), 16, audioFormat.getChannels(), audioFormat.getChannels() * 2, audioFormat.getSampleRate(), false);
        try (AudioInputStream audioInputStream2 = AudioSystem.getAudioInputStream(this.format, audioInputStream);
             ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();){
            int n;
            byte[] byArray = new byte[8192];
            while ((n = audioInputStream2.read(byArray)) != -1) {
                byteArrayOutputStream.write(byArray, 0, n);
            }
            this.pcmData = byteArrayOutputStream.toByteArray();
        }
    }

    public final void play() {
        if (this.pcmData == null || this.pcmData.length == 0) {
            return;
        }
        try (SourceDataLine sourceDataLine = (SourceDataLine)AudioSystem.getLine(new DataLine.Info(SourceDataLine.class, this.format));){
            sourceDataLine.open(this.format);
            sourceDataLine.start();
            int n = 0;
            while (!this.stop) {
                int n2 = this.pcmData.length - n;
                int n3 = Math.min(4096, n2);
                if (n3 > 0) {
                    sourceDataLine.write(this.pcmData, n, n3);
                    n += n3;
                }
                if (n < this.pcmData.length) continue;
                sourceDataLine.drain();
                if (this.stop) break;
                try {
                    Thread.sleep(500L);
                }
                catch (InterruptedException interruptedException) {
                    break;
                }
                n = 0;
            }
            sourceDataLine.stop();
        }
        catch (Exception exception) {
            exception.printStackTrace();
        }
    }

    public final void stop() {
        this.stop = true;
    }
}

