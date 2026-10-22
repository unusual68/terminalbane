/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.sound.sampled.spi;

import com.hnhn.hmb.happy_moon_beach.sound.sampled.AudioFormats;
import com.hnhn.hmb.happy_moon_beach.sound.sampled.spi.TFormatConversionProvider;
import java.util.ArrayList;
import java.util.Collection;
import javax.sound.sampled.AudioFormat;

public abstract class SimpleFormatConversionProvider
extends TFormatConversionProvider {
    private final Collection<AudioFormat.Encoding> m_sourceEncodings = new ArrayList<AudioFormat.Encoding>();
    private final Collection<AudioFormat.Encoding> m_targetEncodings = new ArrayList<AudioFormat.Encoding>();
    private final Collection<AudioFormat> m_sourceFormats;
    private final Collection<AudioFormat> m_targetFormats;

    private static void collectEncodings(Collection<AudioFormat> collection, Collection<AudioFormat.Encoding> collection2) {
        for (AudioFormat audioFormat : collection) {
            collection2.add(audioFormat.getEncoding());
        }
    }

    protected SimpleFormatConversionProvider(Collection<AudioFormat> collection, Collection<AudioFormat> collection2) {
        if (collection == null) {
            collection = new ArrayList<AudioFormat>();
        }
        if (collection2 == null) {
            collection2 = new ArrayList<AudioFormat>();
        }
        this.m_sourceFormats = collection;
        this.m_targetFormats = collection2;
        SimpleFormatConversionProvider.collectEncodings(this.m_sourceFormats, this.m_sourceEncodings);
        SimpleFormatConversionProvider.collectEncodings(this.m_targetFormats, this.m_targetEncodings);
    }

    @Override
    public AudioFormat.Encoding[] getSourceEncodings() {
        return this.m_sourceEncodings.toArray(EMPTY_ENCODING_ARRAY);
    }

    @Override
    public AudioFormat.Encoding[] getTargetEncodings() {
        return this.m_targetEncodings.toArray(EMPTY_ENCODING_ARRAY);
    }

    @Override
    public boolean isSourceEncodingSupported(AudioFormat.Encoding encoding) {
        return this.m_sourceEncodings.contains(encoding);
    }

    @Override
    public boolean isTargetEncodingSupported(AudioFormat.Encoding encoding) {
        return this.m_targetEncodings.contains(encoding);
    }

    @Override
    public AudioFormat.Encoding[] getTargetEncodings(AudioFormat audioFormat) {
        if (this.isAllowedSourceFormat(audioFormat)) {
            return this.getTargetEncodings();
        }
        return EMPTY_ENCODING_ARRAY;
    }

    @Override
    public AudioFormat[] getTargetFormats(AudioFormat.Encoding encoding, AudioFormat audioFormat) {
        if (this.isConversionSupported(encoding, audioFormat)) {
            return this.m_targetFormats.toArray(EMPTY_FORMAT_ARRAY);
        }
        return EMPTY_FORMAT_ARRAY;
    }

    protected boolean isAllowedSourceFormat(AudioFormat audioFormat) {
        for (AudioFormat audioFormat2 : this.m_sourceFormats) {
            if (!AudioFormats.matches(audioFormat2, audioFormat)) continue;
            return true;
        }
        return false;
    }
}

