import { asArray, asRecord, asText, asNumber, toDate, scoreSeverity } from "./format.js";

/**
 * 审计流数据归一化。
 *
 * WHY：/api/console/audit 将四类来源（安全审计事件、网络事件、护盾切换、活动告警）
 * 放在同一个响应中，且字段结构各不相同。总览页与审计页都需要合并、过滤与展示，
 * 因此在工具层统一归一化为相同行结构，避免两个页面各自维护一套解析逻辑。
 */
export const AUDIT_KINDS = [
  { id: "all", label: "全部" },
  { id: "event", label: "审计事件" },
  { id: "network", label: "网络事件" },
  { id: "shield", label: "护盾切换" },
  { id: "alert", label: "活动告警" }
];

/** 判断审计事件是否需要更高警示级别（仅用于视觉强调，不改变业务含义）。 */
function eventSeverity(category, action) {
  const text = `${category} ${action}`.toUpperCase();
  if (/ALERT|BAN|KICK|BLOCK|TAMPER|BREACH|CRITICAL|FAILED|ERROR/.test(text)) return "warning";
  if (/ENGAGE|LOCKDOWN|SHELTER/.test(text)) return "warning";
  return "info";
}

function normalizeTime(value) {
  const date = toDate(value);
  return date ? date.getTime() : 0;
}

/**
 * 将审计响应转换为统一行集合。
 *
 * @returns {{ events: object[], networkIncidents: object[], shieldTransitions: object[], activeAlerts: object[], all: object[] }}
 */
export function normalizeAuditFeed(feed) {
  const record = asRecord(feed);

  const events = asArray(record.events).map((item, index) => {
    const row = asRecord(item);
    const category = asText(row.category, "EVENT");
    const action = asText(row.action, "—");
    return {
      id: `event-${index}-${asText(row.timestamp, "t")}`,
      kind: "event",
      kindLabel: "审计事件",
      time: normalizeTime(row.timestamp),
      rawTime: row.timestamp,
      category,
      primary: asText(row.player, "system"),
      action,
      details: asText(row.details, ""),
      severity: eventSeverity(category, action),
      riskScore: null,
      raw: row
    };
  });

  const networkIncidents = asArray(record.networkIncidents).map((item, index) => {
    const row = asRecord(item);
    const riskScore = asNumber(row.riskScore, 0);
    return {
      id: `network-${index}-${asText(row.ip, "ip")}-${asText(row.timestamp, "t")}`,
      kind: "network",
      kindLabel: "网络事件",
      time: normalizeTime(row.timestamp),
      rawTime: row.timestamp,
      category: `网络 · ${asText(row.source, "threat-fusion")}`,
      primary: asText(row.ip, "unknown"),
      action: asText(row.type, "incident"),
      details: asText(row.details, ""),
      severity: scoreSeverity(riskScore),
      riskScore,
      raw: row
    };
  });

  const shieldTransitions = asArray(record.shieldTransitions).map((item, index) => {
    const row = asRecord(item);
    const riskScore = asNumber(row.riskScore, 0);
    return {
      id: `shield-${index}-${asText(row.mode, "mode")}-${asText(row.timestamp, "t")}`,
      kind: "shield",
      kindLabel: "护盾切换",
      time: normalizeTime(row.timestamp),
      rawTime: row.timestamp,
      category: "Mirage Shield",
      primary: asText(row.mode, "UNKNOWN"),
      action: "ENGAGE",
      details: `${asText(row.reason, "手动切换")}${row.kernelHeat !== undefined ? ` · 内核热 ${asText(row.kernelHeat)}` : ""}`,
      severity: scoreSeverity(riskScore),
      riskScore,
      raw: row
    };
  });

  const activeAlerts = asArray(record.activeAlerts).map((item, index) => {
    // 兼容 Jackson 直接序列化对象以及极少数情况下返回字符串摘要。
    const row = typeof item === "string" ? { type: "ALERT", details: item } : asRecord(item);
    const resolved = row.resolved === true;
    return {
      id: `alert-${index}-${asText(row.type, "alert")}-${asText(row.timestamp, "t")}`,
      kind: "alert",
      kindLabel: "活动告警",
      time: normalizeTime(row.timestamp),
      rawTime: row.timestamp,
      category: asText(row.type, "ALERT"),
      primary: asText(row.player, "system"),
      action: resolved ? "RESOLVED" : "ACTIVE",
      details: asText(row.details, ""),
      severity: resolved ? "success" : "critical",
      riskScore: resolved ? null : 100,
      raw: row
    };
  });

  const all = [...events, ...networkIncidents, ...shieldTransitions, ...activeAlerts]
    // 时间有效的按倒序排列，缺少时间的保留原有相对顺序并放到末尾。
    .map((item, index) => ({ item, index }))
    .sort((a, b) => (b.item.time - a.item.time) || (a.index - b.index))
    .map((entry) => entry.item);

  return { events, networkIncidents, shieldTransitions, activeAlerts, all };
}

/** 按分类与关键字过滤归一化后的审计行；关键字同时匹配分类、主体、动作与详情。 */
export function filterAuditItems(items, { kind = "all", keyword = "" } = {}) {
  const query = String(keyword || "").trim().toLowerCase();
  return items.filter((item) => {
    if (kind !== "all" && item.kind !== kind) return false;
    if (!query) return true;
    const haystack = `${item.kindLabel} ${item.category} ${item.primary} ${item.action} ${item.details} ${item.riskScore ?? ""}`.toLowerCase();
    return haystack.includes(query);
  });
}

/** 根据分类 id 获取中文标签。 */
export function auditKindLabel(kind) {
  return AUDIT_KINDS.find((entry) => entry.id === kind)?.label || kind;
}
