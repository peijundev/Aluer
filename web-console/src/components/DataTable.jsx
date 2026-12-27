/**
 * Material 3 风格数据表格。
 *
 * WHY：统一表头、斑马/悬停色调、横向滚动与空状态，避免每个页面各自维护表格样式。
 * columns 定义：
 *   { key, label, render?(row), mono?, align?, width?, className? }
 * render 返回值可以直接是 React 节点；缺省取 row[key]。
 */
export function DataTable({
  columns,
  rows,
  rowKey,
  emptyText = "暂无数据",
  dense = false,
  className = "",
  onRowClick,
  ariaLabel
}) {
  const safeRows = Array.isArray(rows) ? rows : [];
  return (
    <div className={`table-scroll ${className}`.trim()}>
      <table className={`data-table ${dense ? "data-table--dense" : ""}`.trim()} aria-label={ariaLabel}>
        <thead>
          <tr>
            {columns.map((column) => (
              <th
                key={column.key}
                scope="col"
                style={column.width ? { width: column.width } : undefined}
                className={[
                  column.align === "right" ? "align-right" : "",
                  column.align === "center" ? "align-center" : "",
                  column.className || ""
                ]
                  .filter(Boolean)
                  .join(" ")}
              >
                {column.label}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {safeRows.length === 0 ? (
            <tr>
              <td className="data-table__empty" colSpan={columns.length || 1}>
                {emptyText}
              </td>
            </tr>
          ) : (
            safeRows.map((row, index) => {
              const key = rowKey ? rowKey(row, index) : index;
              const content = (
                <tr
                  key={key}
                  onClick={onRowClick ? () => onRowClick(row, index) : undefined}
                  className={onRowClick ? "is-clickable" : undefined}
                >
                  {columns.map((column) => {
                    const value = column.render ? column.render(row, index) : row?.[column.key];
                    const isEmpty = value === null || value === undefined || value === "";
                    return (
                      <td
                        key={column.key}
                        className={[
                          column.mono ? "mono" : "",
                          column.align === "right" ? "align-right" : "",
                          column.align === "center" ? "align-center" : "",
                          column.cellClassName || ""
                        ]
                          .filter(Boolean)
                          .join(" ")}
                      >
                        {isEmpty ? <span className="muted">—</span> : value}
                      </td>
                    );
                  })}
                </tr>
              );
              return content;
            })
          )}
        </tbody>
      </table>
    </div>
  );
}

export default DataTable;
