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
import { CodeBlock } from "../components/CodeBlock.jsx";
import { LoadingState, ErrorState, EmptyState } from "../components/StateViews.jsx";
import { asRecord, asArray, asText, asNumber } from "../utils/format.js";

/** 新建 Profile 的空白模板，字段与后端 EnvironmentProfile 默认值保持一致。 */
const NEW_PROFILE_TEMPLATE = {
  id: "new-profile",
  name: "新环境",
  description: "",
  version: "1.0",
  engine: {
    baseUrl: "http://127.0.0.1:8080",
    authMode: "NONE",
    tokenRef: "",
    timeoutSeconds: 30
  },
  workspaces: {
    cwd: "",
    additionalDirectories: [],
    ruleFiles: ["CLAUDE.md", "AGENTS.md"],
    readOnlyPaths: []
  },
  env: {
    dotenvFiles: [],
    vars: {},
    secretRefs: []
  },
  mcpServers: [],
  acpAgents: [],
  minecraft: {
    serverDir: "",
    jarFile: "server.jar",
    processName: "java",
    pluginsDir: "plugins",
    logPath: "logs/latest.log",
    worldDirs: ["world", "world_nether", "world_the_end"],
    port: 25565,
    rcon: {
      host: "127.0.0.1",
      port: 25575,
      passwordRef: ""
    }
  },
  hooks: [],
  ui: {
    theme: "dark",
    density: "comfortable",
    refreshIntervalSeconds: 5
  }
};

/** 渲染键值对条目列表。 */
function KeyValueList({ entries, emptyText = "未配置" }) {
  if (!entries.length) return <p className="muted">{emptyText}</p>;
  return (
    <dl className="kv-list">
      {entries.map(([key, value]) => (
        <div key={key} className="kv-list__row">
          <dt className="mono">{key}</dt>
          <dd className="mono">{asText(value, "—")}</dd>
        </div>
      ))}
    </dl>
  );
}

/** 渲染结构化区块。 */
function StructureSection({ title, icon, children }) {
  return (
    <section className="structure-section">
      <h3 className="section-subtitle">{title}</h3>
      {children}
    </section>
  );
}

export default function EnvironmentPage() {
  const { showSnackbar, refreshKey } = useConsole();
  const [profiles, setProfiles] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [selectedId, setSelectedId] = useState("");
  const [detail, setDetail] = useState(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState("");
  const [creating, setCreating] = useState(false);
  const [activeTab, setActiveTab] = useState("structured");
  const [jsonDraft, setJsonDraft] = useState("");
  const [jsonError, setJsonError] = useState("");
  const [saveBusy, setSaveBusy] = useState(false);
  const [confirmSaveOpen, setConfirmSaveOpen] = useState(false);

  const loadProfiles = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setLoading(true);
    try {
      const result = asRecord(await apiFetch("/api/acp/profiles"));
      const items = asArray(result.items).map((item) => asRecord(item));
      setProfiles({ count: asNumber(result.count, items.length), items });
      setError("");
    } catch (requestError) {
      setError(requestError.message || "Profile 列表加载失败");
      if (!silent) setProfiles(null);
    } finally {
      setLoading(false);
    }
  }, []);

  const loadDetail = useCallback(async (profileId, { silent = false } = {}) => {
    if (!profileId) {
      setDetail(null);
      return;
    }
    if (!silent) setDetailLoading(true);
    try {
      const result = asRecord(await apiFetch(`/api/acp/profiles/${encodeURIComponent(profileId)}`));
      const profile = asRecord(result.profile);
      setDetail(profile);
      setDetailError("");
      if (!silent) {
        setJsonDraft(JSON.stringify(profile, null, 2));
        setJsonError("");
      }
    } catch (requestError) {
      setDetailError(requestError.message || "Profile 详情加载失败");
      if (!silent) setDetail(null);
    } finally {
      if (!silent) setDetailLoading(false);
    }
  }, []);

  useEffect(() => {
    loadProfiles();
  }, [loadProfiles]);

  // 列表加载完成后自动选中首个 Profile；新建草稿状态下不抢占选中项。
  useEffect(() => {
    if (creating) return;
    const items = asArray(asRecord(profiles).items).map((item) => asRecord(item));
    if (items.length === 0) {
      if (selectedId) setSelectedId("");
      return;
    }
    if (selectedId && items.some((item) => asText(item.id) === selectedId)) return;
    setSelectedId(asText(items[0].id));
  }, [profiles, creating, selectedId]);

  useEffect(() => {
    if (refreshKey === 0 || creating) return;
    loadProfiles({ silent: true });
    if (selectedId) loadDetail(selectedId, { silent: true });
  }, [refreshKey, creating, selectedId, loadProfiles, loadDetail]);

  useEffect(() => {
    if (selectedId && !creating) loadDetail(selectedId);
  }, [selectedId, creating, loadDetail]);

  const profileItems = useMemo(() => asArray(asRecord(profiles).items).map((item) => asRecord(item)), [profiles]);
  const profile = asRecord(detail);
  const engine = asRecord(profile.engine);
  const workspaces = asRecord(profile.workspaces);
  const env = asRecord(profile.env);
  const minecraft = asRecord(profile.minecraft);
  const rcon = asRecord(minecraft.rcon);
  const ui = asRecord(profile.ui);
  const mcpServers = asArray(profile.mcpServers).map((item) => asRecord(item));
  const acpAgents = asArray(profile.acpAgents).map((item) => asRecord(item));
  const hooks = asArray(profile.hooks).map((item) => asRecord(item));
  const envVars = Object.entries(asRecord(env.vars));
  const hasRedactedPlaceholder = jsonDraft.includes("***REDACTED***");

  function selectProfile(id) {
    setCreating(false);
    setSelectedId(id);
    setActiveTab("structured");
    setJsonError("");
  }

  function startCreate() {
    setCreating(true);
    setSelectedId("");
    setDetail(null);
    setDetailError("");
    setActiveTab("json");
    setJsonDraft(JSON.stringify(NEW_PROFILE_TEMPLATE, null, 2));
    setJsonError("");
  }

  function formatJson() {
    try {
      const parsed = JSON.parse(jsonDraft);
      setJsonDraft(JSON.stringify(parsed, null, 2));
      setJsonError("");
    } catch (parseError) {
      setJsonError(`JSON 语法错误：${parseError.message}`);
    }
  }

  function resetJson() {
    if (creating) {
      setJsonDraft(JSON.stringify(NEW_PROFILE_TEMPLATE, null, 2));
      setJsonError("");
      return;
    }
    if (detail) {
      setJsonDraft(JSON.stringify(detail, null, 2));
      setJsonError("");
    }
  }

  function requestSave() {
    let parsed;
    try {
      parsed = JSON.parse(jsonDraft);
    } catch (parseError) {
      const message = `JSON 语法错误：${parseError.message}`;
      setJsonError(message);
      showSnackbar("无法保存：JSON 语法错误", "error", parseError.message);
      return;
    }
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      const message = "Profile 必须是一个 JSON 对象";
      setJsonError(message);
      showSnackbar(message, "error");
      return;
    }
    if (!asText(parsed.id).trim()) {
      const message = "Profile id 不能为空";
      setJsonError(message);
      showSnackbar(message, "error");
      return;
    }
    if (hasRedactedPlaceholder) {
      // 脱敏占位符若被原样保存，会把字面量 ***REDACTED*** 写回配置；必须先让用户确认。
      setConfirmSaveOpen(true);
      return;
    }
    performSave(parsed);
  }

  async function performSave(parsed) {
    setSaveBusy(true);
    setJsonError("");
    try {
      const result = asRecord(
        await apiFetch("/api/acp/profiles", { method: "POST", body: parsed })
      );
      const saved = asRecord(result.profile);
      setConfirmSaveOpen(false);
      setCreating(false);
      showSnackbar(
        `Profile ${asText(saved.id, parsed.id)} 已保存到用户级目录 ~/.aluer/envs`,
        hasRedactedPlaceholder ? "warning" : "success",
        hasRedactedPlaceholder ? "保存内容包含 ***REDACTED*** 占位符，请确认是否应替换为环境变量引用。" : ""
      );
      setDetail(saved);
      setJsonDraft(JSON.stringify(saved, null, 2));
      const savedId = asText(saved.id, asText(parsed.id));
      setSelectedId(savedId);
      await loadProfiles({ silent: true });
      // 主动刷新一次详情，确保展示的是后端规范化后的脱敏结果。
      await loadDetail(savedId);
    } catch (requestError) {
      const message = requestError.message || "保存 Profile 失败";
      setJsonError(message);
      showSnackbar(message, "error");
    } finally {
      setSaveBusy(false);
    }
  }

  function selectForEditProfile(profileItem) {
    const id = asText(profileItem.id);
    if (creating) return;
    if (id === selectedId) return;
    selectProfile(id);
  }

  return (
    <div className="page environment-page">
      <Card>
        <CardHeader
          icon="tune"
          title="环境（Environment Profiles）"
          subtitle="查看脱敏后的 Profile 结构，或直接编辑 JSON 并保存到用户级环境目录"
          actions={
            <>
              <Button variant="tonal" size="sm" icon="add" onClick={startCreate}>新建 Profile</Button>
              <Button
                variant="outlined"
                size="sm"
                icon="refresh"
                loading={loading && Boolean(profiles)}
                onClick={() => {
                  loadProfiles();
                  if (selectedId && !creating) loadDetail(selectedId);
                }}
              >
                刷新
              </Button>
            </>
          }
        />

        <div className="inline-alert inline-alert--info">
          <SeverityBadge level="info" icon="info">Profile 来源</SeverityBadge>
          <div className="source-notes">
            <p>
              用户级：<code className="mono">~/.aluer/envs/&lt;id&gt;.yaml</code>，用于保存个人机器上的多套环境（如 dev / prod / lobby）；
              本页面保存（<code className="mono">POST /api/acp/profiles</code>）即写入此目录。
            </p>
            <p>
              项目级：<code className="mono">&lt;项目工作目录&gt;/.aluer/env.yaml</code>，随仓库分发给团队；引擎读取时按 id 合并用户级与项目级配置，
              本页面不会改写项目级文件。
            </p>
            <p>
              接口返回的 Profile 已经过 SecretRedactor 脱敏（敏感值显示为 <code className="mono">***REDACTED***</code>）。
              真正的密钥请通过 <code className="mono">tokenRef</code> / <code className="mono">passwordRef</code> /{' '}
              <code className="mono">secretRefs</code> 引用环境变量，避免把明文或占位符写回配置。
            </p>
          </div>
        </div>

        {loading && !profiles ? (
          <LoadingState label="正在加载 Environment Profiles…" />
        ) : error && !profiles ? (
          <ErrorState title="Profile 列表加载失败" message={error} onRetry={() => loadProfiles()} />
        ) : (
          <div className="split-panel environment-layout">
            <div className="environment-layout__list">
              {profileItems.length === 0 && !creating ? (
                <EmptyState
                  compact
                  icon="tune"
                  title="尚无 Profile"
                  description="可新建一个 Profile 并保存到 ~/.aluer/envs。"
                  action={<Button variant="filled" size="sm" icon="add" onClick={startCreate}>新建 Profile</Button>}
                />
              ) : (
                <ul className="select-list" role="listbox" aria-label="Environment Profile 列表">
                  {profileItems.map((item) => {
                    const id = asText(item.id);
                    const active = !creating && id === selectedId;
                    return (
                      <li key={id}>
                        <button
                          type="button"
                          role="option"
                          aria-selected={active}
                          className={`select-list__item ${active ? "is-active" : ""}`.trim()}
                          onClick={() => selectForEditProfile(item)}
                        >
                          <span className="select-list__title">{asText(item.name, id)}</span>
                          <span className="mono select-list__sub">{id}</span>
                          <span className="select-list__meta">
                            {asArray(item.acpAgents).length} 个 Agent · {asArray(item.mcpServers).length} 个 MCP
                          </span>
                        </button>
                      </li>
                    );
                  })}
                  {creating ? (
                    <li>
                      <button type="button" className="select-list__item is-active" aria-current="true">
                        <span className="select-list__title">新建 Profile（未保存）</span>
                        <span className="mono select-list__sub">draft</span>
                      </button>
                    </li>
                  ) : null}
                </ul>
              )}
              {error && profiles ? (
                <p className="inline-note inline-note--warning">列表刷新失败：{error}</p>
              ) : null}
            </div>

            <div className="environment-layout__main">
              {!creating && !selectedId ? (
                <EmptyState icon="tune" title="请选择一个 Profile" description="从左侧选择 Profile 查看脱敏结构，或新建一个 Profile。" />
              ) : creating ? (
                <div className="editor-head">
                  <div>
                    <h2 className="panel-title">新建 Profile</h2>
                    <p className="muted">编辑下方 JSON 后点击“保存 Profile”，将写入 ~/.aluer/envs/&lt;id&gt;.yaml。</p>
                  </div>
                  <div className="editor-actions">
                    <Button variant="text" size="sm" icon="code" onClick={formatJson}>格式化 JSON</Button>
                    <Button variant="text" size="sm" icon="refresh" onClick={resetJson}>恢复模板</Button>
                    <Button variant="filled" size="sm" icon="save" loading={saveBusy} onClick={requestSave}>保存 Profile</Button>
                  </div>
                </div>
              ) : detailLoading && !detail ? (
                <LoadingState label="正在加载 Profile 详情…" />
              ) : detailError && !detail ? (
                <ErrorState title="Profile 详情加载失败" message={detailError} onRetry={() => loadDetail(selectedId)} />
              ) : !detail ? (
                <EmptyState title="暂无 Profile 详情" />
              ) : (
                <>
                  <div className="editor-head">
                    <div>
                      <h2 className="panel-title">{asText(profile.name, selectedId)}</h2>
                      <div className="chip-row">
                        <Chip tone="neutral" mono>{asText(profile.id, selectedId)}</Chip>
                        <Chip tone="success" icon="shield">已脱敏</Chip>
                        <Chip tone="primary">版本 {asText(profile.version, "—")}</Chip>
                      </div>
                    </div>
                    <div className="editor-actions">
                      {activeTab === "json" ? (
                        <>
                          <Button variant="text" size="sm" icon="code" onClick={formatJson}>格式化 JSON</Button>
                          <Button variant="text" size="sm" icon="refresh" onClick={resetJson}>重置</Button>
                        </>
                      ) : null}
                      {activeTab === "json" ? (
                        <Button variant="filled" size="sm" icon="save" loading={saveBusy} onClick={requestSave}>保存 Profile</Button>
                      ) : (
                        <Button variant="tonal" size="sm" icon="edit" onClick={() => setActiveTab("json")}>编辑 JSON</Button>
                      )}
                    </div>
                  </div>
                  {detailError ? (
                    <div className="inline-alert inline-alert--warning" role="alert">
                      <SeverityBadge level="warning">刷新失败</SeverityBadge>
                      <span>{detailError}</span>
                    </div>
                  ) : null}
                  <Tabs
                    tabs={[
                      { id: "structured", label: "脱敏结构", icon: "fact_check" },
                      { id: "json", label: "JSON 编辑", icon: "code" }
                    ]}
                    value={activeTab}
                    onChange={(tab) => {
                      setActiveTab(tab);
                      setJsonError("");
                    }}
                    ariaLabel="Profile 视图切换"
                  />
                </>
              )}

              {creating ? (
                <div className="json-editor">
                    {hasRedactedPlaceholder ? (
                      <div className="inline-alert inline-alert--warning" role="alert">
                        <SeverityBadge level="warning">脱敏占位符</SeverityBadge>
                        <span>草稿包含 ***REDACTED***，保存前请确认是否应替换为环境变量引用。</span>
                      </div>
                    ) : null}
                    <textarea
                      className="text-input text-input--textarea mono json-textarea"
                      aria-label="Profile JSON 编辑器"
                      value={jsonDraft}
                      onChange={(event) => {
                        setJsonDraft(event.target.value);
                        if (jsonError) setJsonError("");
                      }}
                      spellCheck={false}
                      rows={26}
                      disabled={saveBusy}
                    />
                    {jsonError ? <p className="field__error" role="alert">{jsonError}</p> : <p className="field__hint">JSON 语法将在保存时校验；也可点击“格式化 JSON”提前检查。</p>}
                </div>
              ) : detail ? (
                activeTab === "json" ? (
                  <div className="json-editor">
                    {hasRedactedPlaceholder ? (
                      <div className="inline-alert inline-alert--warning" role="alert">
                        <SeverityBadge level="warning">脱敏占位符</SeverityBadge>
                        <span>
                          当前文本包含 <code className="mono">***REDACTED***</code> 占位符；直接保存会把占位符当作字面值写入配置，
                          请先替换为环境变量引用或真实值。
                        </span>
                      </div>
                    ) : null}
                    <textarea
                      className="text-input text-input--textarea mono json-textarea"
                      aria-label="Profile JSON 编辑器"
                      value={jsonDraft}
                      onChange={(event) => {
                        setJsonDraft(event.target.value);
                        if (jsonError) setJsonError("");
                      }}
                      spellCheck={false}
                      rows={26}
                      disabled={saveBusy}
                    />
                    {jsonError ? <p className="field__error" role="alert">{jsonError}</p> : <p className="field__hint">编辑完成后点击“保存 Profile”，将提交到 POST /api/acp/profiles 并写入 ~/.aluer/envs。</p>}
                  </div>
                ) : (
                  <div className="profile-structure">
                    <StructureSection title="基本信息">
                      <div className="detail-grid detail-grid--compact">
                        <div className="detail-item"><span>ID</span><strong className="mono">{asText(profile.id, "—")}</strong></div>
                        <div className="detail-item"><span>名称</span><strong>{asText(profile.name, "—")}</strong></div>
                        <div className="detail-item"><span>版本</span><strong className="mono">{asText(profile.version, "—")}</strong></div>
                        <div className="detail-item"><span>说明</span><strong>{asText(profile.description, "—")}</strong></div>
                      </div>
                    </StructureSection>

                    <StructureSection title="引擎连接（engine）">
                      <div className="detail-grid detail-grid--compact">
                        <div className="detail-item"><span>baseUrl</span><strong className="mono">{asText(engine.baseUrl, "—")}</strong></div>
                        <div className="detail-item"><span>authMode</span><strong className="mono">{asText(engine.authMode, "—")}</strong></div>
                        <div className="detail-item"><span>tokenRef</span><strong className="mono">{asText(engine.tokenRef, "—")}</strong></div>
                        <div className="detail-item"><span>timeoutSeconds</span><strong className="mono">{asText(engine.timeoutSeconds, "—")}</strong></div>
                      </div>
                    </StructureSection>

                    <StructureSection title="工作区（workspaces）">
                      <div className="detail-grid detail-grid--compact">
                        <div className="detail-item"><span>cwd</span><strong className="mono">{asText(workspaces.cwd, "—")}</strong></div>
                        <div className="detail-item"><span>ruleFiles</span><strong className="mono">{asArray(workspaces.ruleFiles).map((f) => asText(f)).join(", ") || "—"}</strong></div>
                        <div className="detail-item"><span>additionalDirectories</span><strong className="mono">{asArray(workspaces.additionalDirectories).map((f) => asText(f)).join(", ") || "—"}</strong></div>
                        <div className="detail-item"><span>readOnlyPaths</span><strong className="mono">{asArray(workspaces.readOnlyPaths).map((f) => asText(f)).join(", ") || "—"}</strong></div>
                      </div>
                    </StructureSection>

                    <StructureSection title="环境变量（env）">
                      <div className="detail-grid detail-grid--compact">
                        <div className="detail-item"><span>dotenvFiles</span><strong className="mono">{asArray(env.dotenvFiles).map((f) => asText(f)).join(", ") || "—"}</strong></div>
                        <div className="detail-item"><span>secretRefs</span><strong className="mono">{asArray(env.secretRefs).map((f) => asText(f)).join(", ") || "—"}</strong></div>
                      </div>
                      <h4 className="section-subtitle section-subtitle--small">vars（脱敏值）</h4>
                      <KeyValueList entries={envVars} emptyText="未配置内联环境变量" />
                    </StructureSection>

                    <StructureSection title={`MCP 服务器（${mcpServers.length}）`}>
                      {mcpServers.length === 0 ? (
                        <p className="muted">未配置 MCP 服务器</p>
                      ) : (
                        <DataTable
                          dense
                          columns={[
                            { key: "name", label: "名称", mono: true },
                            { key: "transport", label: "传输", render: (row) => <Chip tone="secondary" mono>{asText(row.transport, "—")}</Chip> },
                            { key: "command", label: "命令 / URL", mono: true, render: (row) => asText(row.command, "") || asText(row.url, "—") },
                            { key: "args", label: "参数", mono: true, render: (row) => asArray(row.args).map((a) => asText(a)).join(" ") || "—" },
                            { key: "enabled", label: "启用", render: (row) => (row.enabled === false ? <SeverityBadge level="unknown">停用</SeverityBadge> : <SeverityBadge level="success">启用</SeverityBadge>) }
                          ]}
                          rows={mcpServers}
                          rowKey={(row, index) => `${asText(row.name, "mcp")}-${index}`}
                          emptyText="未配置 MCP 服务器"
                          ariaLabel="MCP 服务器"
                        />
                      )}
                    </StructureSection>

                    <StructureSection title={`ACP Agents（${acpAgents.length}）`}>
                      {acpAgents.length === 0 ? (
                        <p className="muted">未配置 ACP Agent</p>
                      ) : (
                        <DataTable
                          dense
                          columns={[
                            { key: "id", label: "Agent ID", mono: true },
                            { key: "name", label: "名称" },
                            { key: "adapterPreset", label: "适配器", render: (row) => <Chip tone="secondary" mono>{asText(row.adapterPreset, "—")}</Chip> },
                            { key: "command", label: "命令", mono: true, render: (row) => [asText(row.command), ...asArray(row.args).map((a) => asText(a))].filter(Boolean).join(" ") || "—" },
                            { key: "cwd", label: "工作目录", mono: true, render: (row) => asText(row.cwd, "—") },
                            { key: "permissionMode", label: "权限模式", render: (row) => <Chip tone={asText(row.permissionMode) === "FULL_ACCESS" ? "warning" : "neutral"} mono>{asText(row.permissionMode, "—")}</Chip> },
                            { key: "autoStart", label: "自动启动", render: (row) => (row.autoStart ? <SeverityBadge level="info">是</SeverityBadge> : <span className="muted">否</span>) }
                          ]}
                          rows={acpAgents}
                          rowKey={(row, index) => `${asText(row.id, "agent")}-${index}`}
                          emptyText="未配置 ACP Agent"
                          ariaLabel="ACP Agent 配置"
                        />
                      )}
                    </StructureSection>

                    <StructureSection title="Minecraft 服务端">
                      <div className="detail-grid detail-grid--compact">
                        <div className="detail-item"><span>serverDir</span><strong className="mono">{asText(minecraft.serverDir, "—")}</strong></div>
                        <div className="detail-item"><span>jarFile</span><strong className="mono">{asText(minecraft.jarFile, "—")}</strong></div>
                        <div className="detail-item"><span>端口</span><strong className="mono">{asText(minecraft.port, "—")}</strong></div>
                        <div className="detail-item"><span>进程名</span><strong className="mono">{asText(minecraft.processName, "—")}</strong></div>
                        <div className="detail-item"><span>插件目录</span><strong className="mono">{asText(minecraft.pluginsDir, "—")}</strong></div>
                        <div className="detail-item"><span>日志路径</span><strong className="mono">{asText(minecraft.logPath, "—")}</strong></div>
                        <div className="detail-item"><span>世界目录</span><strong className="mono">{asArray(minecraft.worldDirs).map((d) => asText(d)).join(", ") || "—"}</strong></div>
                        <div className="detail-item"><span>RCON</span><strong className="mono">{`${asText(rcon.host, "—")}:${asText(rcon.port, "—")} · passwordRef=${asText(rcon.passwordRef, "—")}`}</strong></div>
                      </div>
                    </StructureSection>

                    <StructureSection title={`Hook 绑定（${hooks.length}）`}>
                      {hooks.length === 0 ? (
                        <p className="muted">未配置 Profile 级 Hook 绑定</p>
                      ) : (
                        <DataTable
                          dense
                          columns={[
                            { key: "id", label: "ID", mono: true },
                            { key: "hookPoint", label: "Hook 点", mono: true },
                            { key: "agentId", label: "Agent", mono: true },
                            { key: "enabled", label: "启用", render: (row) => (row.enabled === false ? <SeverityBadge level="unknown">停用</SeverityBadge> : <SeverityBadge level="success">启用</SeverityBadge>) }
                          ]}
                          rows={hooks}
                          rowKey={(row, index) => `${asText(row.id, "hook")}-${index}`}
                          emptyText="未配置 Hook 绑定"
                          ariaLabel="Hook 绑定"
                        />
                      )}
                    </StructureSection>

                    <StructureSection title="UI 偏好（ui）">
                      <div className="detail-grid detail-grid--compact">
                        <div className="detail-item"><span>theme</span><strong className="mono">{asText(ui.theme, "—")}</strong></div>
                        <div className="detail-item"><span>density</span><strong className="mono">{asText(ui.density, "—")}</strong></div>
                        <div className="detail-item"><span>refreshIntervalSeconds</span><strong className="mono">{asText(ui.refreshIntervalSeconds, "—")}</strong></div>
                      </div>
                    </StructureSection>

                    <StructureSection title="完整脱敏 JSON">
                      <CodeBlock title="EnvironmentProfile（redacted）" code={profile} maxHeight={360} />
                    </StructureSection>
                  </div>
                )
              ) : null}
            </div>
          </div>
        )}
      </Card>

      {/* 含脱敏占位符时的保存确认 */}
      <Dialog
        open={confirmSaveOpen}
        title="检测到脱敏占位符"
        subtitle="保存内容包含 ***REDACTED*** 字面值"
        icon="warning"
        tone="error"
        size="sm"
        onClose={() => {
          if (!saveBusy) setConfirmSaveOpen(false);
        }}
        actions={
          <>
            <Button variant="text" disabled={saveBusy} onClick={() => setConfirmSaveOpen(false)}>返回修改</Button>
            <Button
              variant="danger"
              icon="save"
              loading={saveBusy}
              onClick={() => {
                try {
                  performSave(JSON.parse(jsonDraft));
                } catch (parseError) {
                  setConfirmSaveOpen(false);
                  setJsonError(`JSON 语法错误：${parseError.message}`);
                }
              }}
            >
              仍然保存
            </Button>
          </>
        }
      >
        <p className="dialog-text">
          当前 JSON 草稿包含从接口读取的脱敏占位符 <code className="mono">***REDACTED***</code>。
          如果直接保存，这些字面值会覆盖原有配置。通常应将其替换为环境变量引用（如 <code className="mono">tokenRef</code>、
          <code className="mono">passwordRef</code>、<code className="mono">secretRefs</code>）后再保存。
        </p>
      </Dialog>
    </div>
  );
}
