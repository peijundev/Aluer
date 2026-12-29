import { useCallback, useEffect, useMemo, useState } from "react";
import { apiFetch } from "../api/client.js";
import { useConsole } from "../state/ConsoleContext.jsx";
import { Card, CardHeader } from "./Card.jsx";
import { Button } from "./Button.jsx";
import { Chip } from "./Chip.jsx";
import { SeverityBadge } from "./SeverityBadge.jsx";
import { LoadingState, ErrorState } from "./StateViews.jsx";
import { asRecord, asArray, asText } from "../utils/format.js";

/**
 * 设置中心：引擎全量配置动态表单（GET/PUT /api/config）。
 * 字段 schema 由后端反射生成，密钥字段不回显明文，需重启项带标记。
 */
export default function EngineConfigPanel() {
  const { showSnackbar } = useConsole();
  const [snapshot, setSnapshot] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [query, setQuery] = useState("");
  const [selectedGroup, setSelectedGroup] = useState("engine");
  const [drafts, setDrafts] = useState({});
  const [textDrafts, setTextDrafts] = useState({});
  const [secretDrafts, setSecretDrafts] = useState({});
  const [invalid, setInvalid] = useState({});
  const [busy, setBusy] = useState(false);
  const [restartInfo, setRestartInfo] = useState([]);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const result = asRecord(await apiFetch("/api/config"));
      setSnapshot(result);
      setError("");
      const groups = asArray(result.groups).map((g) => asRecord(g));
      setSelectedGroup((current) => {
        if (current && groups.some((g) => asText(g.key) === current)) return current;
        return groups.length ? asText(groups[0].key) : "engine";
      });
    } catch (requestError) {
      setError(requestError.message || "加载引擎配置失败");
      setSnapshot(null);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    load();
  }, [load]);

  const groups = useMemo(() => asArray(asRecord(snapshot).groups).map((g) => asRecord(g)), [snapshot]);
  const dirtyCount =
    Object.keys(drafts).length + Object.values(secretDrafts).filter((v) => String(v || "").trim()).length;

  function setDraft(path, value) {
    setDrafts((current) => ({ ...current, [path]: value }));
  }

  function renderField(field) {
    const path = asText(field.path);
    const type = asText(field.type, "string");
    const secret = field.secret === true;
    const options = asArray(field.options).map((o) => asText(o));
    const currentValue = field.value;
    const draft = Object.prototype.hasOwnProperty.call(drafts, path) ? drafts[path] : undefined;
    const inputText =
      textDrafts[path] !== undefined
        ? textDrafts[path]
        : draft !== undefined
          ? typeof draft === "object" ? JSON.stringify(draft) : String(draft)
          : currentValue !== undefined && currentValue !== null
            ? typeof currentValue === "object" ? JSON.stringify(currentValue) : String(currentValue)
            : "";

    let control;
    if (secret) {
      control = (
        <input
          type="password"
          autoComplete="new-password"
          placeholder={field.configured ? "已配置（留空保持不变）" : "未配置"}
          value={secretDrafts[path] ?? ""}
          onChange={(e) => setSecretDrafts((s) => ({ ...s, [path]: e.target.value }))}
        />
      );
    } else if (type === "boolean") {
      const checked = draft !== undefined ? Boolean(draft) : field.configured === true && (currentValue === true || currentValue === "true");
      control = (
        <label style={{ display: "flex", alignItems: "center", gap: 8 }}>
          <input type="checkbox" checked={checked} onChange={(e) => setDraft(path, e.target.checked)} />
          <span className="mono muted">{checked ? "true" : "false"}</span>
        </label>
      );
    } else if (options.length > 0) {
      const value = draft !== undefined ? String(draft) : asText(currentValue, options[0]);
      control = (
        <select value={value} onChange={(e) => setDraft(path, e.target.value)}>
          {options.map((opt) => (
            <option key={opt} value={opt}>{opt}</option>
          ))}
        </select>
      );
    } else if (type === "list" || type === "json") {
      control = (
        <>
          <textarea
            rows={3}
            className="mono"
            value={inputText}
            onChange={(e) => {
              const text = e.target.value;
              setTextDrafts((s) => ({ ...s, [path]: text }));
              try {
                const parsed = text.trim() ? JSON.parse(text) : null;
                setDraft(path, parsed);
                setInvalid((s) => ({ ...s, [path]: false }));
              } catch {
                setInvalid((s) => ({ ...s, [path]: true }));
              }
            }}
          />
          {invalid[path] ? <span style={{ color: "var(--md-error)", fontSize: 12 }}>JSON 格式无效</span> : null}
        </>
      );
    } else {
      control = (
        <input
          value={inputText}
          onChange={(e) => {
            const text = e.target.value;
            setTextDrafts((s) => ({ ...s, [path]: text }));
            if (type === "int" || type === "long") {
              setDraft(path, text.trim() === "" ? text : Number(text));
            } else if (type === "double") {
              setDraft(path, text.trim() === "" ? text : Number(text));
            } else {
              setDraft(path, text);
            }
          }}
        />
      );
    }

    return (
      <div key={path} className="config-field" style={{ padding: "10px 0", borderBottom: "1px solid var(--md-outline-variant)" }}>
        <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap", marginBottom: 4 }}>
          <strong>{asText(field.label, path)}</strong>
          {field.restartRequired ? <SeverityBadge level="warning">需重启</SeverityBadge> : null}
          {secret ? <Chip tone="neutral" mono>密钥</Chip> : null}
          {asText(field.subgroup) ? <span className="muted" style={{ fontSize: 12 }}>{asText(field.subgroup)}</span> : null}
          {asArray(field.envAliases).length ? (
            <span className="mono muted" style={{ fontSize: 11 }}>ENV: {asArray(field.envAliases).map((v) => asText(v)).join(" / ")}</span>
          ) : null}
        </div>
        <div className="mono muted" style={{ fontSize: 11, marginBottom: 4 }}>
          {path}{asText(field.description) ? ` · ${asText(field.description)}` : ""}
        </div>
        <div>{control}</div>
      </div>
    );
  }

  const search = query.trim();
  const visibleGroups = useMemo(() => {
    const groupsArr = groups.map((group) => ({
      key: asText(group.key),
      title: asText(group.title, asText(group.key)),
      description: asText(group.description),
      fields: asArray(group.fields).map((f) => asRecord(f)),
    }));
    if (!search) return groupsArr.filter((g) => g.key === selectedGroup).slice(0, 1);
    return groupsArr
      .map((group) => ({
        ...group,
        fields: group.fields.filter((field) =>
          asText(field.path).toLowerCase().includes(search.toLowerCase()) ||
          asText(field.label).toLowerCase().includes(search.toLowerCase()) ||
          asText(field.description).toLowerCase().includes(search.toLowerCase()) ||
          asText(field.subgroup).toLowerCase().includes(search.toLowerCase())
        )
      }))
      .filter((group) => group.fields.length > 0);
  }, [groups, selectedGroup, search]);

  async function save() {
    if (Object.values(invalid).some(Boolean)) {
      showSnackbar("存在 JSON 格式错误的配置项", "error");
      return;
    }
    const changes = { ...drafts };
    Object.entries(secretDrafts).forEach(([path, value]) => {
      if (String(value || "").trim()) changes[path] = String(value).trim();
    });
    if (Object.keys(changes).length === 0) {
      showSnackbar("没有需要保存的配置变更", "info");
      return;
    }
    setBusy(true);
    try {
      const result = asRecord(await apiFetch("/api/config", { method: "PUT", body: { changes }, timeout: 30000 }));
      if (result.snapshot) setSnapshot(result.snapshot);
      else await load();
      setDrafts({});
      setTextDrafts({});
      setSecretDrafts({});
      setInvalid({});
      const restart = asArray(result.restartRequired).map((p) => asText(p));
      setRestartInfo(restart);
      showSnackbar(
        restart.length ? `配置已保存；以下项需重启生效：${restart.join(", ")}` : "配置已保存并应用",
        "success"
      );
    } catch (requestError) {
      showSnackbar(requestError.message || "保存配置失败", "error");
    } finally {
      setBusy(false);
    }
  }

  return (
    <Card>
      <CardHeader
        icon="tune"
        title="引擎全量配置"
        subtitle={`覆盖全部 serverguard.* / aluer.* 与运行配置；持久化到 ${asText(snapshot?.configFile, "<Aluer目录>/data/config/aluer.yml")}`}
        actions={
          <div style={{ display: "flex", gap: 8, alignItems: "center" }}>
            <Chip tone={dirtyCount > 0 ? "warning" : "neutral"}>{dirtyCount > 0 ? `${dirtyCount} 项未保存` : "无未保存修改"}</Chip>
            <Button variant="text" size="sm" icon="refresh" loading={loading} onClick={load}>刷新</Button>
          </div>
        }
      />
      {loading && !snapshot ? (
        <LoadingState label="正在加载引擎配置…" />
      ) : error && !snapshot ? (
        <ErrorState title="加载失败" message={error} onRetry={load} />
      ) : snapshot ? (
        <div style={{ display: "grid", gap: 12 }}>
          <div className="mono muted" style={{ fontSize: 12 }}>
            数据目录：{asText(snapshot.dataDir)} · 配置文件：{asText(snapshot.configFile)}
          </div>
          {restartInfo.length ? (
            <div className="restart-banner" style={{ background: "var(--md-tertiary-container)", padding: 10, borderRadius: 10, fontSize: 13 }}>
              以下配置已持久化，将在下次启动 Aluer 后生效：{restartInfo.join(", ")}
            </div>
          ) : null}
          <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
            <input
              style={{ flex: 1, minWidth: 220 }}
              placeholder="搜索配置项（路径 / 标签 / 说明）"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
            />
            <Button loading={busy} disabled={dirtyCount === 0 || busy} onClick={save}>保存引擎配置</Button>
            <Button
              variant="outlined"
              disabled={dirtyCount === 0 || busy}
              onClick={() => { setDrafts({}); setTextDrafts({}); setSecretDrafts({}); setInvalid({}); }}
            >放弃更改</Button>
          </div>
          <div style={{ display: "grid", gridTemplateColumns: "200px 1fr", gap: 16, alignItems: "start" }}>
            <div style={{ display: "grid", gap: 6 }}>
              {groups.map((group) => {
                const key = asText(group.key);
                const active = !search && key === selectedGroup;
                return (
                  <button
                    key={key}
                    type="button"
                    onClick={() => { setSelectedGroup(key); setQuery(""); }}
                    style={{
                      textAlign: "left", padding: "8px 10px", borderRadius: 10, cursor: "pointer",
                      border: active ? "1px solid var(--md-primary)" : "1px solid var(--md-outline-variant)",
                      background: active ? "var(--md-secondary-container)" : "transparent"
                    }}
                  >
                    <div><strong>{asText(group.title, key)}</strong></div>
                    <div className="muted" style={{ fontSize: 11 }}>{asArray(group.fields).length} 项</div>
                  </button>
                );
              })}
            </div>
            <div>
              {visibleGroups.length === 0 ? (
                <p className="muted">没有匹配的配置项</p>
              ) : (
                visibleGroups.map((group) => (
                  <div key={group.key} style={{ marginBottom: 16 }}>
                    {search ? <h4 style={{ margin: "8px 0" }}>{group.title}</h4> : null}
                    {!search && group.description ? <p className="muted" style={{ marginTop: 0 }}>{group.description}</p> : null}
                    {group.fields.map(renderField)}
                  </div>
                ))
              )}
            </div>
          </div>
        </div>
      ) : null}
    </Card>
  );
}
