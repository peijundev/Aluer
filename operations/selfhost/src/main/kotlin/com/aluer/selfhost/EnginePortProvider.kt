package com.aluer.selfhost

/** 提供当前引擎 Web/WebSocket 实际监听端口（引擎侧由 Spring WebServerApplicationContext 解析）。 */
fun interface EnginePortProvider {
    fun port(): Int
}
