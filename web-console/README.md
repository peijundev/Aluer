# Aluer ServerUtility Console（web-console）

M5 阶段 Web 控制台：Vite + React 19 + 原生 CSS，实现 Material 3 设计系统，直接调用
engine-server 的 `/api/**` 接口与 `/api/console/stream/overview` SSE 实时流。

## 开发与构建

```bash
npm install
npm run dev      # http://0.0.0.0:4173，/api 代理到 http://localhost:8080
npm run build    # 输出到 ../engine-server/src/main/resources/static（assetsDir: console-assets）
npm run tokens   # 由 ../config/design-tokens/material3.json 重新生成 src/styles/tokens.css
```

`npm run dev` 与 `npm run build` 会自动先执行 `scripts/generate-tokens.mjs`，保证 Web 端与
桌面端共享同一份 Material 3 设计令牌。构建时 `emptyOutDir: true` 会清理 static 目录下旧的
`nebula-assets` 等历史产物。

## 页面

总览、Agents、ACP、Hooks、环境、模块、网络、审计、设置。状态式导航（无 react-router），
支持深色（默认）/浅色主题切换、自动刷新间隔（3/6/10/30 秒）、可选 Bearer Token、引擎地址配置，
以及 SSE 断线时自动回退定时轮询。

## 数据层

- `src/api/client.js`：fetch 封装（`VITE_API_BASE` 或设置页引擎地址、AbortController 超时、
  JSON/错误解析、可选 `Authorization: Bearer <token>`，令牌保存在 localStorage）。
- `src/api/sse.js`：解析 `event: overview` 的 SSE 数据；错误/断线时状态降级为 `degraded`，
  由 App 回退轮询；SSE `live` 时暂停总览轮询。
- 浏览器原生 EventSource 不支持自定义 Authorization 头；启用令牌且 SSE 被拒绝时自动回退
  到带 Bearer 头的 fetch 轮询。
