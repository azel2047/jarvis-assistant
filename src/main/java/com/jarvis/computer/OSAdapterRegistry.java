package com.jarvis.computer;

import com.jarvis.util.OSDetector;
import com.jarvis.util.OSPlatform;

import java.util.EnumMap;
import java.util.Map;

public class OSAdapterRegistry {

    private final Map<OSPlatform, OSAdapter> adapters = new EnumMap<>(OSPlatform.class);
    private volatile OSAdapter activeAdapter;

    public OSAdapterRegistry() {
        register(new LinuxAdapter());
        register(new MacOSAdapter());
        register(new WindowsAdapter());
        this.activeAdapter = adapters.get(OSDetector.current());
    }

    public final void register(OSAdapter adapter) {
        adapters.put(adapter.platform(), adapter);
    }

    public OSAdapter current() {
        return activeAdapter;
    }

    public void overrideActiveAdapter(OSAdapter customAdapter) {
        if (customAdapter != null) {
            this.activeAdapter = customAdapter;
        }
    }

    public OSAdapter forPlatform(OSPlatform platform) {
        return adapters.get(platform);
    }
}
