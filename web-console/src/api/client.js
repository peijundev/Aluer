/**
 * 控制台数据层：统一的 fetch 封装与本地配置读取。
 *
 * WHY：
 * - 引擎地址既可能来自构建期 VITE_API_BASE，也可能来自设置页持久化的地址；
 *   所有请求都通过 resolveUrl 动态解析，修改设置后无需刷新页面即可生效；
 * - 每个请求使用 AbortController 兜底超时，避免引擎无响应时页面永久停留在加载态；
 * - 统一解析非 2xx 响应中的 message/error 字段，让页面与 Snackbar 展示后端真实错误；
 * - 可选的 Bearer token 存于 localStorage，而不是硬编码，方便私有部署按需开启。
 */

export const STORAGE_KEYS = {
  engineBase: "aluer.console.engineBase",
  token: "aluer.console.token",
  theme: "aluer.console.theme",
  autoRefresh: "aluer.console.autoRefresh",
  refreshInterval: "aluer.console.refreshInterval",
  page: "aluer.console.page"
};

export const DEFAULT_TIMEOUT_MS = 15000;

/** 安全读取 localStorage（隐私模式/禁用存储时返回 fallback）。 */
export function readStorage(key, fallback = "") {
  try {
    const value = window.localStorage.getItem(key);
    return value === null ? fallback : value;
  } catch {
    return fallback;
  }
}

/** 安全写入 localStorage，忽略配额或隐私模式异常。 */
export function writeStorage(key, value) {
  try {
    window.localStorage.setItem(key, String(value));
  } catch {
    // 存储不可用时仅失去持久化能力，不应影响控制台运行。
  }
}

/** 移除本地配置项。 */
export function removeStorage(key) {
  try {
    window.localStorage.removeItem(key);
  } catch {
    // 同上。
  }
}

/** 读取持久化的引擎基地址（可能为空字符串，表示使用同源或 Vite 代理）。 */
export function getEngineBase() {
  const stored = readStorage(STORAGE_KEYS.engineBase, "").trim();
  const envBase = (import.meta.env.VITE_API_BASE || "").trim();
  return (stored || envBase).replace(/\/+$/, "");
}

/** 读取可选访问令牌。 */
export function getToken() {
  return readStorage(STORAGE_KEYS.token, "").trim();
}

/** 计算当前生效的后端根地址；空值表示相对当前页面源。 */
export function resolveUrl(path, baseOverride, tokenUnused) {
  const rawPath = String(path || "");
  if (/^https?:\/\//i.test(rawPath)) return rawPath;
  const base = (baseOverride !== undefined ? baseOverride : getEngineBase()).replace(/\/+$/, "");
  return `${base}${rawPath.startsWith("/") ? rawPath : `/${rawPath}`}`;
}

/** 计算 SSE 流地址（供 EventSource 使用）。 */
export function resolveStreamUrl(path, baseOverride) {
  return resolveUrl(path, baseOverride);
}

/** 拼接查询参数，跳过 null/undefined 值。 */
export function buildQuery(params = {}) {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value === undefined || value === null || value === "") continue;
    search.set(key, String(value));
  }
  const query = search.toString();
  return query ? `?${query}` : "";
}

/** 从错误响应体中提取最能说明问题的文本。 */
function extractErrorMessage(data, response) {
  if (data && typeof data === "object") {
    const candidate = data.message || data.error || data.detail || data.reason || data.title;
    if (typeof candidate === "string" && candidate.trim()) return candidate.trim();
    if (data.errors && typeof data.errors === "object") {
      const first = Object.values(data.errors)[0];
      if (typeof first === "string") return first;
    }
  }
  if (typeof data === "string" && data.trim()) {
    return data.trim().slice(0, 300);
  }
  return `请求失败（HTTP ${response.status}${response.statusText ? ` ${response.statusText}` : ""}）`;
}

/**
 * 发送 JSON API 请求。
 *
 * @param {string} path 以 / 开头的 API 路径
 * @param {object} options
 * @param {string} [options.method] HTTP 方法
 * @param {any} [options.body] 请求体，对象会自动 JSON 序列化
 * @param {number} [options.timeout] 超时毫秒数
 * @param {AbortSignal} [options.signal] 外部取消信号
 * @param {string} [options.baseUrl] 覆盖引擎地址（设置页连接测试使用）
 * @param {string} [options.token] 覆盖令牌（设置页连接测试使用）
 */
export async function apiFetch(path, options = {}) {
  const {
    method = "GET",
    body,
    timeout = DEFAULT_TIMEOUT_MS,
    signal,
    baseUrl,
    token,
    headers = {}
  } = options;

  const controller = new AbortController();
  let timedOut = false;
  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, Math.max(1000, timeout));

  // 外部取消信号需要转发到内部 controller，确保组件卸载时请求真正中止。
  if (signal) {
    if (signal.aborted) {
      controller.abort();
    } else {
      signal.addEventListener("abort", () => controller.abort(), { once: true });
    }
  }

  const authToken = token !== undefined ? String(token || "").trim() : getToken();
  const requestHeaders = { Accept: "application/json", ...headers };
  if (authToken) requestHeaders.Authorization = `Bearer ${authToken}`;

  const init = { method: method.toUpperCase(), headers: requestHeaders, signal: controller.signal };
  if (body !== undefined && body !== null && init.method !== "GET" && init.method !== "HEAD") {
    if (typeof body === "string") {
      init.body = body;
    } else {
      requestHeaders["Content-Type"] = "application/json";
      init.body = JSON.stringify(body);
    }
  }

  try {
    const response = await fetch(resolveUrl(path, baseUrl), init);
    const text = await response.text();
    let data = null;
    if (text) {
      try {
        data = JSON.parse(text);
      } catch {
        data = text;
      }
    }
    if (!response.ok) {
      const error = new Error(extractErrorMessage(data, response));
      error.status = response.status;
      error.data = data;
      throw error;
    }
    return data;
  } catch (error) {
    if (error && error.name === "AbortError") {
      const aborted = new Error(timedOut ? `请求超时（${Math.round(timeout / 1000)} 秒）` : "请求已取消");
      aborted.name = "AbortError";
      aborted.timedOut = timedOut;
      throw aborted;
    }
    // 原生 fetch 只在网络层失败时抛出 TypeError；转换成中文提示并保留原始原因便于排查。
    if (error instanceof TypeError) {
      const networkError = new Error(`无法连接引擎：${error.message || "网络不可达"}`);
      networkError.cause = error;
      throw networkError;
    }
    throw error;
  } finally {
    clearTimeout(timer);
  }
}


/**
 * 以原始字节上传（插件/模组 JAR）。与 apiFetch 共用鉴权与地址解析。
 */
export async function apiUploadBytes(path, fileOrBlob, options = {}) {
  const { method = "POST", query = {}, timeout = 120000, filename } = options;
  const search = buildQuery({ ...query, ...(filename ? { filename } : {}) });
  const url = resolveUrl(`${path}${search}`);
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), Math.max(1000, timeout));
  const headers = { Accept: "application/json", "Content-Type": "application/octet-stream" };
  const authToken = getToken();
  if (authToken) headers.Authorization = `Bearer ${authToken}`;
  try {
    const response = await fetch(url, { method, headers, body: fileOrBlob, signal: controller.signal });
    const text = await response.text();
    let data = null;
    if (text) {
      try { data = JSON.parse(text); } catch { data = text; }
    }
    if (!response.ok) {
      const error = new Error(extractErrorMessage(data, response));
      error.status = response.status;
      error.data = data;
      throw error;
    }
    return data;
  } finally {
    clearTimeout(timer);
  }
}
