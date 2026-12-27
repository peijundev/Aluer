package com.aluer.ai;

import java.util.ArrayList;
import java.util.List;

/**
 * AI 分析结果模型（由 ACP Hook 的结构化输出转换而来）。
 *
 * <p>WHY：M3 阶段移除内置大模型调用后，仍保留稳定的分析结果数据结构，
 * 供告警处理管道、自动执行器与命令调度器复用；数据来源改为 HookService 解析的
 * ACP Agent 结构化回复。</p>
 */
public class AiAnalysisResult {
    private String severity = "info";
    private String rootCause = "";
    private String description = "";
    private String autoAction = "none";
    private List<String> recommendedActions = new ArrayList<>();
    private double confidence = 0.0;

    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }
    public String getRootCause() { return rootCause; }
    public void setRootCause(String rootCause) { this.rootCause = rootCause; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getAutoAction() { return autoAction; }
    public void setAutoAction(String autoAction) { this.autoAction = autoAction; }
    public List<String> getRecommendedActions() { return recommendedActions; }
    public void addRecommendedAction(String action) { this.recommendedActions.add(action); }
    public double getConfidence() { return confidence; }
    public void setConfidence(double confidence) { this.confidence = confidence; }
}
