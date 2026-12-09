package com.jarvis.computer;

import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;

public class ClipboardService {

    private volatile String headlessFallbackBuffer = "";

    public boolean writeText(String content) {
        String safe = content == null ? "" : content;
        this.headlessFallbackBuffer = safe;
        if (GraphicsEnvironment.isHeadless()) {
            return true;
        }
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(safe), null);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public String readText() {
        if (GraphicsEnvironment.isHeadless()) {
            return headlessFallbackBuffer;
        }
        try {
            var clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            if (clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
                return String.valueOf(clipboard.getData(DataFlavor.stringFlavor));
            }
        } catch (Exception ignored) {
        }
        return headlessFallbackBuffer;
    }
}
