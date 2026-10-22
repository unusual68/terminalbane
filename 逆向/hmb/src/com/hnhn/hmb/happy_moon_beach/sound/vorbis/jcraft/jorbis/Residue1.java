/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis;

import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.Block;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.Residue0;

final class Residue1
extends Residue0 {
    Residue1() {
    }

    @Override
    int inverse(Block block, Object object, float[][] fArray, int[] nArray, int n) {
        int n2 = 0;
        for (int i = 0; i < n; ++i) {
            if (nArray[i] == 0) continue;
            fArray[n2++] = fArray[i];
        }
        if (n2 != 0) {
            return Residue1._01inverse(block, object, fArray, n2, 1);
        }
        return 0;
    }
}

