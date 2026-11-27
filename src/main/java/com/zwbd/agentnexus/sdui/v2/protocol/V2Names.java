package com.zwbd.agentnexus.sdui.v2.protocol;

/**
 * LCD_085 v3 控制面消息名称常量。
 *
 * <p>取值固定为 lcd085.v3 Command Schema 与事件模型。历史类名保留为内部代码标识。</p>
 *
 * <p>{@code device.hello} / {@code device.schema.begin} / {@code device.schema.end} /
 * {@code device.ready} 都是**事件**（无 id）；{@code device.schema.get} 与
 * {@code device.schemas.ready} 是平台请求（带 id）。</p>
 */
public final class V2Names {

    private V2Names() {}

    // ── 业务面（终端接入指南 §5）──
    public static final String BUSINESS_RESET = "business.reset";
    public static final String BUSINESS_SCENES_REPLACE = "business.scenes.replace";
    public static final String BUSINESS_TRIGGER = "business.trigger";

    // ── 平台交互 ──
    public static final String PLATFORM_INTERACTION = "business.interaction";
    public static final String ACTION_PLATFORM_REPORT = "business.interaction";
    public static final String AUDIO_CAPTURE_START = "audio.capture.start";
    public static final String AUDIO_CAPTURE_STOP = "audio.capture.stop";
    public static final String AUDIO_CAPTURE_TOGGLE = "audio.capture.toggle";
    public static final String AUDIO_CAPTURE_STARTED = "audio.capture.started";
    public static final String AUDIO_CAPTURE_STOPPED = "audio.capture.stopped";

    // ── 初始化与 Schema 协商（终端接入指南 §3）──
    public static final String DEVICE_HELLO = "device.hello";
    public static final String DEVICE_SCHEMA_GET = "device.schema.get";
    public static final String DEVICE_SCHEMA_BEGIN = "device.schema.begin";
    public static final String DEVICE_SCHEMA_END = "device.schema.end";
    public static final String DEVICE_SCHEMAS_READY = "device.schemas.ready";
    public static final String DEVICE_READY = "device.ready";

    // ── 显示（终端接入指南 §6）──
    public static final String DISPLAY_INFO_GET = "display.info.get";
    public static final String DISPLAY_INFO_EVENT = "display.info";
    public static final String DISPLAY_LUA_SELECT = "display.lua.select";
    public static final String DISPLAY_LUA_DISABLE = "display.lua.disable";
    public static final String DISPLAY_LUA_STATUS = "display.lua.status";
    public static final String DISPLAY_LUA_RESULT = "display.lua.result";
    public static final String DISPLAY_LUA_STATE = "display.lua.state";
    public static final String DISPLAY_THEME_SET = "display.theme.set";
    public static final String DISPLAY_SECTION_SET = "display.section.set";
    public static final String DISPLAY_IMAGE_BEGIN = "display.image.begin";
    public static final String DISPLAY_IMAGE_STATUS = "display.image.status";
    public static final String DISPLAY_IMAGE_STATE = "display.image.state";
    public static final String DISPLAY_IMAGE_END = "display.image.end";
    public static final String DISPLAY_CANVAS_OPEN = "display.canvas.open";
    public static final String DISPLAY_CANVAS_CLOSE = "display.canvas.close";

    // ── 音频（终端接入指南 §7）──
    public static final String AUDIO_START = "audio.playback.start";
    public static final String AUDIO_PLAYBACK_STATUS = "audio.playback.status";
    public static final String AUDIO_PLAYBACK_STATE = "audio.playback.state";
    public static final String AUDIO_STOP = "audio.playback.stop";

    // ── SD resource library ──
    public static final String STORAGE_STATUS_GET = "storage.status.get";
    public static final String STORAGE_FORMAT = "storage.format";
    public static final String STORAGE_FORMAT_RESULT_EVENT = "storage.format.result";
    public static final String RESOURCE_INVENTORY_GET = "resource.inventory.get";
    public static final String RESOURCE_TRANSFER_BEGIN = "resource.transfer.begin";
    public static final String RESOURCE_TRANSFER_PROGRESS = "resource.transfer.progress";
    public static final String RESOURCE_TRANSFER_COMMIT = "resource.transfer.commit";
    public static final String RESOURCE_TRANSFER_ABORT = "resource.transfer.abort";
    public static final String RESOURCE_REMOVE = "resource.remove";
    public static final String DISPLAY_RESOURCE_SHOW = "display.resource.show";
    public static final String DISPLAY_RESOURCE_STATUS = "display.resource.status";
    public static final String AUDIO_RESOURCE_PLAY = "audio.resource.play";
    public static final String AUDIO_RESOURCE_STOP = "audio.resource.stop";
    public static final String AUDIO_RESOURCE_STATUS = "audio.resource.status";
    public static final String STORAGE_STATUS_EVENT = "storage.status";
    public static final String RESOURCE_INVENTORY_EVENT = "resource.inventory";
    public static final String RESOURCE_TRANSFER_STATE_EVENT = "resource.transfer.state";
    public static final String DISPLAY_RESOURCE_STATE_EVENT = "display.resource.state";
    public static final String AUDIO_RESOURCE_STATE_EVENT = "audio.resource.state";

    // ── 系统命令（终端接入指南 §8）──
    public static final String SYSTEM_VOLUME_SET = "system.volume.set";
    public static final String SYSTEM_BRIGHTNESS_SET = "system.brightness.set";
    public static final String SYSTEM_REBOOT = "system.reboot";
    public static final String SYSTEM_PROVISIONING_START = "system.provisioning.start";

    // ── 触发源（终端接入指南 §5.1）──
    /**
     * 物理按键前缀。终端形态为 {@code button.<键位>.<动作>}。
     *
     * <p><b>不带尾点</b>：分隔符只在使用处统一拼 {@code prefix + "."}。这里放一次是为了避免
     * "前缀里带点、使用处再补一个点"变成 {@code button..} —— 那会让所有物理按键推断不出来源。</p>
     */
    public static final String TRIGGER_PHYSICAL_PREFIX = "button";

    /** 云端触发前缀。终端 wire 形态为 {@code platform.trigger.<token>}，平台内部 triggerId 即前缀本身。 */
    public static final String TRIGGER_PLATFORM_PREFIX = "platform.trigger";

    /**
     * 触发源的对外取值。
     *
     * <p>放在协议包而不是 {@code TriggerSource} 枚举里：能力投影（{@code capability}）与业务绑定
     * （{@code business}）都要写这两个值，而后者依赖前者、不能反向依赖，否则成包环。让两边都依赖
     * 协议常量，是同一条事实的唯一声明点。</p>
     */
    public static final String TRIGGER_SOURCE_PHYSICAL = "physical";

    /** 云端触发来源取值。见 {@link #TRIGGER_SOURCE_PHYSICAL}。 */
    public static final String TRIGGER_SOURCE_PLATFORM = "platform";
}
