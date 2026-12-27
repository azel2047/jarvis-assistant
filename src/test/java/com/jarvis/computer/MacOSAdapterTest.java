package com.jarvis.computer;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MacOSAdapterTest {

    @Test
    void normalizesSpokenAppNames() throws Exception {
        Method normalize = MacOSAdapter.class.getDeclaredMethod("normalize", String.class);
        normalize.setAccessible(true);
        assertEquals("antigravity", normalize.invoke(null, "anti Gravity"));
        assertEquals("googlechrome", normalize.invoke(null, "Google Chrome"));
        assertEquals("", normalize.invoke(null, (Object) null));
    }
}
