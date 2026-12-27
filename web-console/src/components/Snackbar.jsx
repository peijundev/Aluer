import { useEffect } from "react";
import Icon from "./Icon.jsx";
import { IconButton } from "./Button.jsx";

/**
 * 全局 Snackbar。
 *
 * WHY：操作结果与错误统一在屏幕底部以反色 Snackbar 呈现，避免页面内零散提示。
 * 每条消息按 id 重新计时；错误级别适当延长展示时间，方便阅读具体原因。
 */
const LEVEL_META = {
  info: { icon: "info", timeout: 4500 },
  success: { icon: "check_circle", timeout: 4000 },
  warning: { icon: "warning", timeout: 6000 },
  error: { icon: "error", timeout: 7000 }
};

export function Snackbar({ snackbar, onClose }) {
  useEffect(() => {
    if (!snackbar) return undefined;
    const meta = LEVEL_META[snackbar.severity] || LEVEL_META.info;
    const timer = window.setTimeout(() => onClose?.(), meta.timeout);
    return () => window.clearTimeout(timer);
  }, [snackbar, onClose]);

  if (!snackbar) return null;
  const meta = LEVEL_META[snackbar.severity] || LEVEL_META.info;
  return (
    <div
      className={`snackbar snackbar--${snackbar.severity || "info"}`}
      role="status"
      aria-live="polite"
      key={snackbar.id}
    >
      <Icon name={meta.icon} size={20} className="snackbar__icon" />
      <div className="snackbar__content">
        <span className="snackbar__message">{snackbar.message}</span>
        {snackbar.detail ? <span className="snackbar__detail">{snackbar.detail}</span> : null}
      </div>
      <IconButton
        icon="close"
        ariaLabel="关闭提示"
        size={18}
        className="snackbar__close"
        onClick={onClose}
      />
    </div>
  );
}

export default Snackbar;
