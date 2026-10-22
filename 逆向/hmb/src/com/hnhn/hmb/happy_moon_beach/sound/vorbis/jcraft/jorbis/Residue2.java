/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis;

import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.Block;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.Residue0;

final class Residue2
extends Residue0 {
    Residue2() {
    }

    @Override
    int inverse(Block block, Object object, float[][] fArray, int[] nArray, int n) {
        int n2 = 0;
        for (n2 = 0; n2 < n && nArray[n2] == 0; ++n2) {
        }
        if (n2 == n) {
            return 0;
        }
        return Residue2._2inverse(block, object, fArray, n);
    }
}

