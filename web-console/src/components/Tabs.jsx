import Icon from "./Icon.jsx";

/**
 * Material 3 Tabs。
 *
 * WHY：用于审计分类切换、ACP 双视图、Hook 列表/历史以及总览图表指标切换。
 * 受控组件：通过 value/onChange 管理选中项；支持数字徽标展示数量。
 */
export function Tabs({ tabs, value, onChange, ariaLabel = "选项卡", variant = "primary", className = "" }) {
  return (
    <div
      className={`tabs tabs--${variant} ${className}`.trim()}
      role="tablist"
      aria-label={ariaLabel}
    >
      {tabs.map((tab) => {
        const selected = tab.id === value;
        return (
          <button
            key={tab.id}
            type="button"
            role="tab"
            aria-selected={selected}
            className={`tabs__tab ${selected ? "is-selected" : ""}`.trim()}
            onClick={() => onChange?.(tab.id)}
          >
            {tab.icon ? <Icon name={tab.icon} size={17} /> : null}
            <span>{tab.label}</span>
            {tab.count !== undefined && tab.count !== null ? (
              <span className="tabs__count">{tab.count}</span>
            ) : null}
          </button>
        );
      })}
    </div>
  );
}

export default Tabs;
