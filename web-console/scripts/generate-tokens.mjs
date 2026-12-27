#!/usr/bin/env node
/**
 * Material 3 设计令牌生成器。
 *
 * WHY：桌面端（Compose Material 3）与 Web 控制台必须共享同一份设计令牌定义，
 * 避免两端色彩角色、字体、圆角与间距各自漂移。本脚本在 dev/build 前由 npm
 * 生命周期自动调用，直接读取仓库根目录 config/design-tokens/material3.json，
 * 生成 src/styles/tokens.css（不手写色彩数值）。
 */
import { readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = dirname(fileURLToPath(import.meta.url));
const projectRoot = resolve(__dirname, "..");
const tokensPath = resolve(projectRoot, "../config/design-tokens/material3.json");
const outputPath = resolve(projectRoot, "src/styles/tokens.css");

const tokens = JSON.parse(readFileSync(tokensPath, "utf-8"));

/** camelCase / PascalCase 转 kebab-case，用于生成稳定的 CSS 自定义属性名。 */
function kebab(value) {
  return String(value)
    .replace(/([a-z0-9])([A-Z])/g, "$1-$2")
    .replace(/([A-Z])([A-Z][a-z])/g, "$1-$2")
    .toLowerCase();
}

/** 生成一组色彩角色变量（--md-sys-color-*）。 */
function colorVars(roles) {
  return Object.entries(roles)
    .map(([name, value]) => `  --md-sys-color-${kebab(name)}: ${value};`)
    .join("\n");
}

/** 生成语义状态色变量：info/success/warning/critical/unknown。 */
function semanticVars(semantic, mode) {
  return Object.entries(semantic)
    .map(([name, pair]) => `  --md-sys-color-${kebab(name)}: ${pair[mode]};`)
    .join("\n");
}

/** 生成字体族、字阶、形状、间距与密度变量。 */
function foundationVars() {
  const lines = [];
  lines.push("  /* Typography */");
  lines.push(`  --md-sys-font-sans: ${tokens.typography.fontFamilies.sans};`);
  lines.push(`  --md-sys-font-mono: ${tokens.typography.fontFamilies.mono};`);
  for (const [name, style] of Object.entries(tokens.typography.styles)) {
    const prefix = `--md-sys-typescale-${kebab(name)}`;
    lines.push(`  ${prefix}-size: ${style.size}px;`);
    lines.push(`  ${prefix}-line-height: ${style.lineHeight}px;`);
    lines.push(`  ${prefix}-weight: ${style.weight};`);
  }
  lines.push("");
  lines.push("  /* Shape */");
  for (const [name, value] of Object.entries(tokens.shape)) {
    lines.push(`  --md-sys-shape-corner-${kebab(name)}: ${value}px;`);
  }
  lines.push("");
  lines.push("  /* Spacing */");
  for (const [name, value] of Object.entries(tokens.spacing)) {
    lines.push(`  --md-sys-spacing-${kebab(name)}: ${value}px;`);
  }
  lines.push("");
  lines.push("  /* Density */");
  for (const [name, value] of Object.entries(tokens.density)) {
    lines.push(`  --md-sys-density-${kebab(name)}: ${value}px;`);
  }
  return lines.join("\n");
}

const css = `/* ============================================================================
 * Material 3 设计令牌 —— 自动生成，请勿手工编辑。
 *
 * 来源: config/design-tokens/material3.json (${tokens.meta.name} v${tokens.meta.version})
 * 生成: web-console/scripts/generate-tokens.mjs
 *
 * 默认主题为深色（:root 即深色语义），浅色通过 <html data-theme="light"> 切换。
 * 色彩角色命名遵循 Material 3（primary / onPrimary / surfaceContainer / ...）。
 * ========================================================================== */

:root {
  color-scheme: dark;

${colorVars(tokens.color.dark)}

  /* Semantic status colors (dark) */
${semanticVars(tokens.color.semantic, "dark")}

${foundationVars()}
}

:root[data-theme="dark"] {
  color-scheme: dark;

${colorVars(tokens.color.dark)}

  /* Semantic status colors (dark) */
${semanticVars(tokens.color.semantic, "dark")}
}

:root[data-theme="light"] {
  color-scheme: light;

${colorVars(tokens.color.light)}

  /* Semantic status colors (light) */
${semanticVars(tokens.color.semantic, "light")}
}
`;

mkdirSync(dirname(outputPath), { recursive: true });
writeFileSync(outputPath, css, "utf-8");
console.log(`[tokens] generated ${outputPath} from ${tokensPath}`);
