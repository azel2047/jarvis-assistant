package com.jarvis.ai;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class OllamaProviderDownscaleTest {

    @Test
    void shrinksWideCapturesAndLeavesSmallOnesAlone() throws Exception {
        String small = png(640, 400);
        assertEquals(small, OllamaProvider.downscale(small));

        String wide = png(2560, 1600);
        BufferedImage out = ImageIO.read(new ByteArrayInputStream(
                Base64.getDecoder().decode(OllamaProvider.downscale(wide))));
        assertEquals(1280, out.getWidth());
        assertEquals(800, out.getHeight());
    }

    @Test
    void passesThroughNonImagePayload() {
        assertEquals("not-an-image", OllamaProvider.downscale("not-an-image"));
        assertNull(OllamaProvider.downscale(null));
    }

    private static String png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }
}
