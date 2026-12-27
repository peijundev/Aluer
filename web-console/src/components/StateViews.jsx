import Icon from "./Icon.jsx";
import { Button } from "./Button.jsx";

/**
 * 加载 / 空 / 错误三种页面状态视图。
 *
 * WHY：规范要求每个数据页面加载态、空态、错误态完整；统一组件可避免遗漏，
 * 并保证错误态始终提供可操作的「重试」入口而不是仅展示一句失败文本。
 */
export function LoadingState({ label = "正在加载…", compact = false }) {
  return (
    <div className={`state-view state-view--loading ${compact ? "state-view--compact" : ""}`.trim()} role="status">
      <span className="state-spinner" aria-hidden="true" />
      <span>{label}</span>
    </div>
  );
}

export function ErrorState({ title = "加载失败", message, onRetry, retryLabel = "重试", compact = false }) {
  return (
    <div className={`state-view state-view--error ${compact ? "state-view--compact" : ""}`.trim()} role="alert">
      <span className="state-view__icon state-view__icon--critical" aria-hidden="true">
        <Icon name="error" size={26} />
      </span>
      <div className="state-view__content">
        <strong>{title}</strong>
        {message ? <p>{message}</p> : null}
      </div>
      {onRetry ? (
        <Button variant="outlined" size="sm" icon="refresh" onClick={onRetry}>
          {retryLabel}
        </Button>
      ) : null}
    </div>
  );
}

export function EmptyState({ icon = "inbox", title = "暂无数据", description, action, compact = false }) {
  return (
    <div className={`state-view state-view--empty ${compact ? "state-view--compact" : ""}`.trim()}>
      <span className="state-view__icon" aria-hidden="true">
        <Icon name={icon} size={28} />
      </span>
      <div className="state-view__content">
        <strong>{title}</strong>
        {description ? <p>{description}</p> : null}
      </div>
      {action ? <div className="state-view__action">{action}</div> : null}
    </div>
  );
}
