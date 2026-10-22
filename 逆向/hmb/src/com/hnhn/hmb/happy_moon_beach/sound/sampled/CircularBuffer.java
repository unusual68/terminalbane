/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.sound.sampled;

import java.util.logging.Level;
import java.util.logging.Logger;

public final class CircularBuffer {
    private static final Logger LOG = Logger.getLogger(CircularBuffer.class.getName());
    private final boolean m_bBlockingRead;
    private final boolean m_bBlockingWrite;
    private final byte[] m_abData;
    private final int m_nSize;
    private long m_lReadPos;
    private long m_lWritePos;
    private final BufferListener m_trigger;
    private boolean m_bOpen;

    public CircularBuffer(int n, boolean bl, boolean bl2, BufferListener bufferListener) {
        this.m_bBlockingRead = bl;
        this.m_bBlockingWrite = bl2;
        this.m_nSize = n;
        this.m_abData = new byte[this.m_nSize];
        this.m_lReadPos = 0L;
        this.m_lWritePos = 0L;
        this.m_trigger = bufferListener;
        this.m_bOpen = true;
    }

    public void close() {
        this.m_bOpen = false;
    }

    private boolean isOpen() {
        return this.m_bOpen;
    }

    public int availableRead() {
        return (int)(this.m_lWritePos - this.m_lReadPos);
    }

    public int availableWrite() {
        return this.m_nSize - this.availableRead();
    }

    private int getReadPos() {
        return (int)(this.m_lReadPos % (long)this.m_nSize);
    }

    private int getWritePos() {
        return (int)(this.m_lWritePos % (long)this.m_nSize);
    }

    /*
     * WARNING - Removed try catching itself - possible behaviour change.
     */
    public int read(byte[] byArray, int n, int n2) {
        LOG.log(Level.FINE, ">TCircularBuffer.read(): called.");
        this.dumpInternalState();
        if (!this.isOpen()) {
            if (this.availableRead() > 0) {
                n2 = Math.min(n2, this.availableRead());
                LOG.log(Level.FINE, "reading rest in closed buffer, length: {0}", n2);
            } else {
                LOG.log(Level.FINE, "< not open. returning -1.");
                return -1;
            }
        }
        CircularBuffer circularBuffer = this;
        synchronized (circularBuffer) {
            if (this.m_trigger != null && this.availableRead() < n2) {
                LOG.log(Level.FINE, "executing trigger.");
                this.m_trigger.dataReady();
            }
            if (!this.m_bBlockingRead) {
                n2 = Math.min(this.availableRead(), n2);
            }
            int n3 = n2;
            while (n3 > 0) {
                while (this.availableRead() == 0) {
                    try {
                        this.wait();
                    }
                    catch (InterruptedException interruptedException) {
                        LOG.log(Level.FINE, interruptedException.getMessage());
                    }
                }
                int n4 = Math.min(this.availableRead(), n3);
                while (n4 > 0) {
                    int n5 = Math.min(n4, this.m_nSize - this.getReadPos());
                    System.arraycopy(this.m_abData, this.getReadPos(), byArray, n, n5);
                    this.m_lReadPos += (long)n5;
                    n += n5;
                    n4 -= n5;
                    n3 -= n5;
                }
                this.notifyAll();
            }
            LOG.log(Level.FINE, "After read:");
            LOG.log(Level.FINE, "< completed. Read {0} bytes", n2);
            return n2;
        }
    }

    /*
     * WARNING - Removed try catching itself - possible behaviour change.
     */
    public int write(byte[] byArray, int n, int n2) {
        LOG.log(Level.FINE, ">TCircularBuffer.write(): called; nLength: {0}", n2);
        this.dumpInternalState();
        CircularBuffer circularBuffer = this;
        synchronized (circularBuffer) {
            LOG.log(Level.FINE, "entered synchronized block.");
            if (!this.m_bBlockingWrite) {
                n2 = Math.min(this.availableWrite(), n2);
            }
            int n3 = n2;
            while (n3 > 0) {
                while (this.availableWrite() == 0) {
                    try {
                        this.wait();
                    }
                    catch (InterruptedException interruptedException) {
                        LOG.log(Level.FINE, interruptedException.getMessage());
                    }
                }
                int n4 = Math.min(this.availableWrite(), n3);
                while (n4 > 0) {
                    int n5 = Math.min(n4, this.m_nSize - this.getWritePos());
                    System.arraycopy(byArray, n, this.m_abData, this.getWritePos(), n5);
                    this.m_lWritePos += (long)n5;
                    n += n5;
                    n4 -= n5;
                    n3 -= n5;
                }
                this.notifyAll();
            }
            LOG.log(Level.FINE, "After write:");
            this.dumpInternalState();
            LOG.log(Level.FINE, "< completed. Wrote {0} bytes", n2);
            return n2;
        }
    }

    private void dumpInternalState() {
        LOG.log(Level.FINE, "m_lReadPos  = {0} ^= {1}", new Object[]{this.m_lReadPos, this.getReadPos()});
        LOG.log(Level.FINE, "m_lWritePos = {0} ^= {1}", new Object[]{this.m_lWritePos, this.getWritePos()});
        LOG.log(Level.FINE, "availableRead()  = {0}", this.availableRead());
        LOG.log(Level.FINE, "availableWrite() = {0}", this.availableWrite());
    }

    public static interface BufferListener {
        public void dataReady();
    }
}

