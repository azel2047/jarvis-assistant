package com.jarvis.computer;

public class SystemControlService {

    private final OSAdapterRegistry adapterRegistry;
    private final SystemInformationService systemInfo;
    private final ProcessManager processManager;
    private final ApplicationLauncher applicationLauncher;
    private final WindowManager windowManager;
    private final VolumeController volumeController;
    private final MediaController mediaController;
    private final ClipboardService clipboardService;
    private final FileManagementService fileManagementService;

    public SystemControlService(OSAdapterRegistry adapterRegistry,
                                SystemInformationService systemInfo,
                                ProcessManager processManager,
                                ApplicationLauncher applicationLauncher,
                                WindowManager windowManager,
                                VolumeController volumeController,
                                MediaController mediaController,
                                ClipboardService clipboardService,
                                FileManagementService fileManagementService) {
        this.adapterRegistry = adapterRegistry;
        this.systemInfo = systemInfo;
        this.processManager = processManager;
        this.applicationLauncher = applicationLauncher;
        this.windowManager = windowManager;
        this.volumeController = volumeController;
        this.mediaController = mediaController;
        this.clipboardService = clipboardService;
        this.fileManagementService = fileManagementService;
    }

    public OSAdapterRegistry adapters() {
        return adapterRegistry;
    }

    public SystemInformationService systemInfo() {
        return systemInfo;
    }

    public ProcessManager processes() {
        return processManager;
    }

    public ApplicationLauncher launcher() {
        return applicationLauncher;
    }

    public WindowManager windows() {
        return windowManager;
    }

    public VolumeController volume() {
        return volumeController;
    }

    public MediaController media() {
        return mediaController;
    }

    public ClipboardService clipboard() {
        return clipboardService;
    }

    public FileManagementService files() {
        return fileManagementService;
    }
}
