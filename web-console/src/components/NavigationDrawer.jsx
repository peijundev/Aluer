import Icon from "./Icon.jsx";

/**
 * 主导航（Material 3 NavigationDrawer / NavigationRail 响应式形态）。
 *
 * WHY：桌面宽屏使用 280px 抽屉展示图标 + 完整标签；中等/窄屏由 CSS 自动折叠为
 * 88px 导航栏（Rail），仅保留图标与短标签，避免挤压内容区。导航状态由 App 持有，
 * 无需引入 react-router。
 */
export const NAV_ITEMS = [
  { id: "overview", label: "总览", icon: "dashboard" },
  { id: "server", label: "服务器", icon: "dns" },
  { id: "agents", label: "Agents", icon: "smart_toy" },
  { id: "acp", label: "ACP", icon: "auto_awesome" },
  { id: "hooks", label: "Hooks", icon: "extension" },
  { id: "environment", label: "环境", icon: "tune" },
  { id: "modules", label: "模块", icon: "grid_view" },
  { id: "network", label: "网络", icon: "public" },
  { id: "audit", label: "审计", icon: "fact_check" },
  { id: "settings", label: "设置", icon: "settings" }
];

export function NavigationDrawer({ currentPage, onNavigate }) {
  return (
    <aside className="nav-drawer" aria-label="控制台导航">
      <div className="nav-brand">
        <span className="nav-brand__logo" aria-hidden="true">
          <Icon name="shield" size={24} />
        </span>
        <div className="nav-brand__text">
          <strong className="nav-brand__title">Aluer ServerUtility</strong>
          <span className="nav-brand__subtitle">Console · Material 3</span>
        </div>
      </div>

      <nav className="nav-menu">
        <ul className="nav-list" role="list">
          {NAV_ITEMS.map((item) => {
            const active = item.id === currentPage;
            return (
              <li key={item.id}>
                <button
                  type="button"
                  className={`nav-item ${active ? "is-active" : ""}`.trim()}
                  aria-current={active ? "page" : undefined}
                  title={item.label}
                  onClick={() => onNavigate?.(item.id)}
                >
                  <span className="nav-item__indicator" aria-hidden="true">
                    <Icon name={item.icon} size={22} />
                  </span>
                  <span className="nav-item__label">{item.label}</span>
                </button>
              </li>
            );
          })}
        </ul>
      </nav>

      <div className="nav-footer">
        <span className="nav-footer__dot" aria-hidden="true" />
        <span className="nav-footer__text">Aluer ServerUtility Console</span>
      </div>
    </aside>
  );
}

export default NavigationDrawer;
