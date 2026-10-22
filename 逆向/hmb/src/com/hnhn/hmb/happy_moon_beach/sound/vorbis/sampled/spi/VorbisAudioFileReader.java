/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.sound.vorbis.sampled.spi;

import com.hnhn.hmb.happy_moon_beach.sound.sampled.spi.TAudioFileReader;
import com.hnhn.hmb.happy_moon_beach.sound.util.SoundException;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jogg.Packet;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jogg.Page;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jogg.StreamState;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jogg.SyncState;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.Comment;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.Info;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.VorbisFile;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.sampled.VorbisAudioFileFormat;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.StringTokenizer;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.UnsupportedAudioFileException;

public final class VorbisAudioFileReader
extends TAudioFileReader {
    private static final Logger LOG = Logger.getLogger(VorbisAudioFileReader.class.getName());
    public static final AudioFormat.Encoding VORBISENC = new AudioFormat.Encoding("VORBISENC");
    public static final AudioFileFormat.Type OGG_AUDIOFILEFORMAT_TYPE = new AudioFileFormat.Type("OGG", "ogg");
    private SyncState oggSyncState_ = null;
    private StreamState oggStreamState_ = null;
    private Page oggPage_ = null;
    private Packet oggPacket_ = null;
    private Info vorbisInfo = null;
    private Comment vorbisComment = null;
    private final int bufferMultiple_ = 4;
    private byte[] buffer = null;
    private int bytes = 0;
    private int index = 0;
    private InputStream oggBitStream_ = null;
    private static final int INITAL_READ_LENGTH = 64000;
    private static final int MARK_LIMIT = 64001;

    public VorbisAudioFileReader() {
        super(64001, true);
    }

    @Override
    public AudioFileFormat getAudioFileFormat(File file) throws UnsupportedAudioFileException, IOException {
        AudioFileFormat audioFileFormat;
        LOG.log(Level.FINE, "getAudioFileFormat(File file)");
        BufferedInputStream bufferedInputStream = new BufferedInputStream(new FileInputStream(file));
        try {
            ((InputStream)bufferedInputStream).mark(64001);
            this.getAudioFileFormat(bufferedInputStream);
            ((InputStream)bufferedInputStream).reset();
            VorbisFile vorbisFile = new VorbisFile(file.getAbsolutePath());
            audioFileFormat = this.getAudioFileFormat(bufferedInputStream, (int)file.length(), Math.round(vorbisFile.time_total(-1) * 1000.0f));
        }
        catch (Throwable throwable) {
            try {
                try {
                    ((InputStream)bufferedInputStream).close();
                }
                catch (Throwable throwable2) {
                    throwable.addSuppressed(throwable2);
                }
                throw throwable;
            }
            catch (SoundException soundException) {
                throw new IOException(soundException.getMessage());
            }
        }
        ((InputStream)bufferedInputStream).close();
        return audioFileFormat;
    }

    @Override
    public AudioFileFormat getAudioFileFormat(URL uRL) throws UnsupportedAudioFileException, IOException {
        LOG.log(Level.FINE, "getAudioFileFormat(URL url)");
        try (InputStream inputStream = uRL.openStream();){
            AudioFileFormat audioFileFormat = this.getAudioFileFormat(inputStream);
            return audioFileFormat;
        }
    }

    @Override
    public AudioFileFormat getAudioFileFormat(InputStream inputStream) throws UnsupportedAudioFileException, IOException {
        LOG.log(Level.FINE, "getAudioFileFormat(InputStream inputStream)");
        try {
            if (!inputStream.markSupported()) {
                inputStream = new BufferedInputStream(inputStream);
            }
            inputStream.mark(64001);
            AudioFileFormat audioFileFormat = this.getAudioFileFormat(inputStream, -1, -1);
            return audioFileFormat;
        }
        finally {
            inputStream.reset();
        }
    }

    @Override
    public AudioFileFormat getAudioFileFormat(InputStream inputStream, long l) throws UnsupportedAudioFileException, IOException {
        return this.getAudioFileFormat(inputStream, (int)l, -1);
    }

    protected AudioFileFormat getAudioFileFormat(InputStream inputStream, int n, int n2) throws UnsupportedAudioFileException, IOException {
        HashMap<String, Object> hashMap = new HashMap<String, Object>();
        HashMap<String, Object> hashMap2 = new HashMap<String, Object>();
        if (n2 == -1) {
            n2 = 0;
        }
        if (n2 > 0) {
            hashMap.put("duration", (long)n2 * 1000L);
        }
        this.oggBitStream_ = inputStream;
        this.oggSyncState_ = new SyncState();
        this.oggStreamState_ = new StreamState();
        this.oggPage_ = new Page();
        this.oggPacket_ = new Packet();
        this.vorbisInfo = new Info();
        this.vorbisComment = new Comment();
        this.buffer = null;
        this.bytes = 0;
        this.oggSyncState_.init();
        this.index = 0;
        try {
            this.readHeaders(hashMap, hashMap2);
        }
        catch (IOException iOException) {
            LOG.log(Level.FINE, iOException.getMessage());
            throw new UnsupportedAudioFileException(iOException.getMessage());
        }
        String string = this.vorbisInfo.toString();
        LOG.log(Level.FINE, string);
        int n3 = string.lastIndexOf("bitrate:");
        int n4 = -1;
        int n5 = -1;
        int n6 = -1;
        if (n3 != -1) {
            StringTokenizer stringTokenizer = new StringTokenizer(string = string.substring(n3 + 8), ",");
            if (stringTokenizer.hasMoreTokens()) {
                n4 = Integer.parseInt(stringTokenizer.nextToken());
            }
            if (stringTokenizer.hasMoreTokens()) {
                n5 = Integer.parseInt(stringTokenizer.nextToken());
            }
            if (stringTokenizer.hasMoreTokens()) {
                n6 = Integer.parseInt(stringTokenizer.nextToken());
            }
        }
        if (n5 > 0) {
            hashMap2.put("bitrate", n5);
        }
        hashMap2.put("vbr", true);
        if (n4 > 0) {
            hashMap.put("ogg.bitrate.min.bps", n4);
        }
        if (n6 > 0) {
            hashMap.put("ogg.bitrate.max.bps", n6);
        }
        if (n5 > 0) {
            hashMap.put("ogg.bitrate.nominal.bps", n5);
        }
        if (this.vorbisInfo.channels > 0) {
            hashMap.put("ogg.channels", this.vorbisInfo.channels);
        }
        if (this.vorbisInfo.rate > 0) {
            hashMap.put("ogg.frequency.hz", this.vorbisInfo.rate);
        }
        if (n > 0) {
            hashMap.put("ogg.length.bytes", n);
        }
        hashMap.put("ogg.version", this.vorbisInfo.version);
        float f = -1.0f;
        if (n5 > 0) {
            f = n5 / 8;
        } else if (n4 > 0) {
            f = n4 / 8;
        }
        AudioFormat audioFormat = new AudioFormat(VORBISENC, this.vorbisInfo.rate, -1, this.vorbisInfo.channels, 1, f, false, hashMap2);
        return new VorbisAudioFileFormat(OGG_AUDIOFILEFORMAT_TYPE, audioFormat, -1, n, hashMap);
    }

    @Override
    public AudioInputStream getAudioInputStream(InputStream inputStream) throws UnsupportedAudioFileException, IOException {
        LOG.log(Level.FINE, "getAudioInputStream(InputStream inputStream)");
        return this.getAudioInputStream(inputStream, -1, -1);
    }

    public AudioInputStream getAudioInputStream(InputStream inputStream, int n, int n2) throws UnsupportedAudioFileException, IOException {
        LOG.log(Level.FINE, "getAudioInputStream(InputStream inputStreamint medialength, int totalms)");
        try {
            if (!inputStream.markSupported()) {
                inputStream = new BufferedInputStream(inputStream);
            }
            inputStream.mark(64001);
            AudioFileFormat audioFileFormat = this.getAudioFileFormat(inputStream, n, n2);
            inputStream.reset();
            return new AudioInputStream(inputStream, audioFileFormat.getFormat(), audioFileFormat.getFrameLength());
        }
        catch (IOException | UnsupportedAudioFileException exception) {
            inputStream.reset();
            throw exception;
        }
    }

    @Override
    public AudioInputStream getAudioInputStream(File file) throws UnsupportedAudioFileException, IOException {
        LOG.log(Level.FINE, "getAudioInputStream(File file)");
        FileInputStream fileInputStream = new FileInputStream(file);
        try {
            return this.getAudioInputStream(fileInputStream);
        }
        catch (IOException | UnsupportedAudioFileException exception) {
            ((InputStream)fileInputStream).close();
            throw exception;
        }
    }

    @Override
    public AudioInputStream getAudioInputStream(URL uRL) throws UnsupportedAudioFileException, IOException {
        LOG.log(Level.FINE, "getAudioInputStream(URL url)");
        InputStream inputStream = uRL.openStream();
        try {
            return this.getAudioInputStream(inputStream);
        }
        catch (IOException | UnsupportedAudioFileException exception) {
            if (inputStream != null) {
                inputStream.close();
            }
            throw exception;
        }
    }

    private void readHeaders(Map<String, Object> map, Map<String, Object> map2) throws IOException {
        LOG.log(Level.FINE, "readHeaders(");
        int n = 2048;
        this.index = this.oggSyncState_.buffer(n);
        this.buffer = this.oggSyncState_.data;
        this.bytes = this.readFromStream(this.buffer, this.index, n);
        if (this.bytes == -1) {
            LOG.log(Level.FINE, "Cannot get any data from selected Ogg bitstream.");
            throw new IOException("Cannot get any data from selected Ogg bitstream.");
        }
        this.oggSyncState_.wrote(this.bytes);
        if (this.oggSyncState_.pageout(this.oggPage_) != 1) {
            if (this.bytes < n) {
                throw new IOException("EOF");
            }
            LOG.log(Level.FINE, "Input does not appear to be an Ogg bitstream.");
            throw new IOException("Input does not appear to be an Ogg bitstream.");
        }
        this.oggStreamState_.init(this.oggPage_.serialno());
        this.vorbisInfo.init();
        this.vorbisComment.init();
        map.put("ogg.serial", this.oggPage_.serialno());
        if (this.oggStreamState_.pagein(this.oggPage_) < 0) {
            LOG.log(Level.FINE, "Error reading first page of Ogg bitstream data.");
            throw new IOException("Error reading first page of Ogg bitstream data.");
        }
        if (this.oggStreamState_.packetout(this.oggPacket_) != 1) {
            LOG.log(Level.FINE, "Error reading initial header packet.");
            throw new IOException("Error reading initial header packet.");
        }
        if (this.vorbisInfo.synthesis_headerin(this.vorbisComment, this.oggPacket_) < 0) {
            LOG.log(Level.FINE, "This Ogg bitstream does not contain Vorbis audio data.");
            throw new IOException("This Ogg bitstream does not contain Vorbis audio data.");
        }
        int n2 = 0;
        while (n2 < 2) {
            int n3;
            while (n2 < 2 && (n3 = this.oggSyncState_.pageout(this.oggPage_)) != 0) {
                if (n3 != 1) continue;
                this.oggStreamState_.pagein(this.oggPage_);
                while (n2 < 2 && (n3 = this.oggStreamState_.packetout(this.oggPacket_)) != 0) {
                    if (n3 == -1) {
                        LOG.log(Level.FINE, "Corrupt secondary header.  Exiting.");
                        throw new IOException("Corrupt secondary header.  Exiting.");
                    }
                    this.vorbisInfo.synthesis_headerin(this.vorbisComment, this.oggPacket_);
                    ++n2;
                }
            }
            this.index = this.oggSyncState_.buffer(n);
            this.buffer = this.oggSyncState_.data;
            this.bytes = this.readFromStream(this.buffer, this.index, n);
            if (this.bytes == -1) break;
            if (this.bytes == 0 && n2 < 2) {
                LOG.log(Level.FINE, "End of file before finding all Vorbis headers!");
                throw new IOException("End of file before finding all Vorbis  headers!");
            }
            this.oggSyncState_.wrote(this.bytes);
        }
        byte[][] byArray = this.vorbisComment.user_comments;
        int n4 = 0;
        for (byte[] byArray2 : byArray) {
            if (byArray2 == null) break;
            String string = new String(byArray2, 0, byArray2.length - 1, StandardCharsets.UTF_8).trim();
            LOG.log(Level.FINE, string);
            if (string.toLowerCase(Locale.ENGLISH).startsWith("artist")) {
                map.put("author", string.substring(7));
            } else if (string.toLowerCase(Locale.ENGLISH).startsWith("title")) {
                map.put("title", string.substring(6));
            } else if (string.toLowerCase(Locale.ENGLISH).startsWith("album")) {
                map.put("album", string.substring(6));
            } else if (string.toLowerCase(Locale.ENGLISH).startsWith("date")) {
                map.put("date", string.substring(5));
            } else if (string.toLowerCase(Locale.ENGLISH).startsWith("copyright")) {
                map.put("copyright", string.substring(10));
            } else if (string.toLowerCase(Locale.ENGLISH).startsWith("comment")) {
                map.put("comment", string.substring(8));
            } else if (string.toLowerCase(Locale.ENGLISH).startsWith("genre")) {
                map.put("ogg.comment.genre", string.substring(6));
            } else if (string.toLowerCase(Locale.ENGLISH).startsWith("tracknumber")) {
                map.put("ogg.comment.track", string.substring(12));
            } else {
                map.put("ogg.comment.ext." + ++n4, string);
            }
            map.put("ogg.comment.encodedby", new String(this.vorbisComment.vendor, 0, this.vorbisComment.vendor.length - 1, Charset.forName("US-ASCII")));
        }
    }

    private int readFromStream(byte[] byArray, int n, int n2) {
        int n3;
        try {
            n3 = this.oggBitStream_.read(byArray, n, n2);
        }
        catch (Exception exception) {
            LOG.log(Level.FINE, "Cannot Read Selected Song");
            n3 = -1;
        }
        return n3;
    }
}

