/**
 * 通用数据归一化与展示格式化工具。
 *
 * WHY：引擎接口混合了 Java Map、Kotlin data class 与枚举序列化结果，字段可能缺失、
 * 为 null 或为数组形式的时间戳。页面层统一通过本文件做防御式取值，避免单个字段异常
 * 导致整个控制台白屏。
 */

/** 把任意值收敛为普通对象，数组与 null 返回空对象。 */
export function asRecord(value) {
  return value !== null && typeof value === "object" && !Array.isArray(value) ? value : {};
}

/** 把任意值收敛为数组。 */
export function asArray(value) {
  return Array.isArray(value) ? value : [];
}

/** 安全转换为展示文本。 */
export function asText(value, fallback = "") {
  if (value === null || value === undefined || value === "") return fallback;
  if (typeof value === "string") return value;
  if (typeof value === "number" || typeof value === "boolean") return String(value);
  try {
    return JSON.stringify(value);
  } catch {
    return fallback;
  }
}

/** 安全转换为有限数字。 */
export function asNumber(value, fallback = 0) {
  if (value === null || value === undefined || value === "") return fallback;
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : fallback;
}

/** 固定小数位展示；非法值回退为 "—"。 */
export function formatNumber(value, digits = 0) {
  if (value === null || value === undefined || value === "") return "—";
  const parsed = Number(value);
  if (!Number.isFinite(parsed)) return "—";
  return parsed.toFixed(digits);
}

/** 百分比展示，统一保留一位小数。 */
export function formatPercent(value, digits = 1) {
  if (value === null || value === undefined || value === "") return "—";
  const parsed = Number(value);
  if (!Number.isFinite(parsed)) return "—";
  return `${parsed.toFixed(digits)}%`;
}

/** 字节/耗时等长度缩短，供长 ID 与摘要展示。 */
export function truncate(text, max = 48) {
  const value = asText(text);
  if (value.length <= max) return value;
  return `${value.slice(0, Math.max(0, max - 1))}…`;
}

/**
 * 将多种时间表示解析为 Date。
 *
 * WHY：后端 LocalDateTime 经 Jackson 可能输出 ISO 字符串，也可能输出 [year,month,day,...]
 * 数组；事件时间戳则可能是 epoch 毫秒或秒。统一在这里兼容，避免列表出现 NaN:NaN。
 */
export function toDate(value) {
  if (value === null || value === undefined || value === "") return null;
  if (value instanceof Date) return Number.isNaN(value.getTime()) ? null : value;
  if (Array.isArray(value)) {
    const [year, month = 1, day = 1, hour = 0, minute = 0, second = 0] = value;
    const date = new Date(year, month - 1, day, hour, minute, second);
    return Number.isNaN(date.getTime()) ? null : date;
  }
  if (typeof value === "number") {
    // 小于 1e12 的数字按 Unix 秒处理（常见于外部告警时间），否则按毫秒处理。
    const date = new Date(value < 1e12 ? value * 1000 : value);
    return Number.isNaN(date.getTime()) ? null : date;
  }
  if (typeof value === "object") return toDate(asText(value));
  const text = String(value).trim();
  if (!text) return null;
  if (/^\d+$/.test(text)) return toDate(Number(text));
  // 兼容 "2026-12-27 19:00:00" 这类非标准 ISO 空格分隔格式。
  const normalized = text.includes("T") ? text : text.replace(" ", "T");
  let date = new Date(normalized);
  if (Number.isNaN(date.getTime())) date = new Date(text);
  return Number.isNaN(date.getTime()) ? null : date;
}

const pad2 = (n) => String(n).padStart(2, "0");

/** 本地时间 YYYY-MM-DD HH:mm:ss。 */
export function formatDateTime(value) {
  const date = toDate(value);
  if (!date) return "—";
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${pad2(date.getHours())}:${pad2(date.getMinutes())}:${pad2(date.getSeconds())}`;
}

/** 本地时间 HH:mm:ss，用于图表坐标轴与紧凑列表。 */
export function formatTime(value) {
  const date = toDate(value);
  if (!date) return "—";
  return `${pad2(date.getHours())}:${pad2(date.getMinutes())}:${pad2(date.getSeconds())}`;
}

/** 相对时间（用于最近心跳、事件时间）。 */
export function timeAgo(value) {
  const date = toDate(value);
  if (!date) return "—";
  const diff = Date.now() - date.getTime();
  if (diff < 0) return "刚刚";
  const seconds = Math.floor(diff / 1000);
  if (seconds < 10) return "刚刚";
  if (seconds < 60) return `${seconds} 秒前`;
  const minutes = Math.floor(seconds / 60);
  if (minutes < 60) return `${minutes} 分钟前`;
  const hours = Math.floor(minutes / 60);
  if (hours < 24) return `${hours} 小时前`;
  const days = Math.floor(hours / 24);
  if (days < 30) return `${days} 天前`;
  return formatDateTime(date);
}

/** 毫秒耗时展示：<1000 显示 ms，否则显示秒。 */
export function formatDurationMs(value) {
  const ms = Number(value);
  if (!Number.isFinite(ms)) return "—";
  if (ms < 1000) return `${Math.round(ms)} ms`;
  return `${(ms / 1000).toFixed(2)} s`;
}

/** 将秒数格式化为 1d 2h 3m 4s 形式的运行时长。 */
export function formatUptime(seconds) {
  const total = Math.max(0, Math.floor(asNumber(seconds)));
  const days = Math.floor(total / 86400);
  const hours = Math.floor((total % 86400) / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const secs = total % 60;
  const parts = [];
  if (days) parts.push(`${days}d`);
  if (hours) parts.push(`${hours}h`);
  if (minutes) parts.push(`${minutes}m`);
  parts.push(`${secs}s`);
  return parts.join(" ");
}

/** 按风险分映射语义级别（0-100）。 */
export function scoreSeverity(score) {
  const value = asNumber(score);
  if (value >= 85) return "critical";
  if (value >= 60) return "warning";
  if (value >= 30) return "info";
  return "success";
}

/** 健康组件状态映射到语义级别与中文标签。 */
export function healthStatusTone(status) {
  const text = asText(status).toUpperCase();
  if (text === "UP" || text === "HEALTHY" || text === "OK" || text === "ENABLED") {
    return { level: "success", label: text };
  }
  if (text === "DEGRADED" || text === "WARN" || text === "WARNING") {
    return { level: "warning", label: text };
  }
  if (text === "DOWN" || text === "ERROR" || text === "FAILED" || text === "UNHEALTHY") {
    return { level: "critical", label: text };
  }
  if (text === "DISABLED" || text === "UNKNOWN" || !text) {
    return { level: "unknown", label: text || "UNKNOWN" };
  }
  return { level: "info", label: text };
}

/** 生成稳定且可读的列表 key；避免在渲染中使用 Math.random。 */
export function itemKey(item, index, prefix = "item") {
  const record = asRecord(item);
  const id = record.id ?? record.ip ?? record.agentId ?? record.hookId ?? record.sessionId;
  return id !== undefined && id !== null && `${id}` !== "" ? `${prefix}-${id}-${index}` : `${prefix}-${index}`;
}

/** 把时间戳转为本地文件名片段（导出/复制场景）。 */
export function compactTimestamp(date = new Date()) {
  return `${date.getFullYear()}${pad2(date.getMonth() + 1)}${pad2(date.getDate())}-${pad2(date.getHours())}${pad2(date.getMinutes())}${pad2(date.getSeconds())}`;
}
