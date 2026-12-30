package com.terminalbane.client;

import com.terminalbane.client.cosmic.BaneCosmicShaders;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** P2：资源包 reload 后清理我方 shader/RenderType 绑定，避免星空只在首载有效。 */
@Mod.EventBusSubscriber(modid = com.terminalbane.TerminalBaneMod.MODID,
        bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ClientReloadEvents {
    private ClientReloadEvents() {}

    @SubscribeEvent
    public static void onRegister(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((net.minecraft.server.packs.resources.ResourceManagerReloadListener) manager -> {
            try {
                BaneCosmicShaders.resetForReload();
                com.terminalbane.client.ui.WanyueSkin.applyPalette();
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("ClientReloadEvents.reload", t);
            }
        });
    }
}
