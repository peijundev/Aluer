import React from "react";
import ReactDOM from "react-dom/client";
import App from "./App.jsx";
import "./styles/tokens.css";
import "./styles/base.css";
import "./styles/layout.css";
import "./styles/components.css";
import "./styles/pages.css";

/**
 * 根级错误边界。
 *
 * WHY：控制台任何页面渲染异常时给出可理解的恢复提示，而不是整页空白；
 * 真正错误栈仍输出到控制台，方便排查。
 */
class RootErrorBoundary extends React.Component {
  constructor(props) {
    super(props);
    this.state = { error: null };
  }

  static getDerivedStateFromError(error) {
    return { error };
  }

  componentDidCatch(error, info) {
    console.error("Aluer ServerUtility Console crashed", error, info);
  }

  render() {
    if (this.state.error) {
      return (
        <div className="fatal-shell" role="alert">
          <div className="card fatal-card">
            <span className="fatal-card__badge">ALUER UI RECOVERY</span>
            <h1>控制台界面加载失败</h1>
            <p>前端捕获到运行时错误，引擎服务可能仍在正常运行。请刷新页面；若问题持续，请查看浏览器控制台或重新构建静态资源。</p>
            <pre className="code-block__pre mono">{String(this.state.error?.message || this.state.error)}</pre>
          </div>
        </div>
      );
    }
    return this.props.children;
  }
}

ReactDOM.createRoot(document.getElementById("root")).render(
  <React.StrictMode>
    <RootErrorBoundary>
      <App />
    </RootErrorBoundary>
  </React.StrictMode>
);
