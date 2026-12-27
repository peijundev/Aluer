import { useState } from "react";
import Icon from "./Icon.jsx";
import { Button } from "./Button.jsx";

/**
 * 等宽代码块（JSON / 原始响应 / 命令行文本）。
 *
 * WHY：Profile 脱敏结构、Hook rawResponse、ACP prompt 结果等都需要保留原始换行与缩进；
 * 提供一键复制，降低运维人员手工选中长文本的成本。
 */
export function CodeBlock({
  code,
  title,
  language = "json",
  maxHeight = 360,
  actions,
  className = ""
}) {
  const [copied, setCopied] = useState(false);
  const text = typeof code === "string" ? code : JSON.stringify(code ?? null, null, 2);

  async function handleCopy() {
    try {
      if (navigator.clipboard && window.isSecureContext) {
        await navigator.clipboard.writeText(text);
      } else {
        // 非安全上下文（http 局域网访问）下 clipboard API 不可用，降级到临时 textarea。
        const textarea = document.createElement("textarea");
        textarea.value = text;
        textarea.style.position = "fixed";
        textarea.style.opacity = "0";
        document.body.appendChild(textarea);
        textarea.select();
        document.execCommand("copy");
        document.body.removeChild(textarea);
      }
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1800);
    } catch {
      setCopied(false);
    }
  }

  return (
    <div className={`code-block ${className}`.trim()}>
      <div className="code-block__bar">
        <span className="code-block__title">
          <Icon name="code" size={15} />
          {title || language.toUpperCase()}
        </span>
        <div className="code-block__actions">
          {actions}
          <Button variant="text" size="sm" icon={copied ? "check" : "content_copy"} onClick={handleCopy}>
            {copied ? "已复制" : "复制"}
          </Button>
        </div>
      </div>
      <pre className="code-block__pre" style={{ maxHeight }} tabIndex={0}>
        <code>{text}</code>
      </pre>
    </div>
  );
}

export default CodeBlock;
