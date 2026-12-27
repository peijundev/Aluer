import { useEffect, useRef } from "react";
import { createPortal } from "react-dom";
import { IconButton } from "./Button.jsx";
import Icon from "./Icon.jsx";

/**
 * Material 3 Dialog。
 *
 * WHY：二次确认（SHELTER 模式、删除 Hook、隔离/释放 IP）与表单编辑需要模态交互。
 * 使用 Portal 渲染到 body 顶层，避免被页面的 overflow/层叠上下文裁剪；
 * 打开期间锁定页面滚动，并支持 ESC 关闭与点击遮罩关闭。
 */
export function Dialog({
  open,
  title,
  subtitle,
  icon,
  tone = "default",
  size = "md",
  onClose,
  children,
  actions,
  closeOnScrim = true
}) {
  const panelRef = useRef(null);

  useEffect(() => {
    if (!open) return undefined;
    const handleKeyDown = (event) => {
      if (event.key === "Escape") onClose?.();
    };
    document.addEventListener("keydown", handleKeyDown);
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    // 打开后聚焦对话框容器，便于键盘用户立即进入交互与 ESC 关闭。
    const timer = window.setTimeout(() => panelRef.current?.focus(), 0);
    return () => {
      document.removeEventListener("keydown", handleKeyDown);
      document.body.style.overflow = previousOverflow;
      window.clearTimeout(timer);
    };
  }, [open, onClose]);

  if (!open) return null;

  return createPortal(
    <div
      className="dialog-scrim"
      onMouseDown={(event) => {
        if (closeOnScrim && event.target === event.currentTarget) onClose?.();
      }}
    >
      <div
        className={`dialog dialog--${size} dialog--${tone}`}
        role="dialog"
        aria-modal="true"
        aria-label={typeof title === "string" ? title : undefined}
        tabIndex={-1}
        ref={panelRef}
      >
        <header className="dialog__header">
          <div className="dialog__title-wrap">
            {icon ? (
              <span className={`dialog__icon dialog__icon--${tone}`} aria-hidden="true">
                <Icon name={icon} size={22} />
              </span>
            ) : null}
            <div>
              <h2 className="dialog__title">{title}</h2>
              {subtitle ? <p className="dialog__subtitle">{subtitle}</p> : null}
            </div>
          </div>
          {onClose ? <IconButton icon="close" ariaLabel="关闭对话框" onClick={onClose} /> : null}
        </header>
        <div className="dialog__body">{children}</div>
        {actions ? <footer className="dialog__actions">{actions}</footer> : null}
      </div>
    </div>,
    document.body
  );
}

export default Dialog;
