package com.zwbd.agentnexus.sdui.orchestration.runtime;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IndexedImageEncoderTest {

    @Test
    void convertsPngDataUriIntoCompleteHighNibbleFirstFrame() throws Exception {
        BufferedImage source = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        source.setRGB(0, 0, Color.RED.getRGB());
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(source, "png", png);

        var frame = IndexedImageEncoder.encode("data:image/png;base64,"
                + Base64.getEncoder().encodeToString(png.toByteArray()));

        assertEquals(128, frame.width());
        assertEquals(128, frame.height());
        assertEquals(16, frame.palette().length);
        assertEquals(8192, frame.bytes().length);
        assertEquals(0xcc, frame.bytes()[0] & 0xff);
    }

    @Test
    void rejectsNonImageInput() {
        assertThrows(IllegalArgumentException.class, () -> IndexedImageEncoder.encode("not-base64"));
    }
}
