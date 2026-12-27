package com.aluer.ai;

/**
 * 自治防御决策指令（由 ACP autonomy.plan Hook 的结构化输出转换而来）。
 *
 * <p>WHY：AluerSovereignEngine 的自治循环需要统一、可校验的决策结构，
 * 不论决策来源是 ACP Hook 还是内核本地护栏，都转换为本类后交由安全护栏过滤。</p>
 */
public class AutonomyDirective {
    private String workflow = "MONITOR_ONLY";
    private String defenseLevel = "LOW";
    private int riskScore = 0;
    private double confidence = 0.0;
    private String targetIp = "";
    private boolean shouldQuarantine = false;
    private boolean shouldEnableWhitelist = false;
    private String summary = "";
    private String reason = "";

    public String getWorkflow() { return workflow; }
    public void setWorkflow(String workflow) { this.workflow = workflow; }
    public String getDefenseLevel() { return defenseLevel; }
    public void setDefenseLevel(String defenseLevel) { this.defenseLevel = defenseLevel; }
    public int getRiskScore() { return riskScore; }
    public void setRiskScore(int riskScore) { this.riskScore = riskScore; }
    public double getConfidence() { return confidence; }
    public void setConfidence(double confidence) { this.confidence = confidence; }
    public String getTargetIp() { return targetIp; }
    public void setTargetIp(String targetIp) { this.targetIp = targetIp; }
    public boolean isShouldQuarantine() { return shouldQuarantine; }
    public void setShouldQuarantine(boolean shouldQuarantine) { this.shouldQuarantine = shouldQuarantine; }
    public boolean isShouldEnableWhitelist() { return shouldEnableWhitelist; }
    public void setShouldEnableWhitelist(boolean shouldEnableWhitelist) { this.shouldEnableWhitelist = shouldEnableWhitelist; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
}
