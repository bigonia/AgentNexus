package com.zwbd.agentnexus.sdui.v2.transport.sink;

import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 业务交互上报事件接收器。
 *
 * <p>01_INTERACTION_MODEL.md §4 的 {@code platform.interaction} 是平台唯一需要处理的
 * 终端主动业务事件。终端只上报 {@code device_id + token}，平台负责恢复业务上下文。</p>
 *
 * <p>注意与 {@code platform.interaction.report} 的区别：后者是**本地响应序列中的一个动作**，
 * 由平台在下发绑定时配置 token；前者是终端上报到平台的**事件名**。</p>
 *
 * <h2>两件必须在这里做对的事</h2>
 * <ol>
 *   <li><b>搬离连接读线程。</b> 续接包含 TTS 与音频下行，会 await 本设备的回包。跑在读线程上时，
 *       该设备的后续入站消息也排队等着——等到的正是这次 await 要的那条结果帧，于是每个平台步骤都以
 *       {@code timeout} 收场，而终端明明立刻回了 {@code ok}。见 {@link DeviceTaskExecutor}。</li>
 *   <li><b>在任务线程里重新建立租户。</b> 设备线程没有 HTTP 上下文，Hibernate 的 {@code @TenantId}
 *       会退化成 {@code default}；而续接要读的部署记录、工作流定义、运行记录<b>都是租户表</b>，
 *       租户不对时查询返回空，表现为"业务上报找不到活动部署"。{@code GlobalContext} 是 ThreadLocal，
 *       外层线程设过也没用——换了线程就得自己设一遍。</li>
 * </ol>
 * <p>两者缺一都会让闭环在日志里静默断掉，且看起来都像是配置问题。</p>
 */
@Slf4j
@Component
public class PlatformInteractionEventSink implements V2Contexts.EventSink {

    private com.zwbd.agentnexus.sdui.v2.display.LocalPageService localPages;
    @org.springframework.beans.factory.annotation.Autowired
    public void setLocalPages(com.zwbd.agentnexus.sdui.v2.display.LocalPageService pages) { this.localPages = pages; }
    private final BusinessConfigService businessConfigService;
    private final DeviceTenantScope deviceTenant;
    private final DeviceTaskExecutor deviceTasks;
    private com.zwbd.agentnexus.sdui.scene.TerminalSceneService scenes;
    @org.springframework.beans.factory.annotation.Autowired
    public void setScenes(com.zwbd.agentnexus.sdui.scene.TerminalSceneService scenes) { this.scenes = scenes; }

    public PlatformInteractionEventSink(BusinessConfigService businessConfigService,
                                        DeviceTenantScope deviceTenant,
                                        DeviceTaskExecutor deviceTasks) {
        this.businessConfigService = businessConfigService;
        this.deviceTenant = deviceTenant;
        this.deviceTasks = deviceTasks;
    }

    private com.zwbd.agentnexus.sdui.app.installation.AppTerminalService apps;
    @org.springframework.beans.factory.annotation.Autowired
    public void setApps(@org.springframework.context.annotation.Lazy com.zwbd.agentnexus.sdui.app.installation.AppTerminalService apps) { this.apps = apps; }

    @Override
    public List<String> names() {
        return List.of(V2Names.PLATFORM_INTERACTION);
    }

    @Override
    public void onEvent(V2Contexts.EventContext context) {
        String token = context.body() == null ? null : context.body().path("token").asText(null);
        if (token == null || token.isBlank()) {
            log.warn("业务交互上报缺少 token，已丢弃: device={}", context.deviceId());
            return;
        }
        log.debug("终端业务事件已接收: device={}, generation={}, event={}", context.deviceId(), context.generation(), context.name());
        boolean accepted = deviceTasks.execute(context.deviceId(), V2Names.PLATFORM_INTERACTION,
                () -> deviceTenant.runWith(context.deviceId(),
                        () -> {
                            Runnable dispatch = () -> {
                                if (apps != null && apps.handleReport(context.deviceId(), token)) return;
                                if (scenes != null) scenes.handleReport(context.deviceId(), token);
                            };
                            if (localPages != null) localPages.interaction(context.deviceId(), context.generation(), context.body(), dispatch);
                            else dispatch.run();
                        }));
        if (!accepted) {
            log.warn("业务交互上报未被受理（队列已满），本次续接未发生: device={}", context.deviceId());
        }
    }
}
