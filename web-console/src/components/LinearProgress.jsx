/**
 * Material 3 线性进度条。
 *
 * WHY：同时承载「指标进度（value）」与「不确定加载态（indeterminate）」两种语义：
 * value 为 null/undefined 时渲染循环动画，否则按 0-100 百分比填充。
 * tone 决定语义色，配合文本标签使用，不单独靠颜色传递严重级别。
 */
export function LinearProgress({ value, tone = "primary", label, showValue = false, className = "" }) {
  const indeterminate = value === null || value === undefined || !Number.isFinite(Number(value));
  const clamped = indeterminate ? null : Math.max(0, Math.min(100, Number(value)));
  const classes = [
    "linear-progress",
    `linear-progress--${tone}`,
    indeterminate ? "is-indeterminate" : "",
    className
  ]
    .filter(Boolean)
    .join(" ");

  return (
    <div className="linear-progress-wrap">
      <div
        className={classes}
        role="progressbar"
        aria-label={label || "进度"}
        aria-valuemin={indeterminate ? undefined : 0}
        aria-valuemax={indeterminate ? undefined : 100}
        aria-valuenow={indeterminate ? undefined : Math.round(clamped)}
      >
        <div
          className="linear-progress__bar"
          style={indeterminate ? undefined : { width: `${clamped}%` }}
        />
      </div>
      {showValue && !indeterminate ? (
        <span className="linear-progress__value">{label ? `${label} ` : ""}{Math.round(clamped)}%</span>
      ) : label && !showValue ? (
        <span className="sr-only">{label}</span>
      ) : null}
    </div>
  );
}

export default LinearProgress;
