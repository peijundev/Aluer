package com.aluer.config

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.ClassPathResource
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * application.yml 结构回归测试：防止 super-evolution 安全开关再次因缩进错位落到 self-healing 下而静默失效。
 */
class ApplicationYamlBindingTest {

    @Suppress("UNCHECKED_CAST")
    private fun loadYaml(): Map<String, Any?> {
        val raw = ClassPathResource("application.yml").inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return Yaml(SafeConstructor(LoaderOptions())).load<Any?>(raw) as Map<String, Any?>
    }

    @Test
    fun `super-evolution is a sibling of self-healing under serverguard security`() {
        val root = loadYaml()
        val serverguard = root["serverguard"] as Map<*, *>
        val security = serverguard["security"] as Map<*, *>

        assertTrue(security.containsKey("super-evolution"), "serverguard.security.super-evolution 必须存在")
        val selfHealing = security["self-healing"] as Map<*, *>
        assertFalse(
            selfHealing.containsKey("super-evolution"),
            "super-evolution 不得再缩进到 self-healing 下"
        )
        val superEvolution = security["super-evolution"] as Map<*, *>
        assertTrue(superEvolution.size >= 100, "super-evolution 应包含全部安全开关，实际 ${superEvolution.size} 项")
        assertTrue(superEvolution.containsKey("jwt-auth"))
    }

    @Test
    fun `super-evolution switches bind onto SuperEvolutionConfig`() {
        val env = StandardEnvironment()
        YamlPropertySourceLoader().load("application", ClassPathResource("application.yml"))
            .forEach { env.propertySources.addLast(it) }
        // 覆盖一项以证明绑定确实读取 yml 中的路径（全部默认值都是 true，无法区分默认与绑定）
        env.propertySources.addFirst(
            MapPropertySource("test-override", mapOf("serverguard.security.super-evolution.jwt-auth" to "false"))
        )

        val config = Binder.get(env).bind("serverguard", ServerGuardConfig::class.java).get()

        assertFalse(config.security.superEvolution.isJwtAuth, "yml 中 super-evolution.jwt-auth 应可绑定为 false")
        assertTrue(config.security.superEvolution.isBruteForce)
    }
}
