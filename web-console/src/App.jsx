import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  apiFetch,
  STORAGE_KEYS,
  readStorage,
  writeStorage
} from "./api/client.js";
import { createOverviewStream } from "./api/sse.js";
import { ConsoleContext } from "./state/ConsoleContext.jsx";
import { NavigationDrawer, NAV_ITEMS } from "./components/NavigationDrawer.jsx";
import TopAppBar from "./components/TopAppBar.jsx";
import Snackbar from "./components/Snackbar.jsx";
import OverviewPage from "./pages/OverviewPage.jsx";
import ServerPage from "./pages/ServerPage.jsx";
import AgentsPage from "./pages/AgentsPage.jsx";
import AcpPage from "./pages/AcpPage.jsx";
import HooksPage from "./pages/HooksPage.jsx";
import EnvironmentPage from "./pages/EnvironmentPage.jsx";
import ModulesPage from "./pages/ModulesPage.jsx";
import NetworkPage from "./pages/NetworkPage.jsx";
import AuditPage from "./pages/AuditPage.jsx";
import SettingsPage from "./pages/SettingsPage.jsx";
import { asRecord, asNumber } from "./utils/format.js";

// 允许的刷新间隔白名单，防止 localStorage 被手工改成异常值。
const ALLOWED_INTERVALS = [3, 6, 10, 30];
const MAX_HISTORY_POINTS = 120;

/** 读取初始页面，非法值回退到总览。 */
function initialPage() {
  const stored = readStorage(STORAGE_KEYS.page, "overview");
  return NAV_ITEMS.some((item) => item.id === stored) ? stored : "overview";
}

/** 读取初始刷新间隔。 */
function initialInterval() {
  const parsed = Number(readStorage(STORAGE_KEYS.refreshInterval, "6"));
  return ALLOWED_INTERVALS.includes(parsed) ? parsed : 6;
}

/** 读取初始主题（默认深色）。 */
function initialTheme() {
  return readStorage(STORAGE_KEYS.theme, "dark") === "light" ? "light" : "dark";
}

/** 读取初始自动刷新开关（默认开启）。 */
function initialAutoRefresh() {
  return readStorage(STORAGE_KEYS.autoRefresh, "true") !== "false";
}

/** 全局 React 根组件：持有设置、SSE 连接、总览/健康数据与 Snackbar。 */
function ConsoleApp() {
  const [page, setPage] = useState(initialPage);
  const [theme, setThemeState] = useState(initialTheme);
  const [engineBase, setEngineBaseState] = useState(() => readStorage(STORAGE_KEYS.engineBase, "").trim());
  const [token, setTokenState] = useState(() => readStorage(STORAGE_KEYS.token, "").trim());
  const [autoRefresh, setAutoRefreshState] = useState(initialAutoRefresh);
  const [refreshInterval, setRefreshIntervalState] = useState(initialInterval);

  const [sseStatus, setSseStatus] = useState("connecting");
  const [streamNonce, setStreamNonce] = useState(0);
  const [previousSseStatusRef] = useState({ current: "connecting" });

  const [overview, setOverview] = useState(null);
  const [overviewLoading, setOverviewLoading] = useState(true);
  const [overviewError, setOverviewError] = useState("");
  const [history, setHistory] = useState([]);
  const [health, setHealth] = useState(null);
  const [healthLoading, setHealthLoading] = useState(true);
  const [healthError, setHealthError] = useState("");
  const [refreshing, setRefreshing] = useState(false);
  const [refreshKey, setRefreshKey] = useState(0);

  const [snackbar, setSnackbar] = useState(null);
  const lastOverviewTimestampRef = useRef(null);

  /** 统一 Snackbar 入口；每次生成新 id 让 Snackbar 重新计时。 */
  const showSnackbar = useCallback((message, severity = "info", detail = "") => {
    setSnackbar({
      id: `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
      message,
      severity,
      detail
    });
  }, []);

  const hideSnackbar = useCallback(() => setSnackbar(null), []);

  // 主题切换：同步写入 html[data-theme] 与 theme-color，浏览器 UI 与 CSS 变量一起生效。
  useEffect(() => {
    document.documentElement.dataset.theme = theme;
    document.documentElement.style.colorScheme = theme;
    const meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.setAttribute("content", theme === "light" ? "#F8F9FF" : "#111318");
    writeStorage(STORAGE_KEYS.theme, theme);
  }, [theme]);

  // 所有设置 setter 都同步写入 localStorage，确保紧接着发起的 fetch/SSE 读取到最新地址与令牌。
  const setTheme = useCallback((next) => {
    const value = next === "light" ? "light" : "dark";
    setThemeState(value);
    writeStorage(STORAGE_KEYS.theme, value);
  }, []);

  const setEngineBase = useCallback((next) => {
    const value = String(next ?? "").trim().replace(/\/+$/, "");
    setEngineBaseState(value);
    writeStorage(STORAGE_KEYS.engineBase, value);
  }, []);

  const setToken = useCallback((next) => {
    const value = String(next ?? "").trim();
    setTokenState(value);
    writeStorage(STORAGE_KEYS.token, value);
  }, []);

  const setAutoRefresh = useCallback((next) => {
    const value = Boolean(next);
    setAutoRefreshState(value);
    writeStorage(STORAGE_KEYS.autoRefresh, value ? "true" : "false");
  }, []);

  const setRefreshInterval = useCallback((next) => {
    const parsed = Number(next);
    const value = ALLOWED_INTERVALS.includes(parsed) ? parsed : 6;
    setRefreshIntervalState(value);
    writeStorage(STORAGE_KEYS.refreshInterval, String(value));
  }, []);

  const reconnectStream = useCallback(() => {
    setStreamNonce((value) => value + 1);
  }, []);

  /**
   * 接收一份 overview 数据：更新状态并追加内存历史点（最多 120 个）。
   * WHY：SSE、轮询与手动刷新都会汇聚到这里，保证历史曲线不依赖某一种传输方式。
   */
  const applyOverview = useCallback((rawData) => {
    const data = asRecord(rawData);
    setOverview(data);
    setOverviewError("");
    const metrics = asRecord(asRecord(data.server).metrics);
    const timestamp = data.timestamp;
    const isDuplicate = timestamp !== undefined && timestamp === lastOverviewTimestampRef.current;
    if (!isDuplicate && Object.keys(metrics).length > 0) {
      lastOverviewTimestampRef.current = timestamp;
      const point = {
        t: Date.now(),
        tps: asNumber(metrics.tps, 0),
        cpu: asNumber(metrics.cpuUsage, 0),
        memory: asNumber(metrics.memoryUsage, 0),
        players: asNumber(metrics.onlinePlayers, 0)
      };
      setHistory((current) => {
        const next = current.length >= MAX_HISTORY_POINTS
          ? [...current.slice(current.length - MAX_HISTORY_POINTS + 1), point]
          : [...current, point];
        return next;
      });
    }
  }, []);

  /** 加载总览；silent 用于自动刷新/操作后静默刷新，notify 控制失败时是否弹 Snackbar。 */
  const loadOverview = useCallback(
    async ({ silent = false, notify = false } = {}) => {
      if (!silent) setOverviewLoading(true);
      try {
        const data = await apiFetch("/api/console/overview", { timeout: 12000 });
        applyOverview(data);
        return { ok: true };
      } catch (requestError) {
        const message = requestError.message || "总览数据加载失败";
        setOverviewError(message);
        if (notify) showSnackbar(`总览刷新失败：${message}`, "error");
        return { ok: false, error: message };
      } finally {
        setOverviewLoading(false);
      }
    },
    [applyOverview, showSnackbar]
  );

  /** 加载 /api/health 健康报告。 */
  const loadHealth = useCallback(
    async ({ silent = false, notify = false } = {}) => {
      if (!silent) setHealthLoading(true);
      try {
        const data = await apiFetch("/api/health", { timeout: 10000 });
        setHealth(asRecord(data));
        setHealthError("");
        return { ok: true };
      } catch (requestError) {
        const message = requestError.message || "健康检查加载失败";
        setHealthError(message);
        if (notify) showSnackbar(`健康检查失败：${message}`, "error");
        return { ok: false, error: message };
      } finally {
        setHealthLoading(false);
      }
    },
    [showSnackbar]
  );

  /**
   * 统一刷新入口。
   * - 顶部手动刷新 / 页面重试：notify=true 展示结果 Snackbar；
   * - 动作后的数据回填：silent=true，不覆盖动作自身的成功提示。
   */
  const refreshAll = useCallback(
    async ({ silent = false, notify = false } = {}) => {
      if (!silent) setRefreshing(true);
      const [overviewResult, healthResult] = await Promise.all([
        loadOverview({ silent: true, notify: false }),
        loadHealth({ silent: true, notify: false })
      ]);
      setRefreshKey((value) => value + 1);
      if (!silent) setRefreshing(false);
      if (notify) {
        if (!overviewResult.ok) {
          showSnackbar(`刷新失败：${overviewResult.error}`, "error");
        } else if (!healthResult.ok) {
          showSnackbar("总览已刷新，但健康检查失败", "warning", healthResult.error);
        } else {
          showSnackbar("数据已刷新", "success");
        }
      }
      return overviewResult.ok;
    },
    [loadOverview, loadHealth, showSnackbar]
  );

  // 初次加载以及引擎地址/令牌变化时：清空旧引擎数据并重新拉取，避免跨引擎脏数据。
  useEffect(() => {
    setOverview(null);
    setHealth(null);
    setHistory([]);
    setOverviewError("");
    setHealthError("");
    setOverviewLoading(true);
    setHealthLoading(true);
    lastOverviewTimestampRef.current = null;
    loadOverview({ silent: true, notify: true });
    loadHealth({ silent: true, notify: false });
    // showSnackbar 稳定；token 变化也重新连接，确保带鉴权环境及时切换为轮询回退。
  }, [engineBase, token, loadOverview, loadHealth]);

  // 实际生效的引擎地址：设置页保存的地址优先，其次构建期 VITE_API_BASE，最后为同源（空串）。
  const effectiveBase = engineBase || import.meta.env.VITE_API_BASE || "";

  // SSE 订阅：引擎地址/令牌/手动重连变化时重建连接。
  useEffect(() => {
    setSseStatus("connecting");
    previousSseStatusRef.current = "connecting";
    const close = createOverviewStream({
      baseUrl: effectiveBase,
      onOverview: (data) => {
        applyOverview(data);
      },
      onStatus: (next) => {
        const previous = previousSseStatusRef.current;
        previousSseStatusRef.current = next;
        setSseStatus(next);
        if (next === "degraded" && previous === "live") {
          showSnackbar("SSE 连接已断开，已回退到定时轮询", "warning");
        } else if (next === "live" && previous === "degraded") {
          showSnackbar("SSE 实时流已恢复，轮询已暂停", "success");
        }
      }
    });
    return close;
  }, [effectiveBase, token, streamNonce, applyOverview, showSnackbar]);

  /**
   * 自动刷新定时器。
   * WHY：SSE 处于 live 时暂停 /api/console/overview 轮询（避免重复请求），但仍推进
   * refreshKey 让当前页面的非 SSE 数据（Agents / ACP / Hooks / 网络等）按间隔刷新；
   * SSE 降级时同时轮询总览与健康检查作为回退。
   */
  useEffect(() => {
    if (!autoRefresh) return undefined;
    const timer = window.setInterval(() => {
      if (sseStatus !== "live") {
        loadOverview({ silent: true });
        loadHealth({ silent: true });
      }
      setRefreshKey((value) => value + 1);
    }, refreshInterval * 1000);
    return () => window.clearInterval(timer);
  }, [autoRefresh, refreshInterval, sseStatus, loadOverview, loadHealth]);

  const navigate = useCallback((nextPage) => {
    if (!NAV_ITEMS.some((item) => item.id === nextPage)) return;
    setPage(nextPage);
    writeStorage(STORAGE_KEYS.page, nextPage);
    window.scrollTo({ top: 0, behavior: "instant" });
  }, []);

  const currentPageMeta = NAV_ITEMS.find((item) => item.id === page) || NAV_ITEMS[0];
  const engineDisplay = effectiveBase || (typeof window !== "undefined" ? window.location.origin : "同源");
  const overviewRefresh = useCallback(
    (options = {}) => refreshAll({ silent: Boolean(options.silent), notify: !options.silent }),
    [refreshAll]
  );
  const refreshHealth = useCallback(() => loadHealth({ silent: false, notify: true }), [loadHealth]);

  const contextValue = useMemo(
    () => ({
      engineBase,
      token,
      theme,
      autoRefresh,
      refreshInterval,
      sseStatus,
      refreshKey,
      showSnackbar,
      setEngineBase,
      setToken,
      setTheme,
      setAutoRefresh,
      setRefreshInterval,
      reconnectStream
    }),
    [
      engineBase,
      token,
      theme,
      autoRefresh,
      refreshInterval,
      sseStatus,
      refreshKey,
      showSnackbar,
      setEngineBase,
      setToken,
      setTheme,
      setAutoRefresh,
      setRefreshInterval,
      reconnectStream
    ]
  );

  function renderPage() {
    switch (page) {
      case "overview":
        return (
          <OverviewPage
            overview={overview}
            health={health}
            history={history}
            loading={overviewLoading}
            error={overviewError}
            healthLoading={healthLoading}
            healthError={healthError}
            onRefresh={overviewRefresh}
            onRefreshHealth={refreshHealth}
            onNavigate={navigate}
          />
        );
      case "server":
        return <ServerPage />;
      case "agents":
        return <AgentsPage />;
      case "acp":
        return <AcpPage />;
      case "hooks":
        return <HooksPage />;
      case "environment":
        return <EnvironmentPage />;
      case "modules":
        return <ModulesPage />;
      case "network":
        return <NetworkPage />;
      case "audit":
        return <AuditPage />;
      case "settings":
        return <SettingsPage />;
      default:
        return null;
    }
  }

  return (
    <ConsoleContext.Provider value={contextValue}>
      <div className="app-shell">
        <NavigationDrawer currentPage={page} onNavigate={navigate} />
        <div className="app-main">
          <TopAppBar
            title={currentPageMeta.label}
            engineDisplay={engineDisplay}
            sseStatus={sseStatus}
            autoRefresh={autoRefresh}
            onToggleAutoRefresh={setAutoRefresh}
            refreshInterval={refreshInterval}
            onChangeRefreshInterval={setRefreshInterval}
            theme={theme}
            onToggleTheme={() => setTheme(theme === "dark" ? "light" : "dark")}
            onRefresh={() => refreshAll({ notify: true })}
            refreshing={refreshing}
            onOpenSettings={() => navigate("settings")}
          />
          <main className="app-content" id="main-content" tabIndex={-1}>
            {renderPage()}
          </main>
        </div>
      </div>
      <Snackbar snackbar={snackbar} onClose={hideSnackbar} />
    </ConsoleContext.Provider>
  );
}

export default ConsoleApp;
