package com.aluer.agent.forge;

import net.minecraftforge.fml.common.Mod;

@Mod(AluerForgeAgent.MOD_ID)
public final class AluerForgeAgent {
    public static final String MOD_ID = "aluer_serverutility_agent";

    public AluerForgeAgent() {
        ForgeAgentRuntime.getInstance().register();
    }
}
