package com.jarvis.automation;

import com.jarvis.ai.AIProviderRegistry;
import com.jarvis.computer.ApplicationLauncher;
import com.jarvis.computer.ClipboardService;
import com.jarvis.computer.FileManagementService;
import com.jarvis.computer.MediaController;
import com.jarvis.computer.OSAdapter;
import com.jarvis.computer.OSAdapterRegistry;
import com.jarvis.computer.ProcessManager;
import com.jarvis.computer.SystemControlService;
import com.jarvis.computer.SystemInformationService;
import com.jarvis.computer.VolumeController;
import com.jarvis.computer.WindowManager;
import com.jarvis.computer.vision.OCRService;
import com.jarvis.computer.vision.ScreenCaptureService;
import com.jarvis.computer.vision.ScreenContextService;
import com.jarvis.computer.vision.VisualAnalysisService;
import com.jarvis.config.SecureConfigurationService;
import com.jarvis.core.NaturalIntentRouter;
import com.jarvis.intelligence.ICalendarAdapter;
import com.jarvis.intelligence.IntelligenceAdapters.NewsReport;
import com.jarvis.intelligence.IntelligenceAdapters.SearchReport;
import com.jarvis.intelligence.IntelligenceAdapters.WeatherReport;
import com.jarvis.intelligence.IntelligenceService;
import com.jarvis.memory.ContextRetrievalService;
import com.jarvis.memory.EmbeddingService;
import com.jarvis.memory.MemoryExtractor;
import com.jarvis.memory.MemoryRepository;
import com.jarvis.memory.MemoryService;
import com.jarvis.model.AIMode;
import com.jarvis.model.Workflow;
import com.jarvis.model.Workflow.WorkflowExecution;
import com.jarvis.security.ActionApprovalService;
import com.jarvis.security.AuditLogService;
import com.jarvis.security.PermissionManager;
import com.jarvis.security.PromptInjectionGuard;
import com.jarvis.security.RiskLevel;
import com.jarvis.security.SecretManager;
import com.jarvis.security.ToolPermissionRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkflowAndIntentTest {

    @TempDir
    Path tempDir;

    @Test
    void workflowExecutorSupportsSequentialConditionsRetriesAndApprovalGates() {
        SecretManager sm = new SecretManager(tempDir.resolve("vault.json"));
        AuditLogService audit = new AuditLogService(null, sm);
        ToolPermissionRegistry reg = new ToolPermissionRegistry(null);
        ActionApprovalService approvals = new ActionApprovalService(null, sm, audit);
        PermissionManager pm = new PermissionManager(reg, approvals, audit, new PromptInjectionGuard());

        OSAdapterRegistry osReg = new OSAdapterRegistry();
        SystemInformationService sysInfo = new SystemInformationService();
        SystemControlService sysCtrl = new SystemControlService(
                osReg, sysInfo, new ProcessManager(sysInfo, pm),
                new ApplicationLauncher(osReg, null, null, pm),
                new WindowManager(osReg, pm), new VolumeController(osReg, pm),
                new MediaController(osReg), new ClipboardService(), new FileManagementService(pm)
        );
        ScreenCaptureService capture = new ScreenCaptureService(osReg, pm, tempDir.resolve("caps"));

        TaskRegistry tasks = new TaskRegistry(1L, sysCtrl, capture, pm);
        AtomicInteger flakyCounter = new AtomicInteger(0);
        tasks.register("FLAKY_STEP", params -> {
            int attempt = flakyCounter.incrementAndGet();
            return attempt < 2
                    ? new TaskRegistry.StepOutcome(false, "Transient error on attempt 1")
                    : new TaskRegistry.StepOutcome(true, "Succeeded on retry attempt " + attempt);
        });

        WorkflowService wfService = new WorkflowService(null);
        WorkflowExecutor executor = new WorkflowExecutor(tasks, null, pm);

        Path newWorkspace = tempDir.resolve("dev_workspace");
        Workflow wf = wfService.saveWorkflow(
                1L, "Test Dev Setup", "Verifies retry and folder creation", "prepare test", null, true, false,
                List.of(
                        new WorkflowStep(1, "Create Workspace Folder", "CREATE_FOLDER",
                                Map.of("path", newWorkspace.toString()), "ALWAYS", 0, 100, false, RiskLevel.MEDIUM),
                        new WorkflowStep(2, "Retryable Step", "FLAKY_STEP",
                                Map.of(), "PREVIOUS_SUCCESS", 2, 60, false, RiskLevel.LOW),
                        new WorkflowStep(3, "Gated High Risk Step", "SYSTEM_SNAPSHOT",
                                Map.of(), "PREVIOUS_SUCCESS", 0, 50, true, RiskLevel.HIGH)
                )
        );

        approvals.setInteractiveApprovalHandler(req -> CompletableFuture.completedFuture(true));
        WorkflowExecution exec = executor.execute(wf, "TEST_RUNNER");
        assertEquals("COMPLETED", exec.status());
        assertEquals(3, exec.stepsCompleted());
        assertTrue(Files.isDirectory(newWorkspace));
        assertEquals(2, flakyCounter.get());
    }

    @Test
    void naturalIntentRouterHandlesEnglishAndIndonesianCommandsDeterministically() throws Exception {
        SecretManager sm = new SecretManager(tempDir.resolve("vault_intent.json"));
        SecureConfigurationService cfg = new SecureConfigurationService(sm, tempDir.resolve("cfg.properties"));
        AuditLogService audit = new AuditLogService(null, sm);
        ToolPermissionRegistry reg = new ToolPermissionRegistry(null);
        ActionApprovalService approvals = new ActionApprovalService(null, sm, audit);
        PermissionManager pm = new PermissionManager(reg, approvals, audit, new PromptInjectionGuard());

        OSAdapter mockOs = mock(OSAdapter.class);
        when(mockOs.setVolumePercent(anyInt())).thenReturn(new OSAdapter.CommandOutcome(true, 0, "ok", ""));
        when(mockOs.getVolumePercent()).thenReturn(40);
        when(mockOs.mediaControl(anyString())).thenReturn(new OSAdapter.CommandOutcome(true, 0, "ok", ""));
        when(mockOs.openApplication(anyString(), anyList())).thenReturn(new OSAdapter.CommandOutcome(true, 0, "ok", ""));

        OSAdapterRegistry osReg = new OSAdapterRegistry();
        osReg.overrideActiveAdapter(mockOs);

        SystemInformationService sysInfo = new SystemInformationService();
        SystemControlService sysCtrl = new SystemControlService(
                osReg, sysInfo, new ProcessManager(sysInfo, pm),
                new ApplicationLauncher(osReg, null, null, pm),
                new WindowManager(osReg, pm), new VolumeController(osReg, pm),
                new MediaController(osReg), new ClipboardService(), new FileManagementService(pm)
        );
        ScreenCaptureService capture = new ScreenCaptureService(osReg, pm, tempDir.resolve("caps"));
        OCRService ocr = new OCRService();
        ScreenContextService screenCtx = new ScreenContextService(capture, ocr, sysCtrl.windows());
        AIProviderRegistry aiReg = new AIProviderRegistry(AIMode.HYBRID, false);
        VisualAnalysisService vision = new VisualAnalysisService(screenCtx, aiReg, new PromptInjectionGuard());

        TaskRegistry tasks = new TaskRegistry(1L, sysCtrl, capture, pm);
        WorkflowService wfService = new WorkflowService(null);
        AutomationEngine autoEngine = new AutomationEngine(
                wfService, new WorkflowExecutor(tasks, null, pm), new AutomationScheduler(wfService), tasks, new ExecutionHistory(null)
        );

        EmbeddingService emb = new EmbeddingService(null);
        MemoryRepository memRepo = new MemoryRepository(null);
        MemoryService memSvc = new MemoryService(memRepo, new MemoryExtractor(), emb, new ContextRetrievalService(memRepo, emb), audit, true, 365);

        IntelligenceService intel = new IntelligenceService(
                cfg, null, memSvc,
                q -> new SearchReport(true, q, List.of(), "ok"),
                (c, la, lo) -> new WeatherReport(true, "Jakarta", 29.5, 11.0, "Partly cloudy", "MockMeteo", OffsetDateTime.now(), "ok"),
                (u, m) -> new NewsReport(true, u, List.of(), OffsetDateTime.now(), "ok"),
                new ICalendarAdapter(false, "")
        );

        NaturalIntentRouter router = new NaturalIntentRouter(1L, aiReg, sysCtrl, capture, vision, autoEngine, memSvc, intel, null);

        // 1. Set volume
        var volRes = router.tryHandleDirectIntent("Hey JARVIS, set volume to 40 percent");
        assertTrue(volRes.handled());
        assertTrue(volRes.toolSuccess());
        assertTrue(volRes.responseText().contains("40%"));

        // 2. Indonesian CPU query
        var cpuIdRes = router.tryHandleDirectIntent("JARVIS, berapa penggunaan CPU saya?");
        assertTrue(cpuIdRes.handled());
        assertTrue(cpuIdRes.responseText().contains("CPU:"));

        // 3. Switch mode
        var modeRes = router.tryHandleDirectIntent("Hey JARVIS, switch to local AI mode");
        assertTrue(modeRes.handled());
        assertEquals(AIMode.LOCAL, aiReg.currentMode());

        // 4. Weather intent
        var wxRes = router.tryHandleDirectIntent("Weather in Jakarta");
        assertTrue(wxRes.handled());
        assertTrue(wxRes.responseText().contains("29.5°C"));

        // 5. Multi-step prompt starting with "buka ..." must fall through to LLM + tool calling
        var multiStep = router.tryHandleDirectIntent("buka chrome terus cek ada folder p05 ga di folder EDA");
        assertFalse(multiStep.handled());

        // 6. Media playback intents
        var playRes = router.tryHandleDirectIntent("open spotify and play music");
        assertTrue(playRes.handled());
        assertEquals("media_control", playRes.toolName());
        assertTrue(playRes.toolSuccess());
        var pauseRes = router.tryHandleDirectIntent("pause music");
        assertTrue(pauseRes.handled());
        assertTrue(pauseRes.responseText().contains("paused"));
        assertTrue(router.tryHandleDirectIntent("play music").handled());

        // 7. Indonesian phonetic app alias ("Buka Krom.") works, while garbled STT ("Buka akun yang asylasi terlalu.") does NOT launch bogus app
        var kromRes = router.tryHandleDirectIntent("Buka Krom.");
        assertTrue(kromRes.handled());
        assertEquals("open_application", kromRes.toolName());
        assertTrue(kromRes.toolSuccess());
        assertFalse(router.tryHandleDirectIntent("Buka akun yang asylasi terlalu.").handled());

        // 8. Real-world Whisper Indonesian WhatsApp transcripts (comma after 'ke', period after name, STT typos)
        java.util.List<String> capturedApprovalSummaries = new java.util.ArrayList<>();
        approvals.setInteractiveApprovalHandler(req -> {
            capturedApprovalSummaries.add(req.actionSummary());
            return CompletableFuture.completedFuture(false);
        });

        var waComma = router.tryHandleDirectIntent("Kirim WhatsApp ke, gilang, lang, lu dimana?");
        assertTrue(waComma.handled());
        assertEquals("send_whatsapp", waComma.toolName());

        var waPeriod = router.tryHandleDirectIntent("Kirim WhatsApp ke Love. Kamu dimana sayang?");
        assertTrue(waPeriod.handled());
        assertEquals("send_whatsapp", waPeriod.toolName());

        var waTypo = router.tryHandleDirectIntent("Kira mau ya ke gilang, lang belikan warokok?");
        assertTrue(waTypo.handled());
        assertEquals("send_whatsapp", waTypo.toolName());

        assertEquals(
                List.of(
                        "Send WhatsApp message to 'gilang'",
                        "Send WhatsApp message to 'Love'",
                        "Send WhatsApp message to 'gilang'"
                ),
                capturedApprovalSummaries
        );

        // 9. Default ScreenCaptureService output directory is ~/Documents
        ScreenCaptureService defaultCap = new ScreenCaptureService(osReg, pm);
        assertEquals(Path.of(System.getProperty("user.home", "."), "Documents"), defaultCap.outputDirectory());
    }
}
