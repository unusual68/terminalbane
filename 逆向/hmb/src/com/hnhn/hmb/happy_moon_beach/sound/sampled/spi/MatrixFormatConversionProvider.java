/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.sound.sampled.spi;

import com.hnhn.hmb.happy_moon_beach.sound.sampled.AudioFormats;
import com.hnhn.hmb.happy_moon_beach.sound.sampled.spi.SimpleFormatConversionProvider;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sound.sampled.AudioFormat;

public abstract class MatrixFormatConversionProvider
extends SimpleFormatConversionProvider {
    private final Map<AudioFormat, List<AudioFormat.Encoding>> m_targetEncodingsFromSourceFormat = new HashMap<AudioFormat, List<AudioFormat.Encoding>>();
    private final Map<AudioFormat, Map<AudioFormat.Encoding, Collection<AudioFormat>>> m_targetFormatsFromSourceFormat = new HashMap<AudioFormat, Map<AudioFormat.Encoding, Collection<AudioFormat>>>();

    protected MatrixFormatConversionProvider(List<AudioFormat> list, List<AudioFormat> list2, boolean[][] blArray) {
        super(list, list2);
        for (int i = 0; i < list.size(); ++i) {
            AudioFormat audioFormat = list.get(i);
            ArrayList<AudioFormat.Encoding> arrayList = new ArrayList<AudioFormat.Encoding>();
            this.m_targetEncodingsFromSourceFormat.put(audioFormat, arrayList);
            HashMap<AudioFormat.Encoding, ArrayList<AudioFormat>> hashMap = new HashMap<AudioFormat.Encoding, ArrayList<AudioFormat>>();
            this.m_targetFormatsFromSourceFormat.put(audioFormat, hashMap);
            for (int j = 0; j < list2.size(); ++j) {
                AudioFormat audioFormat2 = list2.get(j);
                if (!blArray[i][j]) continue;
                AudioFormat.Encoding encoding = audioFormat2.getEncoding();
                arrayList.add(encoding);
                ArrayList<AudioFormat> arrayList2 = (ArrayList<AudioFormat>)hashMap.get(encoding);
                if (arrayList2 == null) {
                    arrayList2 = new ArrayList<AudioFormat>();
                    hashMap.put(encoding, arrayList2);
                }
                arrayList2.add(audioFormat2);
            }
        }
    }

    @Override
    public AudioFormat.Encoding[] getTargetEncodings(AudioFormat audioFormat) {
        for (Map.Entry<AudioFormat, List<AudioFormat.Encoding>> entry : this.m_targetEncodingsFromSourceFormat.entrySet()) {
            AudioFormat audioFormat2 = entry.getKey();
            if (!AudioFormats.matches(audioFormat2, audioFormat)) continue;
            List<AudioFormat.Encoding> list = entry.getValue();
            return list.toArray(EMPTY_ENCODING_ARRAY);
        }
        return EMPTY_ENCODING_ARRAY;
    }

    @Override
    public AudioFormat[] getTargetFormats(AudioFormat.Encoding encoding, AudioFormat audioFormat) {
        for (Map.Entry<AudioFormat, Map<AudioFormat.Encoding, Collection<AudioFormat>>> entry : this.m_targetFormatsFromSourceFormat.entrySet()) {
            AudioFormat audioFormat2 = entry.getKey();
            if (!AudioFormats.matches(audioFormat2, audioFormat)) continue;
            Map<AudioFormat.Encoding, Collection<AudioFormat>> map = entry.getValue();
            Collection<AudioFormat> collection = map.get(encoding);
            if (collection != null) {
                return collection.toArray(EMPTY_FORMAT_ARRAY);
            }
            return EMPTY_FORMAT_ARRAY;
        }
        return EMPTY_FORMAT_ARRAY;
    }
}

