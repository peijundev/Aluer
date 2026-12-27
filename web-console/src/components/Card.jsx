import Icon from "./Icon.jsx";

/**
 * Material 3 卡片与卡片标题。
 *
 * WHY：使用 surfaceContainer 色调层级（而非旧版玻璃拟态）建立信息分组；
 * Card 默认采用 medium 圆角与低强调边框，避免页面出现大面积纯白/纯黑突兀区域。
 */
export function Card({ children, className = "", tone = "default", as: Tag = "section", ...rest }) {
  return (
    <Tag className={`card card--${tone} ${className}`.trim()} {...rest}>
      {children}
    </Tag>
  );
}

/** 卡片标题行：图标 + 标题/副标题 + 右侧操作区。 */
export function CardHeader({ icon, title, subtitle, actions, className = "" }) {
  return (
    <header className={`card__header ${className}`.trim()}>
      <div className="card__heading">
        {icon ? (
          <span className="card__icon" aria-hidden="true">
            <Icon name={icon} size={20} />
          </span>
        ) : null}
        <div className="card__titles">
          <h2 className="card__title">{title}</h2>
          {subtitle ? <p className="card__subtitle">{subtitle}</p> : null}
        </div>
      </div>
      {actions ? <div className="card__actions">{actions}</div> : null}
    </header>
  );
}

export default Card;
