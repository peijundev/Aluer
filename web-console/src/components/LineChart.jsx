import { useMemo, useState } from "react";
import { Tabs } from "./Tabs.jsx";
import { formatTime, formatNumber, formatPercent, asNumber } from "../utils/format.js";
import { EmptyState } from "./StateViews.jsx";

/**
 * 客户端内存历史折线图（SVG 实现）。
 *
 * WHY：
 * - 不引入 Chart.js/Recharts 等重型图表库，直接以 SVG 路径绘制，保证构建体积精简；
 * - 历史点由 App 层在内存中维护（最多 120 点），这里只负责按所选指标渲染折线、
 *   网格、坐标轴与最新值；每个指标使用真实量纲（TPS 0-20，CPU/内存 0-100%，玩家自适应），
 *   避免把不同量纲强行归一化造成误读。
 */
const METRICS = [
  { id: "tps", label: "TPS", color: "var(--md-sys-color-primary)", domain: 20, format: (v) => formatNumber(v, 2), axisFormat: (v) => formatNumber(v, 0), unit: "" },
  { id: "cpu", label: "CPU", color: "var(--md-sys-color-tertiary)", domain: 100, format: (v) => formatPercent(v), axisFormat: (v) => `${Math.round(v)}%`, unit: "%" },
  { id: "memory", label: "内存", color: "var(--md-sys-color-secondary)", domain: 100, format: (v) => formatPercent(v), axisFormat: (v) => `${Math.round(v)}%`, unit: "%" },
  { id: "players", label: "玩家", color: "var(--md-sys-color-success)", domain: null, format: (v) => formatNumber(v, 0), axisFormat: (v) => formatNumber(v, 0), unit: "人" }
];

const VIEW_W = 720;
const VIEW_H = 240;
const PAD = { left: 46, right: 18, top: 16, bottom: 30 };

export function MetricHistoryChart({ history = [], maxPoints = 120 }) {
  const [metricId, setMetricId] = useState("tps");
  const metric = METRICS.find((m) => m.id === metricId) || METRICS[0];
  const points = Array.isArray(history) ? history : [];

  const model = useMemo(() => {
    const values = points.map((p) => asNumber(p[metric.id], 0));
    const dataMax = values.length ? Math.max(...values) : 0;
    let domainMax;
    if (metric.domain) {
      // TPS 固定 0-20 便于识别 20 TPS 满速；百分比固定 0-100。
      domainMax = metric.domain;
    } else {
      // 玩家数自适应上限，至少 10 的整数倍，避免低人数时折线贴顶。
      domainMax = Math.max(10, Math.ceil((dataMax * 1.25) / 10) * 10);
    }
    const plotW = VIEW_W - PAD.left - PAD.right;
    const plotH = VIEW_H - PAD.top - PAD.bottom;
    const coords = values.map((value, index) => {
      const x = values.length <= 1
        ? PAD.left + plotW / 2
        : PAD.left + (index / (values.length - 1)) * plotW;
      const ratio = domainMax > 0 ? Math.min(1, Math.max(0, value / domainMax)) : 0;
      const y = PAD.top + plotH - ratio * plotH;
      return { x, y, value, time: points[index]?.t };
    });
    const linePath = coords
      .map((point, index) => `${index === 0 ? "M" : "L"}${point.x.toFixed(1)} ${point.y.toFixed(1)}`)
      .join(" ");
    const areaPath = coords.length
      ? `${linePath} L${coords[coords.length - 1].x.toFixed(1)} ${(PAD.top + plotH).toFixed(1)} L${coords[0].x.toFixed(1)} ${(PAD.top + plotH).toFixed(1)} Z`
      : "";
    const ticks = [0, 0.25, 0.5, 0.75, 1].map((ratio) => ({
      value: domainMax * ratio,
      y: PAD.top + plotH - ratio * plotH
    }));
    const latest = values.length ? values[values.length - 1] : null;
    return { coords, linePath, areaPath, ticks, domainMax, latest, plotW, plotH };
  }, [points, metric]);

  const tabs = METRICS.map((m) => ({ id: m.id, label: m.label }));

  return (
    <div className="chart">
      <div className="chart__header">
        <div>
          <div className="chart__current">
            <span className="chart__current-label">{metric.label} 当前值</span>
            <strong className="chart__current-value">
              {model.latest === null ? "—" : metric.format(model.latest)}
            </strong>
          </div>
          <p className="chart__caption">
            客户端内存历史 · 已记录 {points.length}/{maxPoints} 个采样点
          </p>
        </div>
        <Tabs
          tabs={tabs}
          value={metricId}
          onChange={setMetricId}
          ariaLabel="历史指标选择"
          variant="secondary"
        />
      </div>

      {points.length < 2 ? (
        <EmptyState
          compact
          icon="show_chart"
          title="正在采集性能样本"
          description="至少需要 2 个采样点才能绘制折线；保持自动刷新或 SSE 连接即可累积趋势。"
        />
      ) : (
        <div className="chart__canvas">
          <svg
            viewBox={`0 0 ${VIEW_W} ${VIEW_H}`}
            className="chart__svg"
            role="img"
            aria-label={`${metric.label} 历史折线图，当前值 ${model.latest === null ? "未知" : metric.format(model.latest)}`}
          >
            {model.ticks.map((tick) => (
              <g key={tick.y}>
                <line
                  x1={PAD.left}
                  x2={VIEW_W - PAD.right}
                  y1={tick.y}
                  y2={tick.y}
                  className="chart__grid"
                />
                <text x={PAD.left - 8} y={tick.y + 4} textAnchor="end" className="chart__axis-label">
                  {metric.axisFormat(tick.value)}
                </text>
              </g>
            ))}
            <line
              x1={PAD.left}
              x2={PAD.left}
              y1={PAD.top}
              y2={VIEW_H - PAD.bottom}
              className="chart__axis"
            />
            <line
              x1={PAD.left}
              x2={VIEW_W - PAD.right}
              y1={VIEW_H - PAD.bottom}
              y2={VIEW_H - PAD.bottom}
              className="chart__axis"
            />
            <path d={model.areaPath} style={{ fill: metric.color }} opacity="0.12" />
            <path
              d={model.linePath}
              fill="none"
              style={{ stroke: metric.color }}
              strokeWidth="2.5"
              strokeLinejoin="round"
              strokeLinecap="round"
            />
            {model.coords.length > 0 ? (
              <circle
                cx={model.coords[model.coords.length - 1].x}
                cy={model.coords[model.coords.length - 1].y}
                r="4"
                style={{ fill: metric.color, stroke: "var(--md-sys-color-surface)" }}
                strokeWidth="2"
              />
            ) : null}
            <text x={PAD.left} y={VIEW_H - 8} className="chart__axis-label">
              {formatTime(points[0]?.t)}
            </text>
            <text x={VIEW_W - PAD.right} y={VIEW_H - 8} textAnchor="end" className="chart__axis-label">
              {formatTime(points[points.length - 1]?.t)}
            </text>
          </svg>
        </div>
      )}
    </div>
  );
}

export default MetricHistoryChart;
