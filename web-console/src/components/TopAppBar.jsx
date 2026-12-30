import { IconButton } from "./Button.jsx";
import { Chip } from "./Chip.jsx";
import { SeverityBadge } from "./SeverityBadge.jsx";
import { Icon } from "./Icon.jsx";

const SSE_BADGE = {
  live: { level: "success", label: "SSE 实时", icon: "check_circle", title: "SSE 总览流在线，轮询已暂停" },
  connecting: { level: "info", label: "SSE 连接中", icon: "info", title: "正在连接 /api/console/stream/overview" },
  degraded: { level: "warning", label: "轮询回退", icon: "warning", title: "SSE 不可用，已回退定时轮询并持续尝试重连" }
};

/**
 * 顶部应用栏（Material 3 TopAppBar）。
 *
 * WHY：集中展示引擎地址、SSE/连接状态、自动刷新开关与间隔、主题切换和手动刷新，
 * 所有页面都能看到当前数据来源与实时性，避免误以为数据是实时的。
 */
export function TopAppBar({
  title,
  engineDisplay,
  sseStatus,
  autoRefresh,
  onToggleAutoRefresh,
  refreshInterval,
  onChangeRefreshInterval,
  theme,
  onToggleTheme,
  onRefresh,
  refreshing,
  onOpenSettings
}) {
  const badge = SSE_BADGE[sseStatus] || SSE_BADGE.connecting;
  return (
    <header className="top-app-bar">
      <div className="top-app-bar__title-wrap">
        <h1 className="top-app-bar__title">{title}</h1>
        <span className="top-app-bar__subtitle">Aluer ServerUtility Console</span>
      </div>

      <div className="top-app-bar__actions">
        <button
          type="button"
          className="engine-chip"
          title={`引擎地址：${engineDisplay}（点击前往设置）`}
          onClick={onOpenSettings}
        >
          <Icon name="lan" size={17} />
          <span className="mono engine-chip__text">{engineDisplay}</span>
        </button>

        <SeverityBadge level={badge.level} icon={badge.icon} title={badge.title} className="topbar-sse">
          {badge.label}
        </SeverityBadge>

        <div className="topbar-refresh">
          <label className="topbar-switch" title="开启后按所选间隔自动刷新数据（SSE 实时时暂停总览轮询）">
            <span>自动刷新</span>
            <span className={`switch switch--compact ${autoRefresh ? "is-checked" : ""}`.trim()}>
              <input
                type="checkbox"
                role="switch"
                checked={autoRefresh}
                aria-label="自动刷新"
                onChange={(event) => onToggleAutoRefresh?.(event.target.checked)}
              />
              <span className="switch__track" aria-hidden="true">
                <span className="switch__thumb" />
              </span>
            </span>
          </label>
          <select
            className="topbar-select"
            aria-label="自动刷新间隔"
            value={refreshInterval}
            onChange={(event) => onChangeRefreshInterval?.(Number(event.target.value))}
            title="自动刷新间隔"
          >
            <option value={3}>3s</option>
            <option value={6}>6s</option>
            <option value={10}>10s</option>
            <option value={30}>30s</option>
          </select>
        </div>

        <IconButton
          icon={theme === "dark" ? "light_mode" : "dark_mode"}
          ariaLabel={theme === "dark" ? "切换到浅色主题" : "切换到深色主题"}
          title={theme === "dark" ? "切换到浅色主题" : "切换到深色主题"}
          onClick={onToggleTheme}
        />
        <IconButton
          icon="refresh"
          ariaLabel="手动刷新数据"
          title="手动刷新数据"
          onClick={onRefresh}
          disabled={refreshing}
          className={refreshing ? "is-spinning" : ""}
        />
      </div>
    </header>
  );
}

export default TopAppBar;
