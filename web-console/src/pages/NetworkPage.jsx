import { useCallback, useEffect, useState } from "react";
import { apiFetch, buildQuery } from "../api/client.js";
import { useConsole } from "../state/ConsoleContext.jsx";
import { Card, CardHeader } from "../components/Card.jsx";
import { Button } from "../components/Button.jsx";
import { Chip } from "../components/Chip.jsx";
import { SeverityBadge } from "../components/SeverityBadge.jsx";
import { LinearProgress } from "../components/LinearProgress.jsx";
import { DataTable } from "../components/DataTable.jsx";
import { Dialog } from "../components/Dialog.jsx";
import { Field } from "../components/FormControls.jsx";
import { CodeBlock } from "../components/CodeBlock.jsx";
import { LoadingState, ErrorState, EmptyState } from "../components/StateViews.jsx";
import {
  asRecord,
  asArray,
  asText,
  asNumber,
  scoreSeverity,
  formatDateTime
} from "../utils/format.js";

/** 风险级别映射为 SeverityBadge 级别与中文说明。 */
function riskLevelMeta(level) {
  const text = asText(level, "low").toLowerCase();
  if (text === "critical") return { level: "critical", label: "critical · 严重" };
  if (text === "high") return { level: "critical", label: "high · 高" };
  if (text === "medium") return { level: "warning", label: "medium · 中" };
  return { level: "success", label: `${text || "low"} · 低` };
}

/** IP 风险详情面板，供查询结果与列表复用。 */
function IpSummary({ record, compact = false }) {
  const data = asRecord(record);
  const score = asNumber(data.riskScore, 0);
  const meta = riskLevelMeta(data.riskLevel);
  const reasons = asArray(data.reasons).map((reason) => asText(reason));
  const metadata = asRecord(data.metadata);
  return (
    <div className={`ip-summary ${compact ? "ip-summary--compact" : ""}`.trim()}>
      <div className="ip-summary__head">
        <span className="mono ip-summary__ip">{asText(data.ip, "—")}</span>
        <SeverityBadge level={meta.level}>{meta.label}</SeverityBadge>
        <SeverityBadge level={scoreSeverity(score)}>风险分 {score}</SeverityBadge>
        {data.blocked ? <Chip tone="critical" icon="shield">已封禁</Chip> : null}
        {data.quarantined ? <Chip tone="warning" icon="warning">已隔离</Chip> : <Chip tone="neutral">未隔离</Chip>}
      </div>
      <LinearProgress value={score} tone={scoreSeverity(score)} label="IP 风险分" />
      {reasons.length > 0 ? (
        <div className="chip-row">
          {reasons.map((reason, index) => (
            <Chip key={`${reason}-${index}`} tone="secondary">{reason}</Chip>
          ))}
        </div>
      ) : (
        <p className="muted">未记录风险原因</p>
      )}
      {!compact && Object.keys(metadata).length > 0 ? (
        <CodeBlock title="metadata" code={metadata} maxHeight={180} />
      ) : null}
    </div>
  );
}

export default function NetworkPage() {
  const { showSnackbar, refreshKey } = useConsole();
  const [offenders, setOffenders] = useState(null);
  const [offendersLoading, setOffendersLoading] = useState(true);
  const [offendersError, setOffendersError] = useState("");
  const [incidents, setIncidents] = useState(null);
  const [incidentsLoading, setIncidentsLoading] = useState(true);
  const [incidentsError, setIncidentsError] = useState("");

  const [ipInput, setIpInput] = useState("");
  const [lookupBusy, setLookupBusy] = useState(false);
  const [lookupResult, setLookupResult] = useState(null);
  const [lookupError, setLookupError] = useState("");
  const [lookupElapsed, setLookupElapsed] = useState(null);
  const [lookupAt, setLookupAt] = useState(null);

  const [actionDialog, setActionDialog] = useState({ open: false, action: "quarantine", ip: "", reason: "" });
  const [actionError, setActionError] = useState("");
  const [actionBusy, setActionBusy] = useState(false);

  const loadOffenders = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setOffendersLoading(true);
    try {
      const result = asRecord(await apiFetch("/api/security/network/offenders?limit=20"));
      setOffenders({ count: asNumber(result.count, 0), items: asArray(result.items).map((item) => asRecord(item)) });
      setOffendersError("");
    } catch (requestError) {
      setOffendersError(requestError.message || "高风险 IP 列表加载失败");
      if (!silent) setOffenders(null);
    } finally {
      setOffendersLoading(false);
    }
  }, []);

  const loadIncidents = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setIncidentsLoading(true);
    try {
      const result = asRecord(await apiFetch("/api/security/network/incidents?limit=20"));
      setIncidents({ count: asNumber(result.count, 0), items: asArray(result.items).map((item) => asRecord(item)) });
      setIncidentsError("");
    } catch (requestError) {
      setIncidentsError(requestError.message || "网络事件列表加载失败");
      if (!silent) setIncidents(null);
    } finally {
      setIncidentsLoading(false);
    }
  }, []);

  const refreshAll = useCallback(
    ({ silent = false } = {}) => {
      loadOffenders({ silent });
      loadIncidents({ silent });
    },
    [loadOffenders, loadIncidents]
  );

  useEffect(() => {
    refreshAll();
  }, [refreshAll]);

  useEffect(() => {
    if (refreshKey === 0) return;
    refreshAll({ silent: true });
  }, [refreshKey, refreshAll]);

  async function lookupIp(rawIp) {
    const ip = asText(rawIp).trim();
    if (!ip) {
      setLookupError("请输入要查询的 IP 地址");
      return;
    }
    setLookupBusy(true);
    setLookupError("");
    const started = performance.now();
    try {
      const result = asRecord(
        await apiFetch(`/api/security/network/ip?ip=${encodeURIComponent(ip)}`)
      );
      if (result.status === "invalid") {
        setLookupError(asText(result.message, "IP 地址无效"));
        setLookupResult(null);
      } else {
        setLookupResult(result);
        setIpInput(ip);
      }
      setLookupElapsed(Math.round(performance.now() - started));
      setLookupAt(Date.now());
    } catch (requestError) {
      const message = requestError.message || "IP 查询失败";
      setLookupError(message);
      setLookupResult(null);
      showSnackbar(message, "error");
    } finally {
      setLookupBusy(false);
    }
  }

  function openActionDialog(action, ip) {
    setActionError("");
    setActionDialog({ open: true, action, ip: asText(ip), reason: "" });
  }

  async function confirmAction() {
    const reason = actionDialog.reason.trim();
    const ip = actionDialog.ip.trim();
    if (!ip) {
      setActionError("IP 不能为空");
      return;
    }
    if (!reason) {
      setActionError("请填写操作原因");
      return;
    }
    const isQuarantine = actionDialog.action === "quarantine";
    setActionBusy(true);
    setActionError("");
    try {
      const query = buildQuery({ ip, reason, actor: "web-console" });
      const path = `/api/security/network/${isQuarantine ? "quarantine" : "release"}${query}`;
      const result = asRecord(await apiFetch(path, { method: "POST" }));
      if (result.status === "invalid") {
        const message = asText(result.message, "IP 地址无效");
        setActionError(message);
        showSnackbar(message, "error");
        return;
      }
      const status = asText(result.status, isQuarantine ? "quarantined" : "released");
      showSnackbar(
        isQuarantine
          ? `IP ${ip} 已隔离`
          : status === "not-quarantined"
            ? `IP ${ip} 当前未被隔离，已执行释放`
            : `IP ${ip} 已释放`,
        isQuarantine ? "warning" : "success",
        `status: ${status}`
      );
      // 隔离/释放接口返回最新的 inspectIP 结果，可直接刷新查询面板。
      setLookupResult({
        ...result,
        status: undefined,
        quarantine: undefined,
        releasedQuarantine: undefined
      });
      setIpInput(ip);
      setLookupAt(Date.now());
      setLookupElapsed(null);
      setActionDialog({ open: false, action: "quarantine", ip: "", reason: "" });
      await Promise.all([loadOffenders({ silent: true }), loadIncidents({ silent: true })]);
    } catch (requestError) {
      const message = requestError.message || "操作失败";
      setActionError(message);
      showSnackbar(message, "error");
    } finally {
      setActionBusy(false);
    }
  }

  const offenderItems = offenders?.items || [];
  const incidentItems = incidents?.items || [];

  const offenderColumns = [
    {
      key: "ip",
      label: "IP 地址",
      render: (row) => (
        <div className="cell-stack">
          <span className="mono cell-primary">{asText(row.ip, "—")}</span>
          <span className="cell-secondary">
            {row.quarantined ? <SeverityBadge level="warning">已隔离</SeverityBadge> : null}{' '}
            {row.blocked ? <SeverityBadge level="critical">已封禁</SeverityBadge> : null}
          </span>
        </div>
      )
    },
    {
      key: "riskScore",
      label: "风险分",
      width: "160px",
      render: (row) => {
        const score = asNumber(row.riskScore, 0);
        return (
          <div className="score-cell">
            <SeverityBadge level={scoreSeverity(score)}>{score}</SeverityBadge>
            <LinearProgress value={score} tone={scoreSeverity(score)} label="风险分" />
          </div>
        );
      }
    },
    {
      key: "riskLevel",
      label: "风险级别",
      render: (row) => {
        const meta = riskLevelMeta(row.riskLevel);
        return <SeverityBadge level={meta.level}>{meta.label}</SeverityBadge>;
      }
    },
    {
      key: "reasons",
      label: "风险原因",
      render: (row) => {
        const reasons = asArray(row.reasons).map((reason) => asText(reason)).filter(Boolean);
        if (!reasons.length) return <span className="muted">—</span>;
        return (
          <div className="chip-wrap">
            {reasons.slice(0, 4).map((reason, index) => (
              <Chip key={`${reason}-${index}`} tone="secondary">{reason}</Chip>
            ))}
            {reasons.length > 4 ? <Chip tone="neutral">+{reasons.length - 4}</Chip> : null}
          </div>
        );
      }
    },
    {
      key: "actions",
      label: "操作",
      align: "right",
      render: (row) => {
        const ip = asText(row.ip);
        return (
          <div className="row-actions">
            <Button variant="text" size="sm" icon="search" onClick={() => lookupIp(ip)}>查询</Button>
            {row.quarantined ? (
              <Button variant="outlined" size="sm" icon="check_circle" onClick={() => openActionDialog("release", ip)}>释放</Button>
            ) : (
              <Button variant="tonal" size="sm" icon="shield" onClick={() => openActionDialog("quarantine", ip)}>隔离</Button>
            )}
          </div>
        );
      }
    }
  ];

  const incidentColumns = [
    {
      key: "timestamp",
      label: "时间",
      width: "170px",
      mono: true,
      render: (row) => <span title={formatDateTime(row.timestamp)}>{formatDateTime(row.timestamp)}</span>
    },
    { key: "source", label: "来源", render: (row) => <Chip tone="secondary" mono>{asText(row.source, "—")}</Chip> },
    {
      key: "ip",
      label: "IP 地址",
      mono: true,
      render: (row) => (
        <button type="button" className="link-button mono" onClick={() => lookupIp(row.ip)} title="点击查询该 IP">
          {asText(row.ip, "—")}
        </button>
      )
    },
    { key: "type", label: "类型", render: (row) => asText(row.type, "—") },
    { key: "details", label: "详情", render: (row) => <span className="cell-wrap">{asText(row.details, "—")}</span> },
    {
      key: "riskScore",
      label: "风险分",
      align: "right",
      render: (row) => (
        <SeverityBadge level={scoreSeverity(row.riskScore)}>{asNumber(row.riskScore, 0)}</SeverityBadge>
      )
    },
    {
      key: "actions",
      label: "操作",
      align: "right",
      render: (row) => (
        <Button
          variant="tonal"
          size="sm"
          icon="shield"
          onClick={() => openActionDialog("quarantine", row.ip)}
        >
          隔离
        </Button>
      )
    }
  ];

  return (
    <div className="page network-page">
      {/* IP 查询 */}
      <Card>
        <CardHeader
          icon="search"
          title="IP 态势查询"
          subtitle="GET /api/security/network/ip?ip= · 查看指定 IP 的综合风险评分、封禁/隔离状态与判定原因"
        />
        <form
          className="ip-lookup-form"
          onSubmit={(event) => {
            event.preventDefault();
            lookupIp(ipInput);
          }}
        >
          <Field label="IP 地址" htmlFor="network-ip-input" className="ip-lookup-form__field">
            <input
              id="network-ip-input"
              className="text-input mono"
              type="text"
              value={ipInput}
              placeholder="例如 203.0.113.10"
              onChange={(event) => {
                setIpInput(event.target.value);
                if (lookupError) setLookupError("");
              }}
              disabled={lookupBusy}
            />
          </Field>
          <Button type="submit" variant="filled" icon="search" loading={lookupBusy}>
            查询 IP
          </Button>
          {lookupResult ? (
            <Button
              variant="outlined"
              icon={lookupResult.quarantined ? "check_circle" : "shield"}
              onClick={() => openActionDialog(lookupResult.quarantined ? "release" : "quarantine", lookupResult.ip || ipInput)}
            >
              {lookupResult.quarantined ? "释放该 IP" : "隔离该 IP"}
            </Button>
          ) : null}
        </form>
        {lookupError ? (
          <div className="inline-alert inline-alert--error" role="alert">
            <SeverityBadge level="critical">查询失败</SeverityBadge>
            <span>{lookupError}</span>
          </div>
        ) : null}
        {lookupResult ? (
          <div className="ip-lookup-result">
            <div className="ip-lookup-result__meta muted">
              最近查询 · {formatDateTime(lookupAt || Date.now())}
              {lookupElapsed !== null ? ` · 耗时 ${lookupElapsed} ms` : ""}
            </div>
            <IpSummary record={lookupResult} />
          </div>
        ) : !lookupError ? (
          <p className="muted ip-lookup-hint">输入 IP 地址后点击查询，或从下方风险列表 / 网络事件中直接点击 IP 或“查询”。</p>
        ) : null}
      </Card>

      <div className="two-column-grid two-column-grid--wide-left">
        {/* 高风险 IP */}
        <Card>
          <CardHeader
            icon="shield"
            title="高风险 IP（Offenders）"
            subtitle="GET /api/security/network/offenders?limit=20"
            actions={
              <>
                <Chip tone="neutral">共 {offenders?.count ?? offenderItems.length}</Chip>
                <Button
                  variant="text"
                  size="sm"
                  icon="refresh"
                  loading={offendersLoading && Boolean(offenders)}
                  onClick={() => loadOffenders()}
                >
                  刷新
                </Button>
              </>
            }
          />
          {offendersError && offenders ? (
            <div className="inline-alert inline-alert--warning" role="alert">
              <SeverityBadge level="warning">刷新失败</SeverityBadge>
              <span>{offendersError}</span>
            </div>
          ) : null}
          {offendersLoading && !offenders ? (
            <LoadingState label="正在加载高风险 IP…" />
          ) : offendersError && !offenders ? (
            <ErrorState title="高风险 IP 加载失败" message={offendersError} onRetry={() => loadOffenders()} />
          ) : offenderItems.length === 0 ? (
            <EmptyState icon="shield" title="暂无高风险 IP" description="当前网络威胁融合未发现需要关注的高风险来源。" />
          ) : (
            <DataTable
              dense
              columns={offenderColumns}
              rows={offenderItems}
              rowKey={(row, index) => `${asText(row.ip, "ip")}-${index}`}
              ariaLabel="高风险 IP 列表"
            />
          )}
        </Card>

        {/* 网络事件 */}
        <Card>
          <CardHeader
            icon="public"
            title="近期网络事件（Incidents）"
            subtitle="GET /api/security/network/incidents?limit=20"
            actions={
              <>
                <Chip tone="neutral">共 {incidents?.count ?? incidentItems.length}</Chip>
                <Button
                  variant="text"
                  size="sm"
                  icon="refresh"
                  loading={incidentsLoading && Boolean(incidents)}
                  onClick={() => loadIncidents()}
                >
                  刷新
                </Button>
              </>
            }
          />
          {incidentsError && incidents ? (
            <div className="inline-alert inline-alert--warning" role="alert">
              <SeverityBadge level="warning">刷新失败</SeverityBadge>
              <span>{incidentsError}</span>
            </div>
          ) : null}
          {incidentsLoading && !incidents ? (
            <LoadingState label="正在加载网络事件…" />
          ) : incidentsError && !incidents ? (
            <ErrorState title="网络事件加载失败" message={incidentsError} onRetry={() => loadIncidents()} />
          ) : incidentItems.length === 0 ? (
            <EmptyState icon="public" title="暂无网络事件" description="近期未检测到 DDoS、端口扫描、入侵或异常报文事件。" />
          ) : (
            <DataTable
              dense
              columns={incidentColumns}
              rows={incidentItems}
              rowKey={(row, index) => `${asText(row.source, "src")}-${asText(row.ip, "ip")}-${asText(row.timestamp, index)}-${index}`}
              ariaLabel="网络事件列表"
            />
          )}
        </Card>
      </div>

      {/* 隔离/释放原因确认 */}
      <Dialog
        open={actionDialog.open}
        title={actionDialog.action === "quarantine" ? "隔离 IP 地址" : "释放 IP 地址"}
        subtitle={actionDialog.ip}
        icon={actionDialog.action === "quarantine" ? "shield" : "check_circle"}
        tone={actionDialog.action === "quarantine" ? "error" : "default"}
        size="sm"
        onClose={() => {
          if (!actionBusy) setActionDialog({ open: false, action: "quarantine", ip: "", reason: "" });
        }}
        actions={
          <>
            <Button
              variant="text"
              disabled={actionBusy}
              onClick={() => setActionDialog({ open: false, action: "quarantine", ip: "", reason: "" })}
            >
              取消
            </Button>
            <Button
              variant={actionDialog.action === "quarantine" ? "danger" : "filled"}
              icon={actionDialog.action === "quarantine" ? "shield" : "check_circle"}
              loading={actionBusy}
              onClick={confirmAction}
            >
              {actionDialog.action === "quarantine" ? "确认隔离" : "确认释放"}
            </Button>
          </>
        }
      >
        <div className="dialog-form">
          <Field
            label="操作原因（reason）"
            htmlFor="network-action-reason"
            required
            error={actionError}
            hint={
              actionDialog.action === "quarantine"
                ? "隔离会将该 IP 加入封禁与防火墙黑名单，并写入网络事件记录。"
                : "释放会从封禁、黑名单与隔离列表移除该 IP。"
            }
          >
            <textarea
              id="network-action-reason"
              className="text-input text-input--textarea"
              rows={3}
              value={actionDialog.reason}
              placeholder={actionDialog.action === "quarantine" ? "例如：持续端口扫描与异常报文" : "例如：确认为误报或攻击已停止"}
              onChange={(event) => {
                setActionDialog((current) => ({ ...current, reason: event.target.value }));
                if (actionError) setActionError("");
              }}
              disabled={actionBusy}
            />
          </Field>
        </div>
      </Dialog>
    </div>
  );
}
