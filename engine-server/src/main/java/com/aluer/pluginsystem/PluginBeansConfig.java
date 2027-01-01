package com.aluer.pluginsystem;

import com.aluer.config.ServerGuardConfig;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

/**
 * 插件系统 Spring Bean 装配。
 *
 * <p>将 {@link PluginManager} 注册为容器 Bean，并注入插件目录与按类型解析容器 Bean 的能力；
 * 无 Spring 容器的单元测试仍可直接构造 {@code PluginManager}。</p>
 */
@Configuration
public class PluginBeansConfig {

    @Bean
    public PluginManager pluginManager(ServerGuardConfig config, ApplicationContext applicationContext) {
        String dir = config != null && config.getPlugin() != null
            ? config.getPlugin().getDirectory()
            : null;
        Path pluginsDirectory = dir == null || dir.isBlank()
            ? Path.of("serverguard", "plugins")
            : Path.of(dir);
        PluginManager manager = new PluginManager(pluginsDirectory);
        // 通过依赖注入把容器 Bean 查找能力交给 PluginManager，避免静态 ServiceRegistry 全局状态
        manager.setServiceLookup(applicationContext::getBean);
        return manager;
    }
}
