package com.aluer.agent.plugin.client

/**
 * Agent 传输层抽象。
 *
 * 把 WebSocket 的具体实现隔离在 [AgentTransport] 之后，目的是让 [AgentClient] 的连接状态机、
 * 握手、心跳、队列与重连逻辑完全脱离 `java.net.http.WebSocket`，从而可以在单元测试中注入
 * 内存假传输（FakeTransport）做确定性验证，也便于未来替换为其他传输实现。
 *
 * 实现约定：
 * - [connect] 必须异步触发，不得在调用线程阻塞等待建连；
 * - [send] 返回 true 表示消息已被传输层接受（不代表对端已收到），返回 false 表示本次发送失败，
 *   调用方负责重新入队；
 * - [close] 必须幂等，重复调用不得抛异常；
 * - 传输层监听的 [AgentTransportListener] 回调可能来自任意线程。
 */
interface AgentTransport {

    /**
     * 连接到指定 WebSocket 地址。建连成功后通过 [AgentTransportListener.onOpen] 通知，
     * 失败通过 [AgentTransportListener.onError] / [AgentTransportListener.onClose] 通知。
     */
    fun connect(url: String)

    /**
     * 发送一条完整的文本帧。
     *
     * @return true 表示已提交给传输层发送队列；false 表示当前不可发送或提交失败
     */
    fun send(text: String): Boolean

    /** 关闭连接并释放关联资源；必须幂等。 */
    fun close()

    /** 当前传输层是否处于可发送状态（连接已打开且输出未关闭）。 */
    fun isOpen(): Boolean
}

/**
 * 传输层事件监听器。
 *
 * 所有回调都可能在不同线程触发，[AgentClient] 内部会对过期的连接代际回调做丢弃处理，
 * 因此实现方无需保证回调顺序，但不应在回调中长时间阻塞（否则会拖慢 WebSocket 读线程）。
 */
interface AgentTransportListener {
    /** 连接已建立，可以开始握手。 */
    fun onOpen()

    /** 收到一条完整的文本消息（已由传输层完成分片重组）。 */
    fun onText(text: String)

    /** 连接已关闭。 */
    fun onClose(code: Int, reason: String)

    /** 传输层发生错误（通常随后还会收到 onClose，或由调用方主动断开）。 */
    fun onError(cause: Throwable)
}

/** 传输层工厂：每个连接代际都会创建一个新的传输实例，避免旧连接状态污染新连接。 */
fun interface AgentTransportFactory {
    fun create(listener: AgentTransportListener): AgentTransport
}
