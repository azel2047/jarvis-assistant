package com.jarvis.computer;

import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.GlobalMemory;
import oshi.hardware.HardwareAbstractionLayer;
import oshi.software.os.FileSystem;
import oshi.software.os.OSFileStore;
import oshi.software.os.OperatingSystem;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Queries real hardware and operating system telemetry via OSHI (never fake or static metrics).
 */
public class SystemInformationService {

    public record StorageVolume(String name, String mount, double usedGb, double totalGb, double usagePercent) {
    }

    public record SystemTelemetry(
            String osDescription,
            String processorName,
            int physicalCores,
            int logicalCores,
            double cpuUsagePercent,
            double memoryUsedGb,
            double memoryTotalGb,
            double memoryUsagePercent,
            long uptimeSeconds,
            List<StorageVolume> volumes
    ) {
        public String formattedSummary() {
            Duration up = Duration.ofSeconds(uptimeSeconds);
            return String.format(
                    "OS: %s | CPU: %s (%.1f%% across %d threads) | RAM: %.2f / %.2f GB (%.1f%%) | Uptime: %dh %dm",
                    osDescription, processorName, cpuUsagePercent, logicalCores,
                    memoryUsedGb, memoryTotalGb, memoryUsagePercent, up.toHours(), up.toMinutesPart()
            );
        }
    }

    private final SystemInfo systemInfo = new SystemInfo();
    private final HardwareAbstractionLayer hardware = systemInfo.getHardware();
    private final OperatingSystem os = systemInfo.getOperatingSystem();
    private volatile long[] prevTicks;

    public SystemInformationService() {
        this.prevTicks = hardware.getProcessor().getSystemCpuLoadTicks();
    }

    public synchronized SystemTelemetry captureTelemetry() {
        CentralProcessor cpu = hardware.getProcessor();
        long[] currentTicks = cpu.getSystemCpuLoadTicks();
        double cpuLoad = cpu.getSystemCpuLoadBetweenTicks(prevTicks) * 100.0;
        this.prevTicks = currentTicks;
        if (Double.isNaN(cpuLoad) || cpuLoad < 0.0) {
            cpuLoad = 0.0;
        }

        GlobalMemory mem = hardware.getMemory();
        double totalGb = mem.getTotal() / (1024.0 * 1024.0 * 1024.0);
        double availGb = mem.getAvailable() / (1024.0 * 1024.0 * 1024.0);
        double usedGb = Math.max(0.0, totalGb - availGb);
        double memPct = totalGb > 0 ? (usedGb / totalGb) * 100.0 : 0.0;

        List<StorageVolume> volumes = new ArrayList<>();
        FileSystem fs = os.getFileSystem();
        for (OSFileStore store : fs.getFileStores()) {
            long totalBytes = store.getTotalSpace();
            if (totalBytes <= 0) {
                continue;
            }
            double vTotal = totalBytes / (1024.0 * 1024.0 * 1024.0);
            double vFree = store.getUsableSpace() / (1024.0 * 1024.0 * 1024.0);
            double vUsed = Math.max(0.0, vTotal - vFree);
            double vPct = (vUsed / vTotal) * 100.0;
            volumes.add(new StorageVolume(store.getName(), store.getMount(), vUsed, vTotal, vPct));
        }

        return new SystemTelemetry(
                os.toString(),
                cpu.getProcessorIdentifier().getName().trim(),
                cpu.getPhysicalProcessorCount(),
                cpu.getLogicalProcessorCount(),
                cpuLoad,
                usedGb,
                totalGb,
                memPct,
                os.getSystemUptime(),
                volumes
        );
    }

    public OperatingSystem operatingSystem() {
        return os;
    }
}
