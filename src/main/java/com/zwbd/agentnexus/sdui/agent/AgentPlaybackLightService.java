package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.debug.PlatformRequestDispatcher;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** A playback-owned indicator; late completion of an old song cannot clear a new song's light. */
@Service
@RequiredArgsConstructor
@Slf4j
public class AgentPlaybackLightService {
    private record Indicator(String request, long generation, String client, String session, String lightToken) { }
    private final Map<String, Indicator> indicators = new ConcurrentHashMap<>();
    private final AgentMaterialPlaybackService playbacks;
    private final AudioStreamService audio;
    private final DeviceConnectionRegistry connections;
    private final TerminalSceneRegistry scenes;
    private final DeviceTaskExecutor lanes;
    private final DeviceTenantScope tenant;
    private final PlatformRequestDispatcher dispatcher;
    private final com.zwbd.agentnexus.sdui.v2.transport.RgbCommandControl rgbControl;

    public Map<String,Object> follow(String device, String playbackId) {
        String client=TerminalSceneService.clientId();
        String session=null;
        var binding=playbacks.binding(device,playbackId,client,session);
        return lanes.submit(device,"playback.light.follow",() -> {
            var indicator=new Indicator(binding.requestId(),binding.generation(),client,session,null);
            requireSession(device,indicator);
            if (!audio.ownsResourcePlayback(device,indicator.request()))
                return Map.<String,Object>of("ok",true,"state","skipped_playback_finished");
            var captured=rgbControl.capture(() -> dispatcher.ordinaryOperation(() -> dispatcher.dispatch(device,
                    AgentProfileService.ACTION_LIGHT_ON,Map.of("r",0,"g",255,"b",0,"brightness",40,"mode","blink"))));
            var result=captured.result();
            if (result.ok()) indicators.put(device,new Indicator(indicator.request(),indicator.generation(),client,session,captured.token()));
            return result.ok()?Map.<String,Object>of("ok",true,"state","blink")
                    :Map.<String,Object>of("ok",false,"error",result.error()==null?"light_failed":result.error());
        }).join();
    }

    public void stopFollowing(String device) {
        var indicator=indicators.get(device);
        if (indicator == null) return;
        lanes.submit(device,"playback.light.stop",() -> { cleanup(device,indicator); return null; }).join();
    }

    private void requireSession(String device, Indicator indicator) {
        if (!connections.isCurrent(device,indicator.generation())) throw new IllegalStateException("灯光关联的播放连接已变化");

    }

    private void cleanup(String device, Indicator indicator) {
        if (indicators.get(device)!=indicator) return;
        try { requireSession(device,indicator); }
        catch (IllegalStateException e) { indicators.remove(device,indicator); return; }
        if (audio.hasResourcePlayback(device) || audio.hasActiveStream(device)) return;
        rgbControl.ifCurrent(device,indicator.lightToken(),() -> {
            var result=dispatcher.ordinaryOperation(() -> dispatcher.dispatch(device,AgentProfileService.ACTION_LIGHT_OFF,Map.of()));
            if (result.ok()) indicators.remove(device,indicator);
            else log.warn("播放指示灯关闭未确认: device={}, error={}",device,result.error());
            return null;
        },() -> { indicators.remove(device,indicator); return null; });
    }

    @Scheduled(fixedDelay=1000)
    public void finished() {
        indicators.forEach((device,indicator) -> lanes.execute(device,"playback.light.complete",
                () -> tenant.runWith(device,() -> cleanup(device,indicator))));
    }
}
