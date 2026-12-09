# J.A.R.V.I.S Software Architecture

## 1. Architectural Principles

- **Strict Modularity & Replaceable Adapters**: Every external runtime (`LLMProvider`, `WakeWordDetector`, `SpeechToTextEngine`, `TextToSpeechEngine`, `OSAdapter`, `WebSearchProvider`, `WeatherProvider`, `NewsProvider`, `CalendarProvider`) sits behind a clean Java 21 interface.
- **Non-Blocking UI Concurrency**: All database queries, HTTP streaming calls, audio recording, OCR, and OS process executions run on daemon worker threads via `JarvisAsync` (`javafx.concurrent.Task`), marshaling UI updates safely via `Platform.runLater`.
- **Offline-First Resilience**: When internet or LLM servers are unreachable, `NaturalIntentRouter`, PostgreSQL memory, deterministic semantic n-gram embeddings, OSHI hardware telemetry, Tesseract OCR diagnosis, reminders, and multi-step automation workflows remain 100% operational.
- **Defense-in-Depth Security**: No tool call, file operation, or workflow step can bypass `PermissionManager`, `ActionApprovalService`, `SecretManager`, or `PromptInjectionGuard`.

---

## 2. System Component Topology

```mermaid
flowchart TD
    UI["JavaFX 21 Aerospace UI (11 Screens + AICoreVisualizer)"] --> CTRL["MainShellController"]
    CTRL --> CORE["JarvisCore Orchestrator"]

    CORE --> ROUTER["NaturalIntentRouter (EN + ID)"]
    CORE --> AI["AIProviderRegistry (LOCAL / CLOUD / HYBRID)"]
    CORE --> TOOLS["ToolCallingEngine"]
    CORE --> VOICE["VoiceEngineService"]
    CORE --> MEM["MemoryService + ContextRetrievalService"]
    CORE --> SYS["SystemControlService + OSHI"]
    CORE --> VIS["ScreenContextService + VisualAnalysisService"]
    CORE --> AUTO["AutomationEngine + WorkflowExecutor"]
    CORE --> INTEL["IntelligenceService"]

    AI --> OLLAMA["OllamaProvider (/api/chat NDJSON)"]
    AI --> CLOUD["CloudAIProvider (/v1/chat/completions SSE)"]

    VOICE --> MIC["MicrophoneService (16kHz PCM + VAD)"]
    VOICE --> SIDECAR["Python Sidecar (openWakeWord + whisper.cpp + Piper)"]
    VOICE --> TTS["TTSRegistry (Piper / espeak-ng / macOS say / Windows SAPI)"]

    TOOLS --> SEC["PermissionManager + ActionApprovalService"]
    SYS --> SEC
    AUTO --> SEC

    MEM --> DAO["Explicit JDBC PreparedStatement DAOs"]
    SEC --> DAO
    AUTO --> DAO
    DAO --> PG[("PostgreSQL 16 (HikariCP • jarvis_assistant)")]
```

---

## 3. Voice Conversation State Machine

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> WAKE_WORD_DETECTED : Local openWakeWord / Push-to-Talk
    WAKE_WORD_DETECTED --> LISTENING
    LISTENING --> SPEECH_RECOGNITION : VAD Silence / Max Duration
    SPEECH_RECOGNITION --> INTENT_PROCESSING : whisper.cpp Transcript
    INTENT_PROCESSING --> AI_REASONING
    AI_REASONING --> TOOL_EXECUTION : Structured tool_call
    TOOL_EXECUTION --> RESPONSE_GENERATION : Verified Tool Result
    AI_REASONING --> RESPONSE_GENERATION : Direct Answer
    RESPONSE_GENERATION --> TEXT_TO_SPEECH
    TEXT_TO_SPEECH --> LISTENING : User Barge-In Interruption
    TEXT_TO_SPEECH --> IDLE : Playback Complete
```

---

## 4. Package Structure (`com.jarvis.*`)

| Package | Responsibility |
| :--- | :--- |
| `com.jarvis.app` | `JarvisApplication` (JavaFX 21 lifecycle, shortcuts, tray) and `JarvisLauncher` (`jpackage`/fat-JAR bootstrap). |
| `com.jarvis.config` | `SecureConfigurationService` (layered defaults, `.env`, user overrides, OS env vars). |
| `com.jarvis.core` | `JarvisCore` central kernel and `NaturalIntentRouter` bilingual deterministic command engine. |
| `com.jarvis.ai` | `LLMProvider`, `OllamaProvider`, `CloudAIProvider`, `AIProviderRegistry`, `PromptManager`, `ContextBuilder`, `ToolCallingEngine`, `ResponseFormatter`. |
| `com.jarvis.voice` | `VoiceEngineService`, `MicrophoneService`, `VoiceSidecarClient`, `OpenWakeWordSidecarDetector`, `WhisperCppEngine`, `TTSRegistry`, and 4 TTS engines. |
| `com.jarvis.memory` | `MemoryService`, `MemoryRepository`, `MemoryExtractor`, `EmbeddingService`, `ContextRetrievalService`, `ConversationSummarizer`. |
| `com.jarvis.computer` | `OSAdapterRegistry`, `MacOSAdapter`, `WindowsAdapter`, `LinuxAdapter`, `SystemInformationService`, `ProcessManager`, `ApplicationLauncher`, `WindowManager`, `VolumeController`, `MediaController`, `ClipboardService`, `FileManagementService`. |
| `com.jarvis.computer.vision` | `ScreenCaptureService`, `OCRService`, `ScreenContextService`, `VisualAnalysisService`. |
| `com.jarvis.automation` | `AutomationEngine`, `WorkflowService`, `WorkflowStep`, `WorkflowExecutor`, `AutomationScheduler`, `TaskRegistry`, `ExecutionHistory`. |
| `com.jarvis.intelligence` | `IntelligenceService`, `DuckDuckGoWebSearchAdapter`, `OpenMeteoWeatherAdapter`, `RssNewsAdapter`, `ICalendarAdapter`. |
| `com.jarvis.security` | `PermissionManager`, `ToolPermissionRegistry`, `ActionApprovalService`, `AuditLogService`, `SecretManager`, `PromptInjectionGuard`, `RiskLevel`. |
| `com.jarvis.database` | `DatabaseConfig`, `DatabaseConnectionPool`, `MigrationRunner`, `DatabaseHealthService`, `TransactionManager`. |
| `com.jarvis.dao` | `UserDao`, `ConversationDao`, `MemoryDao`, `ProjectTaskDao`, `WorkflowDao`, `SecurityDao`, `SettingsDao`. |
| `com.jarvis.model` | Immutable Java 21 domain records and state enums across all 19 database entities. |
| `com.jarvis.controller` & `com.jarvis.ui` | `MainShellController`, `AICoreVisualizer`, `JarvisAsync`, `SystemTrayManager`, and all 11 screen views in `com.jarvis.ui.views`. |

## Phase 2 additions
- `OllamaCloudProvider` (Bearer, SSE, discovery); `AIProviderRegistry` supports multiple cloud providers, privacy filter, safe stream fallback.
- `NativeCredentialBackend` (macOS/Windows/Linux) used first by `SecretManager`, AES vault fallback.
- `MicrophoneService` health/permission check and device watchdog; barge-in polling in `VoiceEngineService`.
