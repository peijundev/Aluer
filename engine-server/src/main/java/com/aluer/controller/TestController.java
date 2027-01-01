package com.aluer.controller;

import com.aluer.service.TestService;
import com.aluer.service.TestService.TestResult;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 自检/诊断端点（含 RCON 执行、攻击模拟等危险操作）。
 *
 * <p>仅在 `dev` Profile 或显式设置 `aluer.test.endpoints.enabled=true` 时加载，
 * 避免生产/远程服务模式把测试入口暴露给任意 API 调用方。</p>
 */
@RestController
@RequestMapping("/api/test")
@Conditional(TestController.TestEndpointsCondition.class)
public class TestController {

    /** dev Profile 或显式开关启用测试端点。 */
    public static class TestEndpointsCondition implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return isEnabled(context.getEnvironment());
        }

        public static boolean isEnabled(Environment env) {
            if (env.acceptsProfiles(Profiles.of("dev"))) {
                return true;
            }
            return Boolean.parseBoolean(env.getProperty("aluer.test.endpoints.enabled", "false"));
        }
    }

    private final TestService testService;

    public TestController(TestService testService) {
        this.testService = testService;
    }

    @GetMapping("/run")
    public Map<String, TestResult> runAllTests() {
        return testService.runAllTests();
    }

    @GetMapping("/quick")
    public Map<String, TestResult> runQuickTests() {
        return testService.runQuickTests();
    }

    @GetMapping("/config")
    public TestResult testConfig() {
        return testService.testConfiguration();
    }

    @GetMapping("/rcon")
    public TestResult testRcon() {
        return testService.testRconConnection();
    }

    @GetMapping("/process")
    public TestResult testProcess() {
        return testService.testProcessMonitor();
    }

    @GetMapping("/resource")
    public TestResult testResource() {
        return testService.testResourceMonitor();
    }

    @GetMapping("/connection")
    public TestResult testConnection() {
        return testService.testConnectionMonitor();
    }

    @GetMapping("/log")
    public TestResult testLog() {
        return testService.testLogMonitor();
    }

    @GetMapping("/email")
    public TestResult testEmail() {
        return testService.testEmailService();
    }

    @GetMapping("/email/send")
    public TestResult sendTestEmail() {
        return testService.sendTestEmail();
    }

    @GetMapping("/autoexecute")
    public TestResult testAutoExecute() {
        return testService.testAutoExecute();
    }

    @GetMapping("/simulate/attack")
    public TestResult simulateAttack() {
        return testService.simulateAttack();
    }

    @GetMapping("/rcon/exec")
    public TestResult execCommand(@RequestParam String command) {
        return testService.testRconCommand(command);
    }
}
