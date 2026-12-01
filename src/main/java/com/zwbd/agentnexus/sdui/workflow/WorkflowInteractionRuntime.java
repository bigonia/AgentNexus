package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.security.PlatformUserService;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.artifact.contract.ArtifactStore;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry;
import com.zwbd.agentnexus.sdui.v2.audio.*;
import com.zwbd.agentnexus.sdui.v2.business.*;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.*;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Event-driven form of V2. Device work is short; recording and remote replies never hold a worker. */
@Service
@RequiredArgsConstructor
@Slf4j
public class WorkflowInteractionRuntime {
    private final InteractionStore store;
    private final WorkflowAppStore legacyEntries;
    private final WorkflowV2Store definitions;
    private final InteractionProtocol protocol;
    private final WorkflowV2Actions actions;
    private final ObjectMapper mapper;
    private final AgentDeviceService devices;
    private final PlatformUserService users;
    private final CapabilityQueryService capabilities;
    private final DeviceConnectionRegistry connections;
    private final DeviceTaskExecutor lanes;
    private final BusinessConfigService configs;
    private final PrimaryViewPublisher views;
    private final PlatformRequestService requests;
    private final SdCommandService correlated;
    private final AudioStreamService streams;
    private final AudioCommandService audio;
    private final AudioOperationControl audioControl;
    private final UplinkAudioCapture captures;
    private final ArtifactStore artifacts;
    private final InteractionAudioFiles audioFiles;
    private final com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenant;
    private final com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry;
    private final InteractionDeviceGuard guard;

    private WorkflowV2Runtime legacy;
    @org.springframework.beans.factory.annotation.Autowired
    public void setLegacy(@org.springframework.context.annotation.Lazy WorkflowV2Runtime legacy) { this.legacy=legacy; }

    private static final long INTERACTION_MS = 120_000, PAGE_MS = 10_000, PROMPT_MS = 3_000, CAPTURE_MS = 30_000;
    private final Map<String, Interaction> live = new ConcurrentHashMap<>();
    private final Map<String, Screen> screens = new ConcurrentHashMap<>();
    private final Map<String, Delivery> pending = new ConcurrentHashMap<>();
    private final Set<String> ticking = ConcurrentHashMap.newKeySet();
    private final Set<String> restoreRequested = ConcurrentHashMap.newKeySet();
    private final ExecutorService players = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), r -> { var t = new Thread(r, "interaction-audio"); t.setDaemon(true); return t; }, new ThreadPoolExecutor.AbortPolicy());

    private static final class Interaction {
        final String id, owner, local;
        volatile String target;
        String entryId;
        final JsonNode definition;
        final long expires;
        volatile Map<String,Object> input=Map.of();
        final Map<String,Object> responses=new ConcurrentHashMap<>();
        final List<Map<String,Object>> trace=new CopyOnWriteArrayList<>();
        final Map<String, Object> deliveries = new ConcurrentHashMap<>();
        volatile boolean finished;
        volatile String reason = "";
        Interaction(String id, String owner, String local, String target, JsonNode definition) {
            this.id=id; this.owner=owner; this.local=local; this.target=target; this.definition=definition.deepCopy(); this.expires=System.currentTimeMillis()+INTERACTION_MS;
        }
    }
    private static final class Screen {
        final String device, owner, key = "ix_" + UUID.randomUUID().toString().replace("-", "").substring(0,20);
        final long generation;
        PrimaryViewPublisher.SavedView previous;
        String previousScene;
        Screen returnTo;
        boolean returnToLauncher;
        boolean homeLauncher;
        int launcherPage;
        boolean persistent;
        boolean customRules;
        boolean rulesInstalled;
        String sceneId() { return rulesInstalled ? key : TerminalSceneRegistry.HOME_RULE; }
        String exitReason;
        volatile boolean closing;
        volatile long validatedAt;
        Map<String,Object> event=Map.of();
        Interaction interaction;
        String page="", capture;
        String confirmTrigger="";
        volatile String state="menu";
        long deadline;
        int pageNumber;
        Delivery delivery;
        volatile Object producer;
        final Map<String, Runnable> options = new HashMap<>();
        Screen(String device, String owner, long generation, PrimaryViewPublisher.SavedView previous, String previousScene) {
            this.device=device; this.owner=owner; this.generation=generation; this.previous=previous; this.previousScene=previousScene;
        }
    }
    private static final class Delivery {
        final Interaction interaction;
        final String sender, receiver;
        final Map<String, Object> payload;
        final Path audio;
        final String audioRef;
        Delivery(Interaction i, String sender, String receiver, Map<String,Object> payload, Path audio) {
            this.interaction=i; this.sender=sender; this.receiver=receiver; this.payload=Collections.unmodifiableMap(new LinkedHashMap<>(payload)); this.audio=audio;
            this.audioRef=audio==null?null:"voice_"+UUID.randomUUID();
        }
    }

    public Map<String, Object> configure(String id, int revision, String device, String target) {
        return configure(id,revision,device,target,Map.of());
    }

    public Map<String,Object> configure(String id,int revision,String device,String target,Map<String,Object> input) {
        requireDevice(device);
        if (target != null) { requireDevice(target); if(device.equals(target)) throw new IllegalArgumentException("对端不能为本机"); }
        var definition=definitions.require(id);
        if(definition.revision()!=revision) throw failure("revision_conflict", "定义修订已变化");
        protocol.validate(definition.definition());
        if(target!=null && !protocol.needsTarget(definition.definition())) throw new IllegalArgumentException("单机应用不设置对端");
        protocol.input(definition.definition(),mapper.valueToTree(input));
        store.configure(definition,device,target,input);
        return Map.of("ok",true,"workflowId",id,"deviceId",device,"revision",revision);
    }

    public List<Map<String,Object>> entries(String device) {
        requireDevice(device);
        return store.entries(device).stream().map(e -> Map.<String,Object>of("workflowId",e.id(),"name",e.definition().path("name").asText(),"deviceId",device,"revision",e.revision(),"defaultTarget",Objects.toString(e.target(),""),"enabled",e.enabled(),"defaultApp",e.defaultApp(),"order",e.order(),"settingsRevision",e.settingsRevision())).toList();
    }

    public Map<String,Object> entry(String device,String id) {
        requireDevice(device);
        var entry=store.entries(device).stream().filter(e -> e.id().equals(id)).findFirst()
                .orElseThrow(() -> failure("not_found","应用入口不存在"));
        return Map.of("workflowId",entry.id(),"deviceId",device,"revision",entry.revision(),"definition",entry.definition(),
                "input",entry.input(),"defaultTarget",Objects.toString(entry.target(),""),"settingsRevision",entry.settingsRevision(),
                "enabled",entry.enabled(),"defaultApp",entry.defaultApp(),"order",entry.order());
    }

    public Map<String,Object> start(String requestId, String local, String target, JsonNode definition) {
        var request=mapper.valueToTree(Map.of("deviceId",local,"targetDeviceId",Objects.toString(target,""),"definition",definition));
        return start(requestId,local,target,definition,null,request,Map.of());
    }

    public Map<String,Object> startWithInput(String requestId,String local,String target,JsonNode definition,Map<String,Object> input) {
        var request=mapper.valueToTree(Map.of("deviceId",local,"targetDeviceId",Objects.toString(target,""),"definition",definition,"input",input));
        return start(requestId,local,target,definition,null,request,input);
    }

    public Map<String,Object> startSaved(String requestId,String local,String target,String id,int revision) {
        return startSaved(requestId,local,target,id,revision,Map.of());
    }

    public Map<String,Object> startSaved(String requestId,String local,String target,String id,int revision,Map<String,Object> input) {
        var request=mapper.valueToTree(Map.of("deviceId",local,"targetDeviceId",Objects.toString(target,""),"workflowId",id,"expectedRevision",revision,"input",input));
        var prior=store.findRequest(requestId);
        if(prior!=null) return retry(prior,request);
        var definition=definitions.require(id);
        if(definition.revision()!=revision) throw failure("revision_conflict","定义修订已变化");
        return start(requestId,local,target,definition.definition(),null,request,input);
    }

    private Map<String,Object> start(String requestId,String local,String target,JsonNode definition,String entryId,JsonNode request,Map<String,Object> input) {
        var prior=store.findRequest(requestId);
        if(prior!=null) return retry(prior,request);
        protocol.validate(definition);
        protocol.input(definition,mapper.valueToTree(input));
        if(!protocol.needsTarget(definition) && target!=null) throw new IllegalArgumentException("单机应用不设置对端");
        requireReady(local);
        if(target!=null) { requireReady(target); if(local.equals(target)) throw new IllegalArgumentException("对端不能为本机"); }
        if(live.size()>=256) throw failure("resource_limit","临时互动已满，请稍后重试");
        var interaction=new Interaction(UUID.randomUUID().toString(),GlobalContext.getUserId(),local,target,definition);
        interaction.entryId=entryId;
        interaction.input=Collections.unmodifiableMap(new LinkedHashMap<>(input));
        if(!store.create(interaction.id,requestId,request,result(interaction))) return retry(store.findRequest(requestId),request);
        live.put(interaction.id,interaction);
        try {
            await(lanes.submit(local,"interaction.open",() -> context(interaction.owner,() -> {
                var screen=openScreen(local,interaction.owner,entryId!=null && !protocol.needsTarget(definition));
                screen.interaction=interaction;
                screen.persistent=entryId!=null && !protocol.needsTarget(definition);
                guard.as(screen.key,() -> { if(target==null && protocol.needsTarget(definition)) targets(screen,0); else run(screen,"open",Map.of()); return null; });
                return true;
            })));
        } catch(RuntimeException e) { interaction.finished=true; interaction.reason=e.getMessage(); persist(interaction); cleanup(interaction); throw e; }
        persist(interaction);
        return result(interaction);
    }

    private Map<String,Object> retry(JsonNode prior, JsonNode request) {
        if(!prior.path("request").equals(request)) throw failure("request_conflict","requestId 已用于不同互动参数");
        return mapper.convertValue(prior.path("result"),new com.fasterxml.jackson.core.type.TypeReference<>(){});
    }

    public Map<String,Object> open(String device,String id,String requestId) {
        var request=mapper.valueToTree(Map.of("deviceId",device,"entryId",id));
        var prior=store.findRequest(requestId);
        if(prior!=null) return retry(prior,request);
        var entry=store.entries(device).stream().filter(e -> e.id().equals(id) && e.enabled()).findFirst().orElseThrow(() -> failure("not_found","本机没有已启用的应用入口"));
        return start(requestId,device,entry.target(),entry.definition(),id,request,mapper.convertValue(entry.input(),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));
    }

    public Map<String,Object> showEntries(String device,int page) {
        return showEntries(device,page,sceneRegistry.enabled(device));
    }

    public Map<String,Object> showHomeEntries(String device) {
        return showEntries(device,0,true);
    }

    private Map<String,Object> showEntries(String device,int page,boolean home) {
        requireReady(device);
        String owner=GlobalContext.getUserId();
        await(lanes.submit(device,"interaction.apps",() -> context(owner,() -> {
            var screen=openScreen(device,owner,false,home);
            screen.homeLauncher=home;
            guard.as(screen.key,() -> {
                try { entryMenu(screen,page); }
                catch(RuntimeException e) { fail(screen,e); throw e; }
                return null;
            }); return true;
        })));
        return Map.of("ok",true,"deviceId",device);
    }

    /** Called on the device lane; discard launcher/app input without restoring its old page. */
    public void leaveForHome(String device) {
        var screen = screens.get(device);
        if (screen != null) context(screen.owner, () -> guard.as(screen.key, () -> {
            discardBackground(screen);
            release(screen, false);
            return null;
        }));
    }

    private void restore(String device) {
        showEntries(device, 0);
    }

    public JsonNode status(String id) {
        var interaction=live.get(id);
        if(interaction!=null && interaction.owner.equals(GlobalContext.getUserId())) persist(interaction);
        return store.result(id);
    }

    public Map<String,Object> end(String id) {
        store.result(id);
        var interaction=live.get(id);
        if(interaction!=null) {
            interaction.finished=true; interaction.reason="用户结束互动"; persist(interaction);
            cleanup(interaction);
        }
        return Map.of("ok",true,"interactionId",id,"endRequested",true);
    }

    public boolean navigate(String device) {
        var screen=screens.get(device);
        if (screen != null) leaveForHome(device);
        showEntries(device,0);
        return true;
    }

    public Object settings(String device,String id,int revision,boolean enabled,boolean defaultApp,int order) {
        requireDevice(device);
        store.settings(id,device,revision,enabled,defaultApp,order);
        if(!enabled) live.values().stream().filter(i -> i.owner.equals(GlobalContext.getUserId()) && i.local.equals(device) && id.equals(i.entryId))
                .forEach(i -> { i.finished=true; i.reason="应用已停用"; cleanup(i); persist(i); });
        return entries(device);
    }

    public void removeEntry(String device,String id) {
        requireDevice(device); store.remove(id,device);
        live.values().stream().filter(i -> device.equals(i.local) && id.equals(i.entryId)).forEach(i -> {
            i.finished=true; i.reason="应用入口已移除"; cleanup(i); persist(i);
        });
    }

    public Object update(String id,Map<String,Object> input) {
        store.result(id);
        var interaction=live.get(id);
        if(interaction==null || interaction.finished || !interaction.owner.equals(GlobalContext.getUserId())) throw failure("interaction_ended","互动已结束");
        protocol.input(interaction.definition,mapper.valueToTree(input));
        interaction.input=Collections.unmodifiableMap(new LinkedHashMap<>(input));
        if(interaction.entryId!=null && !protocol.needsTarget(interaction.definition))
            store.updateInput(interaction.entryId,interaction.local,interaction.definition,input);
        screens.values().forEach(screen -> {
            Screen target=screen.interaction==interaction?screen:screen.returnTo!=null && screen.returnTo.interaction==interaction?screen.returnTo:null;
            if(target!=null) enqueue(screen,() -> {
                var values=new LinkedHashMap<>(target.event); values.put("$input",interaction.input); target.event=values;
                if(protectedOperation(target)) return;
                if(target==screen && !target.page.isEmpty()) showView(target,target.page,values);
            });
        });
        persist(interaction); return result(interaction);
    }

    /** Called on the device lane before an explicit platform view replaces an idle application. */
    public void prepareDebugView(String device) {
        if (!devices.ownsDevice(device)) throw new IllegalArgumentException("设备不属于当前用户");
        Screen screen = screens.get(device);
        for (Screen current = screen; current != null; current = current.returnTo) {
            if (protectedOperation(current)) throw new IllegalStateException("设备正在录音或播放，请先结束后再显示图片");
            if (!current.persistent && !"launcher".equals(current.state) && !"error".equals(current.state))
                throw new IllegalStateException("设备正在进行互动，请先结束互动后再显示图片");
        }
        while (screen != null) {
            Screen current = screen;
            Screen background = current.returnTo;
            context(current.owner, () -> guard.as(current.key, () -> { release(current, false); return null; }));
            screen = background;
            if (screen != null) {
                screens.put(device, screen);
                guard.claim(device, screen.key);
            }
        }
    }

    public boolean foreground(String device) { return screens.containsKey(device); }

    public boolean hasEntries(String device) {
        return store.entries(device).stream().anyMatch(InteractionStore.Entry::enabled)
                || legacyEntries.list(device).stream().anyMatch(app -> app.enabled()
                && !app.definition().path("trigger").path("type").asText().equals("external"));
    }

    private InteractionStore.Entry preferredEntry(String device) {
        var candidates=store.entries(device).stream().filter(InteractionStore.Entry::enabled).toList();
        var explicit=candidates.stream().filter(InteractionStore.Entry::defaultApp).findFirst();
        if(explicit.isPresent()) return explicit.get();
        var old=legacyEntries.list(device).stream().filter(WorkflowAppStore.App::enabled).toList();
        if(old.stream().anyMatch(WorkflowAppStore.App::defaultApp)) return null;
        var first=candidates.stream().min(Comparator.comparingInt(InteractionStore.Entry::order).thenComparing(e -> e.definition().path("name").asText())).orElse(null);
        if(first==null) return null;
        var older=old.stream().min(Comparator.comparingInt(WorkflowAppStore.App::order).thenComparing(e -> e.definition().path("name").asText())).orElse(null);
        if(older!=null && (older.order()<first.order() || older.order()==first.order()
                && older.definition().path("name").asText().compareTo(first.definition().path("name").asText())<0)) return null;
        return first;
    }

    public boolean preferred(String device) { return preferredEntry(device)!=null; }

    @SuppressWarnings("unchecked")
    private void showView(Screen screen,String page,Map<String,Object> event) {
        var view=screen.interaction.definition.path("views").path(page);
        screen.page=page; screen.state="view";
        long duration=screen.persistent && !screen.interaction.definition.path("handlers").has(page+".timeout")?0:PAGE_MS;
        String target=peer(screen.interaction,screen.device);
        if(view.has("sectionType")) {
            var bindings=new ArrayList<TriggerBinding>();
            var tokens=new HashMap<String,Runnable>(); screen.confirmTrigger="";
            if(screen.interaction.definition.path("handlers").has(page+".confirm")) {
                String trigger=capabilities.schemaOf(screen.device).orElseThrow().triggers().stream()
                        .filter(t -> t.configurable() && t.id().startsWith("button.") && t.id().endsWith(".short_press")
                                && !t.id().equals(sceneRegistry.settings(screen.device).navigationTrigger()))
                        .sorted(Comparator.comparing(t -> !(t.id().contains("pwr") || t.id().contains("power")))).map(t -> t.id()).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("设备没有可配置的确认按键"));
                screen.confirmTrigger=trigger;
                String token="ix_"+UUID.randomUUID().toString().replace("-","");
                tokens.put(token,() -> run(screen,page+".confirm",screen.event));
                bindings.add(new TriggerBinding(trigger,TriggerSource.PHYSICAL,null,List.of(new ResponseStep(
                        com.zwbd.agentnexus.sdui.v2.protocol.V2Names.ACTION_PLATFORM_REPORT,Map.of("token",token)))));
            }
            screen.options.clear();
            require(await(configs.applyPrepared(screen.device,new BusinessConfigService.Prepared(
                    new BusinessConfig(screen.device,0,List.of(new BusinessScene(screen.key,bindings))),List.of(),screen.key))));
            screen.customRules=!bindings.isEmpty();
            var fields=(Map<String,Object>)protocol.resolve(view.path("fields"),event);
            display(screen,view.path("sectionType").asText(),fields);
            screen.options.putAll(tokens); screen.deadline=duration==0?0:System.currentTimeMillis()+duration;
            return;
        }
        var options=new LinkedHashMap<String,Runnable>();
        if(view.has("choices")) for(var choice:view.get("choices")) {
            String value=choice.path("value").asText();
            options.put(choice.path("label").asText(),() -> {
                var selected=new LinkedHashMap<>(screen.event); selected.put("value",value);
                screen.interaction.responses.put(screen.device,Map.of("value",value,"at",System.currentTimeMillis()));
                run(screen,page+".select",selected);
            });
        }
        else if(screen.interaction.definition.path("handlers").has(page+".confirm"))
            options.put(String.valueOf(protocol.resolve(view.path("text"),event)),() -> run(screen,page+".confirm",screen.event));
        if(screen.device.equals(screen.interaction.local) && screen.interaction.deliveries.isEmpty() && protocol.needsTarget(screen.interaction.definition))
            options.put("更换目标",() -> targets(screen,0));
        options.put("返回",() -> release(screen));
        if(options.size()==1) {
            screen.options.clear();
            require(views.deliver(screen.device,Map.of("sectionType","text_section","fields",Map.of("title",fitText(String.valueOf(protocol.resolve(view.path("title"),event)),64),"text",fitText(String.valueOf(protocol.resolve(view.path("text"),event)),240))),screen.key));
            screen.deadline=duration==0?0:System.currentTimeMillis()+duration;
        } else menu(screen,String.valueOf(protocol.resolve(view.path("title"),event))+(target==null?"":" · "+deviceName(target)),options,duration);
    }

    private Screen claim(String device,String owner) {
        return claim(device, owner, false);
    }

    private void installRules(Screen screen) {
        if (screen.rulesInstalled) return;
        var config = new BusinessConfig(screen.device, 0, List.of(BusinessScene.empty(screen.key)));
        require(await(configs.applyPrepared(screen.device, new BusinessConfigService.Prepared(config, List.of(), screen.key))));
        screen.rulesInstalled = true;
    }

    private Screen claim(String device,String owner,boolean homeLauncher) {
        requireReady(device);
        if(streams.directionOf(device) == AudioStreamService.Direction.UPLINK) throw failure("audio_busy","设备正在录音");
        Screen previous = screens.get(device);
        if (previous != null) guard.as(previous.key, () -> { release(previous,false); return null; });
        var screen=new Screen(device,owner,connections.currentGeneration(device),views.capture(device),views.currentSceneId(device).orElse(null));
        if(!guard.claim(device,screen.key)) throw failure("device_busy","设备正在交互");
        screens.put(device,screen);
        try {
            guard.as(screen.key,() -> {
                if (!homeLauncher) installRules(screen);
                return null;
            });
            return screen;
        } catch(RuntimeException e) { screens.remove(device,screen); guard.release(device,screen.key); throw e; }
    }

    @SuppressWarnings("unchecked")
    private PrimaryViewPublisher.SavedView latestReturn(PrimaryViewPublisher.SavedView previous,String scene,Map<String,Object> update) {
        if(update!=null && Objects.equals(scene,update.get("scene_id")) && update.get("section") instanceof Map<?,?> section)
            return new PrimaryViewPublisher.SavedView((Map<String,Object>)section,null,null,null);
        return previous;
    }

    private Screen openScreen(String device,String owner,boolean replaceMain) {
        return openScreen(device, owner, replaceMain, false);
    }

    private Screen openScreen(String device,String owner,boolean replaceMain,boolean homeLauncher) {
        var current=screens.get(device);
        Screen background=null;
        PrimaryViewPublisher.SavedView previous=null; String previousScene=null;
        if(current!=null) {
            if(protectedOperation(current)) throw failure("device_busy","请先结束当前录音或播放");
            if(!replaceMain && current.persistent && !current.interaction.finished && !"error".equals(current.state)) {
                background=current; previous=views.capture(device); previousScene=current.key;
                screens.remove(device,current); guard.release(device,current.key);
            } else {
                Screen root=replaceMain && current.returnTo!=null?current.returnTo:current;
                background=replaceMain?null:current.returnTo;
                previous=latestReturn(root.previous,root.previousScene,guard.takeUpdate(device)); previousScene=root.previousScene;
                if(replaceMain && current.returnTo!=null) guard.as(current.key,() -> { discardBackground(current); return null; });
                guard.as(current.key,() -> { release(current,false); return null; });
            }
        }
        Screen screen;
        try { screen=claim(device,owner,homeLauncher); }
        catch(RuntimeException e) {
            if(background!=null) {
                Screen root=background; screens.put(device,root); guard.claim(device,root.key);
                guard.as(root.key,() -> { showView(root,root.page,root.event); return null; });
            }
            throw e;
        }
        if(previous!=null) { screen.previous=previous; screen.previousScene=previousScene; }
        screen.returnTo=background;
        return screen;
    }

    private void discardBackground(Screen screen) {
        Screen root=screen.returnTo;
        if(root==null) return;
        root.closing=true; delete(root.delivery==null?null:root.delivery.audio);
        root.interaction.finished=true; root.interaction.reason="已切换应用"; persist(root.interaction);
        require(await(configs.uninstallInstance(screen.device,root.key)));
        screen.previous=root.previous; screen.previousScene=root.previousScene; screen.returnTo=null;
    }

    private com.zwbd.agentnexus.sdui.scene.TerminalSceneService scenes;

    @org.springframework.beans.factory.annotation.Autowired
    public void setScenes(@org.springframework.context.annotation.Lazy com.zwbd.agentnexus.sdui.scene.TerminalSceneService scenes) {
        this.scenes = scenes;
    }

    private record AppChoice(String name,int priority,int order,Runnable open) { }

    private void entryMenu(Screen screen,int page) {
        var all=new ArrayList<AppChoice>();
        all.add(new AppChoice("首页", -1, 0, () -> {
            discardBackground(screen);
            release(screen, false);
            scenes.enter(screen.device, "home", false);
        }));
        var configured=store.entries(screen.device).stream().filter(InteractionStore.Entry::enabled).toList();
        for(var entry:configured) all.add(new AppChoice(entry.definition().path("name").asText(),entry.defaultApp()?0:2,entry.order(),() -> {
            installRules(screen);
            screen.returnToLauncher=true;
            var interaction=new Interaction(UUID.randomUUID().toString(),screen.owner,screen.device,entry.target(),entry.definition());
            interaction.entryId=entry.id();
            if(live.size()>=256) throw failure("resource_limit","临时互动已满");
            protocol.input(entry.definition(),entry.input());
            interaction.input=mapper.convertValue(entry.input(),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
            if(!protocol.needsTarget(entry.definition())) discardBackground(screen);
            store.create(interaction.id,"terminal:"+interaction.id,Map.of("deviceId",screen.device,"workflowId",entry.id()),result(interaction));
            live.put(interaction.id,interaction); screen.interaction=interaction;
            screen.persistent=!protocol.needsTarget(entry.definition());
            if(entry.target()==null && protocol.needsTarget(entry.definition())) targets(screen,0); else run(screen,"open",Map.of());
        }));
        for(var entry:legacyEntries.list(screen.device)) if(entry.enabled() && !entry.definition().path("trigger").path("type").asText().equals("external") && configured.stream().noneMatch(e -> e.id().equals(entry.id())))
            all.add(new AppChoice(entry.definition().path("name").asText(),entry.defaultApp()?1:2,entry.order(),() -> {
                discardBackground(screen); release(screen,false);
                players.execute(() -> context(screen.owner,() -> legacy.open(entry.id())));
            }));
        if (scenes != null) {
            for (var entry : scenes.status(screen.device).scenes()) {
                if (!"business".equals(entry.type())) continue;
                all.add(new AppChoice(entry.name(), 2, 0, () -> {
                    discardBackground(screen);
                    release(screen, false);
                    players.execute(() -> context(screen.owner, () -> scenes.enter(screen.device, entry.id(), false)));
                }));
            }
        }
        all.sort(Comparator.comparingInt(AppChoice::priority).thenComparingInt(AppChoice::order).thenComparing(AppChoice::name));
        int start=offset(page,all.size());
        var options=new LinkedHashMap<String,Runnable>();
        for(var entry:all.subList(start,Math.min(start+3,all.size()))) options.put((options.size()+1)+". "+entry.name(),entry.open());
        if(start>0) options.put("上一页",() -> entryMenu(screen,page-1));
        if(start+3<all.size()) options.put("下一页",() -> entryMenu(screen,page+1));
        if(!screen.homeLauncher && options.size()<5) options.put("返回",() -> release(screen));
        screen.state="launcher";
        screen.launcherPage=page;
        menu(screen,"应用",options,0);
    }

    private void targets(Screen screen,int page) {
        var all=devices.listDevices().stream().filter(d -> !screen.device.equals(d.get("id")) && Boolean.TRUE.equals(d.get("online"))
                && capabilities.schemaOf(String.valueOf(d.get("id"))).isPresent()).toList();
        int start=offset(page,all.size());
        var options=new LinkedHashMap<String,Runnable>();
        for(var device:all.subList(start,Math.min(start+3,all.size()))) {
            String target=String.valueOf(device.get("id"));
            options.put((options.size()+1)+". "+Objects.toString(device.get("name"),target),() -> {
                requireReady(target); screen.interaction.target=target;
                if(screen.interaction.entryId!=null) store.rememberTarget(screen.interaction.entryId,screen.device,target);
                run(screen,"open",Map.of()); persist(screen.interaction);
            });
        }
        if(start>0) options.put("上一页",() -> targets(screen,page-1));
        if(start+3<all.size()) options.put("下一页",() -> targets(screen,page+1));
        if(options.size()<5) options.put("返回",() -> release(screen));
        menu(screen,all.isEmpty()?"暂无可用目标":"选择目标",options,PAGE_MS);
    }

    private int offset(int page,int size) {
        if(page<0 || (page>0 && page*3>=size)) throw new IllegalArgumentException("页码超出范围");
        return page*3;
    }

    private void menu(Screen screen,String title,LinkedHashMap<String,Runnable> choices,long duration) {
        check(screen);
        if(screen.customRules) {
            require(await(configs.applyPrepared(screen.device,new BusinessConfigService.Prepared(
                    new BusinessConfig(screen.device,0,List.of(BusinessScene.empty(screen.key))),List.of(),screen.key))));
            screen.customRules=false;
            screen.confirmTrigger="";
        }
        var tokens=new HashMap<String,Runnable>(); var items=new ArrayList<Map<String,Object>>();
        choices.forEach((label,task) -> { String token="ix_"+UUID.randomUUID().toString().replace("-",""); tokens.put(token,task); items.add(Map.of("label",fitText(label,48),"token",token)); });
        require(views.deliver(screen.device,Map.of("sectionType","menu_section","fields",Map.of("title",fitText(title,64),"items",items)),screen.sceneId()));
        screen.options.clear(); screen.options.putAll(tokens);
        screen.deadline=duration==0?0:System.currentTimeMillis()+duration;
    }

    public boolean handleReport(String device,String token) {
        if(!token.startsWith("ix_")) return false;
        var screen=screens.get(device);
        if(screen==null) return true;
        // Called from the device lane, but the token's state is validated again in the captured owner context.
        context(screen.owner,() -> guard.as(screen.key,() -> {
            try {
                check(screen);
                if(!views.currentSceneId(device).orElse("").equals(screen.sceneId())) return null;
                Runnable task=screen.options.remove(token);
                if(task==null) return null;
                screen.options.clear(); task.run();
            } catch(RuntimeException e) { fail(screen,e); }
            return null;
        }));
        return true;
    }

    public Map<String,Object> inputContext(String device) {
        var screen=screens.get(device);
        if(screen==null || !screen.owner.equals(GlobalContext.getUserId())) return Map.of();
        return Map.of("interactionId",screen.interaction==null?"":screen.interaction.id,
                "workflowId",screen.interaction==null?"":Objects.toString(screen.interaction.entryId,""),
                "sceneId",screen.sceneId(),"pageActive",views.currentSceneId(device).orElse("").equals(screen.sceneId()),
                "page",screen.page,"mode",screen.state,"trigger",mapper.valueToTree(Map.of("event",screen.confirmTrigger)));
    }

    private void run(Screen screen,String event,Map<String,Object> data) {
        check(screen);
        if(screen.interaction==null) return;
        var values=new LinkedHashMap<String,Object>(data);
        values.put("$input",screen.interaction.input);
        screen.event=Collections.unmodifiableMap(values);
        screen.state="executing"; screen.deadline=0;
        if(screen.interaction.trace.size()>=32) screen.interaction.trace.remove(0);
        screen.interaction.trace.add(Map.of("deviceId",screen.device,"event",event,"at",System.currentTimeMillis()));
        sequence(screen,expand(screen.interaction.definition,screen.interaction.definition.path("handlers").path(event),0),values,0);
        if(screens.get(screen.device)==screen && "executing".equals(screen.state)) {
            if(screen.page.isEmpty()) release(screen); else showView(screen,screen.page,values);
        }
        persist(screen.interaction);
    }

    private JsonNode expand(JsonNode definition,JsonNode source,int depth) {
        if(depth>4) throw new IllegalArgumentException("操作调用过深");
        var result=mapper.createArrayNode();
        for(var step:source) {
            if(step.has("operation")) result.addAll((com.fasterxml.jackson.databind.node.ArrayNode)expand(definition,definition.path("operations").path(step.path("operation").asText()),depth+1));
            else result.add(step);
            if(result.size()>64) throw new IllegalArgumentException("展开后的动作超过64步");
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private void sequence(Screen screen,JsonNode sequence,Map<String,Object> event,int depth) {
        if(depth>4) throw new IllegalArgumentException("操作调用过深");
        for(int stepIndex=0;stepIndex<sequence.size();stepIndex++) {
            var step=sequence.get(stepIndex);
            check(screen);
            if("if".equals(step.path("type").asText())) {
                var condition=step.path("condition");
                boolean branch=protocol.compare(condition.path("operator").asText(),protocol.resolve(condition.path("left"),event),protocol.resolve(condition.path("right"),event));
                var continuation=mapper.createArrayNode();
                continuation.addAll((com.fasterxml.jackson.databind.node.ArrayNode)expand(screen.interaction.definition,step.path(branch?"then":"else"),depth+1));
                for(int n=stepIndex+1;n<sequence.size();n++) continuation.add(sequence.get(n));
                sequence(screen,continuation,event,depth+1); return;
            }
            if(step.has("operation")) { sequence(screen,screen.interaction.definition.path("operations").path(step.path("operation").asText()),event,depth+1); continue; }
            String action=step.path("action").asText();
            switch(action) {
                case "display.view" -> showView(screen,step.path("view").asText(),event);
                case "audio.capture_toggle" -> capture(screen);
                case "interaction.send" -> send(screen, step.has("audio") ? String.valueOf(protocol.resolve(step.get("audio"),event)) : null,
                        step.has("payload") ? (Map<String,Object>)protocol.resolve(step.get("payload"),event) : Map.of());
                case "audio.play" -> {
                    String ref=String.valueOf(protocol.resolve(step.path("audio"),event));
                    if(screen.delivery==null || screen.delivery.audio==null || !screen.delivery.audioRef.equals(ref)) throw new IllegalArgumentException("音频不属于当前接收内容");
                    play(screen,sequence,event,step,depth); return;
                }
                case "view.return" -> { release(screen); return; }
                default -> {
                    if(action.startsWith("display.")) {
                        screen.options.clear(); screen.page=""; screen.confirmTrigger=""; screen.state="view";
                        screen.deadline=System.currentTimeMillis()+PAGE_MS;
                    }
                    var args=(Map<String,Object>)protocol.resolve(step.path("with"),event);
                    protocol.validateDeviceAction(action,args);
                    if(action.equals("display.text")) {
                        display(screen,"text_section",Map.of("title",args.getOrDefault("title",""),"text",args.get("text")));
                    } else if(action.equals("display.section")) {
                        display(screen,(String)args.get("sectionType"),(Map<String,Object>)args.get("fields"));
                    } else {
                        var result=actions.execute(action,screen.device,args,screen.key);
                        if(!result.ok()) throw failure(result.error(),"设备动作失败");
                    }
                }
            }
        }
    }

    private void display(Screen screen,String sectionType,Map<String,Object> fields) {
        require(views.deliver(screen.device,Map.of("sectionId","ix-display","sectionType",sectionType,"fields",fields),screen.key));
    }

    private void capture(Screen screen) {
        if("recording".equals(screen.state)) { stopCapture(screen,false); return; }
        if(streams.hasActiveStream(screen.device) || streams.hasResourcePlayback(screen.device)) throw failure("audio_busy","设备音频忙");
        screen.capture="ix_"+UUID.randomUUID(); captures.expectCapture(screen.device,screen.capture);
        screen.state="recording";
        try {
            var options=new LinkedHashMap<String,Runnable>();
            options.put("停止并发送",() -> stopCapture(screen,false)); options.put("取消",() -> stopCapture(screen,true));
            menu(screen,"正在录音 · "+deviceName(peer(screen.interaction,screen.device)),options,CAPTURE_MS);
            require(await(requests.send(screen.device,"audio.capture.start",Map.of("context",screen.capture))));
            screen.deadline=System.currentTimeMillis()+CAPTURE_MS;
        } catch(RuntimeException e) {
            try {
                require(await(requests.send(screen.device,"audio.capture.stop",null)));
            } catch(RuntimeException stopError) { e.addSuppressed(stopError); }
            captures.cancelCaptureSession(screen.device,screen.capture);
            throw e;
        }
    }

    private void stopCapture(Screen screen,boolean cancel) {
        if(screen.capture==null) return;
        require(await(requests.send(screen.device,"audio.capture.stop",null)));
        screen.state="capture_finishing"; screen.options.clear(); screen.deadline=System.currentTimeMillis()+5000;
        if(cancel) { captures.cancelCaptureSession(screen.device,screen.capture); screen.capture=null; release(screen); }
    }

    private void send(Screen screen,String ref,Map<String,Object> payload) {
        if(screen.interaction.target==null) throw new IllegalArgumentException("尚未选择目标");
        String receiver=peer(screen.interaction,screen.device); requireReady(receiver);
        Path audioFile=null;
        if(ref!=null) {
            if(screen.delivery==null || screen.delivery.audio==null || !screen.delivery.audioRef.equals(ref)) throw new IllegalArgumentException("音频引用不属于当前互动");
            audioFile=audioFiles.copy(screen.delivery.audio);
        }
        var delivery=new Delivery(screen.interaction,screen.device,receiver,payload,audioFile);
        var old=pending.put(receiver,delivery);
        screen.interaction.deliveries.put(receiver,"submitted"); persist(screen.interaction);
        if(old!=null) { old.interaction.deliveries.put(receiver,"superseded_not_displayed"); persist(old.interaction); delete(old.audio); finishIfIdle(old.interaction); }
    }

    private void play(Screen screen,JsonNode sequence,Map<String,Object> event,JsonNode current,int depth) {
        screen.state="playing"; screen.options.clear(); screen.deadline=System.currentTimeMillis()+45_000;
        var options=new LinkedHashMap<String,Runnable>(); options.put("停止",() -> {
            if(screen.producer!=null) require(await(audio.stopDownlink(screen.device,true,screen.producer)));
            release(screen);
        });
        menu(screen,"正在播放 · "+deviceName(peer(screen.interaction,screen.device)),options,45_000);
        int index=0; for(var step:sequence) { if(step==current) break; index++; }
        final int next=index+1;
        var rest=mapper.createArrayNode(); for(int n=next;n<sequence.size();n++) rest.add(sequence.get(n));
        try { players.execute(() -> context(screen.owner,() -> guard.as(screen.key,() -> {
            try {
                await(lanes.submit(screen.device,"interaction.play.start",() -> context(screen.owner,() -> guard.as(screen.key,() -> {
                    check(screen); require(await(audio.startDownlink(screen.device)));
                    screen.producer=audioControl.version(screen.device); return true;
                }))));
                byte[] pcm=audioFiles.read(screen.delivery.audio);
                if(pcm.length==0 || pcm.length>1_323_000) throw new IllegalArgumentException("语音大小无效");
                for(int offset=0;offset<pcm.length;offset+=2048) {
                    check(screen);
                    if(!audio.sendDownlinkAudio(screen.device,Arrays.copyOfRange(pcm,offset,Math.min(offset+2048,pcm.length)),screen.producer)) throw failure("playback_unknown","音频发送中断");
                    Thread.sleep(47);
                }
                require(await(audio.stopDownlink(screen.device,false,screen.producer)));
                boolean ended=false;
                for(int tries=0;tries<40;tries++) {
                    check(screen);
                    var status=await(correlated.execute(screen.device,"audio.playback.status",null,"audio.playback.state",null,3000));
                    if(!status.completed()) throw failure("playback_unknown","播放状态无法确认");
                    if("idle".equals(status.event().path("state").asText())) { ended=true; break; }
                    Thread.sleep(250);
                }
                if(!ended) throw failure("playback_unknown","播放结束无法确认");
                enqueue(screen,() -> {
                    screen.producer=null;
                    screen.state="executing"; screen.deadline=0; screen.options.clear();
                    screen.interaction.deliveries.put(screen.device,"played");
                    var resumed=new LinkedHashMap<>(event); resumed.put("$input",screen.interaction.input);
                    if(screen.interaction.definition.path("handlers").has("audio.completed")) {
                        var completion=mapper.createArrayNode();
                        completion.addAll((com.fasterxml.jackson.databind.node.ArrayNode)expand(screen.interaction.definition,screen.interaction.definition.path("handlers").get("audio.completed"),0));
                        completion.addAll(rest); sequence(screen,completion,resumed,depth);
                    } else sequence(screen,rest,resumed,depth);
                    if(screens.get(screen.device)==screen && "executing".equals(screen.state)) {
                        if(screen.page.isEmpty()) release(screen); else showView(screen,screen.page,resumed);
                    }
                    persist(screen.interaction);
                });
            } catch(Exception e) { enqueue(screen,() -> { if("playing".equals(screen.state)) fail(screen,e); }); }
            return null;
        }))); } catch(RejectedExecutionException e) { throw failure("resource_limit","音频执行队列已满"); }
    }

    public void maintain() {
        for(String device:List.copyOf(restoreRequested)) {
            String key="restore:"+device;
            if(!ticking.add(key)) continue;
            if(!lanes.execute(device,"interaction.restore",() -> {
                try { tenant.runWith(device,() -> {
                    if(screens.containsKey(device)) { restoreRequested.remove(device); return; }
                    if(!hasEntries(device)) { restoreRequested.remove(device); return; }
                    if(streams.hasActiveStream(device) || streams.hasResourcePlayback(device)) return;
                    restore(device); restoreRequested.remove(device);
                }); } catch(RuntimeException e) { log.debug("应用入口等待恢复: {}",e.getMessage()); }
                finally { ticking.remove(key); }
            })) ticking.remove(key);
        }
        for(var screen:List.copyOf(screens.values())) enqueueTick(screen);
        for(var delivery:List.copyOf(pending.values())) {
            if(delivery.interaction.finished || expired(delivery.interaction)) {
                if(pending.remove(delivery.receiver,delivery)) {
                    deliveryState(delivery,"not_delivered"); delete(delivery.audio);
                }
                continue;
            }
            var foreground=screens.get(delivery.receiver);
            if((foreground!=null && protectedOperation(foreground)) || streams.hasActiveStream(delivery.receiver) || streams.hasResourcePlayback(delivery.receiver)) {
                deliveryState(delivery,"waiting_device"); continue;
            }
            String key="pending:"+delivery.receiver;
            if(!ticking.add(key)) continue;
            if(!lanes.execute(delivery.receiver,"interaction.receive",() -> {
                try { context(delivery.interaction.owner,() -> {
                    if(pending.get(delivery.receiver)!=delivery) return null;
                    Screen background=null;
                    PrimaryViewPublisher.SavedView returnView=null; String returnScene=null;
                    var previous=screens.get(delivery.receiver);
                    if(previous!=null) {
                        if(protectedOperation(previous)) return null;
                        if(previous.persistent) {
                            background=previous;
                            screens.remove(previous.device,previous); guard.release(previous.device,previous.key);
                        } else {
                            background=previous.returnTo; returnView=previous.previous; returnScene=previous.previousScene;
                            returnView=latestReturn(returnView,returnScene,guard.takeUpdate(previous.device));
                            guard.as(previous.key,() -> {
                                if("prompt".equals(previous.state)) previous.exitReason="superseded_not_displayed";
                                release(previous,false); return null;
                            });
                        }
                    }
                    Screen screen;
                    try { screen=claim(delivery.receiver,delivery.interaction.owner); }
                    catch(RuntimeException e) {
                        if(background!=null) {
                            Screen root=background;
                            screens.put(root.device,root); guard.claim(root.device,root.key);
                            guard.as(root.key,() -> { showView(root,root.page,root.event); return null; });
                        }
                        throw e;
                    }
                    if(returnView!=null) { screen.previous=returnView; screen.previousScene=returnScene; }
                    screen.returnTo=background;
                    screen.interaction=delivery.interaction; screen.delivery=delivery;
                    if(!pending.remove(delivery.receiver,delivery)) { guard.as(screen.key,() -> { release(screen); return null; }); return null; }
                    guard.as(screen.key,() -> { try { screen.state="prompt";
                        var options=new LinkedHashMap<String,Runnable>(); options.put("立即查看",() -> receive(screen)); options.put("跳过",() -> release(screen));
                        menu(screen,deviceName(delivery.sender)+" 发来"+(delivery.audio==null?"互动":"语音"),options,PROMPT_MS);
                        delivery.interaction.deliveries.put(screen.device,"prompted"); persist(delivery.interaction);
                        } catch(RuntimeException e) { fail(screen,e); }
                        return null;
                    }); return null;
                }); } catch(RuntimeException e) { log.debug("互动暂不能进入: {}",e.getMessage()); }
                finally { ticking.remove(key); }
            })) ticking.remove(key);
        }
        for(var interaction:List.copyOf(live.values())) if(interaction.finished || expired(interaction)) {
            interaction.finished=true; if(interaction.reason.isEmpty()) interaction.reason="互动窗口已结束";
            context(interaction.owner,() -> { persist(interaction); return null; }); cleanup(interaction); live.remove(interaction.id,interaction);
        }
    }

    private void enqueueTick(Screen screen) {
        if(!ticking.add(screen.device)) return;
        if(!lanes.execute(screen.device,"interaction.tick",() -> {
            try { context(screen.owner,() -> guard.as(screen.key,() -> {
                if(screens.get(screen.device)!=screen) return null;
                if (screen.capture == null && !views.currentSceneId(screen.device).orElse("").equals(screen.key)) return null;
                try {
                    check(screen);
                    if(screen.capture!=null) {
                        var captured=captures.takeCompleted(screen.device,screen.capture);
                        if(captured.isPresent()) {
                            var product=captured.get(); screen.capture=null;
                            try {
                                if(!"stopped".equals(product.endReason()) || product.payload().isEmpty()) throw failure("capture_failed","录音异常结束，未发送");
                                Path file=audioFiles.create(product.payload().pcm());
                                if(screen.delivery!=null) delete(screen.delivery.audio);
                                screen.delivery=new Delivery(screen.interaction,screen.device,peer(screen.interaction,screen.device),Map.of(),file);
                                screen.state="view";
                                run(screen,"capture.completed",Map.of("audio",screen.delivery.audioRef));
                            }
                            finally {
                                try { artifacts.delete(product.artifactId()); }
                                catch(RuntimeException e) { log.warn("临时录音产物回收未确认，将由过期清理接续"); }
                            }
                        }
                    }
                    if(screen.deadline>0 && System.currentTimeMillis()>=screen.deadline) {
                        switch(screen.state) {
                            case "recording" -> stopCapture(screen,false);
                            case "capture_finishing" -> throw failure("capture_unknown","录音结束数据未确认，未发送");
                            case "playing" -> throw failure("playback_unknown","播放结束未确认，未自动重播");
                            case "prompt" -> receive(screen);
                            default -> {
                                String timeout=screen.page+".timeout";
                                if(screen.interaction!=null && screen.interaction.definition.path("handlers").has(timeout)) {
                                    screen.deadline=0; run(screen,timeout,screen.event);
                                } else release(screen);
                            }
                        }
                    }
                } catch(RuntimeException e) { fail(screen,e); }
                return null;
            })); } finally { ticking.remove(screen.device); }
        })) ticking.remove(screen.device);
    }

    private void receive(Screen screen) {
        screen.options.clear(); screen.deadline=0;
        var event=new LinkedHashMap<String,Object>(); event.put("payload",screen.delivery.payload);
        if(screen.delivery.audio!=null) event.put("audio",screen.delivery.audioRef);
        screen.interaction.deliveries.put(screen.device,"displayed");
        screen.interaction.responses.put(screen.device,Map.of("from",screen.delivery.sender,"payload",screen.delivery.payload));
        run(screen,"receive",event);
    }

    private void deliveryState(Delivery delivery,String state) {
        if(Objects.equals(delivery.interaction.deliveries.put(delivery.receiver,state),state)) return;
        context(delivery.interaction.owner,() -> { persist(delivery.interaction); return null; });
    }

    private boolean expired(Interaction interaction) {
        return System.currentTimeMillis()>interaction.expires && !(interaction.entryId!=null && !protocol.needsTarget(interaction.definition));
    }

    private void check(Screen screen) {
        if(screen.closing || screens.get(screen.device)!=screen || !connections.isCurrent(screen.device,screen.generation)) throw failure("connection_changed","互动设备连接已变化");
        if(!capabilities.online(screen.device)) throw failure("device_offline","设备已离线");
        if(System.currentTimeMillis()-screen.validatedAt>1000) { requireReady(screen.device); screen.validatedAt=System.currentTimeMillis(); }
        if(!"error".equals(screen.state) && screen.interaction!=null && (screen.interaction.finished || expired(screen.interaction))) throw failure("interaction_ended","互动已结束");
    }

    private boolean protectedOperation(Screen screen) {
        return Set.of("recording","capture_finishing").contains(screen.state);
    }

    private void release(Screen screen) { release(screen,true); }

    private void release(Screen screen,boolean restore) {
        if(screens.get(screen.device)!=screen) return;
        String previousState=screen.state;
        screen.closing=true; screen.options.clear(); screen.deadline=0;
        boolean usable=connections.isCurrent(screen.device,screen.generation) && devices.ownsDevice(screen.device);
        boolean emptyReturn=screen.previous.section()==null && screen.previous.image()==null && screen.previous.canvas()==null && screen.previous.resourceImage()==null;
        Exception cleanupError=null;
        try {
            if(screen.capture!=null) {
                try { if(usable) require(await(requests.send(screen.device,"audio.capture.stop",null))); }
                finally { captures.cancelCaptureSession(screen.device,screen.capture); screen.capture=null; }
            }
            if(usable && screen.producer!=null && audioControl.current(screen.device,screen.producer))
                require(await(audio.stopDownlink(screen.device,true,screen.producer)));
        } catch(RuntimeException e) { cleanupError=e; }
        try {
            if(usable && restore && screen.returnTo==null && !screen.returnToLauncher) {
                var update=guard.takeUpdate(screen.device);
                try {
                    if(update!=null && update.get("section")!=null)
                        require(views.deliver(screen.device,update.get("section"),(String)update.get("scene_id")));
                    else if(update!=null) require(await(requests.send(screen.device,"display.section.set",update)));
                    else if(!emptyReturn) require(await(views.restore(screen.device,screen.previousScene,screen.previous)));
                } catch(RuntimeException e) { cleanupError=e; }
            }
        } finally {
            try {
                if(screen.rulesInstalled) {
                    if(usable) require(await(configs.uninstallInstance(screen.device,screen.key)));
                    else configs.deactivateForUninstall(screen.device,screen.key);
                }
            }
            catch(RuntimeException e) { cleanupError=e; configs.deactivateForUninstall(screen.device,screen.key); }
            finally {
                delete(screen.delivery==null?null:screen.delivery.audio);
                guard.takeUpdate(screen.device); screens.remove(screen.device,screen); guard.release(screen.device,screen.key);
            }
        }
        if(screen.persistent && screen.interaction!=null) {
            screen.interaction.finished=true; if(screen.interaction.reason.isEmpty()) screen.interaction.reason="已退出应用"; persist(screen.interaction);
        }
        if(screen.interaction!=null && !screen.persistent && screen.interaction.deliveries.isEmpty()) {
            screen.interaction.finished=true;
            if(screen.interaction.reason.isEmpty()) screen.interaction.reason="未发送，已退出";
            persist(screen.interaction);
        }
        if(usable && restore) {
            Screen background=screen.returnTo;
            if(background==null && screen.returnToLauncher) {
                // A launcher entry reuses its screen while running. Rebuild its menu and
                // tokens on exit rather than restoring the launcher's own parent page.
                var launcher=claim(screen.device,screen.owner,screen.homeLauncher);
                launcher.previous=screen.previous;
                launcher.previousScene=screen.previousScene;
                launcher.homeLauncher=screen.homeLauncher;
                guard.as(launcher.key,() -> { entryMenu(launcher,screen.launcherPage); return null; });
            } else if(background!=null && background.interaction!=null && !background.interaction.finished
                    && connections.isCurrent(background.device,background.generation)) {
                screens.put(background.device,background); guard.claim(background.device,background.key);
                try { guard.as(background.key,() -> { showView(background,background.page,background.event); return null; }); }
                catch(RuntimeException e) { guard.as(background.key,() -> { fail(background,e); return null; }); }
            } else if(background!=null || cleanupError!=null || emptyReturn || views.currentSceneId(screen.device).orElse("").equals(screen.key)) {
                if(emptyReturn && previousState.equals("launcher")) readyView(screen.device);
                else fallback(screen.device,screen.owner);
            }
        }
        if(cleanupError!=null && screen.interaction!=null) {
            screen.interaction.reason="页面或音频清理未完全确认："+Objects.toString(cleanupError.getMessage(),"unknown");
            persist(screen.interaction);
        }
        if(screen.interaction!=null && screen.delivery!=null) {
            if(cleanupError!=null) screen.interaction.deliveries.put(screen.device,"cleanup_unknown");
            else if(screen.exitReason!=null) screen.interaction.deliveries.put(screen.device,screen.exitReason);
            else if(previousState.equals("prompt")) screen.interaction.deliveries.put(screen.device,"skipped_not_displayed");
            else if(previousState.equals("playing")) screen.interaction.deliveries.put(screen.device,"stopped");
            persist(screen.interaction);
        }
        if(screen.interaction!=null) finishIfIdle(screen.interaction);
    }

    private void finishIfIdle(Interaction interaction) {
        if(interaction.finished || pending.values().stream().anyMatch(d -> d.interaction==interaction)
                || screens.values().stream().anyMatch(s -> s.interaction==interaction || s.returnTo!=null && s.returnTo.interaction==interaction)) return;
        interaction.finished=true;
        if(interaction.reason.isEmpty()) interaction.reason=expired(interaction)?"互动窗口已结束":"互动已结束";
        context(interaction.owner,() -> { persist(interaction); return null; });
    }

    private void fallback(String device,String owner) {
        if(!connections.isOnline(device) || screens.containsKey(device)) return;
        if(hasEntries(device) || legacyEntries.list(device).stream().anyMatch(WorkflowAppStore.App::enabled)) {
            var launcher=claim(device,owner,sceneRegistry.enabled(device));
            launcher.homeLauncher=sceneRegistry.enabled(device);
            launcher.state="launcher";
            guard.as(launcher.key,() -> { entryMenu(launcher,0); return null; });
        } else readyView(device);
    }

    private void cleanup(Interaction interaction) {
        pending.forEach((device,delivery) -> { if(delivery.interaction==interaction && pending.remove(device,delivery)) {
            deliveryState(delivery,"not_delivered"); delete(delivery.audio);
        } });
        screens.values().stream().filter(s -> s.interaction==interaction).forEach(s -> enqueue(s,() -> release(s)));
        screens.values().stream().filter(s -> s.returnTo!=null && s.returnTo.interaction==interaction).forEach(s -> {
            Screen background=s.returnTo;
            enqueue(s,() -> {
                background.closing=true; delete(background.delivery==null?null:background.delivery.audio);
                require(await(configs.uninstallInstance(s.device,background.key)));
            });
        });
    }

    private void enqueue(Screen screen,Runnable action) {
        lanes.execute(screen.device,"interaction.continue",() -> context(screen.owner,() -> guard.as(screen.key,() -> {
            if(screens.get(screen.device)==screen) { try { action.run(); } catch(RuntimeException e) { fail(screen,e); } }
            return null;
        })));
    }

    private void fail(Screen screen,Exception error) {
        log.warn("互动执行失败: device={}, error={}",screen.device,error.getMessage());
        if(screen.interaction!=null) {
            screen.interaction.reason=Objects.toString(error.getMessage(),"执行失败");
            screen.interaction.deliveries.put(screen.device,"failed_or_unknown");
            try { persist(screen.interaction); } catch(RuntimeException e) { log.warn("互动失败结果暂未保存"); }
        }
        if(!screen.closing && !"error".equals(screen.state) && connections.isCurrent(screen.device,screen.generation) && devices.ownsDevice(screen.device)) {
            try {
                if(screen.capture!=null) {
                    try { require(await(requests.send(screen.device,"audio.capture.stop",null))); }
                    finally { captures.cancelCaptureSession(screen.device,screen.capture); screen.capture=null; }
                }
                if(screen.producer!=null) { require(await(audio.stopDownlink(screen.device,true,screen.producer))); screen.producer=null; }
                screen.state="error";
                var options=new LinkedHashMap<String,Runnable>(); options.put("返回",() -> release(screen));
                menu(screen,Objects.toString(error.getMessage(),"操作未完成"),options,3000);
                return;
            } catch(RuntimeException ignored) { }
        }
        try { release(screen); } catch(RuntimeException e) { log.warn("互动页面清理未确认: device={}",screen.device); }
    }

    private Map<String,Object> result(Interaction i) {
        return Map.of("interactionId",i.id,"state",i.finished?"ended":"active","finished",i.finished,"deviceId",i.local,
                "targetDeviceId",Objects.toString(i.target,""),"expiresAt",i.entryId!=null && !protocol.needsTarget(i.definition)?0:i.expires,"deliveries",Map.copyOf(i.deliveries),"reason",i.reason,
                "responses",Map.copyOf(i.responses),"events",List.copyOf(i.trace));
    }
    private void persist(Interaction i) { store.update(i.id,result(i)); }
    private String peer(Interaction i,String device) { return device.equals(i.local)?i.target:i.local; }
    private void readyView(String device) {
        require(views.deliver(device,Map.of("sectionType","text_section","fields",Map.of("title","就绪","text","等待新的互动")),null));
    }
    private static String fitText(String value,int bytes) {
        if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=bytes) return value;
        while(!value.isEmpty() && value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>bytes-3)
            value=value.substring(0,value.offsetByCodePoints(value.length(),-1));
        return value+"…";
    }
    private String deviceName(String device) { return devices.ownedDevice(device).map(d -> Objects.toString(d.getName(),device)).orElse(Objects.toString(device,"选择目标")); }
    private void requireDevice(String device) { if(!users.require(GlobalContext.getUserId()).enabled() || !devices.ownsDevice(device)) throw failure("device_not_found","设备不存在或不属于当前用户"); }
    private void requireReady(String device) { requireDevice(device); if(!capabilities.online(device) || capabilities.schemaOf(device).isEmpty()) throw failure("device_offline","设备离线或未就绪"); }
    private static void require(PlatformRequestService.Outcome result) { if(!result.ok()) throw failure(result.error(),"终端操作失败："+result.error()); }
    private static OperationFailure failure(String code,String reason) { return new OperationFailure(code,409,reason,null); }
    private void delete(Path file) { audioFiles.delete(file); }
    private <T> T await(CompletableFuture<T> result) {
        try { return result.get(15,TimeUnit.SECONDS); }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); throw failure("unknown","操作被中断，请查询原互动"); }
        catch(ExecutionException e) { if(e.getCause() instanceof RuntimeException r) throw r; throw new IllegalStateException(e.getCause()); }
        catch(TimeoutException e) { throw failure("unknown","操作超时，请查询原互动"); }
    }
    private <T> T context(String owner,Supplier<T> task) {
        Object previous=GlobalContext.get(GlobalContext.KEY_USER_ID); var security=SecurityContextHolder.getContext();
        var auth=new UsernamePasswordAuthenticationToken(owner,null,List.of()); auth.setDetails("app:interaction");
        var context=SecurityContextHolder.createEmptyContext(); context.setAuthentication(auth);
        GlobalContext.set(GlobalContext.KEY_USER_ID,owner); SecurityContextHolder.setContext(context);
        try { return task.get(); } finally { GlobalContext.set(GlobalContext.KEY_USER_ID,previous); SecurityContextHolder.setContext(security); }
    }

    public void ready(com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent event) {
        try {
            // Managed devices restore their home synchronously through TerminalSceneService.
            // A second delayed restore would race navigation and replace the selected page.
            if(sceneRegistry.enabled(event.deviceId())) return;
            String owner=tenant.ownerOf(event.deviceId());
            if(owner!=null && !owner.isBlank()) restoreRequested.add(event.deviceId());
        } catch(RuntimeException e) { log.warn("设备已就绪，应用入口暂未恢复: device={}",event.deviceId()); }
    }

    @EventListener public void disconnected(com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent event) { invalidate(event.deviceId()); }
    @org.springframework.transaction.event.TransactionalEventListener(fallbackExecution=true)
    public void forgotten(com.zwbd.agentnexus.sdui.device.contract.DeviceForgottenEvent event) {
        invalidate(event.deviceId()); store.forget(event.deviceId());
    }
    @EventListener public void takeover(com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent event) { invalidate(event.deviceId()); }
    private void invalidate(String device) {
        restoreRequested.remove(device);
        live.values().stream().filter(i -> device.equals(i.local) || device.equals(i.target)).forEach(i -> { i.finished=true; i.reason="设备连接失效，未重放"; });
        var screen=screens.get(device); if(screen!=null) enqueue(screen,() -> release(screen));
        if(screen!=null) {
            configs.deactivateForUninstall(device,screen.key);
            if(screen.returnTo!=null) configs.deactivateForUninstall(device,screen.returnTo.key);
        }
    }
    @PreDestroy public void shutdown() { players.shutdownNow(); pending.values().forEach(d -> delete(d.audio)); screens.values().forEach(s -> { if(s.delivery!=null) delete(s.delivery.audio); }); }
}
