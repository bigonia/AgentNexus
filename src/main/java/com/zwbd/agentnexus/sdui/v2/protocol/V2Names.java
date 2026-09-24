package com.zwbd.agentnexus.sdui.v2.protocol;

/**
 * v2 控制面消息名称常量。
 *
 * <p>取值固定为终端接入指南（lcd085.v2）与模拟脚本使用的字面量，平台不再自行命名。
 * 注意两处易混名称：</p>
 *
 * <pre>
 * platform.interaction         终端 → 平台的主动事件（无 id）
 * platform.interaction.report  本地响应序列中的一个动作，由平台配置 token
 * </pre>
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
    public static final String PLATFORM_INTERACTION = "platform.interaction";
    public static final String ACTION_PLATFORM_REPORT = "platform.interaction.report";

    // ── 初始化与 Schema 协商（终端接入指南 §3）──
    public static final String DEVICE_HELLO = "device.hello";
    public static final String DEVICE_SCHEMA_GET = "device.schema.get";
    public static final String DEVICE_SCHEMA_BEGIN = "device.schema.begin";
    public static final String DEVICE_SCHEMA_END = "device.schema.end";
    public static final String DEVICE_SCHEMAS_READY = "device.schemas.ready";
    public static final String DEVICE_READY = "device.ready";

    // ── 显示（终端接入指南 §6）──
    public static final String DISPLAY_SECTION_SET = "display.section.set";
    public static final String DISPLAY_IMAGE_BEGIN = "display.image.begin";
    public static final String DISPLAY_IMAGE_END = "display.image.end";
    public static final String DISPLAY_CANVAS_OPEN = "display.canvas.open";
    public static final String DISPLAY_CANVAS_CLOSE = "display.canvas.close";

    // ── 音频（终端接入指南 §7）──
    public static final String AUDIO_START = "audio.start";
    public static final String AUDIO_STOP = "audio.stop";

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
