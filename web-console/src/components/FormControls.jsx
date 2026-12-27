/**
 * 表单基础控件包装：字段标签、辅助文本、开关。
 *
 * WHY：让所有页面的表单具备一致的间距、错误提示与可访问性关联（label htmlFor）。
 * 输入控件本身仍使用原生 input/select/textarea，通过全局 .text-input 等类名套用 M3 外观。
 */
export function Field({ label, htmlFor, hint, error, required = false, children, className = "" }) {
  return (
    <div className={`field ${error ? "field--error" : ""} ${className}`.trim()}>
      {label ? (
        <label className="field__label" htmlFor={htmlFor}>
          {label}
          {required ? <span className="field__required" aria-hidden="true"> *</span> : null}
        </label>
      ) : null}
      {children}
      {error ? (
        <p className="field__error" role="alert">{error}</p>
      ) : hint ? (
        <p className="field__hint">{hint}</p>
      ) : null}
    </div>
  );
}

/** Material 3 风格开关，用于自动刷新、启用 Hook 等布尔项。 */
export function Switch({ checked, onChange, label, id, disabled = false, description }) {
  return (
    <label className={`switch-field ${disabled ? "is-disabled" : ""}`.trim()} htmlFor={id}>
      <span className="switch-field__text">
        <span className="switch-field__label">{label}</span>
        {description ? <span className="switch-field__description">{description}</span> : null}
      </span>
      <span className={`switch ${checked ? "is-checked" : ""}`.trim()}>
        <input
          id={id}
          type="checkbox"
          role="switch"
          checked={checked}
          disabled={disabled}
          onChange={(event) => onChange?.(event.target.checked)}
        />
        <span className="switch__track" aria-hidden="true">
          <span className="switch__thumb" />
        </span>
      </span>
    </label>
  );
}

export default Field;
