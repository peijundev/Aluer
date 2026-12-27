import { useCallback, useEffect, useMemo, useState } from "react";
import { apiFetch } from "../api/client.js";
import { useConsole } from "../state/ConsoleContext.jsx";
import { Card, CardHeader } from "../components/Card.jsx";
import { Button } from "../components/Button.jsx";
import { Chip } from "../components/Chip.jsx";
import { SeverityBadge } from "../components/SeverityBadge.jsx";
import { LinearProgress } from "../components/LinearProgress.jsx";
import { Dialog } from "../components/Dialog.jsx";
import { Field } from "../components/FormControls.jsx";
import { MetricHistoryChart } from "../components/LineChart.jsx";
import { LoadingState, ErrorState, EmptyState } from "../components/StateViews.jsx";
import {
  asRecord,
  asArray,
  asText,
  asNumber,
  formatNumber,
  formatPercent,
  timeAgo,
  healthStatusTone,
  scoreSeverity,
  formatUptime
} from "../utils/format.js";
import { normalizeAuditFeed } from "../utils/audit.js";

/** Shield 四种模式；SHELTER 具备强隔离影响，必须二次确认并填写原因。 */
const SHIELD_MODES = [
  { id: "FORTIFY", label: "FORTIFY", icon: "shield", hint: "提升防御等级与边缘安全级别" },
  { id: "MIRAGE", label: "MIRAGE", icon: "auto_awesome", hint: "开启偏转挑战与攻击者限速" },
  { id: "SHELTER", label: "SHELTER", icon: "warning", hint: "最高级别隔离，将阻断高风险来源" },
  { id: "RECOVERY", label: "RECOVERY", icon: "refresh", hint: "降级恢复并触发自愈周期" }
];

/** 将健康组件中除 status 外的字段拼接为摘要。 */
function componentMeta(component) {
  const record = asRecord(component);
  return Object.entries(record)
    .filter(([key, value]) => key !== "status" && value !== null && value !== undefined && value !== "")
    .map(([key, value]) => `${key}: ${typeof value === "object" ? asText(value) : asText(value)}`)
    .join(" · ");
}

/** KPI 指标卡。 */
function KpiCard({ icon, label, value, unit, tone = "primary", hint, loading }) {
  return (
    <div className={`card kpi-card kpi-card--${tone}`}>
      <span className={`kpi-card__icon kpi-card__icon--${tone}`} aria-hidden="true">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor">
          <path d={ICON_PATHS[icon] || ICON_PATHS.info} />
        </svg>
      </span>
      <div className="kpi-card__body">
        <span className="kpi-card__label">{label}</span>
        <span className="kpi-card__value">
          {loading ? <span className="skeleton skeleton--text" aria-hidden="true" /> : value}
          {!loading && unit ? <span className="kpi-card__unit">{unit}</span> : null}
        </span>
        {hint ? <span className="kpi-card__hint">{hint}</span> : null}
      </div>
    </div>
  );
}

// KPI 图标路径与 Icon 组件保持相同的 Material 图标风格；此处直接内联减少重复 SVG 嵌套。
const ICON_PATHS = {
  speed:
    "M20.38 8.57l-1.23 1.85a8 8 0 01-.22 7.58H5.07A8 8 0 0115.58 6.85l1.85-1.23A10 10 0 003.35 19a2 2 0 001.72 1h13.85a2 2 0 001.74-1 10 10 0 00-.27-10.44zm-9.79 6.84a2 2 0 002.83 0l5.66-8.49-8.49 5.66a2 2 0 000 2.83z",
  memory:
    "M15 9H9v6h6V9zm-2 4h-2v-2h2v2zm8-2V9h-2V7c0-1.1-.9-2-2-2h-2V3h-2v2h-2V3H9v2H7c-1.1 0-2 .9-2 2v2H3v2h2v2H3v2h2v2c0 1.1.9 2 2 2h2v2h2v-2h2v2h2v-2h2c1.1 0 2-.9 2-2v-2h2v-2h-2v-2h2zm-4 6H7V7h10v10z",
  people:
    "M16 11c1.66 0 2.99-1.34 2.99-3S17.66 5 16 5c-1.66 0-3 1.34-3 3s1.34 3 3 3zm-8 0c1.66 0 2.99-1.34 2.99-3S9.66 5 8 5C6.34 5 5 6.34 5 8s1.34 3 3 3zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5c0-2.33-4.67-3.5-7-3.5zm8 0c-.29 0-.62.02-.97.05 1.16.84 1.97 1.97 1.97 3.45V19h6v-2.5c0-2.33-4.67-3.5-7-3.5z",
  shield: "M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4z",
  smart_toy:
    "M20 9V7c0-1.1-.9-2-2-2h-3c0-1.66-1.34-3-3-3S9 3.34 9 5H6c-1.1 0-2 .9-2 2v2c-1.66 0-3 1.34-3 3s1.34 3 3 3v4c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2v-4c1.66 0 3-1.34 3-3s-1.34-3-3-3zM7.5 11.5c0-.83.67-1.5 1.5-1.5s1.5.67 1.5 1.5-.67 1.5-1.5 1.5-1.5-.67-1.5-1.5zm9 4.5h-9v-2h9v2zm-.5-3c-.83 0-1.5-.67-1.5-1.5s.67-1.5 1.5-1.5 1.5.67 1.5 1.5-.67 1.5-1.5 1.5z",
  info: "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-6h2v6zm0-8h-2V7h2v2z"
};

export default function OverviewPage({
  overview,
  health,
  history,
  loading,
  error,
  healthLoading,
  healthError,
  onRefresh,
  onRefreshHealth,
  onNavigate
}) {
  const { showSnackbar, refreshKey } = useConsole();
  const [busyMode, setBusyMode] = useState(null);
  const [quickBusy, setQuickBusy] = useState(null);
  const [shelterDialog, setShelterDialog] = useState({ open: false, reason: "", source: "shield" });
  const [shelterError, setShelterError] = useState("");
  const [shelterBusy, setShelterBusy] = useState(false);
  const [agentsSummary, setAgentsSummary] = useState({ online: null, total: null });
  const [agentsError, setAgentsError] = useState("");

  const data = asRecord(overview);
  const server = asRecord(data.server);
  const metrics = asRecord(server.metrics);
  const defense = asRecord(data.defense);
  const shield = asRecord(defense.shield);
  const sovereign = asRecord(defense.sovereign);
  const kernel = asRecord(data.kernel);
  const kernelEngine = asRecord(kernel.engine);

  // 在线 Agent 数量不在 overview 中，单独查询 /api/agents；失败不阻塞总览其他区域。
  const loadAgentsSummary = useCallback(async () => {
    try {
      const result = asRecord(await apiFetch("/api/agents"));
      const items = asArray(result.items);
      const online = items.filter((item) => asText(asRecord(item).status).toUpperCase() === "ONLINE").length;
      setAgentsSummary({
        online: result.connected !== undefined ? asNumber(result.connected, online) : online,
        total: result.count !== undefined ? asNumber(result.count, items.length) : items.length
      });
      setAgentsError("");
    } catch (requestError) {
      setAgentsError(requestError.message || "Agent 统计加载失败");
    }
  }, []);

  useEffect(() => {
    loadAgentsSummary();
  }, [loadAgentsSummary, refreshKey, data.timestamp]);

  const riskScore = asNumber(shield.riskScore, 0);
  const kernelHeat = asNumber(shield.kernelHeat ?? sovereign.kernelHeat, 0);
  const kernelResonance = asNumber(shield.kernelResonance, 0);
  const currentMode = asText(shield.currentMode, "OBSERVE");
  const recommendedMode = asText(shield.recommendedMode, "OBSERVE");
  const deterrenceMessage = asText(shield.deterrenceMessage, "");
  const shieldEnabled = shield.enabled !== false;
  const lastTransition = asRecord(shield.lastTransition);

  const auditRows = useMemo(() => {
    const normalized = normalizeAuditFeed(data.audit);
    return normalized.all.slice(0, 8);
  }, [data.audit]);

  const healthRecord = asRecord(health);
  const healthComponents = asRecord(healthRecord.components);
  const healthSystem = asRecord(healthRecord.system);
  const healthEntries = Object.entries(healthComponents);

  const tps = asNumber(metrics.tps, 0);
  const cpu = asNumber(metrics.cpuUsage, 0);
  const memory = asNumber(metrics.memoryUsage, 0);
  const players = asNumber(metrics.onlinePlayers, 0);
  const tpsTone = tps >= 18 ? "success" : tps >= 15 ? "warning" : "critical";
  const cpuTone = cpu < 70 ? "success" : cpu < 85 ? "warning" : "critical";
  const memoryTone = memory < 70 ? "success" : memory < 85 ? "warning" : "critical";
  const riskTone = scoreSeverity(riskScore);

  /** 打开 SHELTER 二次确认对话框；source 区分来自 Shield 面板还是快捷操作。 */
  function openShelterDialog(source) {
    setShelterError("");
    setShelterDialog({ open: true, reason: "", source });
  }

  async function engageShield(mode, reason) {
    setBusyMode(mode);
    try {
      const result = asRecord(
        await apiFetch("/api/console/shield/engage", {
          method: "POST",
          body: { mode, reason: reason || `console-${mode.toLowerCase()}` }
        })
      );
      if (result.status === "disabled" || result.enabled === false) {
        showSnackbar("Mirage Shield 未启用，模式切换未执行", "warning");
      } else {
        showSnackbar(
          `Mirage Shield 已切换至 ${asText(result.mode, mode)}`,
          "success",
          asText(result.deterrenceMessage)
        );
      }
      await onRefresh?.({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || "切换 Shield 模式失败", "error");
    } finally {
      setBusyMode(null);
    }
  }

  function handleModeClick(mode) {
    if (mode === "SHELTER") {
      openShelterDialog("shield");
      return;
    }
    engageShield(mode);
  }

  async function confirmShelter() {
    const reason = shelterDialog.reason.trim();
    if (!reason) {
      setShelterError("请填写进入 SHELTER 模式的原因");
      return;
    }
    setShelterBusy(true);
    setShelterError("");
    try {
      let result;
      if (shelterDialog.source === "quick") {
        result = asRecord(
          await apiFetch("/api/console/quick-action", {
            method: "POST",
            body: { action: "shield-shelter", reason }
          })
        );
      } else {
        result = asRecord(
          await apiFetch("/api/console/shield/engage", {
            method: "POST",
            body: { mode: "SHELTER", reason }
          })
        );
      }
      if (result.status === "disabled" || result.enabled === false) {
        showSnackbar("Mirage Shield 未启用，SHELTER 模式未执行", "warning");
      } else {
        showSnackbar(
          `已进入 SHELTER 模式：${reason}`,
          "warning",
          asText(result.deterrenceMessage)
        );
      }
      setShelterDialog({ open: false, reason: "", source: "shield" });
      await onRefresh?.({ silent: true });
    } catch (requestError) {
      const message = requestError.message || "进入 SHELTER 模式失败";
      setShelterError(message);
      showSnackbar(message, "error");
    } finally {
      setShelterBusy(false);
    }
  }

  async function runQuickAction(action) {
    if (action === "shield-shelter") {
      openShelterDialog("quick");
      return;
    }
    setQuickBusy(action);
    try {
      const result = asRecord(
        await apiFetch("/api/console/quick-action", {
          method: "POST",
          body: { action, reason: `console-${action}` }
        })
      );
      if (result.status === "failed" || result.status === "error") {
        showSnackbar(asText(result.message, `快捷操作 ${action} 执行失败`), "error");
      } else if (action === "backup-now") {
        const backup = asRecord(result.backup);
        showSnackbar(
          "立即备份已触发",
          "success",
          asText(backup.summary || backup.path || backup.name || backup.message, "")
        );
      } else if (action === "shield-mirage") {
        showSnackbar(
          `Mirage Shield 已切换至 ${asText(result.mode, "MIRAGE")}`,
          "success",
          asText(result.deterrenceMessage)
        );
      } else {
        showSnackbar(`快捷操作 ${action} 已完成`, "success");
      }
      await onRefresh?.({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || `快捷操作 ${action} 失败`, "error");
    } finally {
      setQuickBusy(null);
    }
  }

  if (loading && !overview) {
    return (
      <div className="page">
        <LoadingState label="正在加载总览数据…" />
      </div>
    );
  }

  if (error && !overview) {
    return (
      <div className="page">
        <Card>
          <ErrorState
            title="总览数据加载失败"
            message={error}
            onRetry={() => onRefresh?.()}
          />
        </Card>
      </div>
    );
  }

  return (
    <div className="page overview-page">
      {error ? (
        <div className="inline-alert inline-alert--warning" role="alert">
          <SeverityBadge level="warning" icon="warning">刷新失败</SeverityBadge>
          <span>{error}（当前展示最近一次成功获取的数据）</span>
          <Button variant="text" size="sm" icon="refresh" onClick={() => onRefresh?.()}>重试</Button>
        </div>
      ) : null}

      {/* KPI 指标行 */}
      <section className="kpi-grid" aria-label="核心运行指标">
        <KpiCard icon="speed" label="TPS" value={formatNumber(metrics.tps, 2)} unit="/ 20" tone={tpsTone} hint={tps >= 18 ? "满速运行" : tps >= 15 ? "轻微掉刻" : "明显卡顿"} loading={loading && !overview} />
        <KpiCard icon="memory" label="CPU" value={formatPercent(metrics.cpuUsage)} tone={cpuTone} hint={`tick ${formatNumber(metrics.tickTime, 1)} ms`} loading={loading && !overview} />
        <KpiCard icon="memory" label="内存" value={formatPercent(metrics.memoryUsage)} tone={memoryTone} hint={`连接 ${asNumber(metrics.connections, 0)}`} loading={loading && !overview} />
        <KpiCard icon="people" label="在线玩家" value={formatNumber(metrics.onlinePlayers, 0)} unit="人" tone="primary" hint={server.processRunning ? "服务端进程运行中" : "服务端进程未检测到"} loading={loading && !overview} />
        <KpiCard icon="shield" label="风险分" value={formatNumber(riskScore, 0)} unit="/ 100" tone={riskTone} hint={`内核热 ${formatNumber(kernelHeat, 0)}`} loading={loading && !overview} />
        <KpiCard
          icon="smart_toy"
          label="在线 Agent"
          value={agentsSummary.online === null ? "—" : formatNumber(agentsSummary.online, 0)}
          unit={agentsSummary.total !== null ? `/ ${agentsSummary.total}` : ""}
          tone={agentsSummary.online > 0 ? "tertiary" : "unknown"}
          hint={agentsError ? "Agent 统计获取失败" : "已连接 Minecraft / ACP Agent"}
        />
      </section>

      {/* Mirage Shield 主面板 */}
      <Card className="shield-panel">
        <div className="shield-panel__main">
          <div className="shield-panel__head">
            <div>
              <div className="eyebrow-row">
                <span className="eyebrow">MIRAGE SHIELD</span>
                <SeverityBadge level={shieldEnabled ? "success" : "unknown"} icon={shieldEnabled ? "shield" : "info"}>
                  {shieldEnabled ? "护盾已启用" : "护盾已禁用"}
                </SeverityBadge>
              </div>
              <h2 className="shield-panel__mode">{currentMode}</h2>
              <div className="shield-panel__chips">
                <Chip tone="primary" icon="shield">当前模式 {currentMode}</Chip>
                <Chip tone="secondary" icon="auto_awesome">推荐模式 {recommendedMode}</Chip>
                {data.timestamp ? <Chip tone="neutral">更新于 {timeAgo(data.timestamp)}</Chip> : null}
              </div>
            </div>
            <div className="shield-panel__status">
              <span className="shield-panel__status-label">威胁等级</span>
              <SeverityBadge level={riskTone}>
                {riskScore >= 85 ? "严重" : riskScore >= 60 ? "高" : riskScore >= 30 ? "中" : "低"} · {riskScore}
              </SeverityBadge>
            </div>
          </div>
          <div className="notice-quote">
            <span className="notice-quote__icon" aria-hidden="true">“</span>
            <p>{deterrenceMessage || "当前没有新的威慑消息；护盾将在检测到高风险来源时生成告警通告。"}</p>
          </div>
          {lastTransition.mode ? (
            <p className="shield-panel__last">
              最近切换：<strong>{asText(lastTransition.mode)}</strong>
              {" · "}{asText(lastTransition.reason, "未记录原因")}
              {" · "}{timeAgo(lastTransition.timestamp)}
            </p>
          ) : null}
        </div>

        <div className="shield-panel__side">
          <div className="shield-meters">
            <div className="meter-row">
              <div className="meter-row__head">
                <span>风险分 Risk</span>
                <strong className="mono">{formatNumber(riskScore, 0)} / 100</strong>
              </div>
              <LinearProgress value={riskScore} tone={riskTone} label="风险分" />
            </div>
            <div className="meter-row">
              <div className="meter-row__head">
                <span>内核热 Kernel Heat</span>
                <strong className="mono">{formatNumber(kernelHeat, 0)} / 100</strong>
              </div>
              <LinearProgress value={Math.min(100, kernelHeat)} tone={kernelHeat >= 60 ? "warning" : "tertiary"} label="内核热" />
            </div>
            <div className="meter-row">
              <div className="meter-row__head">
                <span>共振 Resonance</span>
                <strong className="mono">{formatNumber(kernelResonance, 0)} / 100</strong>
              </div>
              <LinearProgress value={Math.min(100, kernelResonance)} tone="primary" label="共振" />
            </div>
            {kernelEngine.heat !== undefined ? (
              <p className="shield-panel__meta muted">
                Kernel 最近脉冲热值：{asText(asRecord(asRecord(kernelEngine.lastPulse)).heat, asText(kernelEngine.heat))}
              </p>
            ) : null}
          </div>
          <div className="shield-actions" role="group" aria-label="Shield 模式切换">
            {SHIELD_MODES.map((mode) => {
              const variant =
                mode.id === "SHELTER" ? "danger" : mode.id === "MIRAGE" ? "filled" : mode.id === "FORTIFY" ? "tonal" : "outlined";
              return (
                <Button
                  key={mode.id}
                  variant={variant}
                  icon={mode.icon}
                  title={mode.hint}
                  loading={busyMode === mode.id}
                  disabled={Boolean(busyMode) || !shieldEnabled}
                  onClick={() => handleModeClick(mode.id)}
                >
                  {mode.label}
                </Button>
              );
            })}
          </div>
          {!shieldEnabled ? (
            <p className="shield-panel__disabled muted">Mirage Shield 在引擎配置中处于禁用状态，需先在引擎侧启用。</p>
          ) : null}
        </div>
      </Card>

      <div className="overview-grid">
        {/* 性能历史折线 */}
        <Card className="overview-grid__chart">
          <CardHeader
            icon="monitor_heart"
            title="性能历史"
            subtitle="TPS / CPU / 内存 / 在线玩家 · 客户端内存保留最近 120 个采样点"
          />
          <MetricHistoryChart history={history} maxPoints={120} />
        </Card>

        {/* 健康检查 */}
        <Card>
          <CardHeader
            icon="fact_check"
            title="健康检查"
            subtitle={healthRecord.status ? `引擎状态 ${asText(healthRecord.status)}` : "GET /api/health"}
            actions={
              <Button variant="text" size="sm" icon="refresh" loading={healthLoading} onClick={() => onRefreshHealth?.()}>
                刷新
              </Button>
            }
          />
          {healthLoading && !health ? (
            <LoadingState compact label="正在检查系统健康…" />
          ) : healthError && !health ? (
            <ErrorState compact title="健康检查失败" message={healthError} onRetry={() => onRefreshHealth?.()} />
          ) : !health ? (
            <EmptyState compact icon="inbox" title="尚无健康检查数据" description="点击刷新以获取引擎健康报告。" />
          ) : (
            <div className="health-panel">
              <div className="health-summary">
                <SeverityBadge level={healthStatusTone(healthRecord.status).level}>
                  {asText(healthRecord.status, "UNKNOWN")}
                </SeverityBadge>
                <span className="muted">
                  运行 {formatUptime(healthRecord.uptimeSeconds)} · v{asText(healthRecord.version, "—")}
                </span>
              </div>
              {healthError ? (
                <p className="inline-note inline-note--warning">刷新失败：{healthError}</p>
              ) : null}
              <ul className="health-list">
                {healthEntries.length === 0 ? (
                  <li className="muted">没有组件状态信息</li>
                ) : (
                  healthEntries.map(([name, component]) => {
                    const record = asRecord(component);
                    const tone = healthStatusTone(record.status);
                    return (
                      <li key={name} className="health-item">
                        <div className="health-item__head">
                          <span className="mono health-item__name">{name}</span>
                          <SeverityBadge level={tone.level}>{tone.label}</SeverityBadge>
                        </div>
                        {componentMeta(record) ? (
                          <span className="health-item__meta muted">{componentMeta(record)}</span>
                        ) : null}
                      </li>
                    );
                  })
                )}
              </ul>
              {healthSystem.heapMaxMB ? (
                <div className="health-system mono">
                  <span>Heap {asNumber(healthSystem.heapUsedMB)}/{asNumber(healthSystem.heapMaxMB)} MB</span>
                  {healthSystem.processCpuLoad !== undefined ? (
                    <span>进程 CPU {formatPercent(healthSystem.processCpuLoad)}</span>
                  ) : null}
                  {healthSystem.javaVersion ? <span>Java {asText(healthSystem.javaVersion)}</span> : null}
                </div>
              ) : null}
            </div>
          )}
        </Card>

        {/* 最近审计 */}
        <Card className="overview-grid__audit">
          <CardHeader
            icon="fact_check"
            title="最近审计"
            subtitle="安全事件 / 网络事件 / 护盾切换 / 活动告警"
            actions={
              <Button variant="text" size="sm" iconAfter="chevron_right" onClick={() => onNavigate?.("audit")}>
                查看全部
              </Button>
            }
          />
          {auditRows.length === 0 ? (
            <EmptyState compact icon="inbox" title="暂无审计记录" description="引擎尚未产生安全审计事件。" />
          ) : (
            <ul className="recent-audit-list">
              {auditRows.map((item) => (
                <li key={item.id} className="recent-audit-item">
                  <div className="recent-audit-item__top">
                    <SeverityBadge level={item.severity}>{item.kindLabel}</SeverityBadge>
                    <Chip tone="neutral" mono>{item.primary}</Chip>
                    <span className="recent-audit-item__time muted">{timeAgo(item.time || item.rawTime)}</span>
                  </div>
                  <div className="recent-audit-item__body">
                    <strong>{item.category} · {item.action}</strong>
                    {item.details ? <p>{item.details}</p> : null}
                  </div>
                </li>
              ))}
            </ul>
          )}
        </Card>

        {/* 快捷操作 */}
        <Card>
          <CardHeader
            icon="bolt"
            title="快捷操作"
            subtitle="经 /api/console/quick-action 执行受控动作"
          />
          <div className="quick-actions">
            <Button
              variant="tonal"
              icon="save"
              loading={quickBusy === "backup-now"}
              disabled={Boolean(quickBusy)}
              onClick={() => runQuickAction("backup-now")}
            >
              立即备份
            </Button>
            <Button
              variant="filled"
              icon="auto_awesome"
              loading={quickBusy === "shield-mirage"}
              disabled={Boolean(quickBusy)}
              onClick={() => runQuickAction("shield-mirage")}
            >
              进入 MIRAGE
            </Button>
            <Button
              variant="danger"
              icon="warning"
              loading={quickBusy === "shield-shelter"}
              disabled={Boolean(quickBusy)}
              onClick={() => runQuickAction("shield-shelter")}
            >
              进入 SHELTER
            </Button>
          </div>
          <div className="quick-notes">
            <p><strong>备份</strong>：触发引擎计划备份流程，生成服务端快照。</p>
            <p><strong>MIRAGE</strong>：提升防御等级并对高风险来源启用挑战与限速。</p>
            <p><strong>SHELTER</strong>：最高级别隔离，需要确认原因并会触发白名单锁定与自愈。</p>
          </div>
          {server.workingDir ? (
            <div className="quick-meta">
              <span className="muted">服务端目录</span>
              <code className="mono">{asText(server.workingDir)}</code>
            </div>
          ) : null}
        </Card>
      </div>

      {/* SHELTER 二次确认对话框 */}
      <Dialog
        open={shelterDialog.open}
        title="确认进入 SHELTER 模式"
        subtitle="SHELTER 是最强隔离模式，将阻断高风险来源并可能启用白名单锁定。"
        icon="warning"
        tone="error"
        size="sm"
        onClose={() => {
          if (!shelterBusy) setShelterDialog({ open: false, reason: "", source: "shield" });
        }}
        actions={
          <>
            <Button
              variant="text"
              disabled={shelterBusy}
              onClick={() => setShelterDialog({ open: false, reason: "", source: "shield" })}
            >
              取消
            </Button>
            <Button variant="danger" icon="warning" loading={shelterBusy} onClick={confirmShelter}>
              确认进入 SHELTER
            </Button>
          </>
        }
      >
        <div className="dialog-form">
          <Field
            label="进入 SHELTER 的原因"
            htmlFor="shelter-reason"
            required
            error={shelterError}
            hint="原因会写入护盾切换审计记录，建议说明触发事件或告警编号。"
          >
            <textarea
              id="shelter-reason"
              className="text-input text-input--textarea"
              rows={3}
              value={shelterDialog.reason}
              placeholder="例如：检测到持续 DDoS 攻击，手动进入隔离模式"
              onChange={(event) => {
                setShelterDialog((current) => ({ ...current, reason: event.target.value }));
                if (shelterError) setShelterError("");
              }}
              disabled={shelterBusy}
            />
          </Field>
          <ul className="dialog-warning-list">
            <li>将提升防御等级并阻断高风险来源的流量。</li>
            <li>可能触发白名单锁定、服务端备份与自愈周期。</li>
            <li>请确认已评估对正常玩家的影响。</li>
          </ul>
        </div>
      </Dialog>
    </div>
  );
}
