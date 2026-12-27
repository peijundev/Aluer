import Icon from "./Icon.jsx";

/**
 * 语义状态标记（SeverityBadge）。
 *
 * WHY：Material 3 要求状态不能只依赖颜色区分（无障碍要求），因此统一采用
 * 「图标 + 文字 + 语义色底色」三要素。语义色来自 tokens.css 的 info/success/warning/
 * critical/unknown，深浅主题自动切换。
 */
const LEVEL_ICONS = {
  info: "info",
  success: "check_circle",
  warning: "warning",
  critical: "error",
  unknown: "info"
};

const LEVEL_LABELS = {
  info: "信息",
  success: "正常",
  warning: "警告",
  critical: "严重",
  unknown: "未知"
};

export function SeverityBadge({ level = "unknown", children, icon, className = "", tone, title }) {
  const safeLevel = LEVEL_ICONS[level] ? level : "unknown";
  return (
    <span
      className={`badge badge--${safeLevel} ${className}`.trim()}
      title={title || (typeof children === "string" ? children : LEVEL_LABELS[safeLevel])}
    >
      <Icon name={icon || LEVEL_ICONS[safeLevel]} size={15} />
      <span className="badge__label">{children ?? LEVEL_LABELS[safeLevel]}</span>
    </span>
  );
}

export default SeverityBadge;
