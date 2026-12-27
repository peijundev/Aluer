import { createContext, useContext } from "react";

/**
 * 控制台全局上下文。
 *
 * WHY：引擎地址、令牌、主题、自动刷新、SSE 状态与 Snackbar 属于跨页面共享状态；
 * 用 Context 暴露后，各页面无需层层透传 props，也能在修改设置后立即获得新配置。
 */
export const ConsoleContext = createContext(null);

/** 读取控制台上下文；缺失 Provider 时直接抛出，便于开发期发现挂载错误。 */
export function useConsole() {
  const context = useContext(ConsoleContext);
  if (!context) {
    throw new Error("useConsole 必须在 ConsoleContext.Provider 内使用");
  }
  return context;
}
