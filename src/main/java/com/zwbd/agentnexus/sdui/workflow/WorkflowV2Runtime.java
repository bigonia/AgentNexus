package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.security.AgentTokenService;
import com.zwbd.agentnexus.security.PlatformUserService;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import com.zwbd.agentnexus.sdui.v2.business.*;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class WorkflowV2Runtime {
    private WorkflowInteractionRuntime interactions;
    @org.springframework.beans.factory.annotation.Autowired
    public void setInteractions(@org.springframework.context.annotation.Lazy WorkflowInteractionRuntime interactions) { this.interactions=interactions; }
    private final WorkflowV2Store store;
    private final WorkflowProcessingStore processing;
    private final WorkflowProcessingService processingService;
    private final WorkflowAppStore apps;
    private final com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry connections;
    private final Map<String,Long> readyGenerations = new ConcurrentHashMap<>();
    private final Map<String,String> recoveryErrors = new ConcurrentHashMap<>();
    private final Set<String> recovering = ConcurrentHashMap.newKeySet();
    private final WorkflowV2Protocol protocol;
    private final WorkflowV2Actions actions;
    private final ObjectMapper mapper;
    private final AgentDeviceService devices;
    private final CapabilityQueryService capabilities;
    private final AgentTokenService tokens;
    private final PlatformUserService users;
    private final BusinessConfigService configs;
    private final DeviceTaskExecutor lanes;
    private final TerminalSceneService scenes;
    private final com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry;
    private final SectionViewResolver views;
    private final Map<String, Run> active = new ConcurrentHashMap<>();
    private final Map<String, Activation> enabled = new ConcurrentHashMap<>();
    private final ExecutorService workers = new ThreadPoolExecutor(4,4,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(64), r -> {
        var thread=new Thread(r,"workflow-v2"); thread.setDaemon(true); return thread;
    },new ThreadPoolExecutor.AbortPolicy());

    private record Caller(String owner,String client,Authentication authentication) { }
    private record Activation(WorkflowV2Store.Definition definition,Caller caller,String device,long generation,String token,String scene,Map<String,String> selections,Map<String,JsonNode> buttons,Map<String,Object> menuFields,Map<String,Long> selectionTimes) { }
    private static final class Run {
        final String id;
        final String requestId;
        final WorkflowV2Store.Definition definition;
        final Caller caller;
        final Map<String,Object> entrypoint;
        final List<Map<String,Object>> steps=new CopyOnWriteArrayList<>();
        volatile long deadline;
        volatile String state="queued";
        volatile String reason="";
        volatile boolean cancel;
        volatile String taskId="";
        Run(String id, String requestId, WorkflowV2Store.Definition d, Caller caller,Map<String,Object> entrypoint) {
            this.id=id; this.requestId=requestId; this.definition=d; this.caller=caller;this.entrypoint=Map.copyOf(entrypoint);
        }
    }

    private Caller caller() {return new Caller(GlobalContext.getUserId(),TerminalSceneService.clientId(),SecurityContextHolder.getContext().getAuthentication());}
    private void authorize(Caller c) {
        if(!users.require(c.owner()).enabled()) throw new IllegalArgumentException("用户已停用");
        if(c.client().startsWith("agent:") && !tokens.isActive(c.client().substring(6),c.owner())) throw new IllegalArgumentException("用户 Token 已失效");
    }
    private void checkDevices(JsonNode definition,boolean online) {
        definition.path("devices").elements().forEachRemaining(d -> {
            if(!devices.ownsDevice(d.asText())) throw new IllegalArgumentException("设备已释放或转交");
            if(online && (!capabilities.online(d.asText()) || capabilities.schemaOf(d.asText()).isEmpty())) throw new IllegalArgumentException("设备离线或能力未就绪："+d.asText());
        });
    }
    public boolean installed(String id) {return apps.find(id)!=null;}
    public boolean busy(String id) {return active.containsKey(id) || processing.waiting(id);}
    public boolean enabled(String id) {var app=apps.find(id);return app!=null && app.enabled();}
    private boolean pageActive(Activation activation) {
        return activation != null && capabilities.online(activation.device())
                && connections.isCurrent(activation.device(), activation.generation())
                && views.currentSceneId(activation.device()).orElse("").equals(activation.scene());
    }

    public Object status(String id) {
        var d=store.require(id);var activation=enabled.get(id);var app=apps.find(id);
        boolean pageActive = pageActive(activation);
        var result = new LinkedHashMap<String, Object>();
        result.put("workflowId", id); result.put("revision", d.revision());
        result.put("enabled", app != null && app.enabled());
        result.put("installed", app != null);
        result.put("deployment", app == null ? Map.of() : app);
        result.put("installationState", app != null && app.enabled() && app.definition().path("trigger").path("type").asText().equals("external") ? "ready" : activation != null ? "ready" : app == null ? "not_installed" : !app.enabled() ? "disabled" : !capabilities.online(app.device()) ? "offline" : recovering.contains(app.device()) ? "recovering" : recoveryErrors.containsKey(id) ? "blocked" : "standby");
        result.put("recoveryError", recoveryErrors.getOrDefault(id,"")); result.put("activeRevision", activation == null ? 0 : activation.definition().revision());
        result.put("busy", busy(id)); result.put("triggerPageActive", pageActive);
        result.put("pageObservation", Map.of("source", "platform_snapshot", "terminalRenderConfirmed", false,
                "sceneId", activation == null ? "" : views.currentSceneId(activation.device()).orElse(""),
                "expectedSceneId", activation == null ? "" : activation.scene()));
        result.put("recentEvents", store.latestEvent(id));
        result.put("nextAction", activation != null && !pageActive ? "触发页面已切走，使用 workflow_open 恢复入口"
                : activation != null ? "在触发页选择菜单项或按绑定按键，使用 workflow_list_events 查看受理结果，再按 runId 查询运行"
                : d.definition().path("trigger").path("type").asText().equals("external") ? app != null && app.enabled() ? "使用 workflow_external_grant 签发导出操作凭据，或 workflow_invoke 调用冻结修订；workflow_run 直接运行保存的定义"
                        : "使用 workflow_enable 启用后台应用后签发 HTTP 凭据；仅直接运行可用 workflow_run"
                : app!=null && app.enabled() ? "使用 workflow_open 打开已安装应用，workflow_apps_show 显示应用列表"
                : "使用 workflow_enable 安装并启用当前修订的触发页面");
        return result;
    }

    public synchronized Object run(String id,int revision,String requestId,JsonNode input) {
        var definition=store.require(id);
        authorize(caller());
        var previous=store.findRequest(id,requestId);
        if(previous!=null) {
            var request=mapper.valueToTree(Map.of("revision",revision,"input",input,"event",Map.of()));
            if(!previous.get("request").equals(request)) throw failure("request_conflict",409,"requestId 已用于不同修订或输入");
            return previous.get("result");
        }
        if(definition.revision()!=revision) throw failure("revision_conflict",409,"修订已变化");
        if(!definition.definition().path("trigger").path("type").asText().equals("external")) throw new IllegalArgumentException("设备事件业务请启用后在真实页面触发");
        protocol.input(input,definition.definition().has("inputSchema")?definition.definition().get("inputSchema"):
                mapper.valueToTree(WorkflowV2Actions.object(Map.of())));
        return submit(definition,requestId,input,Map.of(),caller());
    }
    Object externalInvoke(String owner,String id,int revision,String operation,String requestId,JsonNode input) {
        return contextValue(applicationCaller(owner,id),() -> invoke(id,revision,operation,requestId,input));
    }
    JsonNode externalRun(String owner,String runId) {
        return contextValue(applicationCaller(owner,"query"),() -> {authorize(caller());return store.run(runId);});
    }

    public synchronized Object invoke(String id,int revision,String operation,String requestId,JsonNode input) {
        authorize(caller());
        var app=apps.find(id);
        if(app==null || !app.enabled()) throw failure("app_disabled",409,"应用未安装或已停用");
        if(app.workflowRevision()!=revision) throw failure("revision_conflict",409,"部署修订已变化");
        if(!exported(app.definition(),operation)) throw failure("operation_not_exported",403,"应用未开放此操作");
        protocol.input(input,app.definition().path("operations").path(operation).path("inputSchema"));
        var definition=new WorkflowV2Store.Definition(id,revision,app.definition());
        String key="appcall:"+requestId;
        var event=Map.<String,Object>of("source","external","operation",operation);
        // Resolve a retry before checking online state. Never turn a lost reply into a new physical action.
        var previous=store.findRequest(id,key);
        if(previous!=null) {
            var request=mapper.valueToTree(Map.of("revision",revision,"input",input,"event",event));
            if(!previous.get("request").equals(request)) throw failure("request_conflict",409,"requestId 已用于不同操作或输入");
            return previous.get("result");
        }
        for(var device:app.definition().path("devices")) if(!capabilities.online(device.asText())) throw failure("device_offline",409,"设备离线，未保存待执行动作");
        checkDevices(app.definition(),true);
        return submit(definition,key,input,event,applicationCaller(app.owner(),app.id()));
    }

    public static boolean exported(JsonNode definition,String operation) {
        for(var name:definition.path("exports")) if(name.asText().equals(operation)) return true;
        return false;
    }

    public Map<String,Object> currentInputContext(String device) {
        var activation=enabled.values().stream().filter(a -> a.device().equals(device)).findFirst().orElse(null);
        return Map.of("workflowId",activation==null?"":activation.definition().id(),
                "revision",activation==null?0:activation.definition().revision(),
                "sceneId",views.currentSceneId(device).orElse(""),
                "pageActive",pageActive(activation),
                "trigger",activation==null?Map.of():activation.definition().definition().path("trigger"),
                "buttonBindings",activation==null?List.of():activation.definition().definition().path("buttonBindings"));
    }

    public Object operationCatalog(String id) {
        var app=apps.find(id);
        if(app==null) throw failure("not_found",404,"应用未安装");
        var operations=new LinkedHashMap<String,Object>();
        app.definition().path("operations").fields().forEachRemaining(e -> operations.put(e.getKey(),Map.of(
                "description",e.getValue().path("description").asText(),"inputSchema",e.getValue().path("inputSchema"),
                "external",exported(app.definition(),e.getKey()))));
        return Map.of("workflowId",id,"revision",app.workflowRevision(),"enabled",app.enabled(),"operations",operations,
                "buttonBindings",app.definition().path("buttonBindings"),"trigger",app.definition().path("trigger"));
    }

    private synchronized Object submit(WorkflowV2Store.Definition d,String requestId,JsonNode input,Map<String,Object> event,Caller caller) {
        authorize(caller);
        JsonNode request=mapper.valueToTree(Map.of("revision",d.revision(),"input",input,"event",event));
        var previous=store.findRequest(d.id(),requestId);
        if(previous!=null) {
            if(!previous.get("request").equals(request)) throw failure("request_conflict",409,"requestId 已用于不同修订或输入");
            return previous.get("result");
        }
        var review=protocol.review(d.definition());
        if(!Boolean.TRUE.equals(review.get("ok"))) throw new OperationFailure("invalid_definition",422,"自动化校验未通过",review);
        String runId=store.createRun(d.id(),d.revision(),requestId,request);
        var run=new Run(runId,requestId,d,caller,event);
        var queue = queuedRuns.computeIfAbsent(d.id(), ignored -> new java.util.ArrayDeque<>());
        if (queue.size() >= 64) {
            run.state="failed"; run.reason="运行队列已满"; persist(run);
        } else {
            queue.addLast(new QueuedRun(run,input.deepCopy(),event));
            startNext(d.id());
        }
        return store.run(runId);
    }

    private void execute(Run run,JsonNode input,Map<String,Object> event) {
        var values=new LinkedHashMap<String,Object>();
        values.put("input",mapper.convertValue(input,Object.class));values.put("event",event);values.put("steps",new LinkedHashMap<String,Object>());
        try {
            if (run.cancel) throw new Cancelled();
            run.deadline = System.currentTimeMillis()+180_000;
            run.state="running";persist(run);
            checkDevices(run.definition.definition(),true);
            String operation=String.valueOf(event.getOrDefault("operation",""));
            if(operation.isEmpty()) executeSteps(run,run.definition.definition().path("actions"),values);
            else executeOperation(run,operation,mapper.convertValue(input,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));
            checkpoint(run);run.state="succeeded";
        } catch(Suspension e) {try {park(run,e);} catch(RuntimeException failure) {run.state=failure instanceof Cancelled?"cancelled":failure instanceof Unknown?"unknown":"failed";run.reason=Objects.toString(failure.getMessage(),"保存等待点失败");}}
        catch(Cancelled e) {run.state="cancelled";run.reason="已取消后续步骤；已下发动作未自动撤回";}
        catch(RuntimeException e) {
            run.state=e instanceof Unknown || com.zwbd.agentnexus.sdui.agent.AgentOutcome.unknown(e instanceof TerminalSceneService.SceneFailure f ? f.code : null, e.getMessage()) ? "unknown":"failed";
            run.reason=e.getMessage()==null?"执行失败":e.getMessage();
            log.warn("Workflow V2 run failed: run={}, state={}",run.id,run.state,e);
        } finally {values.clear();try {persist(run);} finally {release(run);}}
    }
    private record QueuedRun(Run run, JsonNode input, Map<String,Object> event) { }
    private final Map<String, java.util.ArrayDeque<QueuedRun>> queuedRuns = new java.util.HashMap<>();

    private synchronized void startNext(String workflow) {
        if (busy(workflow)) return;
        var queue = queuedRuns.get(workflow);
        if (queue == null || queue.isEmpty()) { queuedRuns.remove(workflow); return; }
        QueuedRun next = queue.removeFirst();
        if (queue.isEmpty()) queuedRuns.remove(workflow);
        active.put(workflow,next.run());
        try { workers.execute(() -> context(next.run().caller, () -> execute(next.run(),next.input(),next.event()))); }
        catch (RejectedExecutionException error) {
            next.run().state="failed";next.run().reason="运行队列已满";persist(next.run());release(next.run());
        }
    }

    public synchronized void drainRunQueues() {
        for (String id : java.util.List.copyOf(queuedRuns.keySet())) {
            var queue = queuedRuns.get(id);
            if (queue != null && !queue.isEmpty()) context(queue.peekFirst().run().caller, () -> startNext(id));
        }
    }

    private synchronized void release(Run run) {
        active.remove(run.definition.id(),run);
        notifyAll();
        startNext(run.definition.id());
    }

    public synchronized <T> T edit(String id, java.util.function.Supplier<T> change) {
        while (busy(id) || queuedRuns.containsKey(id)) {
            try { wait(1000); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); throw failure("interrupted",409,"编辑等待已中断"); }
        }
        return change.get();
    }
    private void checkpoint(Run run) {
        if(run.cancel) throw new Cancelled();
        if(System.currentTimeMillis()>run.deadline) throw new Unknown("运行超过180秒；请核对已执行动作");
        authorize(run.caller);checkDevices(run.definition.definition(),false);
    }
    private void executeOperation(Run run,String name,Map<String,Object> input) {
        var operation=run.definition.definition().path("operations").path(name);
        protocol.input(mapper.valueToTree(input),operation.path("inputSchema"));
        var values=new LinkedHashMap<String,Object>();
        values.put("input",input);values.put("steps",new LinkedHashMap<String,Object>());values.put("_operation",name);
        // Operations have isolated inputs and step outputs; they cannot observe caller event internals.
        executeSteps(run,operation.path("actions"),values);
    }

    @SuppressWarnings("unchecked")
    private void executeSteps(Run run,JsonNode list,Map<String,Object> values) {
        for(int index=0;index<list.size();index++) {
            var step=list.get(index);
            checkpoint(run);
            int traceIndex=run.steps.size();
            var trace=new LinkedHashMap<String,Object>();trace.put("stepId",step.path("id").asText());trace.put("state","running");if(values.containsKey("_operation")) trace.put("operation",values.get("_operation"));run.steps.add(trace);persist(run);
            try {
                if(step.path("type").asText().equals("process")) {
                    var processor=processing.processor(step.path("processor").asText(),step.path("processorRevision").asInt());
                    if(!processor.enabled() || processor.revision()!=step.path("processorRevision").asInt()) throw failure("processor_revision_conflict",409,"处理器停用或修订已变化");
                    var input=mapper.valueToTree(resolve(step.path("with"),values));
                    processingService.boundedJson(input);protocol.input(input,processor.inputSchema());
                    trace.put("processor",processor.id());trace.put("processorRevision",processor.revision());
                    throw new Suspension(processor,input,step.path("timeoutSeconds").asInt(),run.steps.size()-1,step.path("id").asText());
                } else if(step.path("type").asText().equals("if")) {
                    var condition=step.path("condition");Object left=resolve(condition.get("left"),values),right=resolve(condition.get("right"),values);
                    boolean selected=compare(condition.path("operator").asText(),left,right);
                    trace.put("branch",selected?"then":"else");
                    executeSteps(run,step.path(selected?"then":"else"),values);
                } else if(step.path("type").asText().equals("invoke")) {
                    String operation=step.path("operation").asText();trace.put("operation",operation);
                    executeOperation(run,operation,(Map<String,Object>)resolve(step.path("with"),values));
                } else {
                    String action=step.path("action").asText();var spec=actions.specs().get(action);
                    var args=(Map<String,Object>)resolve(step.path("with"),values);
                    // Media references carry a private in-memory audio value, all other inputs are checked again after resolution.
                    if(!action.equals("audio.transcribe")) protocol.input(mapper.valueToTree(args),mapper.valueToTree(spec.parameters()));
                    String device=spec.device()?protocol.role(run.definition.definition(),step.path("device")):null;
                    if(action.equals("display.section")) protocol.validateSection(device, mapper.valueToTree(args.get("sectionType")),mapper.valueToTree(args.get("fields")));
                    var activation=enabled.get(run.definition.id());
                    String scene=activation!=null && activation.device().equals(device)?activation.scene():null;
                    if (action.equals("display.return_list")) {
                        if (activation==null || activation.selections().isEmpty() || !activation.device().equals(device))
                            throw new IllegalArgumentException("返回列表要求当前菜单工作流仍处于启用状态");
                        args=Map.of("sectionType","menu_section","fields",activation.menuFields(),
                                "pageId",activation.definition().definition().path("trigger").path("view").asText());
                    }
                    trace.put("action",action);trace.put("expectedConfirmation",spec.confirmation());if(device!=null) trace.put("deviceId",device);
                    var result=actions.execute(action,device,args,scene,() -> checkpoint(run));
                    trace.put("detail",result.detail()==null?Map.of():result.detail());
                    if(!result.ok()) {
                        trace.put("error", result.error() == null ? "action_failed" : result.error());
                        if(com.zwbd.agentnexus.sdui.agent.AgentOutcome.unknown(result.error(), result.detail()))
                            throw new Unknown("设备结果未确认，请核对 detail，勿更换 requestId 重放：" + result.error());
                        throw new IllegalArgumentException("动作失败：" + result.error() + "；详情见步骤 detail");
                    }
                    trace.put("confirmation", spec.confirmation());
                    ((Map<String,Object>)values.get("steps")).put(step.path("id").asText(),result.outputs());
                    var visible=new LinkedHashMap<String,Object>();result.outputs().forEach((key,value) -> visible.put(key,key.equals("audio")?Map.of("type","audio","scope","run_only"):value));
                    trace.put("outputs",visible);
                }
                trace.put("state","succeeded");persist(run);
            } catch(Suspension e) {
                trace.put("state","waiting_processor");
                var remaining=mapper.createArrayNode();for(int next=index+1;next<list.size();next++) remaining.add(list.get(next));
                e.frames.add(new Frame(remaining,values,step.path("type").asText().equals("process")?-1:traceIndex));
                throw e;
            } catch(RuntimeException e) {trace.put("state",e instanceof Cancelled?"cancelled":e instanceof Unknown || com.zwbd.agentnexus.sdui.agent.AgentOutcome.unknown(null,e.getMessage())?"unknown":"failed");trace.put("reason",e.getMessage()==null?"执行失败":e.getMessage());throw e;}
        }
    }
    public synchronized Object cancel(String id) {
        store.run(id);processing.cancel("",id,"用户取消业务");
        queuedRuns.values().forEach(queue -> queue.stream().filter(item -> item.run().id.equals(id)
                && item.run().caller.owner().equals(GlobalContext.getUserId())).forEach(item -> item.run().cancel=true));
        active.values().stream().filter(r -> r.id.equals(id) && r.caller.owner().equals(GlobalContext.getUserId())).forEach(r -> r.cancel=true);
        return Map.of("run",store.run(id),"cancellation","requested_if_running","reason","只阻止后续步骤，已下发动作未自动撤回");
    }
    private synchronized void persist(Run r) {
        if(r.cancel && r.state.equals("waiting_processor")) {
            processing.cancel("",r.id,"用户取消业务");r.state="cancelled";r.reason="用户取消业务";
        }
        store.updateRun(r.id,runResult(r));
    }
    private JsonNode runResult(Run r) {
        boolean finished=!Set.of("queued","running","waiting_processor","result_ready").contains(r.state);
        var result=mapper.valueToTree(Map.of("runId",r.id,"requestId",r.requestId,"workflowId",r.definition.id(),"revision",r.definition.revision(),"state",r.state,
                "finished",finished,"cancelRequested",r.cancel,"reason",r.reason,"steps",r.steps,"entrypoint",r.entrypoint));
        ((com.fasterxml.jackson.databind.node.ObjectNode)result).put("taskId",r.taskId);return result;
    }

    private record Frame(JsonNode remaining,Map<String,Object> values,int completionTrace) { }
    private static final class Suspension extends RuntimeException {
        final WorkflowProcessingStore.Processor processor;
        final JsonNode input;
        final int timeout,trace;
        final String step;
        final List<Frame> frames=new ArrayList<>();
        Suspension(WorkflowProcessingStore.Processor processor,JsonNode input,int timeout,int trace,String step) {
            this.processor=processor;this.input=input;this.timeout=timeout;this.trace=trace;this.step=step;
        }
    }
    /** Only JSON values cross a durable wait. Audio is deliberately run-local and must be transcribed first. */
    private Object durableValue(Object value) {
        if(value==null || value instanceof String || value instanceof Number || value instanceof Boolean) return value;
        if(value instanceof Map<?,?> map) {
            var result=new LinkedHashMap<String,Object>();
            map.forEach((key,item) -> {if(!(String.valueOf(key).equals("audio") && (item instanceof byte[] || item instanceof com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.AudioPayload || item instanceof com.zwbd.agentnexus.sdui.orchestration.runtime.RecordingProduct))) result.put(String.valueOf(key),durableValue(item));});return result;
        }
        if(value instanceof List<?> list) return list.stream().map(this::durableValue).toList();
        throw new IllegalArgumentException("等待外部处理时只能保存JSON内容，音频须先转写");
    }
    private synchronized void park(Run run,Suspension wait) {
        checkpoint(run);
        var ids=new IdentityHashMap<Map<String,Object>,Integer>();var scopes=new ArrayList<Object>();var frames=new ArrayList<Object>();
        for(var frame:wait.frames) {
            Integer scope=ids.get(frame.values());
            if(scope==null) {scope=scopes.size();ids.put(frame.values(),scope);scopes.add(durableValue(frame.values()));}
            frames.add(Map.of("remaining",frame.remaining(),"scope",scope,"completionTrace",frame.completionTrace()));
        }
        var contexts=new LinkedHashMap<String,Object>();
        for(var device:run.definition.definition().path("devices")) contexts.put(device.asText(),views.currentSceneId(device.asText()).orElse(""));
        var snapshot=mapper.valueToTree(Map.of("definition",run.definition.definition(),"revision",run.definition.revision(),"requestId",run.requestId,
                "entrypoint",run.entrypoint,"client",run.caller.client(),"scopes",scopes,"frames",frames,"traceIndex",wait.trace,"stepId",wait.step,"contexts",contexts));
        if(snapshot.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>512*1024) throw new IllegalArgumentException("流程等待上下文超过512KiB");
        ((com.fasterxml.jackson.databind.node.ObjectNode)snapshot).set("steps",mapper.valueToTree(run.steps));
        run.state="waiting_processor";run.reason="等待处理器："+wait.processor.id();
        run.taskId=processing.suspend(run.id,run.definition.id(),wait.trace,wait.processor,wait.input,snapshot,runResult(run),wait.timeout);
    }
    private Caller restoredCaller(String owner,String client) {
        var auth=new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(owner,null,List.of());auth.setDetails(client);
        return new Caller(owner,client,auth);
    }
    public Object resume(String run) {
        store.run(run);processing.allowResume(run);return Map.of("runId",run,"resumeRequested",true,"reason","设备与前台就绪后继续，不重放此前步骤");
    }
    public void resumeProcessing() {
        processing.maintain();
        for(var saved:processing.ready()) {
            var client=restoredCaller(saved.owner(),saved.snapshot().path("client").asText());
            try {context(client,() -> tryResume(saved,client));}
            catch(RuntimeException e) {processing.blocked(saved.run(),Objects.toString(e.getMessage(),"恢复受阻"));}
        }
    }
    @SuppressWarnings("unchecked")
    private synchronized void tryResume(WorkflowProcessingStore.Checkpoint saved,Caller client) {
        if(active.containsKey(saved.workflow())) return;
        var task=processing.task(saved.task(),saved.owner());
        var definition=new WorkflowV2Store.Definition(saved.workflow(),saved.snapshot().path("revision").asInt(),saved.snapshot().path("definition"));
        boolean failed=!task.state().equals("completed");
        try {authorize(client);checkDevices(definition.definition(),false);}
        catch(RuntimeException e) {processing.cancel(saved.workflow(),saved.run(),"运行授权或设备归属失效");return;}
        if(!failed) {
            if(client.client().startsWith("app:")) {
                var app=apps.find(saved.workflow());
                if(app==null || !app.enabled() || app.workflowRevision()!=definition.revision()) {processing.cancel(saved.workflow(),saved.run(),"应用部署已改变");return;}

            }
            for(var device:definition.definition().path("devices")) {
                String id=device.asText();
                if(!capabilities.online(id) || readyGenerations.getOrDefault(id,0L)!=connections.currentGeneration(id)) {processing.blocked(saved.run(),"结果已保存，等待设备就绪");return;}
                if(!"idle".equals(scenes.status(id).resource())) {processing.blocked(saved.run(),"结果已保存，等待设备正常释放资源");return;}
            }
        }
        if(!processing.beginResume(saved.run())) return;
        var run=new Run(saved.run(),saved.snapshot().path("requestId").asText(),definition,client,
                mapper.convertValue(saved.snapshot().path("entrypoint"),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));
        run.taskId=task.id();run.steps.addAll(mapper.convertValue(saved.snapshot().path("steps"),new com.fasterxml.jackson.core.type.TypeReference<List<Map<String,Object>>>(){}));
        run.deadline = System.currentTimeMillis()+180_000;
        active.put(definition.id(),run);
        try {workers.execute(() -> context(client,() -> continueProcessing(run,saved.snapshot(),task)));}
        catch(RejectedExecutionException e) {run.state="failed";run.reason="续接执行队列已满，未执行动作";persist(run);processing.finish(run.id);release(run);}
    }
    @SuppressWarnings("unchecked")
    private void continueProcessing(Run run,JsonNode snapshot,WorkflowProcessingStore.Task task) {
        try {
            if(!task.state().equals("completed")) {
                run.state=task.state().equals("unknown")?"unknown":"failed";run.reason=task.reason();
                for(var trace:run.steps) if("waiting_processor".equals(trace.get("state"))) {trace.put("state",run.state);trace.put("reason",run.reason);}
                return;
            }
            var scopes=mapper.convertValue(snapshot.path("scopes"),new com.fasterxml.jackson.core.type.TypeReference<List<Map<String,Object>>>(){});
            var first=snapshot.path("frames").get(0);
            ((Map<String,Object>)scopes.get(first.path("scope").asInt()).get("steps")).put(snapshot.path("stepId").asText(),mapper.convertValue(task.output(),Map.class));
            var trace=run.steps.get(snapshot.path("traceIndex").asInt());trace.put("state","succeeded");trace.put("taskId",task.id());trace.put("outputs",task.output());
            run.state="running";run.reason="";persist(run);
            for(int i=0;i<snapshot.path("frames").size();i++) {
                var frame=snapshot.path("frames").get(i);int parent=frame.path("completionTrace").asInt();
                if(parent>=0) run.steps.get(parent).put("state","succeeded");
                try {executeSteps(run,frame.path("remaining"),scopes.get(frame.path("scope").asInt()));}
                catch(Suspension wait) {
                    for(int j=i+1;j<snapshot.path("frames").size();j++) {var outer=snapshot.path("frames").get(j);wait.frames.add(new Frame(outer.path("remaining"),scopes.get(outer.path("scope").asInt()),outer.path("completionTrace").asInt()));}
                    throw wait;
                }
            }
            checkpoint(run);run.state="succeeded";
        } catch(Suspension wait) {try {park(run,wait);} catch(RuntimeException failure) {run.state=failure instanceof Cancelled?"cancelled":failure instanceof Unknown?"unknown":"failed";run.reason=Objects.toString(failure.getMessage(),"保存等待点失败");}}
        catch(Cancelled e) {run.state="cancelled";run.reason="后续流程已取消";}
        catch(RuntimeException e) {run.state=e instanceof Unknown?"unknown":"failed";run.reason=Objects.toString(e.getMessage(),"续接失败");}
        finally {try {persist(run);processing.finish(run.id);} finally {release(run);}}
    }

    private synchronized Object activate(String id,int revision) {
        var installed=apps.find(id);
        var d=installed==null?store.require(id):new WorkflowV2Store.Definition(id,installed.workflowRevision(),installed.definition());var c=caller();authorize(c);
        if(d.revision()!=revision) throw failure("revision_conflict",409,"修订已变化");
        if(active.containsKey(id)) throw failure("workflow_busy",409,"自动化运行中");
        var existing=enabled.get(id);
        if(existing!=null) {
            if(existing.definition().revision()==revision && existing.caller.client().equals(c.client())) return status(id);
            throw failure("already_enabled",409,"请先停用当前修订");
        }
        if(d.definition().path("trigger").path("type").asText().equals("external")) throw new IllegalArgumentException("外部调用业务直接使用 workflow_run，无需启用");
        var review=protocol.review(d.definition());if(!Boolean.TRUE.equals(review.get("ok"))) throw new OperationFailure("invalid_definition",422,"自动化校验未通过",review);
        checkDevices(d.definition(),true);
        var trigger=d.definition().path("trigger");String device=protocol.role(d.definition(),trigger.path("device"));
        String token="wf2_"+UUID.randomUUID().toString().replace("-","");String scene="wf2_"+UUID.randomUUID().toString().replace("-","").substring(0,20);
        var selections=new LinkedHashMap<String,String>();
        var view=d.definition().path("views").path(trigger.path("view").asText());
        var fields=mapper.convertValue(view.path("fields"),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
        if (trigger.path("type").asText().equals("menu_select")) {
            var items=new ArrayList<Map<String,Object>>();
            for (var item:view.path("fields").path("items")) {
                String option="wf2_"+UUID.randomUUID().toString().replace("-","");
                selections.put(option,item.path("value").asText());
                items.add(Map.of("label",item.path("label").asText(),"token",option));
            }
            fields.put("items",items);
        }
        var buttons=new LinkedHashMap<String,JsonNode>();
        for(var binding:d.definition().path("buttonBindings")) buttons.put("wf2_"+UUID.randomUUID().toString().replace("-",""),binding.deepCopy());
        var activation=new Activation(d,c,device,connections.currentGeneration(device),token,scene,Map.copyOf(selections),Map.copyOf(buttons),Map.copyOf(fields),new HashMap<>());
        var cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        try {
            await(lanes.submit(device,"workflow.v2.enable",() -> contextValue(c,() -> scenes.presentation(device,() -> {
                if(cancelled.get()) throw new IllegalArgumentException("启用请求已失效");
                authorize(c);checkDevices(d.definition(),true);
                if(enabled.values().stream().anyMatch(a -> a.device().equals(device))) throw failure("device_in_use",409,"设备已启用另一个交互自动化");
                var binding=new TriggerBinding(trigger.path("event").asText(),TriggerSource.PHYSICAL,null,List.of(new ResponseStep(com.zwbd.agentnexus.sdui.v2.protocol.V2Names.ACTION_PLATFORM_REPORT,Map.of("token",token))));
                var bindings=new ArrayList<TriggerBinding>();
                if(activation.selections().isEmpty()) bindings.add(binding);
                activation.buttons().forEach((buttonToken,button) -> bindings.add(new TriggerBinding(button.path("event").asText(),TriggerSource.PHYSICAL,null,
                        List.of(new ResponseStep(com.zwbd.agentnexus.sdui.v2.protocol.V2Names.ACTION_PLATFORM_REPORT,Map.of("token",buttonToken))))));
                var config=new BusinessConfig(device,0,List.of(new BusinessScene(scene,"wf2-view",bindings)));
                var result=await(configs.applyPrepared(device,new BusinessConfigService.Prepared(config,List.of(),"wf2:"+id)));
                if(!result.ok()) throw failure(result.error(),409,"事件规则准备失败："+result.error());
                Map<String, Object> entryPage = new LinkedHashMap<>(Map.of("sectionType", view.path("sectionType").asText(), "fields", fields));
                if (!view.path("sectionType").asText().startsWith("custom.") && !view.path("sectionType").asText().equals("status_section"))
                    entryPage.put("pageId", trigger.path("view").asText());
                var shown=actions.execute("display.section",device,entryPage,scene);
                if(!shown.ok()) throw failure(shown.error(),409,"事件页面显示失败："+shown.error());
                authorize(c);checkDevices(d.definition(),true);
                if(!connections.isCurrent(device,activation.generation())) throw failure("connection_changed",409,"设备连接已变化");
                synchronized(activation) {
                    if(cancelled.get()) throw new IllegalArgumentException("启用请求已失效");
                    enabled.put(id,activation);
                }
                return true;
            }))));
        } catch(RuntimeException e) {
            // The terminal may have accepted rules before a later page/authorization failure.
            synchronized(activation) {cancelled.set(true);enabled.remove(id,activation);}
            try { await(lanes.submit(device,"workflow.v2.enable.cleanup",() -> await(configs.uninstallInstance(device,"wf2:"+id)))); }
            catch(RuntimeException cleanup) {log.warn("Workflow V2 activation cleanup unconfirmed: workflow={}",id);}
            finally {configs.deactivateForUninstall(device,"wf2:"+id);}
            throw e;
        }
        return status(id);
    }
    /** Install intent is durable; activation is a disposable connection-bound projection. */
    public synchronized Object enable(String id, int revision) {
        var d=store.require(id); authorize(caller());
        if(d.revision()!=revision) throw failure("revision_conflict",409,"修订已变化");
        if(busy(id)) throw failure("workflow_busy",409,"应用运行中");
        var review=protocol.review(d.definition());
        if(!Boolean.TRUE.equals(review.get("ok"))) throw new OperationFailure("invalid_definition",422,"定义校验未通过",review);
        checkDevices(d.definition(),false);
        boolean external = d.definition().path("trigger").path("type").asText().equals("external");
        if (external && d.definition().path("devices").isEmpty())
            throw failure("device_required", 422, "启用外部调用应用必须绑定至少一台设备");
        String device = external ? d.definition().path("devices").elements().next().asText()
                : protocol.role(d.definition(),d.definition().path("trigger").path("device"));
        var previous=apps.find(id);
        if(previous==null || !previous.enabled() || previous.workflowRevision()!=revision)
            apps.install(d,device,caller().client());
        if(!external && capabilities.online(device) && enabled.values().stream().noneMatch(a -> a.device().equals(device)))
            return open(id);
        return status(id);
    }

    private Caller applicationCaller(String owner,String app) {
        var authentication=new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(owner,null,List.of());
        authentication.setDetails("app:"+owner+":"+app);
        return new Caller(owner,"app:"+owner+":"+app,authentication);
    }

    private void prepareApplicationSession(String device,Caller target) {
        scenes.presentation(device,() -> true);
    }

    public synchronized Object open(String id) {
        var app=apps.find(id);
        if(app==null || !app.enabled()) throw failure("app_disabled",409,"应用未安装或已停用");
        authorize(caller()); checkDevices(app.definition(),true);
        if (app.definition().path("trigger").path("type").asText().equals("external")) return status(id);
        for(var entry:List.copyOf(enabled.entrySet())) {
            if(!entry.getValue().device().equals(app.device())) continue;
            // Explicit open republishes the entry; the platform snapshot is not a live terminal observation.
            while(active.containsKey(entry.getKey()) || processing.waiting(entry.getKey())) {
                try { wait(1000); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); throw failure("interrupted",409,"打开应用等待已中断"); }
            }
        }
        // Validate resource availability before removing the current entry. No preemption.
        return contextValue(applicationCaller(app.owner(),app.id()),() -> {
            prepareApplicationSession(app.device(),caller());
            scenes.retainPresentation(app.device());
            for(var entry:List.copyOf(enabled.entrySet())) if(entry.getValue().device().equals(app.device())) {if(!entry.getKey().equals(id)) processing.requireManual(entry.getKey());deactivate(entry.getKey());}
            try {
                Object result=activate(id,app.workflowRevision());
                recoveryErrors.remove(id);return result;
            } catch(RuntimeException e) {recoveryErrors.put(id,Objects.toString(e.getMessage(),"恢复失败"));throw e;}
        });
    }

    public Object listApps(String device) {
        if(!devices.ownsDevice(device)) throw failure("not_found",404,"设备不存在");
        return apps.list(device).stream().map(a -> status(a.id())).toList();
    }

    public Object showApps(String device) {
        return interactions.showEntries(device,0);
    }

    public synchronized Object configureApp(String id,int expected,boolean defaultApp,int order) {
        var app=apps.find(id);
        if(app==null || !devices.ownsDevice(app.device())) throw failure("not_found",404,"应用不存在");
        if (defaultApp && app.definition().path("trigger").path("type").asText().equals("external"))
            throw failure("no_page_entry", 409, "外部调用应用没有页面入口，不能设为首页");
        apps.configure(id,expected,defaultApp,order);return status(id);
    }

    public synchronized Object uninstall(String id) {
        var result=disable(id);apps.uninstall(id);recoveryErrors.remove(id);return Map.of("workflowId",id,"uninstalled",true,"cleanup",result);
    }

    public synchronized Object disable(String id) {
        store.require(id);authorize(caller());
        var activation=enabled.get(id);
        if(activation!=null && capabilities.online(activation.device())) {
            // Normal stop, scoped to the application's own playback. Never force another owner off.
            contextValue(applicationCaller(GlobalContext.getUserId(),id),() -> {
                var stopped=actions.execute("audio.stop",activation.device(),Map.of(),activation.scene());
                if(!stopped.ok()) throw failure(stopped.error(),409,"当前播放尚未确认停止，未停用应用");
                return true;
            });
        }
        apps.disable(id);processing.cancel(id,"","应用已停用");recoveryErrors.remove(id);
        var result=deactivate(id);
        if(activation!=null && capabilities.online(activation.device())) {
            try {contextValue(applicationCaller(GlobalContext.getUserId(),id),() -> scenes.clearPresentation(activation.device()));}
            catch(RuntimeException e) {log.warn("应用停用后入口清理待恢复: workflow={}",id);}
        }
        return result;
    }

    private Object deactivate(String id) {
        store.require(id);var a=enabled.remove(id);var r=active.get(id);if(r!=null) r.cancel=true;
        boolean cleaned=true;
        if(a!=null) {
            try {
                if(devices.ownsDevice(a.device()) && capabilities.online(a.device())) {
                    var result=await(lanes.submit(a.device(),"workflow.v2.disable",() -> await(configs.uninstallInstance(a.device(),"wf2:"+id))));
                    cleaned=result.ok();
                } else cleaned=false;
            } catch(RuntimeException e) {cleaned=false;}
            finally {configs.deactivateForUninstall(a.device(),"wf2:"+id);}
        }
        return Map.of("workflowId",id,"enabled",false,"terminalCleanupConfirmed",cleaned,"cancelRequested",r!=null);
    }

    /** Called on a device lane: enqueue only, never await that lane from this callback. */
    public boolean handleReport(String device,String token) {
        if(!token.startsWith("wf2_")) return false;
        var activation=enabled.values().stream().filter(a -> a.device().equals(device) && (a.token().equals(token) || a.buttons().containsKey(token) || a.selections().containsKey(token))).findFirst().orElse(null);
        if(activation==null || !connections.isCurrent(device,activation.generation())) {
            log.info("工作流输入未受理，入口已失效或连接已变化: device={}", device);
            return true;
        }
        long receivedAtNanos = System.nanoTime();
        String eventId = UUID.randomUUID().toString();
        context(activation.caller(), () -> store.event(eventId, activation.definition().id(), device, "received", "", null));
        try { workers.execute(() -> context(activation.caller(), () -> {
            try {
                synchronized (WorkflowV2Runtime.this) {
                    if (enabled.get(activation.definition().id()) != activation) {
                        store.event(eventId, activation.definition().id(), device, "ignored", "自动化已停用或授权已失效", null);
                        return;
                    }
                    boolean menuVisible=activation.selections().isEmpty() || views.current(device).map(section ->
                            "menu_section".equals(section.get("sectionType")) && section.get("fields") instanceof Map<?,?> fields
                            && fields.get("items") instanceof List<?> items && items.stream().anyMatch(item ->
                            item instanceof Map<?,?> option && token.equals(option.get("token")))).orElse(false);
                    if (!menuVisible || !views.currentSceneId(device).orElse("").equals(activation.scene())) {
                        store.event(eventId, activation.definition().id(), device, "ignored", "触发页面已切走；使用 workflow_open 恢复入口", null);
                        return;
                    }
                    long selectionTime=receivedAtNanos;
                    if (activation.selectionTimes().containsKey(token) && selectionTime-activation.selectionTimes().get(token)<500_000_000L) {
                        store.event(eventId,activation.definition().id(),device,"ignored","500毫秒内同一输入重复上报，已防抖",null);
                        return;
                    }
                    var event=new LinkedHashMap<String,Object>();
                    event.put("deviceId",device);
                    event.put("name",activation.selections().isEmpty()?activation.definition().definition().path("trigger").path("event").asText():"menu_select");
                    if (activation.selections().containsKey(token)) event.put("value",activation.selections().get(token));
                    var input=mapper.createObjectNode();
                    var button=activation.buttons().get(token);
                    if(button!=null) {
                        event.put("name",button.path("event").asText());event.put("operation",button.path("operation").asText());
                        input=mapper.valueToTree(resolve(button.path("with"),Map.of("event",event,"input",Map.of(),"steps",Map.of())));
                    }
                    event.put("source","terminal");
                    Object result = submit(activation.definition(), eventId, input,event, activation.caller());
                    activation.selectionTimes().put(token,selectionTime);
                    String runId = mapper.valueToTree(result).path("runId").asText();
                    store.event(eventId, activation.definition().id(), device, "accepted", "已创建运行，使用 runId 查询执行结果", runId);
                }
            } catch (RuntimeException e) {
                String reason = e instanceof OperationFailure failure ? failure.code + ": " + failure.getMessage() : e.getMessage();
                store.event(eventId, activation.definition().id(), device, "rejected", reason == null ? "事件未受理" : reason, null);
                log.warn("Workflow V2 event rejected: workflow={}, event={}, reason={}", activation.definition().id(), eventId, reason);
            }
        })); } catch (RejectedExecutionException e) {
            context(activation.caller(), () -> store.event(eventId, activation.definition().id(), device, "rejected", "事件处理队列已满，本次未执行", null));
        }
        return true;
    }
    @org.springframework.transaction.event.TransactionalEventListener(fallbackExecution=true)
    public void revoked(com.zwbd.agentnexus.security.UserTokenRevokedEvent event) {processing.cancelClient("agent:"+event.tokenId());invalidate(a -> a.caller.client().equals("agent:"+event.tokenId()),r -> r.caller.client().equals("agent:"+event.tokenId()));}
    @org.springframework.transaction.event.TransactionalEventListener(fallbackExecution=true)
    public void released(com.zwbd.agentnexus.sdui.device.contract.DeviceForgottenEvent event) {deviceInvalid(event.deviceId());processing.cancelDevice(event.deviceId());apps.forget(event.deviceId());}
    @EventListener
    public void disconnected(com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent event) {readyGenerations.remove(event.deviceId());deviceInvalid(event.deviceId());}
    @EventListener
    public void takenOver(com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent event) {readyGenerations.remove(event.deviceId());deviceInvalid(event.deviceId());}
    public void ready(com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent event) {readyGenerations.put(event.deviceId(),connections.currentGeneration(event.deviceId()));}
    @EventListener
    public void reset(BusinessClearedEvent event) {deviceInvalid(event.deviceId());}
    private void deviceInvalid(String device) {invalidate(a -> containsDevice(a.definition.definition(),device),r -> containsDevice(r.definition.definition(),device));}
    private boolean containsDevice(JsonNode d,String device) {for(var value:d.path("devices")) if(value.asText().equals(device))return true;return false;}
    private void invalidate(java.util.function.Predicate<Activation> activation,java.util.function.Predicate<Run> run) {
        for(var entry:enabled.entrySet()) {
            if(activation.test(entry.getValue()) && enabled.remove(entry.getKey(),entry.getValue()))
                configs.deactivateForUninstall(entry.getValue().device(),"wf2:"+entry.getKey());
        }
        active.values().stream().filter(run).forEach(r -> r.cancel=true);
    }
    public void checkAuthorization() {
        for(var entry:enabled.entrySet()) {
            var a=entry.getValue();
            try {authorize(a.caller());}
            catch(RuntimeException e) {if(enabled.remove(entry.getKey(),a))configs.deactivateForUninstall(a.device(),"wf2:"+entry.getKey());}
        }
    }
    private Object resolve(JsonNode value,Map<String,Object> values) {
        if(value.isObject() && value.has("ref")) {
            Object current=values;
            for(String part:value.path("ref").asText().split("\\.")) {
                if(!(current instanceof Map<?,?> map) || !map.containsKey(part)) throw new IllegalArgumentException("引用值不存在："+value.path("ref").asText());
                current=map.get(part);
            }
            return current;
        }
        if(value.isObject() && value.has("literal")) return mapper.convertValue(value.get("literal"),Object.class);
        if(value.isObject()) {var map=new LinkedHashMap<String,Object>();value.fields().forEachRemaining(e -> map.put(e.getKey(),resolve(e.getValue(),values)));return map;}
        if(value.isArray()) {var list=new ArrayList<Object>();value.forEach(v -> list.add(resolve(v,values)));return list;}
        return mapper.convertValue(value,Object.class);
    }
    private boolean compare(String operator,Object left,Object right) {
        int comparison=left instanceof Number a && right instanceof Number b?new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())):0;
        boolean same=left instanceof Number && right instanceof Number?comparison==0:Objects.equals(left,right);
        return switch(operator) {case "eq" -> same;case "ne" -> !same;case "gt" -> comparison>0;case "gte" -> comparison>=0;case "lt" -> comparison<0;case "lte" -> comparison<=0;default -> throw new IllegalArgumentException("比较符不支持");};
    }
    private void context(Caller c,Runnable task) {contextValue(c,() -> {task.run();return null;});}
    private <T> T contextValue(Caller c,java.util.function.Supplier<T> task) {
        var previous=SecurityContextHolder.getContext();Object owner=GlobalContext.get(GlobalContext.KEY_USER_ID);
        var context=SecurityContextHolder.createEmptyContext();context.setAuthentication(c.authentication());SecurityContextHolder.setContext(context);GlobalContext.set(GlobalContext.KEY_USER_ID,c.owner());
        try {return task.get();} finally {SecurityContextHolder.setContext(previous);GlobalContext.set(GlobalContext.KEY_USER_ID,owner);}
    }
    private <T> T await(CompletableFuture<T> future) {
        try {return future.get(90,TimeUnit.SECONDS);} catch(InterruptedException e) {Thread.currentThread().interrupt();throw new Unknown("操作等待被中断，请查询结果");}
        catch(TimeoutException e) {throw new Unknown("设备操作超时，执行结果未知");}
        catch(ExecutionException e) {if(e.getCause() instanceof RuntimeException r)throw r;throw new IllegalStateException(e.getCause());}
    }
    private static OperationFailure failure(String code,int status,String reason) {return new OperationFailure(code,status,reason,null);}
    private static class Cancelled extends RuntimeException { }
    private static class Unknown extends IllegalStateException {Unknown(String reason){super(reason);}}
    @PreDestroy public void close() {active.values().forEach(r -> r.cancel=true);workers.shutdownNow();}
}
