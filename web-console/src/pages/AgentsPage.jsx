import { useCallback, useEffect, useMemo, useState } from "react";
import { apiFetch } from "../api/client.js";
import { useConsole } from "../state/ConsoleContext.jsx";
import { Card, CardHeader } from "../components/Card.jsx";
import { Button } from "../components/Button.jsx";
import { Chip } from "../components/Chip.jsx";
import { SeverityBadge } from "../components/SeverityBadge.jsx";
import { DataTable } from "../components/DataTable.jsx";
import { Dialog } from "../components/Dialog.jsx";
import { Field } from "../components/FormControls.jsx";
import { LoadingState, ErrorState, EmptyState } from "../components/StateViews.jsx";
import {
  asRecord,
  asArray,
  asText,
  asNumber,
  formatNumber,
  formatDateTime,
  formatUptime,
  timeAgo
} from "../utils/format.js";

/**
 * 允许下发的命令白名单（与后端 AgentController.allowedCommands 保持一致）。
 * WHY：前端只暴露后端明确允许的命令，减少误操作与探测；target 的语义随命令不同，
 * 通过 placeholder 与 hint 明示，避免运维把玩家名填进 IP 封禁命令。
 */
const COMMANDS = [
  { id: "BAN_IP", label: "BAN_IP · 封禁 IP", target: "目标 IP", required: true, placeholder: "203.0.113.10", hint: "通过插件 Agent 在服务端防火墙/封禁列表中加入该 IP。" },
  { id: "BAN_PLAYER", label: "BAN_PLAYER · 封禁玩家", target: "目标玩家名", required: true, placeholder: "Steve", hint: "封禁指定玩家账号。" },
  { id: "KICK", label: "KICK · 踢出玩家", target: "目标玩家名", required: true, placeholder: "Steve", hint: "将在线玩家踢出服务器。" },
  { id: "CLEAR_LAG", label: "CLEAR_LAG · 清理卡顿", target: "可选目标/区域", required: false, placeholder: "留空表示全局", hint: "清理掉落物、实体或区域造成的卡顿。" },
  { id: "SET_SPAWN_RATE", label: "SET_SPAWN_RATE · 调整刷怪速率", target: "目标速率值", required: true, placeholder: "例如 20", hint: "调整服务端刷怪/生成速率参数。" },
  { id: "ENABLE_WHITELIST", label: "ENABLE_WHITELIST · 开启白名单", target: "无需填写", required: false, placeholder: "", hint: "开启服务器白名单并踢出非白名单玩家。" },
  { id: "DISABLE_WHITELIST", label: "DISABLE_WHITELIST · 关闭白名单", target: "无需填写", required: false, placeholder: "", hint: "关闭服务器白名单限制。" },
  { id: "BROADCAST", label: "BROADCAST · 全服广播", target: "广播内容", required: true, placeholder: "服务器将在 5 分钟后重启", hint: "向全服在线玩家发送公告消息。" },
  { id: "SAVE_ALL", label: "SAVE_ALL · 保存世界", target: "无需填写", required: false, placeholder: "", hint: "保存全部世界与玩家数据。" },
  { id: "EXECUTE", label: "EXECUTE · 执行服务端命令", target: "命令内容", required: true, placeholder: "/list 或 say hello", hint: "在 Minecraft 服务端执行受控命令。" }
];

const AGENT_STATUS_META = {
  ONLINE: { level: "success", label: "ONLINE" },
  OFFLINE: { level: "unknown", label: "OFFLINE" },
  ERROR: { level: "critical", label: "ERROR" }
};

function statusBadge(status) {
  const meta = AGENT_STATUS_META[asText(status).toUpperCase()] || { level: "unknown", label: asText(status, "UNKNOWN") };
  return <SeverityBadge level={meta.level}>{meta.label}</SeverityBadge>;
}

function typeChip(type) {
  const text = asText(type, "UNKNOWN");
  return (
    <Chip tone={text === "MINECRAFT" ? "primary" : text === "ACP" ? "tertiary" : "neutral"} mono>
      {text}
    </Chip>
  );
}

export default function AgentsPage() {
  const { showSnackbar, refreshKey } = useConsole();
  const [data, setData] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [selectedId, setSelectedId] = useState("");
  const [detail, setDetail] = useState(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState("");
  const [commandForm, setCommandForm] = useState({ command: "BAN_PLAYER", target: "", reason: "" });
  const [commandError, setCommandError] = useState("");
  const [commandBusy, setCommandBusy] = useState(false);

  /** 加载 Agent 列表；静默刷新失败时保留旧数据仅显示内联警告。 */
  const loadAgents = useCallback(async ({ silent = false } = {}) => {
    if (!silent) {
      setLoading(true);
    }
    try {
      const result = asRecord(await apiFetch("/api/agents"));
      setData(result);
      setError("");
    } catch (requestError) {
      setError(requestError.message || "Agent 列表加载失败");
      if (!silent) setData(null);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    loadAgents();
  }, [loadAgents]);

  // 自动刷新：仅在已有数据时静默刷新，避免闪烁骨架屏。
  useEffect(() => {
    if (refreshKey === 0) return;
    loadAgents({ silent: true });
  }, [refreshKey, loadAgents]);

  const items = useMemo(() => asArray(asRecord(data).items).map((item) => asRecord(item)), [data]);

  /** 加载指定 Agent 的完整详情与近期事件。 */
  const loadDetail = useCallback(async (agentId, { silent = false } = {}) => {
    if (!agentId) return;
    if (!silent) {
      setDetailLoading(true);
      setDetail(null);
    }
    try {
      const result = asRecord(
        await apiFetch(`/api/agents/${encodeURIComponent(agentId)}`)
      );
      setDetail(result);
      setDetailError("");
    } catch (requestError) {
      setDetailError(requestError.message || "Agent 详情加载失败");
      if (!silent) setDetail(null);
    } finally {
      if (!silent) setDetailLoading(false);
    }
  }, []);

  useEffect(() => {
    if (!selectedId) return;
    if (refreshKey > 0) loadDetail(selectedId, { silent: true });
  }, [refreshKey, selectedId, loadDetail]);

  function openDetail(agentId) {
    setSelectedId(agentId);
    setDetailError("");
    setCommandError("");
    loadDetail(agentId);
  }

  function closeDetail() {
    setSelectedId("");
    setDetail(null);
    setDetailError("");
    setCommandError("");
  }

  const activeCommand = COMMANDS.find((cmd) => cmd.id === commandForm.command) || COMMANDS[0];
  const activeItem = items.find((item) => asText(item.id) === selectedId);
  const detailRecord = asRecord(detail);
  const detailEvents = asArray(detailRecord.events).map((event) => asRecord(event));
  const effectiveDetail = detail || activeItem || {};

  async function submitCommand(event) {
    event.preventDefault();
    if (!selectedId) return;
    const target = commandForm.target.trim();
    const reason = commandForm.reason.trim();
    if (activeCommand.required && !target) {
      setCommandError(`命令 ${activeCommand.id} 需要填写「${activeCommand.target}」`);
      return;
    }
    if (target.length > 256) {
      setCommandError("target 长度不能超过 256 个字符");
      return;
    }
    if (reason.length > 512) {
      setCommandError("reason 长度不能超过 512 个字符");
      return;
    }
    setCommandBusy(true);
    setCommandError("");
    try {
      const result = asRecord(
        await apiFetch(`/api/agents/${encodeURIComponent(selectedId)}/command`, {
          method: "POST",
          body: { command: activeCommand.id, target, reason }
        })
      );
      showSnackbar(
        `命令 ${activeCommand.id} 已下发至 ${selectedId}`,
        "success",
        result.requestId ? `requestId: ${asText(result.requestId)}` : ""
      );
      setCommandForm((current) => ({ ...current, target: "", reason: "" }));
      await Promise.all([loadAgents({ silent: true }), loadDetail(selectedId, { silent: true })]);
    } catch (requestError) {
      const message = requestError.message || "命令下发失败";
      setCommandError(message);
      showSnackbar(message, "error");
    } finally {
      setCommandBusy(false);
    }
  }

  const columns = [
    {
      key: "id",
      label: "Agent",
      render: (row) => (
        <div className="cell-stack">
          <strong className="cell-primary">{asText(row.displayName, asText(row.id, "—"))}</strong>
          <span className="mono cell-secondary">{asText(row.id, "—")}</span>
        </div>
      )
    },
    { key: "type", label: "类型", render: (row) => typeChip(row.type) },
    { key: "status", label: "状态", render: (row) => statusBadge(row.status) },
    { key: "version", label: "版本", mono: true, render: (row) => asText(row.version, "—") },
    {
      key: "tps",
      label: "TPS",
      align: "right",
      mono: true,
      render: (row) => (row.tps === null || row.tps === undefined ? "—" : formatNumber(row.tps, 2))
    },
    {
      key: "onlinePlayers",
      label: "在线玩家",
      align: "right",
      mono: true,
      render: (row) => (row.onlinePlayers === null || row.onlinePlayers === undefined ? "—" : asNumber(row.onlinePlayers))
    },
    {
      key: "lastHeartbeatAt",
      label: "最近心跳",
      render: (row) => (
        <span title={formatDateTime(row.lastHeartbeatAt)}>
          {row.lastHeartbeatAt ? timeAgo(row.lastHeartbeatAt) : "—"}
        </span>
      )
    },
    { key: "eventCount", label: "事件数", align: "right", mono: true, render: (row) => asNumber(row.eventCount, 0) },
    {
      key: "actions",
      label: "操作",
      align: "right",
      render: (row) => (
        <Button variant="tonal" size="sm" icon="chevron_right" onClick={(event) => { event.stopPropagation(); openDetail(asText(row.id)); }}>
          详情 / 命令
        </Button>
      )
    }
  ];

  return (
    <div className="page">
      <Card>
        <CardHeader
          icon="smart_toy"
          title="Agents"
          subtitle="统一查看 Minecraft 插件 Agent 与本机 ACP Agent 的连接状态、指标与事件轨迹"
          actions={
            <>
              <Chip tone="success" icon="check_circle">已连接 {asNumber(asRecord(data).connected, 0)}</Chip>
              <Chip tone="neutral">总数 {asNumber(asRecord(data).count, items.length)}</Chip>
              <Button variant="outlined" size="sm" icon="refresh" loading={loading && Boolean(data)} onClick={() => loadAgents()}>
                刷新
              </Button>
            </>
          }
        />
        {error && data ? (
          <div className="inline-alert inline-alert--warning" role="alert">
            <SeverityBadge level="warning">刷新失败</SeverityBadge>
            <span>{error}（显示上次数据）</span>
            <Button variant="text" size="sm" onClick={() => loadAgents()}>重试</Button>
          </div>
        ) : null}
        {loading && !data ? (
          <LoadingState label="正在加载 Agent 列表…" />
        ) : error && !data ? (
          <ErrorState title="Agent 列表加载失败" message={error} onRetry={() => loadAgents()} />
        ) : items.length === 0 ? (
          <EmptyState
            icon="smart_toy"
            title="暂无 Agent 记录"
            description="启动兼容的 Minecraft 插件 Agent 或本机 ACP Agent 后，将自动出现在此列表。"
            action={<Button variant="outlined" icon="refresh" onClick={() => loadAgents()}>重新加载</Button>}
          />
        ) : (
          <DataTable
            columns={columns}
            rows={items}
            rowKey={(row, index) => `${asText(row.id, "agent")}-${index}`}
            ariaLabel="Agent 列表"
            onRowClick={(row) => openDetail(asText(row.id))}
          />
        )}
      </Card>

      <Dialog
        open={Boolean(selectedId)}
        title={`Agent 详情 · ${asText(effectiveDetail.displayName, selectedId || "—")}`}
        subtitle={selectedId}
        icon="smart_toy"
        size="lg"
        onClose={closeDetail}
        actions={<Button variant="text" onClick={closeDetail}>关闭</Button>}
      >
        {detailLoading && !detail ? (
          <LoadingState label="正在加载 Agent 详情与事件…" />
        ) : detailError && !detail ? (
          <ErrorState title="详情加载失败" message={detailError} onRetry={() => loadDetail(selectedId)} />
        ) : (
          <div className="agent-detail">
            {detailError ? (
              <div className="inline-alert inline-alert--warning" role="alert">
                <SeverityBadge level="warning">刷新失败</SeverityBadge>
                <span>{detailError}</span>
              </div>
            ) : null}

            <section className="detail-grid" aria-label="Agent 基本信息">
              <div className="detail-item"><span>Agent ID</span><strong className="mono">{asText(effectiveDetail.id, selectedId)}</strong></div>
              <div className="detail-item"><span>类型</span><strong>{typeChip(effectiveDetail.type)}</strong></div>
              <div className="detail-item"><span>状态</span><strong>{statusBadge(effectiveDetail.status)}</strong></div>
              <div className="detail-item"><span>实时连接</span><strong>{detailRecord.connected === undefined ? "—" : detailRecord.connected ? <SeverityBadge level="success">已连接</SeverityBadge> : <SeverityBadge level="warning">未连接</SeverityBadge>}</strong></div>
              <div className="detail-item"><span>版本</span><strong className="mono">{asText(effectiveDetail.version, "—")}</strong></div>
              <div className="detail-item"><span>Minecraft 版本</span><strong className="mono">{asText(effectiveDetail.minecraftVersion, "—")}</strong></div>
              <div className="detail-item"><span>服务端品牌</span><strong>{asText(effectiveDetail.serverBrand, "—")}</strong></div>
              <div className="detail-item"><span>远程地址</span><strong className="mono">{asText(effectiveDetail.remoteAddress, "—")}</strong></div>
              <div className="detail-item"><span>TPS</span><strong className="mono">{effectiveDetail.tps === null || effectiveDetail.tps === undefined ? "—" : formatNumber(effectiveDetail.tps, 2)}</strong></div>
              <div className="detail-item"><span>在线玩家</span><strong className="mono">{effectiveDetail.onlinePlayers === null || effectiveDetail.onlinePlayers === undefined ? "—" : asNumber(effectiveDetail.onlinePlayers)}</strong></div>
              <div className="detail-item"><span>运行时长</span><strong className="mono">{effectiveDetail.uptimeSeconds === null || effectiveDetail.uptimeSeconds === undefined ? "—" : formatUptime(effectiveDetail.uptimeSeconds)}</strong></div>
              <div className="detail-item"><span>指标来源</span><strong className="mono">{asText(effectiveDetail.metricsSource, "—")}</strong></div>
              <div className="detail-item"><span>连接时间</span><strong className="mono">{formatDateTime(effectiveDetail.connectedAt)}</strong></div>
              <div className="detail-item"><span>最近心跳</span><strong className="mono" title={formatDateTime(effectiveDetail.lastHeartbeatAt)}>{effectiveDetail.lastHeartbeatAt ? `${timeAgo(effectiveDetail.lastHeartbeatAt)} · ${formatDateTime(effectiveDetail.lastHeartbeatAt)}` : "—"}</strong></div>
              <div className="detail-item"><span>断开时间</span><strong className="mono">{formatDateTime(effectiveDetail.disconnectedAt)}</strong></div>
              <div className="detail-item"><span>事件数</span><strong className="mono">{asNumber(effectiveDetail.eventCount, detailEvents.length)}</strong></div>
            </section>

            {effectiveDetail.lastError ? (
              <div className="inline-alert inline-alert--error" role="alert">
                <SeverityBadge level="critical">最近错误</SeverityBadge>
                <span className="mono">{asText(effectiveDetail.lastError)}</span>
              </div>
            ) : null}

            {asArray(effectiveDetail.capabilities).length > 0 ? (
              <section aria-label="Agent 能力">
                <h3 className="section-subtitle">能力（Capabilities）</h3>
                <div className="chip-row">
                  {asArray(effectiveDetail.capabilities).map((capability, index) => (
                    <Chip key={`${capability}-${index}`} tone="secondary" mono>{asText(capability)}</Chip>
                  ))}
                </div>
              </section>
            ) : null}

            <section className="command-section" aria-label="下发命令">
              <h3 className="section-subtitle">命令下发</h3>
              <p className="section-desc">
                仅允许白名单命令。命令将通过 Agent 通道下发，并记录到安全审计日志。
              </p>
              <form className="command-form" onSubmit={submitCommand}>
                <Field label="命令（白名单）" htmlFor="agent-command">
                  <select
                    id="agent-command"
                    className="text-input text-input--select"
                    value={commandForm.command}
                    onChange={(event) => {
                      setCommandForm((current) => ({ ...current, command: event.target.value }));
                      setCommandError("");
                    }}
                    disabled={commandBusy}
                  >
                    {COMMANDS.map((cmd) => (
                      <option key={cmd.id} value={cmd.id}>{cmd.label}</option>
                    ))}
                  </select>
                </Field>
                <Field label={activeCommand.target} htmlFor="agent-target" required={activeCommand.required} hint={activeCommand.hint}>
                  <input
                    id="agent-target"
                    className="text-input mono"
                    type="text"
                    value={commandForm.target}
                    placeholder={activeCommand.placeholder || "无需填写"}
                    onChange={(event) => {
                      setCommandForm((current) => ({ ...current, target: event.target.value }));
                      if (commandError) setCommandError("");
                    }}
                    disabled={commandBusy}
                  />
                </Field>
                <Field
                  label="原因（reason）"
                  htmlFor="agent-reason"
                  error={commandError}
                  hint="建议填写操作原因，便于审计追溯。"
                  className="command-form__reason"
                >
                  <input
                    id="agent-reason"
                    className="text-input"
                    type="text"
                    value={commandForm.reason}
                    placeholder="例如：触发高危作弊告警"
                    onChange={(event) => {
                      setCommandForm((current) => ({ ...current, reason: event.target.value }));
                      if (commandError) setCommandError("");
                    }}
                    disabled={commandBusy}
                  />
                </Field>
                <div className="command-form__actions">
                  <Button type="submit" variant="filled" icon="send" loading={commandBusy}>
                    下发命令
                  </Button>
                </div>
              </form>
            </section>

            <section aria-label="Agent 近期事件">
              <h3 className="section-subtitle">近期事件（最多 50 条）</h3>
              {detailEvents.length === 0 ? (
                <EmptyState compact icon="inbox" title="暂无事件" description="该 Agent 尚未产生握手、心跳或命令事件。" />
              ) : (
                <DataTable
                  dense
                  columns={[
                    {
                      key: "timestamp",
                      label: "时间",
                      width: "180px",
                      mono: true,
                      render: (row) => <span title={formatDateTime(row.timestamp)}>{formatDateTime(row.timestamp)}</span>
                    },
                    {
                      key: "type",
                      label: "类型",
                      width: "170px",
                      render: (row) => (
                        <Chip tone={/ERROR|FAIL/i.test(asText(row.type)) ? "critical" : "secondary"} mono>
                          {asText(row.type, "EVENT")}
                        </Chip>
                      )
                    },
                    { key: "summary", label: "摘要", render: (row) => <span className="cell-wrap">{asText(row.summary, "—")}</span> }
                  ]}
                  rows={detailEvents}
                  rowKey={(row, index) => `${asText(row.type, "event")}-${asText(row.timestamp, index)}-${index}`}
                  emptyText="暂无事件"
                  ariaLabel="Agent 事件列表"
                />
              )}
            </section>
          </div>
        )}
      </Dialog>
    </div>
  );
}
