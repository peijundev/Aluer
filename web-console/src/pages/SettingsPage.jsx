import { useEffect, useState } from "react";
import { apiFetch, resolveStreamUrl } from "../api/client.js";
import { useConsole } from "../state/ConsoleContext.jsx";
import { Card, CardHeader } from "../components/Card.jsx";
import { Button } from "../components/Button.jsx";
import { Chip } from "../components/Chip.jsx";
import { SeverityBadge } from "../components/SeverityBadge.jsx";
import { Dialog } from "../components/Dialog.jsx";
import { Field, Switch } from "../components/FormControls.jsx";
import { asRecord, asText, formatDateTime } from "../utils/format.js";
import EngineConfigPanel from "../components/EngineConfigPanel.jsx";

const SSE_META = {
  live: { level: "success", label: "SSE 实时", description: "SSE 总览流已连接并持续推送数据，后台轮询已暂停。" },
  connecting: { level: "info", label: "SSE 连接中", description: "正在建立 SSE 连接；连接期间按轮询回退策略保障数据刷新。" },
  degraded: { level: "warning", label: "轮询回退", description: "SSE 连接失败或已断开，已自动回退到定时轮询；浏览器会继续尝试重连 SSE。" }
};

export default function SettingsPage() {
  const {
    engineBase,
    token,
    theme,
    autoRefresh,
    refreshInterval,
    sseStatus,
    setEngineBase,
    setToken,
    setTheme,
    setAutoRefresh,
    setRefreshInterval,
    reconnectStream,
    showSnackbar
  } = useConsole();

  const [engineDraft, setEngineDraft] = useState(engineBase);
  const [tokenDraft, setTokenDraft] = useState(token);
  const [showToken, setShowToken] = useState(false);
  const [engineError, setEngineError] = useState("");
  const [tokenError, setTokenError] = useState("");
  const [saveBusy, setSaveBusy] = useState(false);

  const [testBusy, setTestBusy] = useState(false);
  const [testResult, setTestResult] = useState(null);

  const [resetOpen, setResetOpen] = useState(false);
  const [resetBusy, setResetBusy] = useState(false);

  // 当外部重置或保存导致上下文值变化时，同步回草稿。
  useEffect(() => {
    setEngineDraft(engineBase);
  }, [engineBase]);

  useEffect(() => {
    setTokenDraft(token);
  }, [token]);

  const resolvedBase = engineDraft.trim().replace(/\/+$/, "") || import.meta.env.VITE_API_BASE || "";
  const previewBase = resolvedBase || `${window.location.origin}（当前源 / Vite 代理）`;
  const sseMeta = SSE_META[sseStatus] || SSE_META.connecting;

  function saveConnection(event) {
    event.preventDefault();
    const trimmedBase = engineDraft.trim().replace(/\/+$/, "");
    const trimmedToken = tokenDraft.trim();
    if (trimmedBase) {
      if (!/^https?:\/\//i.test(trimmedBase)) {
        setEngineError("引擎地址需以 http:// 或 https:// 开头，或留空使用当前源");
        return;
      }
      if (/\s/.test(trimmedBase)) {
        setEngineError("引擎地址不能包含空白字符");
        return;
      }
      try {
        // 提前校验 URL 合法性，避免把明显错误的地址写入 localStorage。
        new URL(trimmedBase);
      } catch {
        setEngineError("引擎地址不是合法的 URL");
        return;
      }
    }
    if (trimmedToken && /[\r\n]/.test(trimmedToken)) {
      setTokenError("Token 不能包含换行符");
      return;
    }
    setEngineError("");
    setTokenError("");
    setSaveBusy(true);
    try {
      if (trimmedBase !== engineBase) setEngineBase(trimmedBase);
      if (trimmedToken !== token) setToken(tokenDraft);
      showSnackbar("连接设置已保存并应用", "success", trimmedBase ? `引擎地址：${trimmedBase}` : "引擎地址：当前源（同源 / Vite 代理）");
      reconnectStream?.();
    } finally {
      setSaveBusy(false);
    }
  }

  async function testConnection() {
    const trimmedBase = engineDraft.trim().replace(/\/+$/, "");
    if (trimmedBase && !/^https?:\/\//i.test(trimmedBase)) {
      setEngineError("引擎地址需以 http:// 或 https:// 开头，或留空使用当前源");
      return;
    }
    setTestBusy(true);
    setTestResult(null);
    const started = performance.now();
    try {
      // 与真实请求保持一致：输入框留空时回退到 VITE_API_BASE 或当前源。
      const testBase = trimmedBase || import.meta.env.VITE_API_BASE || "";
      const result = asRecord(
        await apiFetch("/api/health", {
          timeout: 8000,
          baseUrl: testBase,
          token: tokenDraft.trim()
        })
      );
      const latencyMs = Math.round(performance.now() - started);
      const components = asRecord(result.components);
      const componentEntries = Object.entries(components).map(([name, value]) => {
        const record = asRecord(value);
        return { name, status: asText(record.status, "UNKNOWN") };
      });
      setTestResult({
        ok: true,
        latencyMs,
        status: asText(result.status, "UNKNOWN"),
        version: asText(result.version, "—"),
        uptimeSeconds: result.uptimeSeconds,
        timestamp: result.timestamp,
        components: componentEntries,
        testedBase: trimmedBase || import.meta.env.VITE_API_BASE || `${window.location.origin}（当前源）`
      });
      showSnackbar(`连接测试成功：${asText(result.status, "UNKNOWN")}（${latencyMs} ms）`, "success");
    } catch (requestError) {
      setTestResult({
        ok: false,
        error: requestError.message || "连接测试失败",
        testedBase: trimmedBase || import.meta.env.VITE_API_BASE || `${window.location.origin}（当前源）`,
        latencyMs: Math.round(performance.now() - started)
      });
      showSnackbar(requestError.message || "连接测试失败", "error");
    } finally {
      setTestBusy(false);
    }
  }

  function resetDefaults() {
    setResetBusy(true);
    try {
      setEngineBase("");
      setToken("");
      setAutoRefresh(true);
      setRefreshInterval(6);
      setTheme("dark");
      setEngineDraft("");
      setTokenDraft("");
      setEngineError("");
      setTokenError("");
      setTestResult(null);
      setResetOpen(false);
      reconnectStream?.();
      showSnackbar("已恢复默认设置", "success");
    } finally {
      setResetBusy(false);
    }
  }

  return (
    <div className="page settings-page">
      <div className="two-column-grid">
        {/* 连接设置 */}
        <Card>
          <CardHeader
            icon="lan"
            title="引擎连接"
            subtitle="配置控制台访问的 Aluer ServerUtility 引擎地址与可选访问令牌"
            actions={<Chip tone="neutral" mono>{resolvedBase || "同源 / Vite 代理"}</Chip>}
          />
          <form className="settings-form" onSubmit={saveConnection}>
            <Field
              label="引擎地址（Engine Base URL）"
              htmlFor="settings-engine-base"
              error={engineError}
              hint="留空表示使用当前页面源（生产环境同源托管，开发环境经 Vite 代理 /api → localhost:8080）。支持 http:// 或 https://。"
            >
              <input
                id="settings-engine-base"
                className="text-input mono"
                type="url"
                inputMode="url"
                value={engineDraft}
                placeholder="例如 http://127.0.0.1:8080（留空使用当前源）"
                onChange={(event) => {
                  setEngineDraft(event.target.value);
                  if (engineError) setEngineError("");
                }}
                disabled={saveBusy}
                autoComplete="off"
                spellCheck={false}
              />
            </Field>
            <Field
              label="访问令牌（可选 Token）"
              htmlFor="settings-token"
              error={tokenError}
              hint="保存在浏览器 localStorage，请求时以 Authorization: Bearer <token> 发送。公开/内网环境可留空。"
            >
              <div className="input-with-action">
                <input
                  id="settings-token"
                  className="text-input mono"
                  type={showToken ? "text" : "password"}
                  value={tokenDraft}
                  placeholder="留空表示不发送 Authorization 头"
                  onChange={(event) => {
                    setTokenDraft(event.target.value);
                    if (tokenError) setTokenError("");
                  }}
                  disabled={saveBusy}
                  autoComplete="off"
                  spellCheck={false}
                />
                <Button
                  variant="text"
                  size="sm"
                  icon={showToken ? "info" : "search"}
                  onClick={() => setShowToken((current) => !current)}
                  type="button"
                >
                  {showToken ? "隐藏" : "显示"}
                </Button>
              </div>
            </Field>
            <div className="settings-preview">
              <span className="muted">实际请求地址</span>
              <code className="mono">{previewBase}</code>
            </div>
            <div className="inline-alert inline-alert--info">
              <SeverityBadge level="info" icon="info">SSE 与令牌</SeverityBadge>
              <span>
                浏览器原生 EventSource 无法携带 Authorization 头。若引擎强制校验令牌，SSE 连接失败后会自动回退为
                带 Bearer 头的 fetch 轮询，数据仍可正常刷新。
              </span>
            </div>
            <div className="settings-actions">
              <Button type="submit" variant="filled" icon="save" loading={saveBusy}>
                保存并应用
              </Button>
              <Button
                type="button"
                variant="tonal"
                icon="monitor_heart"
                loading={testBusy}
                onClick={testConnection}
              >
                测试连接（/api/health）
              </Button>
            </div>
          </form>

          {testResult ? (
            <div className={`connection-result ${testResult.ok ? "connection-result--ok" : "connection-result--fail"}`}>
              <div className="connection-result__head">
                <SeverityBadge level={testResult.ok ? "success" : "critical"} icon={testResult.ok ? "check_circle" : "error"}>
                  {testResult.ok ? "连接成功" : "连接失败"}
                </SeverityBadge>
                <Chip tone="primary" icon="speed">耗时 {testResult.latencyMs} ms</Chip>
                <span className="mono muted">{testResult.testedBase}</span>
              </div>
              {testResult.ok ? (
                <>
                  <div className="detail-grid detail-grid--compact">
                    <div className="detail-item"><span>健康状态</span><strong className="mono">{testResult.status}</strong></div>
                    <div className="detail-item"><span>引擎版本</span><strong className="mono">{testResult.version}</strong></div>
                    <div className="detail-item"><span>服务器时间</span><strong className="mono">{formatDateTime(testResult.timestamp)}</strong></div>
                    <div className="detail-item">
                      <span>组件</span>
                      <strong className="mono">
                        {testResult.components.length
                          ? testResult.components.map((component) => `${component.name}:${component.status}`).join(" · ")
                          : "—"}
                      </strong>
                    </div>
                  </div>
                  <div className="chip-row">
                    {testResult.components.map((component) => (
                      <Chip
                        key={component.name}
                        tone={/UP|ENABLED|HEALTHY/.test(component.status.toUpperCase()) ? "success" : component.status.toUpperCase() === "DISABLED" ? "neutral" : "warning"}
                        mono
                      >
                        {component.name} · {component.status}
                      </Chip>
                    ))}
                  </div>
                </>
              ) : (
                <p className="connection-result__error" role="alert">{testResult.error}</p>
              )}
            </div>
          ) : null}
        </Card>

        <div className="settings-side">
          {/* 刷新与实时状态 */}
          <Card>
            <CardHeader
              icon="refresh"
              title="刷新与实时连接"
              subtitle="SSE 在线时暂停总览轮询；断线或出错时自动回退到定时轮询"
              actions={
                <SeverityBadge level={sseMeta.level} icon={sseStatus === "live" ? "check_circle" : sseStatus === "degraded" ? "warning" : "info"}>
                  {sseMeta.label}
                </SeverityBadge>
              }
            />
            <div className="settings-form">
              <Switch
                id="settings-auto-refresh"
                checked={autoRefresh}
                onChange={setAutoRefresh}
                label="自动刷新"
                description="按所选间隔刷新当前页面数据；总览 SSE 为 live 时暂停 /api/console/overview 轮询。"
              />
              <Field label="刷新间隔" htmlFor="settings-refresh-interval" hint="同时作用于顶栏选择器与总览轮询回退间隔。">
                <select
                  id="settings-refresh-interval"
                  className="text-input text-input--select"
                  value={refreshInterval}
                  onChange={(event) => setRefreshInterval(Number(event.target.value))}
                >
                  <option value={3}>3 秒</option>
                  <option value={6}>6 秒</option>
                  <option value={10}>10 秒</option>
                  <option value={30}>30 秒</option>
                </select>
              </Field>
              <div className="sse-status-panel">
                <div className="sse-status-panel__row">
                  <span className="muted">SSE 流地址</span>
                  <code className="mono">{resolveStreamUrl("/api/console/stream/overview", engineBase) || "/api/console/stream/overview"}</code>
                </div>
                <div className="sse-status-panel__row">
                  <span className="muted">SSE 状态</span>
                  <strong>{sseMeta.label}</strong>
                </div>
                <p className="field__hint">{sseMeta.description}</p>
                <Button variant="outlined" size="sm" icon="refresh" onClick={() => { reconnectStream?.(); showSnackbar("正在重新连接 SSE 流…", "info"); }}>
                  重新连接 SSE
                </Button>
              </div>
            </div>
          </Card>

          {/* 外观 */}
          <Card>
            <CardHeader
              icon="dark_mode"
              title="外观主题"
              subtitle="Material 3 色彩角色来自 config/design-tokens/material3.json；选择会持久化到 localStorage"
              actions={<Chip tone="primary">{theme === "light" ? "浅色" : "深色"}</Chip>}
            />
            <div className="theme-options" role="group" aria-label="主题选择">
              <button
                type="button"
                className={`theme-option ${theme === "dark" ? "is-active" : ""}`.trim()}
                aria-pressed={theme === "dark"}
                onClick={() => setTheme("dark")}
              >
                <span className="theme-option__swatch theme-option__swatch--dark" aria-hidden="true" />
                <span className="theme-option__text">
                  <strong>深色（默认）</strong>
                  <span className="muted">surface #111318 · primary #A6C8FF</span>
                </span>
                {theme === "dark" ? <Chip tone="primary" icon="check">当前</Chip> : null}
              </button>
              <button
                type="button"
                className={`theme-option ${theme === "light" ? "is-active" : ""}`.trim()}
                aria-pressed={theme === "light"}
                onClick={() => setTheme("light")}
              >
                <span className="theme-option__swatch theme-option__swatch--light" aria-hidden="true" />
                <span className="theme-option__text">
                  <strong>浅色</strong>
                  <span className="muted">surface #F8F9FF · primary #0061A4</span>
                </span>
                {theme === "light" ? <Chip tone="primary" icon="check">当前</Chip> : null}
              </button>
            </div>
          </Card>

          {/* 重置 */}
          <Card>
            <CardHeader
              icon="settings"
              title="本地设置"
              subtitle="引擎地址、令牌、主题、自动刷新与间隔保存在浏览器 localStorage"
            />
            <div className="settings-local">
              <div className="kv-list">
                <div className="kv-list__row">
                  <dt>引擎地址</dt>
                  <dd className="mono">{engineBase || "（空 · 使用当前源 / VITE_API_BASE）"}</dd>
                </div>
                <div className="kv-list__row">
                  <dt>访问令牌</dt>
                  <dd className="mono">{token ? `已设置（${token.length} 字符）` : "未设置"}</dd>
                </div>
                <div className="kv-list__row">
                  <dt>自动刷新</dt>
                  <dd className="mono">{autoRefresh ? `开启 · 每 ${refreshInterval} 秒` : "关闭"}</dd>
                </div>
                <div className="kv-list__row">
                  <dt>主题</dt>
                  <dd className="mono">{theme}</dd>
                </div>
              </div>
              <Button variant="outlined" icon="refresh" onClick={() => setResetOpen(true)}>
                恢复默认设置
              </Button>
            </div>
          </Card>
        </div>
      </div>

      <div style={{ marginTop: 16 }}>
        <EngineConfigPanel />
      </div>

      <Dialog
        open={resetOpen}
        title="恢复默认设置"
        subtitle="将清除引擎地址、令牌与页面偏好"
        icon="refresh"
        tone="error"
        size="sm"
        onClose={() => {
          if (!resetBusy) setResetOpen(false);
        }}
        actions={
          <>
            <Button variant="text" disabled={resetBusy} onClick={() => setResetOpen(false)}>取消</Button>
            <Button variant="danger" icon="refresh" loading={resetBusy} onClick={resetDefaults}>确认恢复</Button>
          </>
        }
      >
        <p className="dialog-text">
          将把引擎地址与 Token 清空，刷新间隔重置为 6 秒、自动刷新开启、主题恢复深色，并重新连接 SSE。
        </p>
      </Dialog>
    </div>
  );
}
