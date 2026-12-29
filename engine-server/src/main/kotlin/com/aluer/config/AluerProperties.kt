package com.aluer.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Aluer 应用级配置（前缀 `aluer`）。
 *
 * <p>集中绑定启动形态与安装位置相关的应用配置，避免在启动代码中通过
 * `System.setProperty` 隐式修改 Spring 配置。</p>
 */
@ConfigurationProperties(prefix = "aluer")
class AluerProperties {
    /** 桌面相关配置。 */
    var desktop: Desktop = Desktop()

    /** Aluer 所在目录覆盖值；为空时按运行 JAR 目录 / 工作目录自动解析。 */
    var home: String = ""

    class Desktop {
        /** 是否在 desktop Profile 下启动 Compose GUI。 */
        var enabled: Boolean = false
    }
}
