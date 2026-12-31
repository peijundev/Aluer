import { useCallback, useEffect, useMemo, useState } from "react";
import { apiFetch, apiUploadBytes } from "../api/client.js";
import { useConsole } from "../state/ConsoleContext.jsx";
import { Card, CardHeader } from "../components/Card.jsx";
import { Button } from "../components/Button.jsx";
import { Chip } from "../components/Chip.jsx";
import { SeverityBadge } from "../components/SeverityBadge.jsx";
import { LoadingState, ErrorState, EmptyState } from "../components/StateViews.jsx";
import { asRecord, asArray, asText, asNumber } from "../utils/format.js";

function phaseBadge(instance) {
  if (instance.activeJob && asText(instance.activeJob.status) === "RUNNING") return { text: "任务中", level: "warning" };
  if (instance.serverRunning) return { text: "运行中", level: "success" };
  if (asText(instance.phase) === "FAILED") return { text: "失败", level: "critical" };
  if (asText(instance.phase) === "STOPPED") return { text: "已停止", level: "unknown" };
  return { text: asText(instance.phase, "未配置"), level: "info" };
}

function JavaRuntimePicker({ runtimes, value, onChange, loading, error, onDetect, requiredMajor }) {
  return (
    <div style={{ display: "grid", gap: 6 }}>
      <div style={{ display: "flex", gap: 8, alignItems: "flex-end", flexWrap: "wrap" }}>
        <label style={{ flex: 1, minWidth: 220 }}>
          Java 运行时
          <select value={value} onChange={(e) => onChange(e.target.value)}>
            <option value="">自动选择（按版本要求匹配，缺少时自动下载托管 Temurin）</option>
            {runtimes.map((runtime) => {
              const path = asText(runtime.path);
              const major = asNumber(runtime.majorVersion, 0);
              const incompatible = requiredMajor && major > 0 && major < requiredMajor;
              return (
                <option key={path} value={path} disabled={incompatible}>
                  Java {major || asText(runtime.version, "?")}
                  {runtime.version && major ? ` · ${asText(runtime.version)}` : ""}
                  {runtime.vendor ? ` · ${asText(runtime.vendor)}` : ""}
                  {runtime.managed ? " · Aluer 托管" : ""}
                  {incompatible ? ` · 不满足 Java ≥ ${requiredMajor}` : ""}
                  {` · ${path}`}
                </option>
              );
            })}
          </select>
        </label>
        <Button variant="outlined" size="sm" loading={loading} onClick={onDetect}>
          {loading ? "正在检测…" : "重新检测系统 Java"}
        </Button>
      </div>
      <span className="muted" style={{ fontSize: 12 }}>
        {loading
          ? "正在扫描系统 Java 运行时…"
          : runtimes.length > 0
            ? `检测到 ${runtimes.length} 个 Java 运行时，可选择本次部署使用的 Java`
            : "未检测到系统 Java；部署时将自动下载托管 Temurin"}
      </span>
      {error ? <span style={{ fontSize: 12, color: "var(--md-error)" }}>{error}</span> : null}
    </div>
  );
}

export default function ServerPage() {
  const { showSnackbar, refreshKey } = useConsole();
  const [instances, setInstances] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [selectedId, setSelectedId] = useState("");
  const [players, setPlayers] = useState(null);
  const [consoleLines, setConsoleLines] = useState([]);
  const [command, setCommand] = useState("");
  const [broadcast, setBroadcast] = useState("");
  const [busy, setBusy] = useState("");
  const [versions, setVersions] = useState([]);
  const [includePrereleases, setIncludePrereleases] = useState(false);
  const [builds, setBuilds] = useState([]);
  const [selectedVersion, setSelectedVersion] = useState("");
  const [selectedBuildId, setSelectedBuildId] = useState("");
  const [eula, setEula] = useState(null);
  const [eulaAgreed, setEulaAgreed] = useState(false);
  const [showCreate, setShowCreate] = useState(false);
  const [createForm, setCreateForm] = useState({ name: "", memoryMb: "2048", serverPort: "", rconPort: "", autoStart: true, platform: "PAPER" });
  const [showSwitch, setShowSwitch] = useState(false);
  const [serverConfig, setServerConfig] = useState(null);
  const [configDraft, setConfigDraft] = useState({});
  const [configBusy, setConfigBusy] = useState(false);
  const [configMessage, setConfigMessage] = useState("");
  const [configDirty, setConfigDirty] = useState(false);
  const [platforms, setPlatforms] = useState([]);
  const [platformVersions, setPlatformVersions] = useState([]);
  const [platformLoaders, setPlatformLoaders] = useState([]);
  const [pVersion, setPVersion] = useState("");
  const [pLoader, setPLoader] = useState("");
  const [javaRuntimes, setJavaRuntimes] = useState([]);
  const [javaPath, setJavaPath] = useState("");
  const [javaDetectLoading, setJavaDetectLoading] = useState(false);
  const [javaDetectError, setJavaDetectError] = useState("");
  const [addons, setAddons] = useState(null);
  const [addonBusy, setAddonBusy] = useState(false);
  const [addonMessage, setAddonMessage] = useState("");

  const loadInstances = useCallback(async ({ silent = false } = {}) => {
    if (!silent) setLoading(true);
    try {
      const result = asRecord(await apiFetch("/api/server/instances"));
      const items = asArray(result.items).map((item) => asRecord(item));
      setInstances({ items, defaultInstanceId: asText(result.defaultInstanceId), enabled: result.enabled === true });
      setError("");
      setSelectedId((current) => {
        if (current && items.some((item) => asText(item.id) === current)) return current;
        const defaultId = asText(result.defaultInstanceId);
        if (defaultId && items.some((item) => asText(item.id) === defaultId)) return defaultId;
        return items.length ? asText(items[0].id) : "";
      });
    } catch (requestError) {
      setError(requestError.message || "加载实例失败");
      if (!silent) setInstances(null);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    loadInstances();
    apiFetch("/api/server/platforms")
      .then((result) => setPlatforms(asArray(asRecord(result).items).map((item) => asRecord(item))))
      .catch(() => setPlatforms([]));
  }, [loadInstances]);

  useEffect(() => {
    if (refreshKey === 0) return;
    loadInstances({ silent: true });
  }, [refreshKey, loadInstances]);

  useEffect(() => {
    const timer = setInterval(() => loadInstances({ silent: true }), 3000);
    return () => clearInterval(timer);
  }, [loadInstances]);

  const items = useMemo(() => asArray(asRecord(instances).items).map((item) => asRecord(item)), [instances]);
  const selected = useMemo(
    () => items.find((item) => asText(item.id) === selectedId) || items[0] || null,
    [items, selectedId]
  );
  const instanceId = selected ? asText(selected.id) : "";
  const phase = selected ? asText(selected.phase, "NOT_CONFIGURED") : "";

  // 选中实例后轮询在线玩家与控制台历史
  useEffect(() => {
    if (!instanceId) {
      setPlayers(null);
      setConsoleLines([]);
      return;
    }
    let cancelled = false;
    async function load() {
      try {
        const history = asRecord(
          await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/console/history?limit=300`)
        );
        if (!cancelled) {
          setConsoleLines(
            asArray(history.items).map((entry) => {
              const item = asRecord(entry);
              return `[${asText(item.level, "INFO")}] ${asText(item.message)}`;
            })
          );
        }
      } catch {
        // 控制台历史失败不阻塞页面
      }
      if (selected && selected.serverRunning) {
        try {
          const result = asRecord(await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/players`));
          if (!cancelled) setPlayers(result);
        } catch {
          if (!cancelled) setPlayers(null);
        }
      } else if (!cancelled) {
        setPlayers(null);
      }
    }
    load();
    const timer = setInterval(load, 2500);
    return () => {
      cancelled = true;
      clearInterval(timer);
    };
  }, [instanceId, selected?.serverRunning]);

  const loadJavaRuntimes = useCallback(async () => {
    setJavaDetectLoading(true);
    setJavaDetectError("");
    try {
      const result = asRecord(await apiFetch("/api/setup/java/runtimes?refresh=true"));
      const list = asArray(result.runtimes)
        .map((item) => asRecord(item))
        .filter((item) => asText(item.path));
      setJavaRuntimes(list);
      setJavaPath((current) => {
        if (!current) return "";
        return list.some((item) => asText(item.path) === current) ? current : "";
      });
    } catch (requestError) {
      setJavaDetectError(requestError.message || "检测系统 Java 失败");
    } finally {
      setJavaDetectLoading(false);
    }
  }, []);

  useEffect(() => {
    setJavaPath(selected ? asText(selected.javaPath) : "");
  }, [selectedId]);

  useEffect(() => {
    if (selected && !selected.eulaAcceptedAt) loadJavaRuntimes();
  }, [selected?.id, selected?.eulaAcceptedAt, loadJavaRuntimes]);

  // 加载 Paper 版本目录
  const loadVersions = useCallback(async (prerelease = includePrereleases) => {
    try {
      const result = asRecord(await apiFetch(`/api/setup/paper/versions?includePrereleases=${prerelease}`));
      const list = asArray(result.versions).map((item) => asRecord(item));
      setVersions(list);
      setSelectedVersion((current) => {
        if (current && list.some((v) => asText(v.version) === current)) return current;
        const recommended = list.find((v) => v.recommended === true) || list.find((v) => v.prerelease !== true) || list[0];
        return recommended ? asText(recommended.version) : "";
      });
    } catch (requestError) {
      showSnackbar(requestError.message || "加载 Paper 版本失败", "error");
    }
  }, [includePrereleases, showSnackbar]);

  useEffect(() => {
    if (selected && !selected.eulaAcceptedAt && phase !== "READY") loadVersions();
  }, [selected?.id]);

  useEffect(() => {
    if (!selectedVersion) return;
    apiFetch(`/api/setup/paper/versions/${encodeURIComponent(selectedVersion)}/builds?includePrereleases=${includePrereleases}`)
      .then((result) => {
        const list = asArray(asRecord(result).builds).map((item) => asRecord(item));
        setBuilds(list);
        setSelectedBuildId(list.length ? String(asNumber(list[0].id, 0)) : "");
      })
      .catch(() => setBuilds([]));
  }, [selectedVersion, includePrereleases]);

  useEffect(() => {
    if (selected && phase === "EULA_PENDING" && !selected.eulaAcceptedAt) {
      apiFetch("/api/setup/eula")
        .then((result) => setEula(asRecord(result)))
        .catch(() => setEula(null));
    }
  }, [selected?.id, phase]);

  async function runAction(key, path, options = {}, successMessage = "操作已提交") {
    setBusy(key);
    try {
      const result = await apiFetch(path, { timeout: 40000, ...options });
      const message = asText(asRecord(result).message, successMessage);
      showSnackbar(message || successMessage, "success");
      await loadInstances({ silent: true });
      return result;
    } catch (requestError) {
      showSnackbar(requestError.message || "操作失败", "error");
      return null;
    } finally {
      setBusy("");
    }
  }

  async function createInstance() {
    const memory = Number(createForm.memoryMb);
    if (!createForm.name.trim()) {
      showSnackbar("请输入实例名称", "error");
      return;
    }
    if (!Number.isFinite(memory) || memory < 128) {
      showSnackbar("内存至少 128 MB", "error");
      return;
    }
    const body = {
      name: createForm.name.trim(),
      memoryMb: memory,
      autoStart: createForm.autoStart,
      platform: createForm.platform || "PAPER"
    };
    if (createForm.serverPort.trim()) body.serverPort = Number(createForm.serverPort);
    if (createForm.rconPort.trim()) body.rconPort = Number(createForm.rconPort);
    setBusy("create");
    try {
      const result = asRecord(await apiFetch("/api/server/instances", { method: "POST", body }));
      showSnackbar(`实例 ${asText(result.name, result.id)} 已创建`, "success");
      setSelectedId(asText(result.id));
      setShowCreate(false);
      setCreateForm({ name: "", memoryMb: "2048", serverPort: "", rconPort: "", autoStart: true });
      await loadInstances({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || "创建失败", "error");
    } finally {
      setBusy("");
    }
  }

  async function downloadSelected(switchVersion = false) {
    if (!selected || !selectedVersion) {
      showSnackbar("请选择 Paper 版本", "error");
      return;
    }
    const body = { version: selectedVersion, buildId: selectedBuildId ? Number(selectedBuildId) : null };
    if (javaPath) body.javaPath = javaPath;
    const path = switchVersion
      ? `/api/server/instances/${encodeURIComponent(instanceId)}/version`
      : `/api/server/instances/${encodeURIComponent(instanceId)}/download`;
    setBusy(switchVersion ? "switch" : "download");
    try {
      const result = await apiFetch(path, { method: "POST", body, timeout: 30000 });
      showSnackbar(asText(asRecord(result).message, `已开始下载 Paper ${selectedVersion}`), "success");
      if (switchVersion) setShowSwitch(false);
      await loadInstances({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || "下载失败", "error");
    } finally {
      setBusy("");
    }
  }

  async function sendCommand(rawCommand = command) {
    const cmd = rawCommand.trim();
    if (!instanceId || !cmd) return;
    setBusy("command");
    try {
      const result = asRecord(
        await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/console/command`, {
          method: "POST",
          body: { command: cmd },
          timeout: 20000
        })
      );
      setConsoleLines((lines) => [
        ...lines.slice(-400),
        `> ${cmd}`,
        asText(result.output, "（无输出）")
      ]);
      setCommand("");
      await loadInstances({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || "命令执行失败", "error");
    } finally {
      setBusy("");
    }
  }

  async function sendBroadcast() {
    const text = broadcast.trim();
    if (!instanceId || !text) {
      showSnackbar("广播内容不能为空", "error");
      return;
    }
    setBusy("broadcast");
    try {
      await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/broadcast`, {
        method: "POST",
        body: { message: text }
      });
      showSnackbar(`已以服务器身份广播：${text}`, "success");
      setBroadcast("");
    } catch (requestError) {
      showSnackbar(requestError.message || "广播失败", "error");
    } finally {
      setBusy("");
    }
  }

  async function playerAction(player, action, customReason = "") {
    let reason = customReason;
    if (["kick", "ban", "ban-ip"].includes(action) && !reason) {
      reason = window.prompt(`请输入 ${player} 的${action === "kick" ? "踢出" : "封禁"}原因：`, "Aluer 管理操作") || "";
    }
    setBusy(`player-${action}-${player}`);
    try {
      const result = asRecord(
        await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/players/${encodeURIComponent(player)}/action`, {
          method: "POST",
          body: { action, reason }
        })
      );
      showSnackbar(`已对 ${player} 执行 ${action}${asText(result.output) ? `：${asText(result.output)}` : ""}`, "success");
      await loadInstances({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || "玩家操作失败", "error");
    } finally {
      setBusy("");
    }
  }

  async function whitelistAction(action) {
    if (!instanceId) return;
    setBusy(`whitelist-${action}`);
    try {
      const result = asRecord(
        await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/whitelist`, {
          method: "POST",
          body: { action }
        })
      );
      showSnackbar(`白名单 ${action}：${asText(result.output, "已执行")}`, "success");
    } catch (requestError) {
      showSnackbar(requestError.message || "白名单操作失败", "error");
    } finally {
      setBusy("");
    }
  }

  function applyConfigResult(result) {
    const cfg = asRecord(result.config);
    if (Object.keys(cfg).length) {
      setServerConfig(cfg);
      const draft = {};
      asArray(cfg.entries).forEach((item) => {
        const entry = asRecord(item);
        draft[asText(entry.key)] = asText(entry.value);
      });
      setConfigDraft(draft);
      setConfigDirty(false);
    }
    const changedKeys = asArray(result.changedKeys).map((k) => asText(k));
    if (result.restarting === true) setConfigMessage("已保存配置，正在重启服务端使配置生效");
    else if (result.restartRequired === true) setConfigMessage("已保存配置；服务端正在运行，需要重启后生效");
    else if (changedKeys.length) setConfigMessage("已保存配置，将在下次启动服务端时生效");
    else setConfigMessage("配置未变化");
  }

  const loadServerConfig = useCallback(async (id) => {
    if (!id) return;
    try {
      const result = asRecord(await apiFetch(`/api/server/instances/${encodeURIComponent(id)}/config`));
      setServerConfig(result);
      const draft = {};
      asArray(result.entries).forEach((item) => {
        const entry = asRecord(item);
        draft[asText(entry.key)] = asText(entry.value);
      });
      setConfigDraft(draft);
      setConfigDirty(false);
      setConfigMessage("");
    } catch (requestError) {
      setConfigMessage(requestError.message || "读取 server.properties 失败");
    }
  }, []);

  const configReady = Boolean(selected?.eulaAcceptedAt);
  useEffect(() => {
    setServerConfig(null);
    setConfigDraft({});
    setConfigMessage("");
    setConfigDirty(false);
    if (instanceId && configReady) loadServerConfig(instanceId);
  }, [instanceId, configReady, loadServerConfig]);

  async function saveConfig(restart = false) {
    if (!instanceId || !serverConfig) return;
    const changed = {};
    asArray(serverConfig.entries).map((item) => asRecord(item)).forEach((entry) => {
      const key = asText(entry.key);
      const current = configDraft[key] !== undefined ? configDraft[key] : asText(entry.value);
      if (current !== asText(entry.value)) changed[key] = current;
    });
    if (Object.keys(changed).length === 0) {
      setConfigMessage("配置未变化");
      return;
    }
    setConfigBusy(true);
    try {
      const result = asRecord(
        await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/config`, {
          method: "PUT",
          body: { properties: changed, restart },
          timeout: 45000
        })
      );
      applyConfigResult(result);
      showSnackbar(result.restarting === true ? "已保存配置并提交重启" : "服务器配置已保存", "success");
      if (result.restarting === true) loadInstances({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || "保存服务器配置失败", "error");
    } finally {
      setConfigBusy(false);
    }
  }

  async function uploadServerIcon(file) {
    if (!file || !instanceId) return;
    setConfigBusy(true);
    try {
      const dataUrl = await new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onload = () => resolve(String(reader.result || ""));
        reader.onerror = () => reject(new Error("读取图标文件失败"));
        reader.readAsDataURL(file);
      });
      const result = asRecord(
        await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/icon`, {
          method: "PUT",
          body: { pngBase64: dataUrl, restart: false },
          timeout: 45000
        })
      );
      applyConfigResult(result);
      showSnackbar("服务器图标已更新", "success");
    } catch (requestError) {
      showSnackbar(requestError.message || "上传服务器图标失败", "error");
    } finally {
      setConfigBusy(false);
    }
  }

  async function deleteServerIcon() {
    if (!instanceId) return;
    setConfigBusy(true);
    try {
      const result = asRecord(
        await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/icon?restart=false`, { method: "DELETE" })
      );
      applyConfigResult(result);
      showSnackbar("服务器图标已删除", "success");
    } catch (requestError) {
      showSnackbar(requestError.message || "删除服务器图标失败", "error");
    } finally {
      setConfigBusy(false);
    }
  }

  const configEntries = useMemo(
    () => (serverConfig ? asArray(serverConfig.entries).map((item) => asRecord(item)) : []),
    [serverConfig]
  );
  const configGroups = useMemo(() => {
    const groups = new Map();
    configEntries.forEach((entry) => {
      const group = asText(entry.group, "custom");
      if (!groups.has(group)) groups.set(group, { key: group, title: asText(entry.groupTitle, group), items: [] });
      groups.get(group).items.push(entry);
    });
    const order = ["basic", "world", "network", "custom"];
    return Array.from(groups.values()).sort((a, b) => {
      const ia = order.indexOf(a.key);
      const ib = order.indexOf(b.key);
      return (ia < 0 ? 99 : ia) - (ib < 0 ? 99 : ib);
    });
  }, [configEntries]);

  const selectedPlatform = selected ? asText(selected.platform, "PAPER") : "PAPER";
  const requiresEula = selected ? selected.requiresEula !== false : true;
  const supportsRcon = selected ? selected.supportsRcon !== false : true;
  const supportsAgent = selected ? selected.supportsAgent !== false : true;

  useEffect(() => {
    if (!selected || selectedPlatform === "PAPER" || selected.eulaAcceptedAt) {
      setPlatformVersions([]);
      return;
    }
    apiFetch(`/api/server/platforms/${encodeURIComponent(selectedPlatform)}/versions?includePrereleases=true`)
      .then((result) => {
        const list = asArray(asRecord(result).versions).map((item) => asRecord(item));
        setPlatformVersions(list);
        const recommended = asText(asRecord(result).recommendedVersion) || asText((list.find((v) => v.recommended) || list[0] || {}).version);
        setPVersion(recommended);
      })
      .catch(() => setPlatformVersions([]));
  }, [selected?.id, selectedPlatform, selected?.eulaAcceptedAt]);

  useEffect(() => {
    if (!selected || !pVersion) return;
    apiFetch(`/api/server/platforms/${encodeURIComponent(selectedPlatform)}/versions/${encodeURIComponent(pVersion)}/loaders?includePrereleases=true`)
      .then((result) => {
        const list = asArray(asRecord(result).loaders).map((item) => asRecord(item));
        setPlatformLoaders(list);
        setPLoader(asText(asRecord(result).recommendedLoaderVersion) || asText((list[0] || {}).id));
      })
      .catch(() => setPlatformLoaders([]));
  }, [selected?.id, selectedPlatform, pVersion]);

  const loadAddons = useCallback(async (id) => {
    if (!id) return;
    try {
      const result = asRecord(await apiFetch(`/api/server/instances/${encodeURIComponent(id)}/addons`));
      setAddons(result);
    } catch (requestError) {
      setAddonMessage(requestError.message || "加载插件/模组失败");
    }
  }, []);

  useEffect(() => {
    setAddons(null);
    setAddonMessage("");
    if (instanceId && selected?.eulaAcceptedAt) loadAddons(instanceId);
  }, [instanceId, selected?.eulaAcceptedAt, loadAddons]);

  useEffect(() => {
    if (selected && !requiresEula && phase === "EULA_PENDING") {
      apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/initialize`, { method: "POST" })
        .then(() => loadInstances({ silent: true }))
        .catch(() => {});
    }
  }, [selected?.id, phase, requiresEula]);

  async function uploadAddonFile(file) {
    if (!file || !instanceId) return;
    setAddonBusy(true);
    try {
      const result = asRecord(await apiUploadBytes(`/api/server/instances/${encodeURIComponent(instanceId)}/addons`, file, {
        filename: file.name,
        query: { replace: "false", restart: "false" },
      }));
      setAddons(asRecord(result.addons));
      setAddonMessage(asText(result.message, "已上传"));
      showSnackbar(asText(result.message, "已上传"), "success");
      await loadInstances({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || "上传插件/模组失败", "error");
    } finally {
      setAddonBusy(false);
    }
  }

  async function toggleAddon(fileName) {
    if (!instanceId) return;
    setAddonBusy(true);
    try {
      const result = asRecord(await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/addons/${encodeURIComponent(fileName)}/toggle`, { method: "POST" }));
      setAddons(asRecord(result.addons));
      setAddonMessage(asText(result.message, "已更新"));
    } catch (requestError) {
      showSnackbar(requestError.message || "切换状态失败", "error");
    } finally {
      setAddonBusy(false);
    }
  }

  async function deleteAddon(fileName) {
    if (!instanceId) return;
    if (!window.confirm(`确定删除 ${fileName}？`)) return;
    setAddonBusy(true);
    try {
      const result = asRecord(await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/addons/${encodeURIComponent(fileName)}`, { method: "DELETE" }));
      setAddons(asRecord(result.addons));
      setAddonMessage(asText(result.message, "已删除"));
    } catch (requestError) {
      showSnackbar(requestError.message || "删除失败", "error");
    } finally {
      setAddonBusy(false);
    }
  }

  async function downloadPlatform(restart = false) {
    if (!instanceId || !pVersion) return;
    setBusy("download");
    try {
      const result = await apiFetch(`/api/server/instances/${encodeURIComponent(instanceId)}/${restart ? "version" : "download"}`, {
        method: "POST", timeout: 40000,
        body: { gameVersion: pVersion, version: pVersion, loaderVersion: pLoader || undefined, javaPath: javaPath || undefined },
      });
      showSnackbar(asText(asRecord(result).message, "已提交下载/安装任务"), "success");
      await loadInstances({ silent: true });
    } catch (requestError) {
      showSnackbar(requestError.message || "下载失败", "error");
    } finally {
      setBusy("");
    }
  }

  const selectedSummary = versions.find((item) => asText(item.version) === selectedVersion);
  const selectedPlatformVersion = platformVersions.find((item) => asText(item.version) === pVersion);

  return (
    <div className="page server-page">
      <div className="page-header-row" style={{ display: "flex", gap: 12, alignItems: "center", marginBottom: 16 }}>
        <div style={{ flex: 1 }}>
          <h2 style={{ margin: 0 }}>服务器管理</h2>
          <p className="muted" style={{ margin: "4px 0 0" }}>
            多平台实例托管、实时控制台、服务器身份广播与玩家原生控制
          </p>
        </div>
        <Button variant="outlined" icon="refresh" loading={loading} onClick={() => loadInstances()}>刷新</Button>
        <Button icon="add" onClick={() => { loadVersions(); setShowCreate((v) => !v); }}>新建实例</Button>
      </div>

      {instances && instances.enabled === false ? (
        <Card>
          <CardHeader icon="warning" title="自托管功能未启用" subtitle="desktop Profile 默认启用；server 模式需设置 SERVERGUARD_SELFHOST_ENABLED=true" />
        </Card>
      ) : null}

      {showCreate ? (
        <Card>
          <CardHeader icon="add" title="新建服务端实例" subtitle="实例目录将位于 <Aluer目录>/server/<实例ID>" />
          <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(180px, 1fr))", gap: 12 }}>
            <label>
              服务器平台
              <select value={createForm.platform} onChange={(e) => setCreateForm({ ...createForm, platform: e.target.value })}>
                {(platforms.length ? platforms : [{ id: "PAPER", displayName: "Paper" }]).map((p) => (
                  <option key={asText(p.id)} value={asText(p.id)}>{asText(p.displayName)} · {asText(p.addonKind, "plugin")} · {p.supportsAgent === false ? "无 Agent" : "Agent"}</option>
                ))}
              </select>
            </label>
            <label>
              实例名称
              <input value={createForm.name} onChange={(e) => setCreateForm({ ...createForm, name: e.target.value })} placeholder="例如：生存服" />
            </label>
            <label>
              内存 MB
              <input value={createForm.memoryMb} onChange={(e) => setCreateForm({ ...createForm, memoryMb: e.target.value.replace(/\D/g, "") })} />
            </label>
            <label>
              游戏端口（留空自动）
              <input value={createForm.serverPort} onChange={(e) => setCreateForm({ ...createForm, serverPort: e.target.value.replace(/\D/g, "") })} />
            </label>
            <label>
              RCON 端口（留空自动）
              <input value={createForm.rconPort} onChange={(e) => setCreateForm({ ...createForm, rconPort: e.target.value.replace(/\D/g, "") })} />
            </label>
          </div>
          <div style={{ marginTop: 12, display: "flex", gap: 12, alignItems: "center" }}>
            <label style={{ display: "flex", alignItems: "center", gap: 6 }}>
              <input type="checkbox" checked={createForm.autoStart} onChange={(e) => setCreateForm({ ...createForm, autoStart: e.target.checked })} />
              启动 Aluer 时自动启动
            </label>
            <Button loading={busy === "create"} onClick={createInstance}>创建实例</Button>
            <Button variant="text" onClick={() => setShowCreate(false)}>取消</Button>
          </div>
        </Card>
      ) : null}

      {loading && !instances ? (
        <LoadingState label="正在加载服务器实例…" />
      ) : error && !instances ? (
        <ErrorState title="加载失败" message={error} onRetry={() => loadInstances()} />
      ) : items.length === 0 ? (
        <EmptyState icon="dns" title="还没有服务端实例" description="点击“新建实例”选择平台与版本并下载托管" />
      ) : (
        <div style={{ display: "grid", gridTemplateColumns: "minmax(220px, 300px) 1fr", gap: 16, alignItems: "start" }}>
          <Card>
            <CardHeader title="实例列表" subtitle={`${items.length} 个实例`} />
            <div style={{ display: "grid", gap: 8 }}>
              {items.map((item) => {
                const id = asText(item.id);
                const badge = phaseBadge(item);
                const active = id === instanceId;
                return (
                  <button
                    key={id}
                    type="button"
                    className="instance-card"
                    onClick={() => setSelectedId(id)}
                    style={{
                      textAlign: "left", padding: 10, borderRadius: 12, cursor: "pointer",
                      border: active ? "1px solid var(--md-primary)" : "1px solid var(--md-outline-variant)",
                      background: active ? "var(--md-secondary-container)" : "transparent"
                    }}
                  >
                    <div style={{ display: "flex", justifyContent: "space-between", gap: 8 }}>
                      <strong>{asText(item.name, id)}</strong>
                      <SeverityBadge level={badge.level}>{badge.text}</SeverityBadge>
                    </div>
                    <div className="mono muted" style={{ fontSize: 12 }}>
                      {id} · {asText(item.platform, "PAPER")} · {asText(item.gameVersion || item.paperVersion, "未选择版本")}{item.paperBuild ? ` b${item.paperBuild}` : ""}
                    </div>
                    <div className="muted" style={{ fontSize: 12 }}>
                      端口 {asNumber(item.serverPort, 25565)} / RCON {asNumber(item.rconPort, 25575)} · {asNumber(item.memoryMb, 2048)} MB
                    </div>
                  </button>
                );
              })}
            </div>
          </Card>

          {selected ? (
            <div style={{ display: "grid", gap: 16 }}>
              <Card>
                <CardHeader
                  icon="dns"
                  title={asText(selected.name, instanceId)}
                  subtitle={`实例 ${instanceId} · ${asText(selected.serverDir)}`}
                  actions={
                    <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
                      {selected.default !== true ? (
                        <Button variant="text" size="sm" onClick={() => runAction("default", `/api/server/instances/${instanceId}/default`, { method: "POST" }, "已设为默认实例")}>设为默认</Button>
                      ) : null}
                      {selected.serverRunning ? (
                        <>
                          <Button
                            variant="tonal" size="sm" loading={busy === "restart"}
                            disabled={Boolean(busy)}
                            onClick={() => {
                              if (window.confirm("确定重启服务端？将先停止再启动并重新接管 RCON。")) {
                                runAction("restart", `/api/server/instances/${instanceId}/restart`, { method: "POST" }, "已提交重启任务");
                              }
                            }}
                          >重启</Button>
                          <Button
                            variant="danger" size="sm" loading={busy === "stop"}
                            disabled={Boolean(busy)}
                            onClick={() => runAction("stop", `/api/server/instances/${instanceId}/stop`, { method: "POST" }, "服务端已停止")}
                          >停止</Button>
                        </>
                      ) : (
                        <Button
                          size="sm" loading={busy === "start"}
                          disabled={Boolean(busy) || !selected.eulaAcceptedAt}
                          onClick={() => runAction("start", `/api/server/instances/${instanceId}/start`, { method: "POST" }, "已提交启动任务")}
                        >启动</Button>
                      )}
                      <Button
                        variant="text" size="sm"
                        onClick={() => {
                          if (window.confirm(`确定删除实例 ${instanceId}？`)) {
                            runAction("delete", `/api/server/instances/${instanceId}?deleteFiles=false`, { method: "DELETE" }, "实例已删除");
                          }
                        }}
                      >删除</Button>
                    </div>
                  }
                />
                <div className="kv-list">
                  <div className="kv-list__row"><dt>阶段</dt><dd className="mono">{phase}</dd></div>
                  <div className="kv-list__row"><dt>服务端版本</dt><dd className="mono">{asText(selected.platform, "PAPER")} {asText(selected.gameVersion || selected.paperVersion, "-")} {asText(selected.loaderVersion, "")}</dd></div>
                  <div className="kv-list__row"><dt>运行状态</dt><dd className="mono">server={String(Boolean(selected.serverRunning))} · rcon={String(Boolean(selected.rconConnected))} · agent={String(Boolean(selected.agentConnected))}</dd></div>
                  <div className="kv-list__row"><dt>端口</dt><dd className="mono">Game {asNumber(selected.serverPort, 25565)} / RCON {asNumber(selected.rconPort, 25575)}</dd></div>
                  <div className="kv-list__row"><dt>Java</dt><dd className="mono">{asText(selected.javaPath, "自动选择（缺少时自动下载 Temurin 到 data/java）")}{selected.managedJava ? " [托管]" : ""}</dd></div>
                  {selected.lastError ? <div className="kv-list__row"><dt>最近错误</dt><dd style={{ color: "var(--md-error)" }}>{asText(selected.lastError)}</dd></div> : null}
                  {selected.activeJob ? (
                    <div className="kv-list__row"><dt>当前任务</dt><dd className="mono">{asText(selected.activeJob.message)} {asNumber(selected.activeJob.progressPercent, 0)}%</dd></div>
                  ) : null}
                </div>
              </Card>

              {/* 安装 / EULA / 切换版本 */}
              {!selected.eulaAcceptedAt && phase !== "READY" ? (
                selectedPlatform !== "PAPER" ? (
                  <Card>
                    <CardHeader icon="download" title={`安装 ${selectedPlatform}`} subtitle={supportsAgent ? "原生 Agent 将按平台适配；当前支持 RCON/控制台托管" : "跨服入口端：无 Agent，使用控制台模式托管"} />
                    {["DOWNLOADING", "INSTALLING", "INITIALIZING", "STARTING_SERVER", "CONNECTING_RCON"].includes(phase) ? (
                      <>
                        <p className="muted">当前阶段 {phase}：{asText(selected.activeJob?.message, "处理中")} {asNumber(selected.activeJob?.progressPercent, 0)}%</p>
                        {["DOWNLOADING", "INSTALLING"].includes(phase) ? (
                          <Button variant="outlined" size="sm" onClick={() => runAction("cancel", `/api/server/instances/${instanceId}/download/cancel`, { method: "POST" }, "已请求取消")}>取消任务</Button>
                        ) : null}
                      </>
                    ) : phase === "EULA_PENDING" ? (
                      <p className="muted">正在初始化并启动服务端…</p>
                    ) : (
                      <div style={{ display: "grid", gap: 12 }}>
                        <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 12 }}>
                          <label>
                            版本
                            <select value={pVersion} onChange={(e) => setPVersion(e.target.value)}>
                              {platformVersions.map((v) => (
                                <option key={asText(v.version)} value={asText(v.version)}>
                                  {asText(v.version)}{v.recommended ? "（推荐）" : ""}{v.prerelease ? "（预发布）" : ""}{v.javaMinimum ? ` · Java ≥ ${asNumber(v.javaMinimum, 17)}` : ""}
                                </option>
                              ))}
                            </select>
                          </label>
                          <label>
                            构建 / Loader
                            <select value={pLoader} onChange={(e) => setPLoader(e.target.value)}>
                              {platformLoaders.map((l) => (
                                <option key={asText(l.id)} value={asText(l.id)}>
                                  {asText(l.id)} · {asText(l.channel, "STABLE")}{l.recommended ? "（推荐）" : ""}
                                </option>
                              ))}
                            </select>
                          </label>
                        </div>
                        <JavaRuntimePicker
                          runtimes={javaRuntimes}
                          value={javaPath}
                          onChange={setJavaPath}
                          loading={javaDetectLoading}
                          error={javaDetectError}
                          onDetect={loadJavaRuntimes}
                          requiredMajor={asNumber(selectedPlatformVersion?.javaMinimum, 0) || null}
                        />
                        <div>
                          <Button loading={busy === "download"} disabled={!pVersion || Boolean(busy)} onClick={() => downloadPlatform(false)}>
                            下载并安装 {selectedPlatform} {pVersion}
                          </Button>
                        </div>
                      </div>
                    )}
                  </Card>
                ) : phase === "EULA_PENDING" ? (
                  <Card>
                    <CardHeader icon="gavel" title="Minecraft EULA" subtitle="需明确同意后才会写入 eula.txt 并自动初始化服务端" />
                    <pre style={{ maxHeight: 240, overflow: "auto", whiteSpace: "pre-wrap", fontSize: 12 }}>{asText(eula?.text, "正在加载 EULA…")}</pre>
                    <label style={{ display: "flex", gap: 8, alignItems: "center", margin: "12px 0" }}>
                      <input type="checkbox" checked={eulaAgreed} onChange={(e) => setEulaAgreed(e.target.checked)} />
                      我已阅读并同意 Minecraft EULA
                    </label>
                    <div style={{ display: "flex", gap: 12 }}>
                      <Button disabled={!eulaAgreed || Boolean(busy)} loading={busy === "agree"} onClick={() => runAction("agree", `/api/server/instances/${instanceId}/eula/agree`, { method: "POST" }, "已同意 EULA，开始初始化")}>同意并继续</Button>
                      <Button variant="outlined" onClick={() => runAction("decline", `/api/server/instances/${instanceId}/eula/decline`, { method: "POST" }, "已暂不接受 EULA")}>暂不接受</Button>
                    </div>
                  </Card>
                ) : ["DOWNLOADING", "INITIALIZING", "STARTING_SERVER", "CONNECTING_RCON"].includes(phase) ? (
                  <Card>
                    <CardHeader
                      icon="download" title="安装进度" subtitle={`当前阶段 ${phase}`}
                      actions={phase === "DOWNLOADING" ? <Button variant="outlined" size="sm" onClick={() => runAction("cancel", `/api/server/instances/${instanceId}/download/cancel`, { method: "POST" }, "已请求取消下载")}>取消下载</Button> : null}
                    />
                    <p className="muted">查看下方控制台输出了解实时安装/Java 下载/初始化日志。</p>
                  </Card>
                ) : (
                  <Card>
                    <CardHeader
                      icon="download" title="安装 Paper 服务端" subtitle="选择 Paper 1.17+ 版本与构建；缺少兼容 Java 时自动下载 Temurin 到 data/java"
                      actions={
                        <label style={{ display: "flex", gap: 6, alignItems: "center", fontSize: 12 }}>
                          <input type="checkbox" checked={includePrereleases} onChange={(e) => { setIncludePrereleases(e.target.checked); loadVersions(e.target.checked); }} />
                          显示预发布版本
                        </label>
                      }
                    />
                    <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 12 }}>
                      <label>
                        Paper 版本
                        <select value={selectedVersion} onChange={(e) => setSelectedVersion(e.target.value)}>
                          {versions.map((item) => (
                            <option key={asText(item.version)} value={asText(item.version)}>
                              {asText(item.version)}{item.recommended ? "（推荐）" : ""}{item.prerelease ? "（预发布）" : ""} · Java ≥ {asNumber(item.javaMinimum, 17)}
                            </option>
                          ))}
                        </select>
                      </label>
                      <label>
                        Build
                        <select value={selectedBuildId} onChange={(e) => setSelectedBuildId(e.target.value)}>
                          {builds.map((build) => (
                            <option key={asText(build.id)} value={asText(build.id)}>
                              build {asText(build.id)} · {asText(build.channel, "STABLE")} · {Math.round(asNumber(build.sizeBytes, 0) / 1048576)} MB
                            </option>
                          ))}
                        </select>
                      </label>
                    </div>
                    {selectedSummary ? (
                      <p className="muted" style={{ marginTop: 8, fontSize: 12 }}>
                        已选择 Paper {asText(selectedSummary.version)} · Java ≥ {asNumber(selectedSummary.javaMinimum, 17)} · 支持状态 {asText(selectedSummary.supportStatus, "-")}
                      </p>
                    ) : null}
                    <div style={{ marginTop: 12 }}>
                      <JavaRuntimePicker
                        runtimes={javaRuntimes}
                        value={javaPath}
                        onChange={setJavaPath}
                        loading={javaDetectLoading}
                        error={javaDetectError}
                        onDetect={loadJavaRuntimes}
                        requiredMajor={asNumber(selectedSummary?.javaMinimum, 0) || null}
                      />
                    </div>
                    <div style={{ marginTop: 12, display: "flex", gap: 12, flexWrap: "wrap" }}>
                      <Button loading={busy === "download"} disabled={!selectedVersion || Boolean(busy)} onClick={() => downloadSelected(false)}>
                        下载并安装 Paper {selectedVersion}
                      </Button>
                      {phase === "FAILED" && selected.eulaAcceptedAt ? (
                        <Button variant="outlined" onClick={() => runAction("init", `/api/server/instances/${instanceId}/initialize`, { method: "POST" }, "已开始重试初始化")}>重试初始化</Button>
                      ) : null}
                    </div>
                  </Card>
                )
              ) : null}

              {selected.eulaAcceptedAt ? (
                <>
                  {phase === "EULA_PENDING" ? (
                    <Card>
                      <CardHeader icon="gavel" title="继续初始化" subtitle="版本切换保留已同意 EULA，继续即可重新启动并接管" />
                      <Button onClick={() => runAction("agree", `/api/server/instances/${instanceId}/eula/agree`, { method: "POST" }, "正在继续初始化")}>继续初始化</Button>
                    </Card>
                  ) : null}
                  <Card>
                    <CardHeader
                      icon="swap_horiz" title="版本管理" subtitle={`当前 Paper ${asText(selected.paperVersion, "-")} build ${asText(selected.paperBuild, "-")}`}
                      actions={<Button variant="outlined" size="sm" onClick={() => { setShowSwitch((v) => !v); if (!showSwitch) loadVersions(); }}>{showSwitch ? "收起" : "切换版本"}</Button>}
                    />
                    {showSwitch ? (
                      <div style={{ display: "grid", gap: 10 }}>
                        <div style={{ display: "flex", gap: 12, flexWrap: "wrap" }}>
                          <label style={{ flex: 1 }}>
                            目标版本
                            <select value={selectedVersion} onChange={(e) => setSelectedVersion(e.target.value)}>
                              {versions.map((item) => (
                                <option key={asText(item.version)} value={asText(item.version)}>
                                  {asText(item.version)}{item.prerelease ? "（预发布）" : ""} · Java ≥ {asNumber(item.javaMinimum, 17)}
                                </option>
                              ))}
                            </select>
                          </label>
                          <label style={{ flex: 1 }}>
                            Build
                            <select value={selectedBuildId} onChange={(e) => setSelectedBuildId(e.target.value)}>
                              {builds.map((build) => (
                                <option key={asText(build.id)} value={asText(build.id)}>build {asText(build.id)} · {asText(build.channel, "STABLE")}</option>
                              ))}
                            </select>
                          </label>
                        </div>
                        <div>
                          <Button loading={busy === "switch"} disabled={!selectedVersion || Boolean(busy)} onClick={() => downloadSelected(true)}>
                            下载并切换版本（保留世界/配置/EULA）
                          </Button>
                        </div>
                      </div>
                    ) : null}
                  </Card>

                  <Card>
                    <CardHeader
                      icon="tune"
                      title="服务器配置（server.properties）"
                      subtitle="MOTD / 服务器图标 / 正版验证 / 难度与玩法 / 网络参数；保存后多数设置需重启服务端生效"
                    />
                    {!serverConfig ? (
                      <p className="muted">{configMessage || "正在读取 server.properties…"}</p>
                    ) : (
                      <div style={{ display: "grid", gap: 12 }}>
                        {(() => {
                          const icon = asRecord(serverConfig.icon);
                          return (
                            <div style={{ display: "flex", gap: 12, alignItems: "center", flexWrap: "wrap" }}>
                              {icon.present === true && asText(icon.dataUrl) ? (
                                <img
                                  src={asText(icon.dataUrl)}
                                  alt="服务器图标"
                                  width={64}
                                  height={64}
                                  style={{ borderRadius: 8, imageRendering: "pixelated" }}
                                />
                              ) : (
                                <div
                                  style={{
                                    width: 64, height: 64, borderRadius: 8, display: "flex",
                                    alignItems: "center", justifyContent: "center", fontSize: 12,
                                    background: "var(--md-surface-variant)"
                                  }}
                                >
                                  无图标
                                </div>
                              )}
                              <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
                                <strong>服务器图标（64×64 PNG，最大 512 KB）</strong>
                                <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
                                  <input
                                    type="file"
                                    accept="image/png"
                                    disabled={configBusy}
                                    onChange={(e) => {
                                      const file = e.target.files && e.target.files[0];
                                      if (file) uploadServerIcon(file);
                                      e.target.value = "";
                                    }}
                                  />
                                  {icon.present === true ? (
                                    <Button variant="text" size="sm" disabled={configBusy} onClick={deleteServerIcon}>删除图标</Button>
                                  ) : null}
                                </div>
                              </div>
                            </div>
                          );
                        })()}
                        {configMessage ? <p className="muted" style={{ margin: 0, fontSize: 12 }}>{configMessage}</p> : null}
                        {configGroups.map((group) => (
                          <div key={group.key} style={{ display: "grid", gap: 10 }}>
                            <strong>{group.title}</strong>
                            {group.items.map((entry) => {
                              const key = asText(entry.key);
                              const type = asText(entry.type, "string");
                              const value = configDraft[key] !== undefined ? configDraft[key] : asText(entry.value);
                              const options = asArray(entry.options).map((item) => asText(item));
                              const range = entry.minValue != null || entry.maxValue != null
                                ? ` · 范围 ${entry.minValue ?? "-"}..${entry.maxValue ?? "-"}`
                                : "";
                              return (
                                <label key={key} style={{ display: "grid", gap: 4 }}>
                                  <span>
                                    {asText(entry.label, key)}{" "}
                                    <span className="mono muted" style={{ fontSize: 11 }}>{key}</span>
                                  </span>
                                  {type === "boolean" ? (
                                    <input
                                      type="checkbox"
                                      checked={value === "true"}
                                      style={{ width: 18, height: 18, justifySelf: "start" }}
                                      onChange={(e) => {
                                        setConfigDraft((prev) => ({ ...prev, [key]: e.target.checked ? "true" : "false" }));
                                        setConfigDirty(true);
                                      }}
                                    />
                                  ) : type === "enum" ? (
                                    <select
                                      value={value}
                                      onChange={(e) => {
                                        setConfigDraft((prev) => ({ ...prev, [key]: e.target.value }));
                                        setConfigDirty(true);
                                      }}
                                    >
                                      {options.map((option) => <option key={option} value={option}>{option}</option>)}
                                    </select>
                                  ) : key === "motd" ? (
                                    <textarea
                                      rows={3}
                                      value={value}
                                      onChange={(e) => {
                                        setConfigDraft((prev) => ({ ...prev, [key]: e.target.value }));
                                        setConfigDirty(true);
                                      }}
                                    />
                                  ) : (
                                    <input
                                      value={value}
                                      inputMode={type === "int" ? "numeric" : undefined}
                                      onChange={(e) => {
                                        const next = e.target.value;
                                        if (type === "int" && !/^-?\d*$/.test(next)) return;
                                        setConfigDraft((prev) => ({ ...prev, [key]: next }));
                                        setConfigDirty(true);
                                      }}
                                    />
                                  )}
                                  {asText(entry.description) || range ? (
                                    <span className="muted" style={{ fontSize: 12 }}>
                                      {asText(entry.description)}{range}
                                    </span>
                                  ) : null}
                                </label>
                              );
                            })}
                          </div>
                        ))}
                        <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
                          <Button loading={configBusy} disabled={configBusy || !configDirty} onClick={() => saveConfig(false)}>保存配置</Button>
                          {selected.serverRunning ? (
                            <Button variant="outlined" loading={configBusy} disabled={configBusy || !configDirty} onClick={() => saveConfig(true)}>
                              保存并重启生效
                            </Button>
                          ) : null}
                          <Button
                            variant="text"
                            disabled={configBusy || !configDirty}
                            onClick={() => {
                              const draft = {};
                              configEntries.forEach((entry) => { draft[asText(entry.key)] = asText(entry.value); });
                              setConfigDraft(draft);
                              setConfigDirty(false);
                              setConfigMessage("");
                            }}
                          >重置未保存更改</Button>
                          <Button variant="text" disabled={configBusy} onClick={() => loadServerConfig(instanceId)}>重新加载</Button>
                        </div>
                      </div>
                    )}
                  </Card>

                  <Card>
                    <CardHeader
                      icon="extension"
                      title={`插件 / 模组（${selected.addonKind || "plugin"}）`}
                      subtitle={`${selected.addonDirectory || "plugins"}/ · 上传 .jar、启用/禁用、删除；运行中修改需重启生效`}
                    />
                    <div style={{ display: "grid", gap: 10 }}>
                      <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
                        <input
                          type="file"
                          accept=".jar"
                          disabled={addonBusy}
                          onChange={(e) => {
                            const file = e.target.files && e.target.files[0];
                            if (file) uploadAddonFile(file);
                            e.target.value = "";
                          }}
                        />
                        <Button variant="text" size="sm" disabled={addonBusy} onClick={() => loadAddons(instanceId)}>刷新列表</Button>
                        {addonMessage ? <span className="muted" style={{ fontSize: 12 }}>{addonMessage}</span> : null}
                      </div>
                      {!addons ? (
                        <p className="muted">正在读取插件/模组目录…</p>
                      ) : asArray(addons.items).length === 0 ? (
                        <p className="muted">暂无{selected.addonKind === "mod" ? "模组" : "插件"}</p>
                      ) : (
                        <div style={{ display: "grid", gap: 8 }}>
                          {asArray(addons.items).map((item) => {
                            const addon = asRecord(item);
                            const fileName = asText(addon.fileName);
                            const protectedFile = addon.protected === true;
                            return (
                              <div key={fileName} style={{ display: "flex", gap: 10, alignItems: "center", padding: "8px 0", borderBottom: "1px solid var(--md-outline-variant)" }}>
                                <div style={{ flex: 1 }}>
                                  <div>
                                    <strong>{asText(addon.name, fileName)}</strong>
                                    {asText(addon.version) ? ` v${asText(addon.version)}` : ""}
                                    {protectedFile ? <span className="muted"> · Aluer 托管/受保护</span> : null}
                                  </div>
                                  <div className="muted mono" style={{ fontSize: 12 }}>
                                    {fileName} · {Math.max(1, Math.round(asNumber(addon.sizeBytes, 0) / 1024))} KB
                                    {asText(addon.loader) ? ` · ${asText(addon.loader)}` : ""}
                                    {asArray(addon.authors).length ? ` · ${asArray(addon.authors).map((a) => asText(a)).join(", ")}` : ""}
                                  </div>
                                </div>
                                <label style={{ display: "flex", alignItems: "center", gap: 6 }}>
                                  <input type="checkbox" checked={addon.enabled === true} disabled={protectedFile || addonBusy} onChange={() => toggleAddon(fileName)} />
                                  {addon.enabled === true ? "启用" : "禁用"}
                                </label>
                                <Button variant="text" size="sm" disabled={protectedFile || addonBusy} onClick={() => deleteAddon(fileName)}>删除</Button>
                              </div>
                            );
                          })}
                        </div>
                      )}
                    </div>
                  </Card>

                  <Card>
                    <CardHeader icon="terminal" title="服务器控制台" subtitle="通过 RCON/控制台执行原生命令；实时日志来自引擎日志总线" />
                    <div className="console-box" style={{ background: "#0b0d12", color: "#e6edf3", fontFamily: "monospace", fontSize: 12, borderRadius: 10, padding: 12, maxHeight: 320, overflow: "auto", whiteSpace: "pre-wrap" }}>
                      {consoleLines.length ? consoleLines.join("\n") : "（暂无输出）"}
                    </div>
                    <div style={{ display: "flex", gap: 8, marginTop: 10 }}>
                      <input
                        style={{ flex: 1 }}
                        value={command}
                        onChange={(e) => setCommand(e.target.value)}
                        onKeyDown={(e) => { if (e.key === "Enter") sendCommand(); }}
                        placeholder="输入命令，例如 list / tps / say 欢迎 / save-all"
                      />
                      <Button disabled={!selected.serverRunning || Boolean(busy) || !command.trim()} loading={busy === "command"} onClick={() => sendCommand()}>发送</Button>
                    </div>
                    <div style={{ display: "flex", gap: 6, marginTop: 8, flexWrap: "wrap" }}>
                      {["list", "tps", "save-all", "whitelist list", "plugins"].map((cmd) => (
                        <Button key={cmd} variant="text" size="sm" disabled={!selected.serverRunning || Boolean(busy)} onClick={() => sendCommand(cmd)}>{cmd}</Button>
                      ))}
                    </div>
                  </Card>

                  <Card>
                    <CardHeader icon="campaign" title="服务器广播" subtitle="以服务器身份（say）向全部在线玩家广播" />
                    <div style={{ display: "flex", gap: 8 }}>
                      <input
                        style={{ flex: 1 }}
                        value={broadcast}
                        onChange={(e) => setBroadcast(e.target.value)}
                        onKeyDown={(e) => { if (e.key === "Enter") sendBroadcast(); }}
                        placeholder="输入广播内容"
                      />
                      <Button disabled={!selected.serverRunning || Boolean(busy) || !broadcast.trim()} loading={busy === "broadcast"} onClick={sendBroadcast}>广播</Button>
                    </div>
                  </Card>

                  <Card>
                    <CardHeader
                      icon="group" title="在线玩家与原生控制" subtitle="list / kick / ban / pardon / op / deop / whitelist 等 MC 原生命令"
                      actions={
                        <div style={{ display: "flex", gap: 6 }}>
                          {["on", "off", "list"].map((action) => (
                            <Button key={action} variant="text" size="sm" disabled={!selected.serverRunning || Boolean(busy)} onClick={() => whitelistAction(action)}>白名单 {action}</Button>
                          ))}
                        </div>
                      }
                    />
                    {!selected.serverRunning ? (
                      <p className="muted">服务端未运行</p>
                    ) : !players || players.available !== true ? (
                      <p className="muted">{asText(players?.raw, "正在查询在线玩家…")}</p>
                    ) : (
                      <div style={{ display: "grid", gap: 8 }}>
                        <p className="muted" style={{ margin: 0 }}>在线 {asNumber(players.count, 0)}/{asNumber(players.max, 0)}：{asArray(players.players).map((p) => asText(p)).join(", ") || "无"}</p>
                        {asArray(players.players).map((p) => {
                          const player = asText(p);
                          return (
                            <div key={player} style={{ display: "flex", gap: 6, flexWrap: "wrap", alignItems: "center" }}>
                              <strong className="mono" style={{ minWidth: 100 }}>{player}</strong>
                              {[
                                ["kick", "踢出"], ["ban", "封禁"], ["pardon", "解封"], ["op", "OP"], ["deop", "DEOP"],
                                ["whitelist-add", "白名单+"], ["whitelist-remove", "白名单-"]
                              ].map(([action, label]) => (
                                <Button key={action} variant="text" size="sm" disabled={Boolean(busy)} onClick={() => playerAction(player, action)}>{label}</Button>
                              ))}
                            </div>
                          );
                        })}
                      </div>
                    )}
                  </Card>
                </>
              ) : null}
            </div>
          ) : null}
        </div>
      )}
    </div>
  );
}
