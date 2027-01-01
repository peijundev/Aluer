package com.aluer.desktop.ui.setup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SetupWizardPathTest {
    @Test
    fun `远程模式缺少默认目录时留空交给远程引擎而不使用客户端路径`() {
        assertEquals(
            "",
            wizardDefaultServerDir(defaultsServerDir = null, remoteTarget = true) { "/client/server/default" },
        )
        assertEquals(
            "",
            wizardDefaultServerDir(defaultsServerDir = "  ", remoteTarget = true) { "/client/server/default" },
        )
    }

    @Test
    fun `远程模式优先使用远程状态返回的目录`() {
        assertEquals(
            "/remote/server/default",
            wizardDefaultServerDir(defaultsServerDir = "/remote/server/default", remoteTarget = true) { "/client" },
        )
    }

    @Test
    fun `本地模式保持现有本地兜底目录`() {
        assertEquals(
            "/client/server/default",
            wizardDefaultServerDir(defaultsServerDir = null, remoteTarget = false) { "/client/server/default" },
        )
    }
}
