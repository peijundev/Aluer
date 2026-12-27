import { useCallback, useEffect, useState } from "react";
import { apiFetch } from "../api/client.js";
import { useConsole } from "../state/ConsoleContext.jsx";
import { Card, CardHeader } from "../components/Card.jsx";
import { Button } from "../components/Button.jsx";
import { Chip } from "../components/Chip.jsx";
import { SeverityBadge } from "../components/SeverityBadge.jsx";
import { LinearProgress } from "../components/LinearProgress.jsx";
import { LoadingState, ErrorState, EmptyState } from "../components/StateViews.jsx";
import { asRecord, asArray, asText, asNumber, scoreSeverity } from "../utils/format.js";

/** 模块信号值到语义级别的映射，与旧控制台阈值保持一致。 */
function signalTone(signal) {
  const score = asNumber(signal, 0);
  if (score >= 85) return "critical";
  if (score >= 60) return "warning";
  if (score >= 25) return "info";
  return "success";
}

function statusChipTone(status) {
  const text = asText(status).toUpperCase();
  if (/FAIL|ERROR|DOWN|OFFLINE/.test(text)) return "critical";
  if (/DRY|WARN|QUEUE/.test(text)) return "warning";
  if (/ACTIVE|ONLINE|TRUE|HIGH|MIRAGE|FORTIFY|SHELTER/.test(text)) return "primary";
  return "secondary";
}

export default function ModulesPage() {
  const { refreshKey } = useConsole();
  const [modules, setModules] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");

  const loadModules = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setLoading(true);
    try {
      const result = await apiFetch("/api/console/modules");
      setModules(asArray(result).map((item) => asRecord(item)));
      setError("");
    } catch (requestError) {
      setError(requestError.message || "模块目录加载失败");
      if (!silent) setModules(null);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    loadModules();
  }, [loadModules]);

  useEffect(() => {
    if (refreshKey === 0) return;
    loadModules({ silent: true });
  }, [refreshKey, loadModules]);

  const items = modules || [];
  const alertCount = items.filter((item) => ["critical", "warning"].includes(signalTone(item.signal))).length;

  return (
    <div className="page">
      <Card>
        <CardHeader
          icon="grid_view"
          title="模块"
          subtitle="GET /api/console/modules · 引擎已注册的安全与运维能力模块及其实时信号"
          actions={
            <>
              <Chip tone={alertCount ? "warning" : "success"} icon={alertCount ? "warning" : "check_circle"}>
                {alertCount ? `${alertCount} 个高信号模块` : "全部信号平稳"}
              </Chip>
              <Chip tone="neutral">共 {items.length} 个模块</Chip>
              <Button
                variant="outlined"
                size="sm"
                icon="refresh"
                loading={loading && Boolean(modules)}
                onClick={() => loadModules()}
              >
                刷新
              </Button>
            </>
          }
        />
        {error && modules ? (
          <div className="inline-alert inline-alert--warning" role="alert">
            <SeverityBadge level="warning">刷新失败</SeverityBadge>
            <span>{error}（显示上次数据）</span>
          </div>
        ) : null}
        {loading && !modules ? (
          <LoadingState label="正在加载模块目录…" />
        ) : error && !modules ? (
          <ErrorState title="模块目录加载失败" message={error} onRetry={() => loadModules()} />
        ) : items.length === 0 ? (
          <EmptyState icon="grid_view" title="暂无模块" description="引擎尚未注册可展示的功能模块。" />
        ) : (
          <div className="module-grid">
            {items.map((module, index) => {
              const id = asText(module.id, `module-${index}`);
              const signal = asNumber(module.signal, 0);
              const tone = signalTone(signal);
              return (
                <article key={id} className={`module-card module-card--${tone}`}>
                  <div className="module-card__head">
                    <div>
                      <h3 className="module-card__name">{asText(module.name, id)}</h3>
                      <span className="mono module-card__id">{id}</span>
                    </div>
                    <Chip tone={statusChipTone(module.status)} mono>{asText(module.status, "UNKNOWN")}</Chip>
                  </div>
                  <p className="module-card__summary">{asText(module.summary, "暂无模块说明")}</p>
                  <div className="module-card__signal">
                    <div className="module-card__signal-head">
                      <span className="muted">信号强度</span>
                      <SeverityBadge level={tone}>{signal} / 100</SeverityBadge>
                    </div>
                    <LinearProgress value={Math.min(100, Math.max(0, signal))} tone={tone} label={`${asText(module.name, id)} 信号`} />
                  </div>
                </article>
              );
            })}
          </div>
        )}
      </Card>
    </div>
  );
}
