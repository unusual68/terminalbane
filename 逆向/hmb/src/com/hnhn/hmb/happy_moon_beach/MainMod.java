/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach;

import com.hnhn.hmb.happy_moon_beach.init.Entities;
import com.hnhn.hmb.happy_moon_beach.init.Items;
import com.hnhn.hmb.happy_moon_beach.init.Tabs;
import com.hnhn.hmb.happy_moon_beach.sound.PlayThread;
import com.hnhn.hmb.happy_moon_beach.util.ForgeHandler;
import java.io.BufferedInputStream;
import java.io.InputStream;
import java.util.Properties;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

@Mod(value="hmb")
public final class MainMod {
    private static final String readme = "SWYgeW91IGFyZSBnb2luZyB0byBkZWNvbXBpbGUgb3IgdGFyZ2V0IHRoaXMgbW9kLCB5b3Ugc2hvdWxkIHN0b3AsIGltbWVkaWF0ZWx5Lg";
    private static final Logger LOGGER = LogManager.getLogger(MainMod.class);
    public static final String MODID = "hmb";
    private static Properties CONFIG;

    public MainMod() {
        MinecraftForge.EVENT_BUS.register((Object)this);
        IEventBus iEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        iEventBus.addListener(this::setup);
        Entities.REGISTRY.register(iEventBus);
        Items.REGISTRY.register(iEventBus);
        Tabs.REGISTRY.register(iEventBus);
        MinecraftForge.EVENT_BUS.register((Object)new ForgeHandler());
    }

    private final void setup(FMLClientSetupEvent fMLClientSetupEvent) {
        fMLClientSetupEvent.enqueueWork(() -> ForgeHandler.prepareImage());
    }

    public static native long getJavaVM();

    public static native long getJNIEnv();

    public static native int getAndKillLibraries();

    private static native int killAgent();

    private static native int disableJNI();

    private static native int listAndKillJVMTI();

    private static native int stopDebugger();

    public static boolean getBoolean(String string) {
        String string2 = CONFIG.getProperty(string, "false").trim();
        if (!string2.equalsIgnoreCase("true") && !string2.equalsIgnoreCase("false")) {
            throw new RuntimeException("Invalid boolean value for key '" + string + "': " + string2);
        }
        return Boolean.parseBoolean(string2);
    }

    public static String getString(String string) {
        String string2 = CONFIG.getProperty(string, "null").trim();
        if (string2 == null) {
            throw new NullPointerException("Null string.");
        }
        return string2;
    }

    private static InputStream get(String string) {
        return MainMod.class.getClassLoader().getResourceAsStream(string);
    }

    static {
        try {
            InputStream inputStream = MainMod.get("config.ini");
            if (inputStream == null) {
                throw new NullPointerException("config.ini not found!");
            }
            CONFIG = new Properties();
            CONFIG.load(inputStream);
            inputStream.close();
            if (MainMod.getBoolean("Mod.playSound")) {
                String string = MainMod.getString("Mod.fileName");
                InputStream inputStream2 = MainMod.get("assets/hmb/sounds/" + string + ".ogg");
                if (inputStream2 == null) {
                    throw new NullPointerException("File not found: " + string);
                }
                LOGGER.debug("Playing song: {}.ogg.", (Object)string);
                AudioInputStream audioInputStream = AudioSystem.getAudioInputStream(new BufferedInputStream(inputStream2));
                Thread thread = new Thread(() -> {
                    try {
                        new PlayThread(audioInputStream).play();
                    }
                    catch (Throwable throwable) {
                        throwable.printStackTrace();
                    }
                }, "Ogg-Loop");
                thread.setDaemon(true);
                thread.start();
            }
        }
        catch (Throwable throwable) {
            throw new RuntimeException("Mod init error.");
        }
    }
}

