package com.aluer.core.platform;

/**
 * 轻量服务注册表 —— 供不依赖 Spring 的模块按类型查找引擎服务。
 *
 * <p>WHY：PluginManager 等工具类需要按需获取引擎中的 Spring Bean（例如在插件脚本中获取服务），
 * 但若直接以全限定名调用 {@code ServerGuardApplication.getContext()}，会导致模块依赖反向指向
 * 启动模块并形成 Gradle 循环依赖。通过本接口由启动模块在 Spring 上下文就绪后注入查找器，
 * 下层模块只依赖 core，不感知 Spring 与启动类的存在。</p>
 *
 * <p>未启动 Spring 上下文（例如纯单元测试）时查找器为空，{@link #getBean(Class)} 返回 null，
 * 调用方按既有行为降级处理。</p>
 */
public final class ServiceRegistry {

    /** 由启动模块实现的 Bean 查找器；以函数式接口解耦具体容器类型。 */
    @FunctionalInterface
    public interface Lookup {
        <T> T getBean(Class<T> type);
    }

    private static volatile Lookup lookup;

    private ServiceRegistry() {
        // 工具类禁止实例化
    }

    /** 由应用启动入口在 Spring 上下文创建后注册查找器；传入 null 可清除注册。 */
    public static void setLookup(Lookup newLookup) {
        lookup = newLookup;
    }

    /**
     * 按类型查找服务 Bean。
     *
     * @return 对应 Bean；未注册查找器或容器中不存在该 Bean 时返回 null
     */
    public static <T> T getBean(Class<T> type) {
        Lookup current = lookup;
        return current == null ? null : current.getBean(type);
    }
}
