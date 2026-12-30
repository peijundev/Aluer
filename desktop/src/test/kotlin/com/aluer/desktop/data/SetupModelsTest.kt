package com.aluer.desktop.data

import com.aluer.desktop.config.OnboardingStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SetupModelsTest {
    private val json = kotlinx.serialization.json.Json {
        ignoreUnknownKeys = true
    }

    @Test
    fun `解析 setup 状态与活动任务`() {
        val element = json.parseToJsonElement(
            """
            {
              "enabled": true,
              "phase": "DOWNLOADING",
              "platform": "FABRIC",
              "gameVersion": "1.21.1",
              "loaderVersion": "0.16.10",
              "paperVersion": "1.21.1",
              "paperBuild": 133,
              "serverDir": "/home/user/AluerServer",
              "serverRunning": false,
              "rconConnected": false,
              "rconPort": 25575,
              "agentConnected": false,
              "activeJob": {"jobId":"j1","phase":"DOWNLOADING","status":"RUNNING","progress":0.4,"downloadedBytes":100,"totalBytes":250,"speedBps":2048,"message":"下载中"},
              "defaults": {"serverDir":"/home/user/AluerServer","memoryMb":2048,"serverPort":25565,"rconPort":25575},
              "javaRuntimes": [{"path":"/usr/bin/java","version":"21"}],
              "eulaAcceptedAt": 0
            }
            """.trimIndent(),
        )
        val status = SetupModels.parseStatus(element)
        assertTrue(status.enabled)
        assertEquals("DOWNLOADING", status.phase)
        assertEquals("FABRIC", status.platform)
        assertEquals("1.21.1", status.gameVersion)
        assertEquals("0.16.10", status.loaderVersion)
        assertEquals("1.21.1", status.paperVersion)
        assertEquals(133, status.paperBuild)
        assertTrue(status.isBusy)
        assertEquals(0.4, status.activeJob!!.progress)
        assertEquals(1, status.javaRuntimes.size)
        assertEquals(25575, status.defaults.rconPort)
    }

    @Test
    fun `解析 Paper 版本目录与兼容标记`() {
        val catalog = SetupModels.parsePaperCatalog(
            json.parseToJsonElement(
                """
                {"versions":[
                  {"version":"1.21.1","latestBuild":133,"channel":"STABLE","sizeBytes":49394394,"javaMinimum":21,"supportStatus":"UNSUPPORTED","recommended":true,"compatibleWithSelectedJava":true},
                  {"version":"26.4","latestBuild":2,"channel":"STABLE","sizeBytes":55000000,"javaMinimum":25,"recommended":false,"compatibleWithSelectedJava":false}
                ]}
                """.trimIndent(),
            ),
        )
        assertEquals(2, catalog.versions.size)
        assertTrue(catalog.versions[0].recommended)
        assertFalse(catalog.versions[1].compatibleWithSelectedJava)
        assertEquals(25, catalog.versions[1].javaMinimum)
    }

    @Test
    fun `解析 EULA 文档与构建列表`() {
        val eula = SetupModels.parseEula(
            json.parseToJsonElement("""{"sourceUrl":"https://www.minecraft.net/eula","fetchedAt":123,"text":"EULA text"}"""),
        )
        assertEquals("https://www.minecraft.net/eula", eula.sourceUrl)
        assertEquals("EULA text", eula.text)
        assertEquals(123L, eula.fetchedAt)
        val builds = SetupModels.parseBuilds(
            json.parseToJsonElement("""{"builds":[{"id":133,"channel":"STABLE","name":"paper-1.21.1-133.jar","sizeBytes":10,"sha256":"abc","url":"https://x"}]}"""),
        )
        assertEquals(1, builds.size)
        assertEquals(133, builds[0].id)
    }

    @Test
    fun `OnboardingStore 完成与重置往返`(@TempDir tempDir: Path) {
        val path = tempDir.resolve("onboarding.json")
        val store = OnboardingStore(path)
        assertFalse(store.load().completed)
        store.markCompleted("selfhosted", completedAt = 999L)
        val loaded = store.load()
        assertTrue(loaded.completed)
        assertEquals("selfhosted", loaded.mode)
        assertEquals(999L, loaded.completedAt)
        store.reset()
        assertFalse(store.load().completed)
        // 权限（POSIX 可用时）
        val supportsPosix = runCatching { Files.getFileStore(path).supportsFileAttributeView("posix") }.getOrDefault(false)
        if (supportsPosix) {
            store.markCompleted("remote")
            assertEquals(
                setOf(java.nio.file.attribute.PosixFilePermission.OWNER_READ, java.nio.file.attribute.PosixFilePermission.OWNER_WRITE),
                Files.getPosixFilePermissions(path),
            )
        }
    }
}
