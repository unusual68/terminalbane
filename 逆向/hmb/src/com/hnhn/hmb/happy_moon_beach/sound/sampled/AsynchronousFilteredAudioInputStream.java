/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.sound.sampled;

import com.hnhn.hmb.happy_moon_beach.sound.sampled.CircularBuffer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;

public abstract class AsynchronousFilteredAudioInputStream
extends AudioInputStream
implements CircularBuffer.BufferListener {
    private static final Logger LOG = Logger.getLogger(AsynchronousFilteredAudioInputStream.class.getName());
    private static final int DEFAULT_BUFFER_SIZE = 327670;
    private static final int DEFAULT_MIN_AVAILABLE = 4096;
    private static final byte[] EMPTY_BYTE_ARRAY = new byte[0];
    private final CircularBuffer m_circularBuffer;
    private byte[] m_abSingleByte;

    public AsynchronousFilteredAudioInputStream(AudioFormat audioFormat, long l) {
        this(audioFormat, l, 327670, 4096);
    }

    public AsynchronousFilteredAudioInputStream(AudioFormat audioFormat, long l, int n, int n2) {
        super(new ByteArrayInputStream(EMPTY_BYTE_ARRAY), audioFormat, l);
        LOG.log(Level.FINE, "TAsynchronousFilteredAudioInputStream.<init>(): begin");
        this.m_circularBuffer = new CircularBuffer(n, false, true, this);
        LOG.log(Level.FINE, "TAsynchronousFilteredAudioInputStream.<init>(): end");
    }

    protected CircularBuffer getCircularBuffer() {
        return this.m_circularBuffer;
    }

    @Override
    public int read() throws IOException {
        int n;
        if (this.m_abSingleByte == null) {
            this.m_abSingleByte = new byte[1];
        }
        int n2 = (n = this.read(this.m_abSingleByte)) == -1 ? -1 : this.m_abSingleByte[0] & 0xFF;
        return n2;
    }

    @Override
    public int read(byte[] byArray) throws IOException {
        LOG.log(Level.FINE, "TAsynchronousFilteredAudioInputStream.read(byte[]): begin");
        int n = this.read(byArray, 0, byArray.length);
        LOG.log(Level.FINE, "TAsynchronousFilteredAudioInputStream.read(byte[]): end");
        return n;
    }

    @Override
    public int read(byte[] byArray, int n, int n2) throws IOException {
        LOG.log(Level.FINE, "TAsynchronousFilteredAudioInputStream.read(byte[], int, int): begin");
        int n3 = this.m_circularBuffer.read(byArray, n, n2);
        LOG.log(Level.FINE, "TAsynchronousFilteredAudioInputStream.read(byte[], int, int): end");
        return n3;
    }

    @Override
    public long skip(long l) throws IOException {
        for (long i = 0L; i < l; ++i) {
            int n = this.read();
            if (n != -1) continue;
            return i;
        }
        return l;
    }

    @Override
    public int available() throws IOException {
        return this.m_circularBuffer.availableRead();
    }

    @Override
    public void close() throws IOException {
        this.m_circularBuffer.close();
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public void mark(int n) {
    }

    @Override
    public void reset() throws IOException {
        throw new IOException("mark not supported");
    }
}

