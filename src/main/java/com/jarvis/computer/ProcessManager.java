package com.jarvis.computer;

import com.jarvis.security.PermissionManager;
import oshi.software.os.OSProcess;
import oshi.software.os.OperatingSystem;
import oshi.software.os.OperatingSystem.ProcessSorting;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class ProcessManager {

    public record ProcessSnapshot(
            int pid,
            String name,
            String user,
            double cpuPercent,
            double memoryMb,
            String state
    ) {
    }

    private final SystemInformationService sysInfo;
    private final PermissionManager permissionManager;

    public ProcessManager(SystemInformationService sysInfo, PermissionManager permissionManager) {
        this.sysInfo = sysInfo;
        this.permissionManager = permissionManager;
    }

    public List<ProcessSnapshot> listTopProcesses(int limit) {
        OperatingSystem os = sysInfo.operatingSystem();
        List<OSProcess> procs = os.getProcesses(
                p -> p.getProcessID() > 0,
                ProcessSorting.CPU_DESC,
                Math.max(1, limit)
        );
        List<ProcessSnapshot> snapshots = new ArrayList<>(procs.size());
        for (OSProcess p : procs) {
            double cpu = Math.max(0.0, p.getProcessCpuLoadCumulative() * 100.0);
            double memMb = p.getResidentSetSize() / (1024.0 * 1024.0);
            snapshots.add(new ProcessSnapshot(
                    p.getProcessID(),
                    p.getName(),
                    p.getUser(),
                    cpu,
                    memMb,
                    p.getState().name()
            ));
        }
        return snapshots;
    }

    public OSAdapter.CommandOutcome terminateProcess(long pid, String actor) {
        long selfPid = ProcessHandle.current().pid();
        if (pid == selfPid) {
            return new OSAdapter.CommandOutcome(false, 1, "", "Refusing to terminate the active J.A.R.V.I.S process");
        }
        var decision = permissionManager.authorize(
                "close_application",
                "Terminate OS process PID " + pid,
                "{\"pid\":" + pid + "}",
                actor
        );
        if (!decision.permitted()) {
            return new OSAdapter.CommandOutcome(false, 1, "", decision.reason());
        }
        Optional<ProcessHandle> handleOpt = ProcessHandle.of(pid);
        if (handleOpt.isEmpty() || !handleOpt.get().isAlive()) {
            return new OSAdapter.CommandOutcome(false, 1, "", "Process PID " + pid + " does not exist or already exited");
        }
        boolean destroyed = handleOpt.get().destroy();
        return new OSAdapter.CommandOutcome(destroyed, destroyed ? 0 : 1,
                destroyed ? "Terminated process PID " + pid : "",
                destroyed ? "" : "OS refused termination signal for PID " + pid);
    }
}
