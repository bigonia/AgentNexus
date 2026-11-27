package com.zwbd.agentnexus.sdui.resource.catalog;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ResourceUploadServiceTest {
    private final ResourceCatalogService catalog = mock(ResourceCatalogService.class);
    private final SdCommandService commands = mock(SdCommandService.class);
    private final ResourceUploadService uploads = new ResourceUploadService(catalog, mock(SdrMp3Converter.class), commands);

    private void screen(int width, int height) {
        var info = JsonNodeFactory.instance.objectNode().put("width", width).put("height", height)
                .put("max_image_bytes", 1048576);
        when(commands.execute(eq("device"), eq(V2Names.DISPLAY_INFO_GET), isNull(), eq(V2Names.DISPLAY_INFO_EVENT),
                isNull(), anyLong())).thenReturn(CompletableFuture.completedFuture(
                new SdCommandService.CommandOutcome("screen", 7, true, null, info)));
    }

    private byte[] image(int width, int height, String format, boolean transparent) throws Exception {
        var image = new BufferedImage(width, height, transparent ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, format, output));
        return output.toByteArray();
    }

    private AtomicReference<byte[]> capture() throws Exception {
        var encoded = new AtomicReference<byte[]>();
        when(catalog.create(anyString(), anyString(), isNull(), anyList(), any())).thenAnswer(call -> {
            encoded.set(((InputStream) call.getArgument(4)).readAllBytes());
            return null;
        });
        return encoded;
    }

    @Test
    void adaptsDimensionsAndTransparencyBeforePublishingADeviceImage() throws Exception {
        screen(128, 128);
        var encoded = capture();
        var source = new MockMultipartFile("file", "source.png", "image/png", image(32, 64, "png", true));
        uploads.createForDevice("device", "png", source);
        var resource = SdrResourceCodec.validate(encoded.get(), SdrResourceCodec.Type.PNG);
        assertEquals(128, resource.width());
        assertEquals(128, resource.height());
        assertEquals("png", ScreenImageCodec.inspect(Arrays.copyOfRange(encoded.get(), 64, encoded.get().length)).format());
    }

    @Test
    void preservesAnAlreadyAdaptedOpaqueJpegByteForByte() throws Exception {
        screen(128, 128);
        var encoded = capture();
        byte[] source = image(128, 128, "jpeg", false);
        uploads.createForDevice("device", "jpeg", new MockMultipartFile("file", "ready.jpg", "image/jpeg", source));
        assertEquals(SdrResourceCodec.Type.JPEG, SdrResourceCodec.validate(encoded.get(), null).type());
        assertArrayEquals(source, Arrays.copyOfRange(encoded.get(), 64, encoded.get().length));
    }

    @Test
    void packagesLuaWithoutQueryingOrChangingTheDisplay() throws Exception {
        var encoded = capture();
        byte[] source = "return {render=function(data) return false end}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        uploads.createForDevice("device", "lua_ui", new MockMultipartFile("file", "ui.lua", "text/plain", source));
        assertEquals(SdrResourceCodec.Type.LUA_UI, SdrResourceCodec.validate(encoded.get(), null).type());
        assertArrayEquals(source, Arrays.copyOfRange(encoded.get(), 64, encoded.get().length));
        verifyNoInteractions(commands);
    }
}
