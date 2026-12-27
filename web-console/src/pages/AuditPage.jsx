import { useCallback, useDeferredValue, useEffect, useMemo, useState } from "react";
import { apiFetch } from "../api/client.js";
import { useConsole } from "../state/ConsoleContext.jsx";
import { Card, CardHeader } from "../components/Card.jsx";
import { Button } from "../components/Button.jsx";
import { Chip } from "../components/Chip.jsx";
import { SeverityBadge } from "../components/SeverityBadge.jsx";
import { DataTable } from "../components/DataTable.jsx";
import { Tabs } from "../components/Tabs.jsx";
import { Dialog } from "../components/Dialog.jsx";
import { CodeBlock } from "../components/CodeBlock.jsx";
import { LoadingState, ErrorState, EmptyState } from "../components/StateViews.jsx";
import { asRecord, formatDateTime } from "../utils/format.js";
import { AUDIT_KINDS, normalizeAuditFeed, filterAuditItems } from "../utils/audit.js";

/** 不同审计来源对应的色调，帮助快速区分事件类别（同时始终显示文字标签）。 */
const KIND_TONE = {
  event: "primary",
  network: "tertiary",
  shield: "secondary",
  alert: "critical"
};

export default function AuditPage() {
  const { refreshKey } = useConsole();
  const [data, setData] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [kind, setKind] = useState("all");
  const [keyword, setKeyword] = useState("");
  const deferredKeyword = useDeferredValue(keyword);
  const [detailItem, setDetailItem] = useState(null);

  const loadAudit = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setLoading(true);
    try {
      const result = asRecord(await apiFetch("/api/console/audit?limit=100"));
      setData(result);
      setError("");
    } catch (requestError) {
      setError(requestError.message || "审计数据加载失败");
      if (!silent) setData(null);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    loadAudit();
  }, [loadAudit]);

  useEffect(() => {
    if (refreshKey === 0) return;
    loadAudit({ silent: true });
  }, [refreshKey, loadAudit]);

  const normalized = useMemo(() => normalizeAuditFeed(data), [data]);

  // 先按关键字过滤全部数据，再计算各分类计数与分类过滤结果，保证标签数字与当前搜索一致。
  const keywordFiltered = useMemo(
    () => filterAuditItems(normalized.all, { kind: "all", keyword: deferredKeyword }),
    [normalized.all, deferredKeyword]
  );

  const kindCounts = useMemo(() => {
    const counts = { all: keywordFiltered.length, event: 0, network: 0, shield: 0, alert: 0 };
    for (const item of keywordFiltered) {
      counts[item.kind] = (counts[item.kind] || 0) + 1;
    }
    return counts;
  }, [keywordFiltered]);

  const visibleItems = useMemo(
    () => (kind === "all" ? keywordFiltered : keywordFiltered.filter((item) => item.kind === kind)),
    [keywordFiltered, kind]
  );

  const tabs = AUDIT_KINDS.map((entry) => ({
    id: entry.id,
    label: entry.label,
    count: kindCounts[entry.id] || 0
  }));

  const columns = [
    {
      key: "time",
      label: "时间",
      width: "176px",
      mono: true,
      render: (row) => (
        <span title={formatDateTime(row.time || row.rawTime)}>
          {formatDateTime(row.time || row.rawTime)}
        </span>
      )
    },
    {
      key: "kind",
      label: "分类",
      width: "150px",
      render: (row) => (
        <div className="cell-stack">
          <Chip tone={KIND_TONE[row.kind] || "neutral"}>{row.kindLabel}</Chip>
          <span className="mono cell-secondary">{row.category}</span>
        </div>
      )
    },
    {
      key: "primary",
      label: "主体",
      mono: true,
      render: (row) => <span className="cell-primary">{row.primary}</span>
    },
    {
      key: "action",
      label: "动作 / 类型",
      mono: true,
      render: (row) => row.action
    },
    {
      key: "details",
      label: "详情",
      render: (row) => <span className="cell-wrap">{row.details || "—"}</span>
    },
    {
      key: "severity",
      label: "级别",
      width: "120px",
      render: (row) => {
        const labelMap = { critical: "严重", warning: "警告", info: "信息", success: "正常", unknown: "未知" };
        return (
          <SeverityBadge level={row.severity}>
            {labelMap[row.severity] || row.severity}
            {row.riskScore !== null && row.riskScore !== undefined ? ` · ${row.riskScore}` : ""}
          </SeverityBadge>
        );
      }
    },
    {
      key: "actions",
      label: "操作",
      align: "right",
      width: "90px",
      render: (row) => (
        <Button variant="text" size="sm" icon="search" onClick={() => setDetailItem(row)}>
          详情
        </Button>
      )
    }
  ];

  return (
    <div className="page">
      <Card>
        <CardHeader
          icon="fact_check"
          title="审计"
          subtitle="GET /api/console/audit?limit=100 · 聚合安全审计事件、网络事件、护盾切换与活动告警"
          actions={
            <>
              <Chip tone="primary">审计事件 {normalized.events.length}</Chip>
              <Chip tone="tertiary">网络事件 {normalized.networkIncidents.length}</Chip>
              <Chip tone="secondary">护盾切换 {normalized.shieldTransitions.length}</Chip>
              <Chip tone={normalized.activeAlerts.length ? "critical" : "neutral"}>活动告警 {normalized.activeAlerts.length}</Chip>
              <Button
                variant="outlined"
                size="sm"
                icon="refresh"
                loading={loading && Boolean(data)}
                onClick={() => loadAudit()}
              >
                刷新
              </Button>
            </>
          }
        />

        {error && data ? (
          <div className="inline-alert inline-alert--warning" role="alert">
            <SeverityBadge level="warning">刷新失败</SeverityBadge>
            <span>{error}（显示上次数据）</span>
            <Button variant="text" size="sm" onClick={() => loadAudit()}>重试</Button>
          </div>
        ) : null}

        {loading && !data ? (
          <LoadingState label="正在加载审计数据…" />
        ) : error && !data ? (
          <ErrorState title="审计数据加载失败" message={error} onRetry={() => loadAudit()} />
        ) : (
          <>
            <div className="audit-toolbar">
              <Tabs tabs={tabs} value={kind} onChange={setKind} ariaLabel="审计分类切换" />
              <div className="search-field">
                <span className="search-field__icon" aria-hidden="true">
                  <svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor">
                    <path d="M15.5 14h-.79l-.28-.27A6.471 6.471 0 0016 9.5 6.5 6.5 0 109.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z" />
                  </svg>
                </span>
                <input
                  className="text-input search-field__input"
                  type="search"
                  value={keyword}
                  placeholder="按关键字过滤：IP、玩家、动作、分类、详情…"
                  aria-label="审计关键字过滤"
                  onChange={(event) => setKeyword(event.target.value)}
                />
                {keyword ? (
                  <button
                    type="button"
                    className="search-field__clear"
                    aria-label="清空关键字"
                    onClick={() => setKeyword("")}
                  >
                    ×
                  </button>
                ) : null}
              </div>
            </div>

            <div className="audit-summary-line muted">
              当前显示 <strong>{visibleItems.length}</strong> 条
              {deferredKeyword ? <>（关键字 “{deferredKeyword}”，搜索前共 {normalized.all.length} 条）</> : null}
              {normalized.all.length === 0 ? " · 引擎暂无审计记录" : null}
            </div>

            {normalized.all.length === 0 ? (
              <EmptyState
                icon="fact_check"
                title="暂无审计记录"
                description="安全审计事件、网络事件、护盾切换与活动告警产生后会汇总显示在这里。"
              />
            ) : visibleItems.length === 0 ? (
              <EmptyState
                icon="search"
                title="没有匹配的审计记录"
                description="可清空关键字或切换到其他分类查看。"
                action={<Button variant="outlined" icon="refresh" onClick={() => { setKeyword(""); setKind("all"); }}>重置过滤条件</Button>}
              />
            ) : (
              <DataTable
                dense
                columns={columns}
                rows={visibleItems}
                rowKey={(row, index) => `${row.id}-${index}`}
                ariaLabel="审计记录列表"
              />
            )}
          </>
        )}
      </Card>

      <Dialog
        open={Boolean(detailItem)}
        title="审计记录详情"
        subtitle={detailItem ? `${detailItem.kindLabel} · ${detailItem.category}` : ""}
        icon="fact_check"
        size="md"
        onClose={() => setDetailItem(null)}
        actions={<Button variant="text" onClick={() => setDetailItem(null)}>关闭</Button>}
      >
        {detailItem ? (
          <div className="audit-detail">
            <div className="detail-grid detail-grid--compact">
              <div className="detail-item"><span>时间</span><strong className="mono">{formatDateTime(detailItem.time || detailItem.rawTime)}</strong></div>
              <div className="detail-item"><span>分类</span><strong><Chip tone={KIND_TONE[detailItem.kind] || "neutral"}>{detailItem.kindLabel}</Chip></strong></div>
              <div className="detail-item"><span>子类别</span><strong className="mono">{detailItem.category}</strong></div>
              <div className="detail-item"><span>主体</span><strong className="mono">{detailItem.primary}</strong></div>
              <div className="detail-item"><span>动作 / 类型</span><strong className="mono">{detailItem.action}</strong></div>
              <div className="detail-item"><span>级别</span><strong><SeverityBadge level={detailItem.severity}>{detailItem.severity}</SeverityBadge></strong></div>
            </div>
            {detailItem.details ? <p className="audit-detail__text">{detailItem.details}</p> : null}
            <CodeBlock title="原始记录（raw）" code={detailItem.raw} maxHeight={320} />
          </div>
        ) : null}
      </Dialog>
    </div>
  );
}
