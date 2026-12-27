import { useCallback, useEffect, useMemo, useState } from "react";
import { apiFetch } from "../api/client.js";
import { useConsole } from "../state/ConsoleContext.jsx";
import { Card, CardHeader } from "../components/Card.jsx";
import { Button } from "../components/Button.jsx";
import { Chip } from "../components/Chip.jsx";
import { SeverityBadge } from "../components/SeverityBadge.jsx";
import { DataTable } from "../components/DataTable.jsx";
import { Tabs } from "../components/Tabs.jsx";
import { Dialog } from "../components/Dialog.jsx";
import { Field, Switch } from "../components/FormControls.jsx";
import { CodeBlock } from "../components/CodeBlock.jsx";
import { LoadingState, ErrorState, EmptyState } from "../components/StateViews.jsx";
import {
  asRecord,
  asArray,
  asText,
  asNumber,
  formatDateTime,
  formatDurationMs,
  timeAgo
} from "../utils/format.js";

/** 后端 HookPoint 枚举兜底列表；正常情况下优先使用 /api/hooks 返回的 points。 */
const FALLBACK_POINTS = [
  { id: "alert.analyze", title: "告警分析" },
  { id: "health.report", title: "健康报告" },
  { id: "autonomy.plan", title: "自治决策" },
  { id: "alert.autoAction", title: "自动处置建议" },
  { id: "custom.ask", title: "自定义问答" },
  { id: "diagnostics.test", title: "诊断测试" }
];

const SEVERITIES = ["info", "low", "medium", "high", "critical"];

const MODE_LABELS = {
  SUGGEST_ONLY: "SUGGEST_ONLY · 仅建议",
  AUTO_APPLY: "AUTO_APPLY · 自动执行"
};

/** 归一化触发点字符串，用于把枚举名（ALERT_ANALYZE）与 id（alert.analyze）对齐。 */
function normalizePointKey(value) {
  return asText(value).toLowerCase().replace(/[^a-z0-9]/g, "");
}

/** 解析 HookDefinition.point 的序列化结果并映射到 points 列表项。 */
function resolvePoint(rawPoint, points) {
  if (rawPoint && typeof rawPoint === "object") {
    const id = asText(rawPoint.id, "");
    const found = points.find((point) => point.id === id);
    return found || { id, title: asText(rawPoint.title, id) };
  }
  const raw = asText(rawPoint, "");
  const key = normalizePointKey(raw);
  const found = points.find((point) => normalizePointKey(point.id) === key || normalizePointKey(point.title) === key);
  return found || { id: raw, title: raw || "未知触发点" };
}

/** 空 Hook 编辑器默认值。 */
function emptyHookForm(pointId, modes) {
  return {
    id: "",
    name: "",
    point: pointId || "alert.analyze",
    enabled: true,
    agentId: "",
    promptTemplate: "",
    description: "",
    mode: modes.includes("SUGGEST_ONLY") ? "SUGGEST_ONLY" : modes[0] || "SUGGEST_ONLY",
    minConfidence: "0.88",
    minSeverity: "high",
    timeoutSeconds: "45",
    cooldownSeconds: "30",
    maxConcurrentRuns: "2"
  };
}

/** 把已有 Hook 定义转换为表单状态。 */
function hookToForm(hook, points, modes) {
  const record = asRecord(hook);
  const policy = asRecord(record.policy);
  const resolvedPoint = resolvePoint(record.point, points);
  const mode = asText(policy.mode, "SUGGEST_ONLY").toUpperCase();
  return {
    id: asText(record.id, ""),
    name: asText(record.name, ""),
    point: resolvedPoint.id,
    enabled: record.enabled !== false,
    agentId: asText(record.agentId, ""),
    promptTemplate: asText(record.promptTemplate, ""),
    description: asText(record.description, ""),
    mode: modes.some((item) => String(item).toUpperCase() === mode) ? mode : modes[0] || "SUGGEST_ONLY",
    minConfidence: String(asNumber(policy.minConfidenceForAutoApply, 0.88)),
    minSeverity: asText(policy.minSeverityForAutoApply, "high"),
    timeoutSeconds: String(asNumber(policy.timeoutSeconds, 45)),
    cooldownSeconds: String(asNumber(policy.cooldownSeconds, 30)),
    maxConcurrentRuns: String(asNumber(policy.maxConcurrentRuns, 2))
  };
}

/** 单次 Hook 运行（测试结果或历史记录）的详情展示。 */
function RunDetailDialog({ open, title, run, onClose }) {
  const record = asRecord(run);
  const success = record.success === true || asText(record.status) === "ok";
  const skipped = asText(record.skippedReason, "");
  return (
    <Dialog
      open={open}
      title={title}
      subtitle={asText(record.hookId, "")}
      icon={success ? "check_circle" : "warning"}
      tone={success ? "default" : "error"}
      size="lg"
      onClose={onClose}
      actions={<Button variant="text" onClick={onClose}>关闭</Button>}
    >
      <div className="run-detail">
        <div className="chip-row">
          <SeverityBadge level={success ? "success" : skipped ? "warning" : "critical"}>
            {success ? "执行成功" : skipped ? "已跳过" : "执行失败"}
          </SeverityBadge>
          {record.hookId ? <Chip tone="primary" mono>{asText(record.hookId)}</Chip> : null}
          {record.runId ? <Chip tone="neutral" mono>runId {asText(record.runId)}</Chip> : null}
          {record.point ? <Chip tone="secondary" mono>{asText(record.point)}</Chip> : null}
          {record.durationMs !== undefined && record.durationMs !== null ? (
            <Chip tone="primary" icon="speed">耗时 {formatDurationMs(record.durationMs)}</Chip>
          ) : null}
        </div>
        <div className="detail-grid detail-grid--compact">
          <div className="detail-item"><span>Agent</span><strong className="mono">{asText(record.agentId, "—")}</strong></div>
          <div className="detail-item"><span>会话</span><strong className="mono">{asText(record.sessionId, "—")}</strong></div>
          <div className="detail-item"><span>开始时间</span><strong className="mono">{formatDateTime(record.startedAt)}</strong></div>
          <div className="detail-item"><span>停止原因</span><strong className="mono">{asText(record.stopReason, "—")}</strong></div>
        </div>
        {asText(record.skippedReason) ? (
          <div className="inline-alert inline-alert--warning" role="status">
            <SeverityBadge level="warning">跳过原因</SeverityBadge>
            <span>{asText(record.skippedReason)}</span>
          </div>
        ) : null}
        {asText(record.error) ? (
          <div className="inline-alert inline-alert--error" role="alert">
            <SeverityBadge level="critical">错误</SeverityBadge>
            <span className="mono">{asText(record.error)}</span>
          </div>
        ) : null}
        <CodeBlock
          title="rawResponse（Agent 原始响应）"
          code={asText(record.rawResponse) || "（无原始响应）"}
          language="json"
          maxHeight={320}
        />
      </div>
    </Dialog>
  );
}

export default function HooksPage() {
  const { showSnackbar, refreshKey } = useConsole();
  const [hooksData, setHooksData] = useState(null);
  const [historyData, setHistoryData] = useState(null);
  const [acpAgents, setAcpAgents] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [historyLoading, setHistoryLoading] = useState(true);
  const [historyError, setHistoryError] = useState("");
  const [activeTab, setActiveTab] = useState("definitions");

  const [editorOpen, setEditorOpen] = useState(false);
  const [editorMode, setEditorMode] = useState("create");
  const [editingId, setEditingId] = useState("");
  const [form, setForm] = useState(() => emptyHookForm("alert.analyze", ["SUGGEST_ONLY", "AUTO_APPLY"]));
  const [formError, setFormError] = useState("");
  const [saveBusy, setSaveBusy] = useState(false);

  const [testBusyId, setTestBusyId] = useState("");
  const [runDialog, setRunDialog] = useState({ open: false, title: "", run: null });

  const [deleteTarget, setDeleteTarget] = useState(null);
  const [deleteBusy, setDeleteBusy] = useState(false);

  const loadHooks = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setLoading(true);
    try {
      const result = asRecord(await apiFetch("/api/hooks"));
      setHooksData(result);
      setError("");
    } catch (requestError) {
      setError(requestError.message || "Hooks 列表加载失败");
      if (!silent) setHooksData(null);
    } finally {
      setLoading(false);
    }
  }, []);

  const loadHistory = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setHistoryLoading(true);
    try {
      const result = asRecord(await apiFetch("/api/hooks/history?limit=50"));
      setHistoryData(result);
      setHistoryError("");
    } catch (requestError) {
      setHistoryError(requestError.message || "Hook 运行历史加载失败");
      if (!silent) setHistoryData(null);
    } finally {
      setHistoryLoading(false);
    }
  }, []);

  const loadAcpAgents = useCallback(async () => {
    try {
      const result = asRecord(await apiFetch("/api/acp/agents"));
      setAcpAgents(asArray(result.items).map((item) => asRecord(item)));
    } catch {
      // Agent 列表仅用于表单输入建议，加载失败不阻塞 Hooks 管理。
      setAcpAgents([]);
    }
  }, []);

  useEffect(() => {
    loadHooks();
    loadHistory();
    loadAcpAgents();
  }, [loadHooks, loadHistory, loadAcpAgents]);

  useEffect(() => {
    if (refreshKey === 0) return;
    loadHooks({ silent: true });
    loadHistory({ silent: true });
  }, [refreshKey, loadHooks, loadHistory]);

  const recordData = asRecord(hooksData);
  const points = useMemo(() => {
    const raw = asArray(recordData.points).map((item) => asRecord(item));
    return raw.length ? raw : FALLBACK_POINTS;
  }, [recordData.points]);
  const modes = useMemo(() => {
    const raw = asArray(recordData.modes).map((item) => asText(item)).filter(Boolean);
    return raw.length ? raw : ["SUGGEST_ONLY", "AUTO_APPLY"];
  }, [recordData.modes]);
  const hookItems = useMemo(() => asArray(recordData.items).map((item) => asRecord(item)), [recordData.items]);
  const historyItems = useMemo(() => asArray(asRecord(historyData).items).map((item) => asRecord(item)), [historyData]);
  const status = asRecord(recordData.status);

  function updateForm(patch) {
    setForm((current) => ({ ...current, ...patch }));
    if (formError) setFormError("");
  }

  function openCreate() {
    setEditorMode("create");
    setEditingId("");
    setForm(emptyHookForm(points[0]?.id, modes));
    setFormError("");
    setEditorOpen(true);
  }

  function openEdit(hook) {
    setEditorMode("edit");
    setEditingId(asText(hook.id));
    setForm(hookToForm(hook, points, modes));
    setFormError("");
    setEditorOpen(true);
  }

  async function saveHook(event) {
    event.preventDefault();
    const id = form.id.trim();
    const name = form.name.trim();
    const point = form.point;
    if (editorMode === "edit" && !id) {
      setFormError("编辑模式下 Hook ID 不能为空");
      return;
    }
    if (id && !/^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/.test(id)) {
      setFormError("Hook ID 需为 1–64 位字母、数字、下划线或连字符，且以字母或数字开头");
      return;
    }
    if (!point) {
      setFormError("请选择触发点");
      return;
    }
    const minConfidence = Number(form.minConfidence);
    if (!Number.isFinite(minConfidence) || minConfidence < 0 || minConfidence > 1) {
      setFormError("自动执行最低置信度必须在 0.0–1.0 之间");
      return;
    }
    const timeoutSeconds = Number(form.timeoutSeconds);
    if (!Number.isFinite(timeoutSeconds) || timeoutSeconds < 5 || timeoutSeconds > 600) {
      setFormError("timeoutSeconds 必须在 5–600 秒之间");
      return;
    }
    const cooldownSeconds = Number(form.cooldownSeconds);
    if (!Number.isFinite(cooldownSeconds) || cooldownSeconds < 0 || cooldownSeconds > 3600) {
      setFormError("cooldownSeconds 必须在 0–3600 秒之间");
      return;
    }
    const maxConcurrentRuns = Number(form.maxConcurrentRuns);
    if (!Number.isFinite(maxConcurrentRuns) || maxConcurrentRuns < 1 || maxConcurrentRuns > 16) {
      setFormError("maxConcurrentRuns 必须在 1–16 之间");
      return;
    }
    const payload = {
      id: id || undefined,
      name,
      point,
      enabled: Boolean(form.enabled),
      agentId: form.agentId.trim(),
      promptTemplate: form.promptTemplate,
      description: form.description,
      policy: {
        mode: form.mode,
        minConfidenceForAutoApply: minConfidence,
        minSeverityForAutoApply: form.minSeverity,
        timeoutSeconds: Math.round(timeoutSeconds),
        cooldownSeconds: Math.round(cooldownSeconds),
        maxConcurrentRuns: Math.round(maxConcurrentRuns)
      }
    };
    setSaveBusy(true);
    setFormError("");
    try {
      const path = editorMode === "edit" ? `/api/hooks/${encodeURIComponent(editingId)}` : "/api/hooks";
      const method = editorMode === "edit" ? "PUT" : "POST";
      const result = asRecord(await apiFetch(path, { method, body: payload }));
      const saved = asRecord(result.hook);
      showSnackbar(
        editorMode === "edit" ? `Hook ${asText(saved.id, editingId)} 已更新` : `Hook ${asText(saved.id, id || "新 Hook")} 已创建`,
        "success"
      );
      setEditorOpen(false);
      await loadHooks({ silent: true });
    } catch (requestError) {
      const message = requestError.message || "保存 Hook 失败";
      setFormError(message);
      showSnackbar(message, "error");
    } finally {
      setSaveBusy(false);
    }
  }

  async function testHook(hook) {
    const id = asText(hook.id);
    const timeout = (asNumber(asRecord(hook.policy).timeoutSeconds, 45) + 20) * 1000;
    setTestBusyId(id);
    try {
      const result = asRecord(
        await apiFetch(`/api/hooks/${encodeURIComponent(id)}/test`, { method: "POST", timeout })
      );
      const ok = result.success === true || asText(result.status) === "ok";
      setRunDialog({ open: true, title: `测试结果 · ${asText(hook.name, id)}`, run: { ...result, hookId: id } });
      showSnackbar(ok ? `Hook ${id} 测试成功` : `Hook ${id} 测试未通过`, ok ? "success" : "warning");
      await loadHistory({ silent: true });
      await loadHooks({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || `Hook ${id} 测试失败`, "error");
    } finally {
      setTestBusyId("");
    }
  }

  async function confirmDelete() {
    if (!deleteTarget) return;
    const id = asText(deleteTarget.id);
    setDeleteBusy(true);
    try {
      await apiFetch(`/api/hooks/${encodeURIComponent(id)}`, { method: "DELETE" });
      showSnackbar(`Hook ${id} 已删除`, "success");
      setDeleteTarget(null);
      await loadHooks({ silent: true });
      await loadHistory({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || `删除 Hook ${id} 失败`, "error");
    } finally {
      setDeleteBusy(false);
    }
  }

  function policySummary(hook) {
    const policy = asRecord(hook.policy);
    return (
      <span className="mono policy-summary">
        置信度≥{asNumber(policy.minConfidenceForAutoApply, 0.88)} · 严重度≥{asText(policy.minSeverityForAutoApply, "high")}
        <br />
        超时 {asNumber(policy.timeoutSeconds, 45)}s · 冷却 {asNumber(policy.cooldownSeconds, 30)}s · 并发 {asNumber(policy.maxConcurrentRuns, 2)}
      </span>
    );
  }

  const definitionColumns = [
    {
      key: "name",
      label: "Hook",
      render: (row) => (
        <div className="cell-stack">
          <strong className="cell-primary">{asText(row.name, "未命名")}</strong>
          <span className="mono cell-secondary">{asText(row.id, "—")}</span>
        </div>
      )
    },
    {
      key: "point",
      label: "触发点",
      render: (row) => {
        const point = resolvePoint(row.point, points);
        return (
          <div className="cell-stack">
            <span>{point.title}</span>
            <span className="mono cell-secondary">{point.id}</span>
          </div>
        );
      }
    },
    {
      key: "agentId",
      label: "绑定 Agent",
      mono: true,
      render: (row) => (row.agentId ? asText(row.agentId) : <Chip tone="warning">未绑定</Chip>)
    },
    {
      key: "mode",
      label: "策略模式",
      render: (row) => {
        const mode = asText(asRecord(row.policy).mode, "SUGGEST_ONLY").toUpperCase();
        return <Chip tone={mode === "AUTO_APPLY" ? "tertiary" : "secondary"} mono>{mode}</Chip>;
      }
    },
    { key: "policy", label: "策略摘要", render: (row) => policySummary(row) },
    {
      key: "enabled",
      label: "启用",
      render: (row) =>
        row.enabled === false ? (
          <SeverityBadge level="unknown">已停用</SeverityBadge>
        ) : (
          <SeverityBadge level="success">已启用</SeverityBadge>
        )
    },
    {
      key: "updatedAt",
      label: "更新时间",
      render: (row) => <span title={formatDateTime(row.updatedAt)}>{timeAgo(row.updatedAt)}</span>
    },
    {
      key: "actions",
      label: "操作",
      align: "right",
      render: (row) => {
        const id = asText(row.id);
        return (
          <div className="row-actions">
            <Button
              variant="tonal"
              size="sm"
              icon="play_arrow"
              loading={testBusyId === id}
              disabled={Boolean(testBusyId) && testBusyId !== id}
              onClick={() => testHook(row)}
            >
              测试
            </Button>
            <Button variant="text" size="sm" icon="edit" onClick={() => openEdit(row)}>编辑</Button>
            <Button variant="text" size="sm" icon="delete" onClick={() => setDeleteTarget(row)}>删除</Button>
          </div>
        );
      }
    }
  ];

  const historyColumns = [
    {
      key: "startedAt",
      label: "时间",
      mono: true,
      render: (row) => <span title={formatDateTime(row.startedAt)}>{formatDateTime(row.startedAt)}</span>
    },
    {
      key: "hookId",
      label: "Hook",
      render: (row) => (
        <div className="cell-stack">
          <span className="mono">{asText(row.hookId, "—")}</span>
          <span className="mono cell-secondary">{asText(row.point, "")}</span>
        </div>
      )
    },
    { key: "agentId", label: "Agent", mono: true, render: (row) => asText(row.agentId, "—") },
    {
      key: "success",
      label: "结果",
      render: (row) => {
        if (row.success === true) return <SeverityBadge level="success">成功</SeverityBadge>;
        if (asText(row.skippedReason)) return <SeverityBadge level="warning">已跳过</SeverityBadge>;
        return <SeverityBadge level="critical">失败</SeverityBadge>;
      }
    },
    {
      key: "durationMs",
      label: "耗时",
      align: "right",
      mono: true,
      render: (row) => formatDurationMs(row.durationMs)
    },
    {
      key: "summary",
      label: "摘要",
      render: (row) => {
        const text = asText(row.skippedReason) || asText(row.error) || asText(row.rawResponse) || "—";
        return <span className="mono cell-secondary cell-wrap">{text.length > 90 ? `${text.slice(0, 89)}…` : text}</span>;
      }
    },
    {
      key: "actions",
      label: "操作",
      align: "right",
      render: (row) => (
        <Button
          variant="text"
          size="sm"
          icon="search"
          onClick={() => setRunDialog({ open: true, title: `运行详情 · ${asText(row.hookId, "Hook")}`, run: row })}
        >
          详情
        </Button>
      )
    }
  ];

  const tabs = [
    { id: "definitions", label: "Hook 定义", count: hookItems.length, icon: "extension" },
    { id: "history", label: "运行历史", count: historyItems.length, icon: "fact_check" }
  ];

  return (
    <div className="page">
      <Card>
        <CardHeader
          icon="extension"
          title="ACP Hooks"
          subtitle="以可配置 Hook 将告警分析、自治决策等场景绑定到 ACP Agent；未绑定或停用时自动降级为确定性规则"
          actions={
            <>
              <Chip tone="primary">定义 {asNumber(status.definitionCount, hookItems.length)}</Chip>
              <Chip tone="success">启用 {asNumber(status.enabledCount, hookItems.filter((h) => h.enabled !== false).length)}</Chip>
              <Chip tone="secondary">运行中 ACP {asNumber(status.runningAcpAgents, 0)}</Chip>
              <Button variant="outlined" size="sm" icon="refresh" loading={loading && Boolean(hooksData)} onClick={() => { loadHooks(); loadHistory(); }}>
                刷新
              </Button>
              <Button variant="filled" size="sm" icon="add" onClick={openCreate}>
                新建 Hook
              </Button>
            </>
          }
        />

        {error && hooksData ? (
          <div className="inline-alert inline-alert--warning" role="alert">
            <SeverityBadge level="warning">刷新失败</SeverityBadge>
            <span>{error}（显示上次数据）</span>
          </div>
        ) : null}

        <Tabs tabs={tabs} value={activeTab} onChange={setActiveTab} ariaLabel="Hooks 视图切换" />

        {activeTab === "definitions" ? (
          <div className="tab-panel">
            {loading && !hooksData ? (
              <LoadingState label="正在加载 Hook 定义…" />
            ) : error && !hooksData ? (
              <ErrorState title="Hooks 加载失败" message={error} onRetry={() => loadHooks()} />
            ) : hookItems.length === 0 ? (
              <EmptyState
                icon="extension"
                title="尚未配置 Hook"
                description="新建 Hook 并绑定 ACP Agent，即可在告警、健康检查或自治决策触发点调用 Agent。"
                action={<Button variant="filled" icon="add" onClick={openCreate}>新建 Hook</Button>}
              />
            ) : (
              <DataTable
                columns={definitionColumns}
                rows={hookItems}
                rowKey={(row, index) => `${asText(row.id, "hook")}-${index}`}
                ariaLabel="Hook 定义列表"
              />
            )}
          </div>
        ) : (
          <div className="tab-panel">
            {historyLoading && !historyData ? (
              <LoadingState label="正在加载运行历史…" />
            ) : historyError && !historyData ? (
              <ErrorState title="运行历史加载失败" message={historyError} onRetry={() => loadHistory()} />
            ) : historyItems.length === 0 ? (
              <EmptyState
                icon="fact_check"
                title="暂无运行历史"
                description="Hook 被测试或由引擎触发后，最近 50 次运行（含 rawResponse / error / skippedReason / 耗时）会显示在这里。"
              />
            ) : (
              <>
                {historyError ? (
                  <div className="inline-alert inline-alert--warning" role="alert">
                    <SeverityBadge level="warning">刷新失败</SeverityBadge>
                    <span>{historyError}</span>
                  </div>
                ) : null}
                <DataTable
                  dense
                  columns={historyColumns}
                  rows={historyItems}
                  rowKey={(row, index) => `${asText(row.id, "run")}-${index}`}
                  ariaLabel="Hook 运行历史"
                />
              </>
            )}
          </div>
        )}
      </Card>

      {/* Hook 新建/编辑对话框 */}
      <Dialog
        open={editorOpen}
        title={editorMode === "edit" ? `编辑 Hook · ${editingId}` : "新建 Hook"}
        subtitle="字段与后端 HookUpsertRequest / HookPolicy 保持一致"
        icon="extension"
        size="lg"
        onClose={() => {
          if (!saveBusy) setEditorOpen(false);
        }}
        actions={
          <>
            <Button variant="text" disabled={saveBusy} onClick={() => setEditorOpen(false)}>取消</Button>
            <Button variant="filled" icon="save" loading={saveBusy} onClick={saveHook}>
              {editorMode === "edit" ? "保存修改" : "创建 Hook"}
            </Button>
          </>
        }
      >
        <form className="form-grid" onSubmit={saveHook}>
          <Field
            label="Hook ID"
            htmlFor="hook-id"
            hint={editorMode === "edit" ? "编辑模式不可修改 ID。" : "留空则由后端生成 hook-xxxxxxxx；自定义需为字母/数字/下划线/连字符。"}
          >
            <input
              id="hook-id"
              className="text-input mono"
              value={form.id}
              readOnly={editorMode === "edit"}
              placeholder="例如 alert-analysis-default"
              onChange={(event) => updateForm({ id: event.target.value })}
              disabled={saveBusy}
            />
          </Field>
          <Field label="名称" htmlFor="hook-name" hint="留空时使用触发点标题。">
            <input
              id="hook-name"
              className="text-input"
              value={form.name}
              placeholder="例如 告警深度分析"
              onChange={(event) => updateForm({ name: event.target.value })}
              disabled={saveBusy}
            />
          </Field>
          <Field label="触发点（point）" htmlFor="hook-point" required>
            <select
              id="hook-point"
              className="text-input text-input--select"
              value={form.point}
              onChange={(event) => updateForm({ point: event.target.value })}
              disabled={saveBusy}
            >
              {points.map((point) => (
                <option key={point.id} value={point.id}>
                  {point.id} · {point.title}
                </option>
              ))}
              {form.point && !points.some((point) => point.id === form.point) ? (
                <option value={form.point}>{form.point}</option>
              ) : null}
            </select>
          </Field>
          <Field label="绑定 ACP Agent（agentId）" htmlFor="hook-agentId" hint="可从已配置的 ACP Agent 中选择，或手工输入 agent id。">
            <input
              id="hook-agentId"
              className="text-input mono"
              list="hook-agent-options"
              value={form.agentId}
              placeholder="例如 ops-agent"
              onChange={(event) => updateForm({ agentId: event.target.value })}
              disabled={saveBusy}
            />
            <datalist id="hook-agent-options">
              {acpAgents.map((agent) => (
                <option key={asText(agent.agentId)} value={asText(agent.agentId)}>
                  {asText(agent.name, asText(agent.agentId))} · {asText(agent.profileId)} {agent.running ? "（运行中）" : ""}
                </option>
              ))}
            </datalist>
          </Field>

          <div className="form-grid__full">
            <Switch
              id="hook-enabled"
              checked={form.enabled}
              onChange={(checked) => updateForm({ enabled: checked })}
              label="启用该 Hook"
              description="停用后引擎在该触发点会跳过此 Hook。"
            />
          </div>

          <Field label="Prompt 模板（promptTemplate）" htmlFor="hook-prompt" className="form-grid__full" hint="支持 {{point}}、{{pointTitle}}、{{contextJson}} 与上下文键占位符；留空使用触发点默认模板。">
            <textarea
              id="hook-prompt"
              className="text-input text-input--textarea mono"
              rows={5}
              value={form.promptTemplate}
              placeholder="例如：请根据以下告警上下文输出严格 JSON：{{contextJson}}"
              onChange={(event) => updateForm({ promptTemplate: event.target.value })}
              disabled={saveBusy}
            />
          </Field>
          <Field label="说明（description）" htmlFor="hook-description" className="form-grid__full">
            <input
              id="hook-description"
              className="text-input"
              value={form.description}
              placeholder="描述该 Hook 的用途"
              onChange={(event) => updateForm({ description: event.target.value })}
              disabled={saveBusy}
            />
          </Field>

          <div className="form-grid__full form-section-title">执行策略（policy）</div>
          <Field label="模式（mode）" htmlFor="hook-mode">
            <select
              id="hook-mode"
              className="text-input text-input--select"
              value={form.mode}
              onChange={(event) => updateForm({ mode: event.target.value })}
              disabled={saveBusy}
            >
              {modes.map((mode) => (
                <option key={mode} value={mode}>{MODE_LABELS[mode] || mode}</option>
              ))}
            </select>
          </Field>
          <Field label="最低自动执行严重级别" htmlFor="hook-minSeverity">
            <select
              id="hook-minSeverity"
              className="text-input text-input--select"
              value={form.minSeverity}
              onChange={(event) => updateForm({ minSeverity: event.target.value })}
              disabled={saveBusy}
            >
              {SEVERITIES.map((severity) => (
                <option key={severity} value={severity}>{severity}</option>
              ))}
            </select>
          </Field>
          <Field label="最低自动执行置信度" htmlFor="hook-minConfidence" hint="0.0–1.0">
            <input
              id="hook-minConfidence"
              className="text-input mono"
              type="number"
              min={0}
              max={1}
              step={0.01}
              value={form.minConfidence}
              onChange={(event) => updateForm({ minConfidence: event.target.value })}
              disabled={saveBusy}
            />
          </Field>
          <Field label="超时（秒）" htmlFor="hook-timeout" hint="5–600">
            <input
              id="hook-timeout"
              className="text-input mono"
              type="number"
              min={5}
              max={600}
              step={1}
              value={form.timeoutSeconds}
              onChange={(event) => updateForm({ timeoutSeconds: event.target.value })}
              disabled={saveBusy}
            />
          </Field>
          <Field label="冷却（秒）" htmlFor="hook-cooldown" hint="0–3600">
            <input
              id="hook-cooldown"
              className="text-input mono"
              type="number"
              min={0}
              max={3600}
              step={1}
              value={form.cooldownSeconds}
              onChange={(event) => updateForm({ cooldownSeconds: event.target.value })}
              disabled={saveBusy}
            />
          </Field>
          <Field label="最大并发运行数" htmlFor="hook-concurrency" hint="1–16">
            <input
              id="hook-concurrency"
              className="text-input mono"
              type="number"
              min={1}
              max={16}
              step={1}
              value={form.maxConcurrentRuns}
              onChange={(event) => updateForm({ maxConcurrentRuns: event.target.value })}
              disabled={saveBusy}
            />
          </Field>
          {formError ? (
            <p className="field__error form-grid__full" role="alert">{formError}</p>
          ) : null}
          {/* 隐藏提交按钮，使回车键可以提交表单；实际按钮在 Dialog footer。 */}
          <button type="submit" className="sr-only" tabIndex={-1} aria-hidden="true">提交</button>
        </form>
      </Dialog>

      {/* 删除确认 */}
      <Dialog
        open={Boolean(deleteTarget)}
        title="删除 Hook"
        subtitle={deleteTarget ? asText(deleteTarget.id) : ""}
        icon="delete"
        tone="error"
        size="sm"
        onClose={() => {
          if (!deleteBusy) setDeleteTarget(null);
        }}
        actions={
          <>
            <Button variant="text" disabled={deleteBusy} onClick={() => setDeleteTarget(null)}>取消</Button>
            <Button variant="danger" icon="delete" loading={deleteBusy} onClick={confirmDelete}>确认删除</Button>
          </>
        }
      >
        <p className="dialog-text">
          确定删除 Hook「{asText(deleteTarget?.name, asText(deleteTarget?.id, ""))}」吗？删除后该触发点将不再调用此 Hook 绑定，
          历史运行记录仍保留。
        </p>
      </Dialog>

      {/* 测试结果 / 历史运行详情 */}
      <RunDetailDialog
        open={runDialog.open}
        title={runDialog.title}
        run={runDialog.run}
        onClose={() => setRunDialog({ open: false, title: "", run: null })}
      />
    </div>
  );
}
