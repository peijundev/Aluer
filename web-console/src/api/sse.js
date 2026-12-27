/**
 * 总览 SSE 实时流封装。
 *
 * WHY：/api/console/stream/overview 会持续推送 event: overview 的 JSON 数据。
 * 使用 EventSource 订阅可避免频繁轮询；当连接失败或浏览器不支持时，状态切换为
 * degraded，由上层 App 自动回退到定时轮询。
 *
 * 注意：原生 EventSource 无法自定义 Authorization 请求头。若引擎开启了强制鉴权，
 * SSE 会失败并自动降级为带 Bearer 头的 fetch 轮询，保证控制台仍可用。
 */
import { resolveStreamUrl } from "./client.js";

/**
 * 创建总览 SSE 订阅。
 *
 * @param {object} options
 * @param {string} [options.baseUrl] 覆盖引擎地址
 * @param {(data: object) => void} options.onOverview 收到 overview 事件时的回调
 * @param {(status: "connecting"|"live"|"degraded") => void} options.onStatus 状态变化回调
 * @returns {() => void} 关闭连接的清理函数
 */
export function createOverviewStream({ baseUrl, onOverview, onStatus }) {
  let status = "connecting";
  const emitStatus = (next) => {
    if (next === status) return;
    status = next;
    onStatus?.(next);
  };

  emitStatus("connecting");

  if (typeof window === "undefined" || typeof window.EventSource !== "function") {
    emitStatus("degraded");
    return () => {};
  }

  const url = resolveStreamUrl("/api/console/stream/overview", baseUrl);
  let source;
  try {
    source = new EventSource(url);
  } catch {
    emitStatus("degraded");
    return () => {};
  }

  source.addEventListener("overview", (event) => {
    try {
      const data = JSON.parse(event.data);
      if (data && typeof data === "object") {
        // 只有真正解析到有效数据才视为 live，避免半开连接误判。
        emitStatus("live");
        onOverview?.(data);
      }
    } catch {
      // 单条损坏事件不应中断整条流，保持当前状态等待下一条。
    }
  });

  // EventSource 出错时浏览器会自动重连；保持连接不关闭，状态降级触发轮询，
  // 一旦重连成功收到 overview 事件会自动恢复 live 并让上层暂停轮询。
  source.onerror = () => {
    emitStatus("degraded");
  };

  return () => {
    try {
      source.close();
    } catch {
      // 忽略重复关闭异常。
    }
  };
}
