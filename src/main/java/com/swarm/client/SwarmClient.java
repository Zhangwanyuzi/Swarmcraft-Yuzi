package com.swarm.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.ArrowSettings;
import net.minecraft.client.CraftAnimation;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SmeltAnimation;
import net.minecraft.client.SwarmCollectors;
import net.minecraft.client.SwarmConsoleScreen;
import net.minecraft.client.SwarmAttackers;
import net.minecraft.client.SwarmMiner;
import net.minecraft.client.VisibleSectorScan;
import org.lwjgl.glfw.GLFW;

public final class SwarmClient implements ClientModInitializer {
    public static KeyMapping keyConsole;
    public static KeyMapping keySector;

    @Override
    public void onInitializeClient() {
        Minecraft mc = Minecraft.getInstance();
        ArrowSettings.load(mc.gameDirectory.toPath());

        keyConsole = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.swarm.console", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_U, KeyMapping.Category.MISC));
        keySector = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.swarm.sector", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_Y, KeyMapping.Category.MISC));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (keyConsole.consumeClick()) {
                client.setScreen(new SwarmConsoleScreen());
            }

            while (keySector.consumeClick()) {
                VisibleSectorScan.scan(client);
            }

            ArrowSettings.syncIfNeeded(client.player);
        });

        WorldRenderEvents.AFTER_ENTITIES.register(ctx -> {
            com.mojang.blaze3d.vertex.PoseStack pose = ctx.matrices();
            net.minecraft.client.renderer.MultiBufferSource consumers = ctx.consumers();
            if (pose == null || !(consumers instanceof net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers)) {
                return;
            }

            SwarmAttackers.submit(pose, buffers);
            SwarmMiner.submit(pose, buffers);
            SwarmCollectors.submit(pose, buffers);
            CraftAnimation.submit(pose, buffers);
            SmeltAnimation.submit(pose, buffers);
        });
    }
}