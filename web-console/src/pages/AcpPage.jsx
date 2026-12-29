import { useCallback, useEffect, useMemo, useState } from "react";
import { apiFetch } from "../api/client.js";
import { useConsole } from "../state/ConsoleContext.jsx";
import { Card, CardHeader } from "../components/Card.jsx";
import { Button } from "../components/Button.jsx";
import { Chip } from "../components/Chip.jsx";
import { SeverityBadge } from "../components/SeverityBadge.jsx";
import { DataTable } from "../components/DataTable.jsx";
import { Field } from "../components/FormControls.jsx";
import { CodeBlock } from "../components/CodeBlock.jsx";
import { LoadingState, ErrorState, EmptyState } from "../components/StateViews.jsx";
import {
  asRecord,
  asArray,
  asText,
  asNumber,
  formatDateTime,
  timeAgo,
  truncate
} from "../utils/format.js";

/** 将 ACP prompt 耗时格式化为易读文本。 */
function elapsedLabel(ms) {
  if (ms === null || ms === undefined) return "—";
  return ms < 1000 ? `${Math.round(ms)} ms` : `${(ms / 1000).toFixed(2)} s`;
}

export default function AcpPage() {
  const { showSnackbar, refreshKey } = useConsole();
  const [profiles, setProfiles] = useState(null);
  const [profilesLoading, setProfilesLoading] = useState(true);
  const [profilesError, setProfilesError] = useState("");
  const [selectedProfileId, setSelectedProfileId] = useState("");
  const [profileDetail, setProfileDetail] = useState(null);
  const [profileDetailLoading, setProfileDetailLoading] = useState(false);
  const [profileDetailError, setProfileDetailError] = useState("");

  const [agentsData, setAgentsData] = useState(null);
  const [agentsLoading, setAgentsLoading] = useState(true);
  const [agentsError, setAgentsError] = useState("");
  const [agentBusy, setAgentBusy] = useState("");

  const [promptAgentId, setPromptAgentId] = useState("");
  const [promptText, setPromptText] = useState("");
  const [promptTimeout, setPromptTimeout] = useState("45");
  const [promptBusy, setPromptBusy] = useState(false);
  const [promptError, setPromptError] = useState("");
  const [promptResult, setPromptResult] = useState(null);

  const [integrations, setIntegrations] = useState(null);
  const [integrationsLoading, setIntegrationsLoading] = useState(true);
  const [integrationsError, setIntegrationsError] = useState("");
  const [integrationBusy, setIntegrationBusy] = useState("");
  const [quickPermissionMode, setQuickPermissionMode] = useState("READ_ONLY");

  const loadIntegrations = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setIntegrationsLoading(true);
    try {
      const result = asRecord(await apiFetch("/api/acp/integrations"));
      setIntegrations(asArray(result.items).map((item) => asRecord(item)));
      setIntegrationsError("");
    } catch (requestError) {
      setIntegrationsError(requestError.message || "系统 Agent 检测失败");
      if (!silent) setIntegrations(null);
    } finally {
      setIntegrationsLoading(false);
    }
  }, []);

  async function quickConnect(integration) {
    const kind = asText(integration.kind);
    if (!kind) return;
    setIntegrationBusy(kind);
    try {
      const result = asRecord(
        await apiFetch("/api/acp/quick-connect", {
          method: "POST",
          body: { kind, permissionMode: quickPermissionMode },
          timeout: 60000
        })
      );
      showSnackbar(
        `已一键连接 ${asText(result.displayName, asText(integration.displayName, kind))}`,
        "success",
        asText(result.launchMode, "")
      );
      await Promise.all([loadProfiles({ silent: true }), loadAgents({ silent: true }), loadIntegrations({ silent: true })]);
    } catch (requestError) {
      showSnackbar(requestError.message || "一键连接失败", "error");
    } finally {
      setIntegrationBusy("");
    }
  }

  const loadProfiles = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setProfilesLoading(true);
    try {
      const result = asRecord(await apiFetch("/api/acp/profiles"));
      const items = asArray(result.items).map((item) => asRecord(item));
      setProfiles({ count: asNumber(result.count, items.length), items });
      setProfilesError("");
      setSelectedProfileId((current) => {
        if (current && items.some((item) => asText(item.id) === current)) return current;
        return items.length ? asText(items[0].id) : "";
      });
    } catch (requestError) {
      setProfilesError(requestError.message || "Profile 列表加载失败");
      if (!silent) setProfiles(null);
    } finally {
      setProfilesLoading(false);
    }
  }, []);

  const loadAgents = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setAgentsLoading(true);
    try {
      const result = asRecord(await apiFetch("/api/acp/agents"));
      setAgentsData(result);
      setAgentsError("");
    } catch (requestError) {
      setAgentsError(requestError.message || "ACP Agent 状态加载失败");
      if (!silent) setAgentsData(null);
    } finally {
      setAgentsLoading(false);
    }
  }, []);

  const loadProfileDetail = useCallback(async (profileId, { silent = false } = {}) => {
    if (!profileId) {
      setProfileDetail(null);
      return;
    }
    if (!silent) setProfileDetailLoading(true);
    try {
      const result = asRecord(await apiFetch(`/api/acp/profiles/${encodeURIComponent(profileId)}`));
      setProfileDetail(asRecord(result.profile));
      setProfileDetailError("");
    } catch (requestError) {
      setProfileDetailError(requestError.message || "Profile 详情加载失败");
      if (!silent) setProfileDetail(null);
    } finally {
      if (!silent) setProfileDetailLoading(false);
    }
  }, []);

  useEffect(() => {
    loadProfiles();
    loadAgents();
    loadIntegrations();
  }, [loadProfiles, loadAgents, loadIntegrations]);

  useEffect(() => {
    if (refreshKey === 0) return;
    loadProfiles({ silent: true });
    loadAgents({ silent: true });
    loadIntegrations({ silent: true });
  }, [refreshKey, loadProfiles, loadAgents, loadIntegrations]);

  useEffect(() => {
    if (selectedProfileId) loadProfileDetail(selectedProfileId);
  }, [selectedProfileId, loadProfileDetail]);

  const profileItems = useMemo(() => asArray(asRecord(profiles).items).map((item) => asRecord(item)), [profiles]);
  const agentItems = useMemo(() => asArray(asRecord(agentsData).items).map((item) => asRecord(item)), [agentsData]);
  const runningAgents = useMemo(() => agentItems.filter((item) => item.running === true), [agentItems]);

  // 选中的 Prompt Agent 若已停止/被移除，自动回退到首个运行中的 Agent，避免提交到无效目标。
  useEffect(() => {
    if (!runningAgents.length) {
      setPromptAgentId("");
      return;
    }
    if (!promptAgentId || !runningAgents.some((item) => asText(item.agentId) === promptAgentId)) {
      setPromptAgentId(asText(runningAgents[0].agentId));
    }
  }, [runningAgents, promptAgentId]);

  async function startAgent(agent) {
    const agentId = asText(agent.agentId);
    const profileId = asText(agent.profileId);
    const key = `${agentId}:start`;
    setAgentBusy(key);
    try {
      const result = asRecord(
        await apiFetch(
          `/api/acp/profiles/${encodeURIComponent(profileId)}/agents/${encodeURIComponent(agentId)}/start`,
          { method: "POST", timeout: 30000 }
        )
      );
      showSnackbar(`ACP Agent ${agentId} 已启动`, "success", result.status ? asText(result.status) : "");
      await loadAgents({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || `启动 ${agentId} 失败`, "error");
      await loadAgents({ silent: true });
    } finally {
      setAgentBusy("");
    }
  }

  async function stopAgent(agent) {
    const agentId = asText(agent.agentId);
    const key = `${agentId}:stop`;
    setAgentBusy(key);
    try {
      await apiFetch(`/api/acp/agents/${encodeURIComponent(agentId)}/stop`, { method: "POST" });
      showSnackbar(`ACP Agent ${agentId} 已停止`, "success");
      await loadAgents({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || `停止 ${agentId} 失败`, "error");
      await loadAgents({ silent: true });
    } finally {
      setAgentBusy("");
    }
  }

  async function submitPrompt(event) {
    event.preventDefault();
    const agentId = promptAgentId;
    const prompt = promptText.trim();
    const timeoutSeconds = Math.round(Number(promptTimeout));
    if (!agentId) {
      setPromptError("请先启动并选择一个运行中的 ACP Agent");
      return;
    }
    if (!prompt) {
      setPromptError("Prompt 内容不能为空");
      return;
    }
    if (!Number.isFinite(timeoutSeconds) || timeoutSeconds < 5 || timeoutSeconds > 600) {
      setPromptError("timeoutSeconds 必须在 5–600 秒之间");
      return;
    }
    setPromptBusy(true);
    setPromptError("");
    const startedAt = performance.now();
    try {
      // 客户端超时比服务端 prompt 超时多留 15 秒，确保服务端能先返回超时结果而不是被前端提前中断。
      const result = asRecord(
        await apiFetch(`/api/acp/agents/${encodeURIComponent(agentId)}/prompt`, {
          method: "POST",
          body: { prompt, timeoutSeconds },
          timeout: (timeoutSeconds + 15) * 1000
        })
      );
      const durationMs = performance.now() - startedAt;
      setPromptResult({
        ok: true,
        agentId,
        sessionId: asText(result.sessionId, ""),
        text: asText(result.text, ""),
        stopReason: asText(result.stopReason, ""),
        eventCount: asNumber(result.eventCount, 0),
        toolCallCount: asNumber(result.toolCallCount, 0),
        durationMs,
        requestedAt: Date.now()
      });
      showSnackbar(`Prompt 已完成（${elapsedLabel(durationMs)}）`, "success");
    } catch (requestError) {
      const durationMs = performance.now() - startedAt;
      setPromptResult({
        ok: false,
        agentId,
        error: requestError.message || "ACP prompt 调用失败",
        durationMs,
        requestedAt: Date.now()
      });
      showSnackbar(requestError.message || "ACP prompt 调用失败", "error");
    } finally {
      setPromptBusy(false);
    }
  }

  const profileDetailRecord = asRecord(profileDetail);
  const detailAcpAgents = asArray(profileDetailRecord.acpAgents);
  const detailMcpServers = asArray(profileDetailRecord.mcpServers);
  const detailSecretRefs = asArray(asRecord(profileDetailRecord.env).secretRefs);

  const agentColumns = [
    {
      key: "agentId",
      label: "Agent",
      render: (row) => (
        <div className="cell-stack">
          <strong className="cell-primary">{asText(row.name, asText(row.agentId, "—"))}</strong>
          <span className="mono cell-secondary">{asText(row.agentId, "—")}</span>
        </div>
      )
    },
    { key: "profileId", label: "Profile", mono: true, render: (row) => asText(row.profileId, "—") },
    { key: "adapterPreset", label: "适配器", render: (row) => <Chip tone="secondary" mono>{asText(row.adapterPreset, "—")}</Chip> },
    { key: "permissionMode", label: "权限模式", render: (row) => <Chip tone={asText(row.permissionMode) === "FULL_ACCESS" ? "warning" : "neutral"} mono>{asText(row.permissionMode, "—")}</Chip> },
    {
      key: "running",
      label: "状态",
      render: (row) =>
        row.running ? (
          <SeverityBadge level="success">运行中</SeverityBadge>
        ) : (
          <SeverityBadge level="unknown">未运行</SeverityBadge>
        )
    },
    {
      key: "sessionId",
      label: "会话",
      render: (row) => (row.sessionId ? <span className="mono" title={asText(row.sessionId)}>{truncate(row.sessionId, 16)}</span> : <span className="muted">—</span>)
    },
    {
      key: "startedAt",
      label: "启动时间",
      render: (row) => (row.startedAt ? <span title={formatDateTime(row.startedAt)}>{timeAgo(row.startedAt)}</span> : <span className="muted">—</span>)
    },
    {
      key: "actions",
      label: "操作",
      align: "right",
      render: (row) => {
        const agentId = asText(row.agentId);
        const busyStart = agentBusy === `${agentId}:start`;
        const busyStop = agentBusy === `${agentId}:stop`;
        return row.running ? (
          <Button
            variant="outlined"
            size="sm"
            icon="stop"
            loading={busyStop}
            disabled={Boolean(agentBusy) && !busyStop}
            onClick={() => stopAgent(row)}
          >
            停止
          </Button>
        ) : (
          <Button
            variant="tonal"
            size="sm"
            icon="play_arrow"
            loading={busyStart}
            disabled={Boolean(agentBusy) && !busyStart}
            onClick={() => startAgent(row)}
          >
            启动
          </Button>
        );
      }
    }
  ];

  const integrationItems = useMemo(() => asArray(integrations).map((item) => asRecord(item)), [integrations]);

  return (
    <div className="page acp-page">
      <Card>
        <CardHeader
          icon="auto_awesome"
          title="一键连接系统 Agent"
          subtitle="自动检测本机 Claude Code / Codex；缺失 ACP 适配器时通过 npx 自动启动（缓存于 Aluer 数据目录）"
          actions={
            <div className="chip-row">
              {["READ_ONLY", "WORKSPACE_WRITE", "FULL_ACCESS"].map((mode) => (
                <Chip
                  key={mode}
                  tone={quickPermissionMode === mode ? "secondary" : "neutral"}
                  selected={quickPermissionMode === mode}
                  onClick={() => setQuickPermissionMode(mode)}
                >
                  {mode === "READ_ONLY" ? "只读" : mode === "WORKSPACE_WRITE" ? "可写工作区" : "完全访问"}
                </Chip>
              ))}
              <Button variant="text" size="sm" icon="refresh" loading={integrationsLoading} onClick={() => loadIntegrations()}>
                重新检测
              </Button>
            </div>
          }
        />
        {integrationsLoading && !integrations ? (
          <LoadingState label="正在检测本机 Claude Code / Codex…" />
        ) : integrationsError && !integrations ? (
          <ErrorState title="检测失败" message={integrationsError} onRetry={() => loadIntegrations()} />
        ) : integrationItems.length === 0 ? (
          <EmptyState icon="auto_awesome" title="未检测到系统 Agent" description="点击“重新检测”重试" />
        ) : (
          <div className="integration-grid" style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(280px, 1fr))", gap: "16px" }}>
            {integrationItems.map((item) => {
              const kind = asText(item.kind);
              const ready = item.ready === true;
              const launchMode = asText(item.launchMode, "UNAVAILABLE");
              return (
                <Card key={kind}>
                  <CardHeader
                    title={asText(item.displayName, kind)}
                    subtitle={asText(item.hint, "")}
                    actions={
                      <SeverityBadge level={ready ? "success" : "critical"}>
                        {launchMode === "DIRECT" ? "直接适配器" : launchMode === "NPX" ? "npx 自动启动" : "不可用"}
                      </SeverityBadge>
                    }
                  />
                  <div className="muted mono" style={{ fontSize: "12px", lineHeight: 1.7, marginBottom: "12px" }}>
                    CLI：{item.cliInstalled ? `${asText(item.cliName)} ${asText(item.cliVersion, "")}` : `未检测到 ${asText(item.cliName)}`}
                    <br />
                    适配器：{item.adapterInstalled ? asText(item.adapterPath, "") : `未检测到 ${asText(item.packageName)}`}
                    {!item.adapterInstalled ? (item.npxInstalled ? "（npx 可用）" : "（npx 不可用）") : ""}
                  </div>
                  <Button
                    variant="filled"
                    icon="link"
                    loading={integrationBusy === kind}
                    disabled={!ready || (Boolean(integrationBusy) && integrationBusy !== kind)}
                    onClick={() => quickConnect(item)}
                    style={{ width: "100%" }}
                  >
                    {ready ? `一键连接 ${asText(item.displayName, kind)}` : "不可用"}
                  </Button>
                </Card>
              );
            })}
          </div>
        )}
      </Card>
      <div className="two-column-grid">
        {/* Environment Profiles 列表 + 脱敏详情 */}
        <Card>
          <CardHeader
            icon="tune"
            title="Environment Profiles"
            subtitle="GET /api/acp/profiles · 所有返回内容已脱敏"
            actions={
              <Button
                variant="text"
                size="sm"
                icon="refresh"
                loading={profilesLoading && Boolean(profiles)}
                onClick={() => loadProfiles()}
              >
                刷新
              </Button>
            }
          />
          {profilesLoading && !profiles ? (
            <LoadingState label="正在加载 Profile 列表…" />
          ) : profilesError && !profiles ? (
            <ErrorState title="Profile 列表加载失败" message={profilesError} onRetry={() => loadProfiles()} />
          ) : profileItems.length === 0 ? (
            <EmptyState
              icon="tune"
              title="尚未配置 Environment Profile"
              description="可在「环境」页面编辑并保存 Profile，来源为 ~/.aluer/envs 或项目 .aluer/env.yaml。"
            />
          ) : (
            <div className="split-panel">
              <ul className="select-list" role="listbox" aria-label="Profile 列表">
                {profileItems.map((profile) => {
                  const id = asText(profile.id);
                  const active = id === selectedProfileId;
                  return (
                    <li key={id}>
                      <button
                        type="button"
                        role="option"
                        aria-selected={active}
                        className={`select-list__item ${active ? "is-active" : ""}`.trim()}
                        onClick={() => setSelectedProfileId(id)}
                      >
                        <span className="select-list__title">{asText(profile.name, id)}</span>
                        <span className="mono select-list__sub">{id}</span>
                        <span className="select-list__meta">
                          {asArray(profile.acpAgents).length} 个 Agent · {asArray(profile.mcpServers).length} 个 MCP
                        </span>
                      </button>
                    </li>
                  );
                })}
              </ul>
              <div className="split-panel__detail">
                {!selectedProfileId ? (
                  <EmptyState compact title="请选择一个 Profile" />
                ) : profileDetailLoading ? (
                  <LoadingState compact label="正在加载 Profile 详情…" />
                ) : profileDetailError ? (
                  <ErrorState
                    compact
                    title="Profile 详情加载失败"
                    message={profileDetailError}
                    onRetry={() => loadProfileDetail(selectedProfileId)}
                  />
                ) : !profileDetail ? (
                  <EmptyState compact title="暂无详情" />
                ) : (
                  <div className="profile-detail">
                    <div className="profile-detail__head">
                      <div>
                        <h3>{asText(profileDetailRecord.name, selectedProfileId)}</h3>
                        <span className="mono muted">{selectedProfileId}</span>
                      </div>
                      <Chip tone="success" icon="shield">已脱敏</Chip>
                    </div>
                    {profileDetailRecord.description ? (
                      <p className="profile-detail__desc">{asText(profileDetailRecord.description)}</p>
                    ) : null}
                    <div className="chip-row">
                      <Chip tone="primary">版本 {asText(profileDetailRecord.version, "—")}</Chip>
                      <Chip tone="secondary">ACP Agents {detailAcpAgents.length}</Chip>
                      <Chip tone="secondary">MCP Servers {detailMcpServers.length}</Chip>
                      <Chip tone="neutral">SecretRefs {detailSecretRefs.length}</Chip>
                    </div>
                    <div className="detail-grid detail-grid--compact">
                      <div className="detail-item">
                        <span>引擎地址</span>
                        <strong className="mono">{asText(asRecord(profileDetailRecord.engine).baseUrl, "—")}</strong>
                      </div>
                      <div className="detail-item">
                        <span>认证方式</span>
                        <strong className="mono">{asText(asRecord(profileDetailRecord.engine).authMode, "—")}</strong>
                      </div>
                      <div className="detail-item">
                        <span>工作区</span>
                        <strong className="mono">{asText(asRecord(profileDetailRecord.workspaces).cwd, "—")}</strong>
                      </div>
                      <div className="detail-item">
                        <span>主题偏好</span>
                        <strong className="mono">{asText(asRecord(profileDetailRecord.ui).theme, "—")}</strong>
                      </div>
                    </div>
                    <CodeBlock
                      title="脱敏 Profile JSON"
                      code={profileDetailRecord}
                      maxHeight={300}
                    />
                  </div>
                )}
              </div>
            </div>
          )}
        </Card>

        {/* ACP Agents 状态与启停 */}
        <Card>
          <CardHeader
            icon="smart_toy"
            title="ACP Agents"
            subtitle="GET /api/acp/agents · 启动与停止本机 ACP 子进程会话"
            actions={
              <>
                <Chip tone={runningAgents.length ? "success" : "neutral"}>
                  运行中 {asNumber(asRecord(agentsData).running, runningAgents.length)}
                </Chip>
                <Button
                  variant="text"
                  size="sm"
                  icon="refresh"
                  loading={agentsLoading && Boolean(agentsData)}
                  onClick={() => loadAgents()}
                >
                  刷新
                </Button>
              </>
            }
          />
          {agentsError && agentsData ? (
            <div className="inline-alert inline-alert--warning" role="alert">
              <SeverityBadge level="warning">刷新失败</SeverityBadge>
              <span>{agentsError}</span>
            </div>
          ) : null}
          {agentsLoading && !agentsData ? (
            <LoadingState label="正在加载 ACP Agent 状态…" />
          ) : agentsError && !agentsData ? (
            <ErrorState title="ACP Agent 状态加载失败" message={agentsError} onRetry={() => loadAgents()} />
          ) : agentItems.length === 0 ? (
            <EmptyState
              icon="smart_toy"
              title="没有可管理的 ACP Agent"
              description="在 Environment Profile 的 acpAgents 中配置 Agent 后即可在此启动。"
            />
          ) : (
            <DataTable
              dense
              columns={agentColumns}
              rows={agentItems}
              rowKey={(row, index) => `${asText(row.agentId, "acp")}-${index}`}
              ariaLabel="ACP Agent 列表"
            />
          )}
        </Card>
      </div>

      {/* Prompt 工作台 */}
      <Card>
        <CardHeader
          icon="auto_awesome"
          title="Prompt 工作台"
          subtitle="POST /api/acp/agents/{agentId}/prompt · 向运行中的 ACP Agent 发送一次性提示并展示响应"
          actions={
            <Chip tone={runningAgents.length ? "success" : "warning"} icon={runningAgents.length ? "check_circle" : "warning"}>
              {runningAgents.length ? `${runningAgents.length} 个 Agent 可用` : "暂无运行中的 Agent"}
            </Chip>
          }
        />
        <div className="prompt-workbench">
          <form className="prompt-form" onSubmit={submitPrompt}>
            <Field label="目标 Agent" htmlFor="prompt-agent" required hint={runningAgents.length ? "仅可选择当前运行中的 ACP Agent。" : "请先在上方启动一个 ACP Agent。"}>
              <select
                id="prompt-agent"
                className="text-input text-input--select"
                value={promptAgentId}
                onChange={(event) => setPromptAgentId(event.target.value)}
                disabled={promptBusy || runningAgents.length === 0}
              >
                {runningAgents.length === 0 ? (
                  <option value="">暂无运行中的 Agent</option>
                ) : (
                  runningAgents.map((agent) => (
                    <option key={asText(agent.agentId)} value={asText(agent.agentId)}>
                      {asText(agent.name, asText(agent.agentId))} ({asText(agent.agentId)}) · {asText(agent.profileId)}
                    </option>
                  ))
                )}
              </select>
            </Field>
            <div className="prompt-form__row">
              <Field label="Prompt" htmlFor="prompt-text" required className="prompt-form__prompt">
                <textarea
                  id="prompt-text"
                  className="text-input text-input--textarea"
                  rows={5}
                  value={promptText}
                  placeholder="输入要发送给 ACP Agent 的提示词，例如：分析当前服务器 TPS 下降的可能原因并给出排查步骤。"
                  onChange={(event) => {
                    setPromptText(event.target.value);
                    if (promptError) setPromptError("");
                  }}
                  disabled={promptBusy}
                />
              </Field>
              <div className="prompt-form__side">
                <Field
                  label="超时（秒）"
                  htmlFor="prompt-timeout"
                  error={promptError}
                  hint="timeoutSeconds，范围 5–600 秒。"
                >
                  <input
                    id="prompt-timeout"
                    className="text-input mono"
                    type="number"
                    min={5}
                    max={600}
                    step={1}
                    value={promptTimeout}
                    onChange={(event) => {
                      setPromptTimeout(event.target.value);
                      if (promptError) setPromptError("");
                    }}
                    disabled={promptBusy}
                  />
                </Field>
                <Button
                  type="submit"
                  variant="filled"
                  icon="send"
                  loading={promptBusy}
                  disabled={runningAgents.length === 0}
                  fullWidth
                >
                  发送 Prompt
                </Button>
              </div>
            </div>
            {promptError ? <p className="field__error" role="alert">{promptError}</p> : null}
          </form>

          <div className="prompt-result" aria-live="polite">
            {promptBusy ? (
              <LoadingState label="ACP Agent 正在处理 Prompt…" />
            ) : !promptResult ? (
              <EmptyState compact icon="auto_awesome" title="尚未发送 Prompt" description="发送后将在此展示响应文本、停止原因、耗时与错误信息。" />
            ) : promptResult.ok ? (
              <div className="prompt-result__card">
                <div className="prompt-result__head">
                  <SeverityBadge level="success">Prompt 完成</SeverityBadge>
                  <Chip tone="secondary" mono>{promptResult.agentId}</Chip>
                  <Chip tone="primary" icon="speed">耗时 {elapsedLabel(promptResult.durationMs)}</Chip>
                  <Chip tone="neutral" mono>stopReason: {promptResult.stopReason || "—"}</Chip>
                </div>
                <div className="detail-grid detail-grid--compact">
                  <div className="detail-item">
                    <span>会话 ID</span>
                    <strong className="mono">{promptResult.sessionId || "—"}</strong>
                  </div>
                  <div className="detail-item">
                    <span>事件数</span>
                    <strong className="mono">{promptResult.eventCount}</strong>
                  </div>
                  <div className="detail-item">
                    <span>工具调用数</span>
                    <strong className="mono">{promptResult.toolCallCount}</strong>
                  </div>
                  <div className="detail-item">
                    <span>完成时间</span>
                    <strong className="mono">{formatDateTime(promptResult.requestedAt)}</strong>
                  </div>
                </div>
                <CodeBlock title="ACP 响应文本" code={promptResult.text || "（Agent 返回空文本）"} language="text" maxHeight={280} />
              </div>
            ) : (
              <div className="prompt-result__card prompt-result__card--error" role="alert">
                <div className="prompt-result__head">
                  <SeverityBadge level="critical">Prompt 失败</SeverityBadge>
                  <Chip tone="secondary" mono>{promptResult.agentId}</Chip>
                  <Chip tone="primary" icon="speed">耗时 {elapsedLabel(promptResult.durationMs)}</Chip>
                </div>
                <p className="prompt-result__error">{promptResult.error}</p>
              </div>
            )}
          </div>
        </div>
      </Card>
    </div>
  );
}
