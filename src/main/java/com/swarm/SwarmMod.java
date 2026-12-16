package com.swarm;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;

public final class SwarmMod implements ModInitializer {
    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                net.minecraft.server.commands.ArrowCommand.registerAll(dispatcher, registryAccess));
        ServerTickEvents.END_SERVER_TICK.register(server ->
                net.minecraft.server.commands.ArrowCommand.tick(server));
    }
}