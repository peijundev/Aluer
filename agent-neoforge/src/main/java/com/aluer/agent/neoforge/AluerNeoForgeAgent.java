package com.aluer.agent.neoforge;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod(AluerNeoForgeAgent.MOD_ID)
public final class AluerNeoForgeAgent {
    public static final String MOD_ID = "aluer_serverutility_agent";

    public AluerNeoForgeAgent(IEventBus modBus) {
        NeoForgeAgentRuntime.getInstance().register();
    }
}
