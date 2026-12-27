import Icon from "./Icon.jsx";

/**
 * Material 3 按钮组件。
 *
 * WHY：统一 filled / tonal / outlined / text / danger 五种变体与禁用/加载态，
 * 避免各页面重复拼装类名导致视觉不一致。加载中按钮自动禁用，防止重复提交写操作。
 */
export function Button({
  children,
  variant = "filled",
  size = "md",
  icon,
  iconAfter,
  loading = false,
  disabled = false,
  type = "button",
  onClick,
  className = "",
  title,
  fullWidth = false,
  ...rest
}) {
  const classes = [
    "btn",
    `btn--${variant}`,
    size === "sm" ? "btn--sm" : "",
    fullWidth ? "btn--full" : "",
    loading ? "is-loading" : "",
    className
  ]
    .filter(Boolean)
    .join(" ");

  return (
    <button
      type={type}
      className={classes}
      disabled={disabled || loading}
      onClick={onClick}
      title={title}
      {...rest}
    >
      {loading ? (
        <span className="btn__spinner" aria-hidden="true" />
      ) : icon ? (
        <Icon name={icon} size={18} />
      ) : null}
      {children !== undefined && children !== null ? <span className="btn__label">{children}</span> : null}
      {!loading && iconAfter ? <Icon name={iconAfter} size={18} /> : null}
    </button>
  );
}

/** 图标按钮（TopAppBar、Dialog 关闭等场景）；ariaLabel 必填以保证无障碍名称。 */
export function IconButton({
  icon,
  ariaLabel,
  title,
  onClick,
  variant = "standard",
  size = 20,
  disabled = false,
  className = "",
  type = "button",
  ...rest
}) {
  return (
    <button
      type={type}
      className={`icon-btn icon-btn--${variant} ${className}`.trim()}
      aria-label={ariaLabel}
      title={title || ariaLabel}
      onClick={onClick}
      disabled={disabled}
      {...rest}
    >
      <Icon name={icon} size={size} />
    </button>
  );
}

export default Button;
