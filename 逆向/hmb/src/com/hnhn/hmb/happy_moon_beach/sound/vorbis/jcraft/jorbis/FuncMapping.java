/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis;

import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jogg.Buffer;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.Block;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.DspState;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.Info;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.InfoMode;
import com.hnhn.hmb.happy_moon_beach.sound.vorbis.jcraft.jorbis.Mapping0;

abstract class FuncMapping {
    public static FuncMapping[] mapping_P = new FuncMapping[]{new Mapping0()};

    FuncMapping() {
    }

    abstract void pack(Info var1, Object var2, Buffer var3);

    abstract Object unpack(Info var1, Buffer var2);

    abstract Object look(DspState var1, InfoMode var2, Object var3);

    abstract void free_info(Object var1);

    abstract void free_look(Object var1);

    abstract int inverse(Block var1, Object var2);
}

