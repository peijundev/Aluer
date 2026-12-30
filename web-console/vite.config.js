import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// Aluer ServerUtility Web 控制台 Vite 配置。
// WHY：
// - 开发服务器固定 0.0.0.0:4173，便于容器/局域网访问，并把 /api 代理到本机 Spring 引擎 8080；
// - 生产构建直接输出到 engine-server 的静态资源目录，打包进 Spring Boot fat jar 后由引擎同源托管；
// - emptyOutDir=true 会清空旧的 nebula-assets 等历史产物，避免残留旧控制台造成加载混淆。
export default defineConfig({
  plugins: [react()],
  server: {
    host: "0.0.0.0",
    port: 4173,
    proxy: {
      "/api": "http://localhost:8080"
    }
  },
  build: {
    outDir: "../engine-server/src/main/resources/static",
    emptyOutDir: true,
    assetsDir: "console-assets"
  }
});
