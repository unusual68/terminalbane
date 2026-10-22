/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.sound.sampled.spi;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.UnsupportedAudioFileException;
import javax.sound.sampled.spi.AudioFileReader;

public abstract class TAudioFileReader
extends AudioFileReader {
    private static final Logger LOG = Logger.getLogger(TAudioFileReader.class.getName());
    private int m_nMarkLimit = -1;
    private final boolean m_bRereading;

    protected TAudioFileReader(int n, boolean bl) {
        this.m_nMarkLimit = n;
        this.m_bRereading = bl;
    }

    private int getMarkLimit() {
        return this.m_nMarkLimit;
    }

    private boolean isRereading() {
        return this.m_bRereading;
    }

    @Override
    public AudioFileFormat getAudioFileFormat(File file) throws UnsupportedAudioFileException, IOException {
        AudioFileFormat audioFileFormat;
        LOG.log(Level.FINE, "TAudioFileReader.getAudioFileFormat(File): begin (class: {0})", this.getClass().getSimpleName());
        long l = file.length();
        try (FileInputStream fileInputStream = new FileInputStream(file);){
            audioFileFormat = this.getAudioFileFormat(fileInputStream, l);
        }
        LOG.log(Level.FINE, "TAudioFileReader.getAudioFileFormat(File): end");
        return audioFileFormat;
    }

    @Override
    public AudioFileFormat getAudioFileFormat(URL uRL) throws UnsupportedAudioFileException, IOException {
        AudioFileFormat audioFileFormat;
        LOG.log(Level.FINE, "TAudioFileReader.getAudioFileFormat(URL): begin (class: {0})", this.getClass().getSimpleName());
        long l = TAudioFileReader.getDataLength(uRL);
        try (InputStream inputStream = uRL.openStream();){
            audioFileFormat = this.getAudioFileFormat(inputStream, l);
        }
        LOG.log(Level.FINE, "TAudioFileReader.getAudioFileFormat(URL): end");
        return audioFileFormat;
    }

    /*
     * WARNING - Removed try catching itself - possible behaviour change.
     */
    @Override
    public AudioFileFormat getAudioFileFormat(InputStream inputStream) throws UnsupportedAudioFileException, IOException {
        AudioFileFormat audioFileFormat;
        LOG.log(Level.FINE, "TAudioFileReader.getAudioFileFormat(InputStream): begin (class: {0})", this.getClass().getSimpleName());
        long l = -1L;
        if (!inputStream.markSupported()) {
            inputStream = new BufferedInputStream(inputStream, this.getMarkLimit());
        }
        inputStream.mark(this.getMarkLimit());
        try {
            audioFileFormat = this.getAudioFileFormat(inputStream, l);
        }
        finally {
            inputStream.reset();
        }
        LOG.log(Level.FINE, "TAudioFileReader.getAudioFileFormat(InputStream): end");
        return audioFileFormat;
    }

    protected abstract AudioFileFormat getAudioFileFormat(InputStream var1, long var2) throws UnsupportedAudioFileException, IOException;

    @Override
    public AudioInputStream getAudioInputStream(File file) throws UnsupportedAudioFileException, IOException {
        AudioInputStream audioInputStream;
        LOG.log(Level.FINE, "TAudioFileReader.getAudioInputStream(File): begin (class: {0})", this.getClass().getSimpleName());
        long l = file.length();
        FileInputStream fileInputStream = new FileInputStream(file);
        try {
            audioInputStream = this.getAudioInputStream(fileInputStream, l);
        }
        catch (IOException | UnsupportedAudioFileException exception) {
            ((InputStream)fileInputStream).close();
            throw exception;
        }
        LOG.log(Level.FINE, "TAudioFileReader.getAudioInputStream(File): end");
        return audioInputStream;
    }

    @Override
    public AudioInputStream getAudioInputStream(URL uRL) throws UnsupportedAudioFileException, IOException {
        LOG.log(Level.FINE, "TAudioFileReader.getAudioInputStream(URL): begin (class: {0})", this.getClass().getSimpleName());
        long l = TAudioFileReader.getDataLength(uRL);
        InputStream inputStream = uRL.openStream();
        AudioInputStream audioInputStream = null;
        try {
            audioInputStream = this.getAudioInputStream(inputStream, l);
        }
        catch (IOException | UnsupportedAudioFileException exception) {
            inputStream.close();
            throw exception;
        }
        LOG.log(Level.FINE, "TAudioFileReader.getAudioInputStream(URL): end");
        return audioInputStream;
    }

    @Override
    public AudioInputStream getAudioInputStream(InputStream inputStream) throws UnsupportedAudioFileException, IOException {
        LOG.log(Level.FINE, "TAudioFileReader.getAudioInputStream(InputStream): begin (class: {0})", this.getClass().getSimpleName());
        long l = -1L;
        AudioInputStream audioInputStream = null;
        if (!inputStream.markSupported()) {
            inputStream = new BufferedInputStream(inputStream, this.getMarkLimit());
        }
        inputStream.mark(this.getMarkLimit());
        try {
            audioInputStream = this.getAudioInputStream(inputStream, l);
        }
        catch (UnsupportedAudioFileException unsupportedAudioFileException) {
            inputStream.reset();
            throw unsupportedAudioFileException;
        }
        catch (IOException iOException) {
            block6: {
                try {
                    inputStream.reset();
                }
                catch (IOException iOException2) {
                    if (iOException2.getCause() != null) break block6;
                    iOException2.initCause(iOException);
                    throw iOException2;
                }
            }
            throw iOException;
        }
        LOG.log(Level.FINE, "TAudioFileReader.getAudioInputStream(InputStream): end");
        return audioInputStream;
    }

    protected AudioInputStream getAudioInputStream(InputStream inputStream, long l) throws UnsupportedAudioFileException, IOException {
        LOG.log(Level.FINE, "TAudioFileReader.getAudioInputStream(InputStream, long): begin (class: {0})", this.getClass().getSimpleName());
        if (this.isRereading()) {
            if (!inputStream.markSupported()) {
                inputStream = new BufferedInputStream(inputStream, this.getMarkLimit());
            }
            inputStream.mark(this.getMarkLimit());
        }
        AudioFileFormat audioFileFormat = this.getAudioFileFormat(inputStream, l);
        if (this.isRereading()) {
            inputStream.reset();
        }
        AudioInputStream audioInputStream = new AudioInputStream(inputStream, audioFileFormat.getFormat(), audioFileFormat.getFrameLength());
        LOG.log(Level.FINE, "TAudioFileReader.getAudioInputStream(InputStream, long): end");
        return audioInputStream;
    }

    private static long getDataLength(URL uRL) throws IOException {
        URLConnection uRLConnection = uRL.openConnection();
        uRLConnection.connect();
        int n = uRLConnection.getContentLength();
        return n > 0 ? (long)n : -1L;
    }
}

