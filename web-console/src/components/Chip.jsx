import Icon from "./Icon.jsx";

/**
 * Material 3 Chip（过滤/状态/标签三种形态在视觉上统一为胶囊形 tonal 容器）。
 * mono 用于 IP、命令、ID 等需要等宽字体的短标识。
 */
export function Chip({ children, tone = "neutral", icon, mono = false, className = "", title, onClick, selected }) {
  const interactive = typeof onClick === "function";
  const classes = [
    "chip",
    `chip--${tone}`,
    mono ? "mono" : "",
    interactive ? "chip--interactive" : "",
    selected ? "is-selected" : "",
    className
  ]
    .filter(Boolean)
    .join(" ");

  const content = (
    <>
      {icon ? <Icon name={icon} size={15} /> : null}
      <span className="chip__label">{children}</span>
    </>
  );

  if (interactive) {
    return (
      <button type="button" className={classes} onClick={onClick} title={title} aria-pressed={selected}>
        {content}
      </button>
    );
  }
  return (
    <span className={classes} title={title}>
      {content}
    </span>
  );
}

export default Chip;
