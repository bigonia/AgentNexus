package com.zwbd.agentnexus.sdui.v2;

import com.fasterxml.jackson.databind.*;
import com.zwbd.agentnexus.sdui.resource.catalog.*;
import com.zwbd.agentnexus.sdui.v2.display.*;
import com.zwbd.agentnexus.sdui.v2.audio.*;
import com.zwbd.agentnexus.sdui.v2.resource.*;
import com.zwbd.agentnexus.sdui.v2.session.*;
import com.zwbd.agentnexus.sdui.v2.transport.*;
import com.zwbd.agentnexus.sdui.v2.protocol.*;
import com.zwbd.agentnexus.sdui.v2.capability.*;
import com.zwbd.agentnexus.sdui.device.contract.*;
import com.zwbd.agentnexus.sdui.scene.*;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.*;
import java.nio.file.*;
import java.util.function.Supplier;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

public class PlatformIntegrationContractTest {
    static final ObjectMapper JSON = new ObjectMapper();

    static void check(boolean yes, String what) { if (!yes) throw new AssertionError(what); }
    static void rejects(Runnable run) { try { run.run(); throw new AssertionError("Expected rejection"); } catch (IllegalArgumentException expected) {} }
    static byte[] png(boolean alpha) throws Exception {
        var image = new BufferedImage(128,128, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var random = new Random(12);
        for(int y=0;y<128;y++) for(int x=0;x<128;x++) image.setRGB(x,y,random.nextInt(0xffffff) | (alpha ? 0x7f000000 : 0xff000000));
        var bytes = new ByteArrayOutputStream(); ImageIO.write(image,"png",bytes); return bytes.toByteArray();
    }
    static void codec() throws Exception {
        byte[] image=png(false), wrapped=SdrResourceCodec.encodeImage(image);
        var meta=SdrResourceCodec.validate(wrapped,SdrResourceCodec.Type.PNG);
        check(meta.width()==128 && meta.height()==128 && meta.size()==image.length+64,"PNG metadata");
        check(Arrays.equals(image,Arrays.copyOfRange(wrapped,64,wrapped.length)),"Original bytes retained");
        check(Arrays.equals(image,SdrPreviewConverter.convert(wrapped,SdrResourceCodec.Type.PNG).bytes()),"Full-color preview");
        var header=ByteBuffer.wrap(wrapped).order(ByteOrder.LITTLE_ENDIAN);
        check(wrapped[5]==4 && header.getInt(8)==image.length,"SDR1 image layout");
        for(int i=16;i<64;i++) check(wrapped[i]==0,"Image reserved bytes");
        byte[] translucent=png(true); rejects(()->ScreenImageCodec.inspect(translucent));
        check(ScreenImageCodec.prepare(translucent,240,240).width()==240,"Platform composition");
        byte[] source="return {render=function(data) return false end}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        check(SdrResourceCodec.validate(SdrResourceCodec.encodeLua(source),SdrResourceCodec.Type.LUA_UI).size()==source.length+64,"Lua package");
        rejects(()->SdrResourceCodec.encodeLua(new byte[]{(byte)0xff}));
        rejects(()->SdrResourceCodec.encodeLua(new byte[]{0}));
        rejects(()->SdrResourceCodec.encodeLua(new byte[65537]));
        byte[] bad=wrapped.clone();bad[16]=1;rejects(()->SdrResourceCodec.validate(bad,null));
        var theme=Map.<String,Object>of("background",0,"primary",0xffffff,"muted",0xa0a0a0,"accent",5088255);
        DisplayTheme.validate(theme);
        rejects(()->DisplayTheme.validate(Map.of("background",0,"primary",0,"muted",0xffffff,"accent",0xffffff)));
    }
    static void schema() throws Exception {
        var clazz=Class.forName("com.zwbd.agentnexus.sdui.v2.capability.TerminalSchemaProjection");
        var method=clazz.getDeclaredMethod("project",JsonNode.class,JsonNode.class,String.class);method.setAccessible(true);
        var command=JSON.readTree(PlatformIntegrationContractTest.class.getResourceAsStream("/sdui/command-schema-8.json"));
        var ui=JSON.readTree(PlatformIntegrationContractTest.class.getResourceAsStream("/sdui/ui-schema-3.json"));
        var schema=(CapabilitySchemaV2)method.invoke(null,command,ui,"lcd085");
        check("8".equals(schema.schemaVersion()),"Command schema version");
        check(schema.surface().image().maxBytes()==1048576,"Encoded-image limit");
        check(schema.surface().canvas().resolutions().contains("128x128"),"Canvas retained");
        check(schema.events().contains("display.lua.result") && schema.events().contains("resource.transfer.state"),"SD event extension merged");
    }
    static void imageTransaction(boolean fail) throws Exception {
        var requests=mock(PlatformRequestService.class);var commands=mock(SdCommandService.class);
        var events=mock(SdEventAwaiter.class);var connections=mock(DeviceConnectionRegistry.class);var sender=mock(DeviceSender.class);
        var sessions=new DisplaySessionService();sessions.beginSection("d");var sections=mock(SectionViewResolver.class);
        var tenant=mock(DeviceTenantScope.class);var scenes=mock(TerminalSceneRegistry.class);
        when(tenant.callWith(eq("d"),any())).thenAnswer(a->((Supplier<?>)a.getArgument(1)).get());
        when(scenes.allowsView("d","scene")).thenReturn(true);when(connections.currentGeneration("d")).thenReturn(4L);
        when(connections.isCurrent("d",4)).thenReturn(true);
        var info=JSON.createObjectNode().put("width",128).put("height",128).put("max_image_bytes",1048576);
        when(commands.execute(eq("d"),eq(V2Names.DISPLAY_INFO_GET),isNull(),eq(V2Names.DISPLAY_INFO_EVENT),isNull(),anyLong(),eq(4L)))
            .thenReturn(CompletableFuture.completedFuture(new SdCommandService.CommandOutcome("q",4,true,null,info)));
        var begin=mock(PlatformRequestService.PreparedRequest.class);when(begin.requestId()).thenReturn("origin");when(begin.connectionGeneration()).thenReturn(4L);
        when(begin.result()).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        when(requests.prepare(eq("d"),eq(V2Names.DISPLAY_IMAGE_BEGIN),any(),anyLong())).thenReturn(begin);
        when(requests.send(eq("d"),eq(V2Names.DISPLAY_IMAGE_END),isNull())).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        var service=new NetworkImageService(requests,commands,events,connections,sender,sessions,sections,tenant,scenes);
        byte[] image=png(false);var received=new ByteArrayOutputStream();
        when(sender.sendBinary(eq("d"),eq(BinaryDataType.IMAGE),any(),eq(4L))).thenAnswer(a->{
            check(sessions.modeOf("d")==DisplaySessionService.ViewMode.SECTION,"Keep old view until displayed");
            byte[] payload=a.getArgument(2);var data=ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
            int offset=data.getInt(16),length=Short.toUnsignedInt(data.getShort(20));
            check(length<=4096 && payload.length==22+length && offset==received.size(),"Chunk layout/ordering");received.write(payload,22,length);
            String id=HexFormat.of().formatHex(Arrays.copyOf(payload,16));
            var state=JSON.createObjectNode().put("transfer_id",id).put("origin_request_id","origin").put("request_id","origin")
                .put("offset",received.size()).put("size",image.length).put("state",fail?"failed":received.size()==image.length?"displayed":"receiving");
            if(fail) state.put("error","unsupported_image");
            service.onEvent(new V2Contexts.EventContext("d",4,V2Names.DISPLAY_IMAGE_STATE,state));return true;
        });
        var result=service.show("d",image,"scene",true).get(5,TimeUnit.SECONDS);
        if(fail) {
            check(!result.ok() && "unsupported_image".equals(result.error()),"Decoder failure returned");
            check(sessions.modeOf("d")==DisplaySessionService.ViewMode.SECTION,"Decoder failure preserves old view");verify(sections,never()).forget("d");
        } else {
            check(result.ok(),"Displayed transaction success");check(Arrays.equals(image,received.toByteArray()),"Complete PNG payload");
            check(sessions.modeOf("d")==DisplaySessionService.ViewMode.IMAGE,"Only displayed replaces view");verify(scenes).viewAccepted("d","scene");
            verify(requests,never()).send(eq("d"),eq(V2Names.DISPLAY_IMAGE_END),any());
        }
    }
    static void audio() {
        var streams=new AudioStreamService(new V2ProtocolProperties(),List.of());var requests=mock(PlatformRequestService.class);var sender=mock(DeviceSender.class);
        var control=new AudioOperationControl();var audio=new AudioCommandService(streams,requests,sender);audio.setControl(control);
        when(requests.send(eq("d"),eq(V2Names.AUDIO_START),any())).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        check(audio.startDownlink("d").join().ok(),"First network playback");Object old=control.version("d");
        check(audio.startDownlink("d").join().ok(),"Replacement network playback");
        verify(requests,times(2)).send(eq("d"),eq(V2Names.AUDIO_START),any());
        check(!audio.sendDownlinkAudio("d",new byte[]{1,2},old),"Old PCM producer rejected");
        check(streams.reserveResourcePlayback("d").isPresent(),"SD replaces network");
        check(audio.startDownlink("d").join().ok()&&!streams.hasResourcePlayback("d"),"Network replaces SD");
        streams.abort("d","reset");streams.start("d",AudioStreamService.Direction.UPLINK);
        check(!audio.startDownlink("d").join().ok()&&streams.reserveResourcePlayback("d").isEmpty(),"Capture refuses replacement");
    }
    @org.junit.jupiter.api.Test void packagesOpaqueImagesAndUtf8LuaWithoutChangingPayloads() throws Exception { codec(); }
    @org.junit.jupiter.api.Test void projectsTheCurrentTerminalSchemas() throws Exception { schema(); }
    @org.junit.jupiter.api.Test void replacesViewOnlyAfterMatchingDisplayedState() throws Exception { imageTransaction(false); }
    @org.junit.jupiter.api.Test void preservesOldViewWhenImageDecodeFails() throws Exception { imageTransaction(true); }
    @org.junit.jupiter.api.Test void replacesPlaybackAndRejectsObsoletePcmProducers() { audio(); }
}
