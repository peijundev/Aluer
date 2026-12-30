package com.aluer.agent.fabric;

import net.fabricmc.api.ModInitializer;

/** Fabric Agent Mod 入口。 */
public final class FabricAgentMod implements ModInitializer {
    @Override
    public void onInitialize() {
        FabricAgentRuntime.getInstance().registerEvents();
    }
}
