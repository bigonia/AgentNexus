package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.security.PlatformUserService;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.artifact.contract.ArtifactStore;
import com.zwbd.agentnexus.sdui.v2.audio.*;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.capability.*;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WorkflowInteractionRuntimeTest {
    @Mock InteractionStore store;
    @Mock WorkflowAppStore legacyEntries;
    @Mock com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry;
    @Mock WorkflowV2Store definitions;
    @Mock InteractionProtocol protocol;
    @Mock WorkflowV2Actions actions;
    @Spy ObjectMapper mapper = new ObjectMapper();
    @Mock AgentDeviceService devices;
    @Mock(answer = Answers.RETURNS_DEEP_STUBS) PlatformUserService users;
    @Mock CapabilityQueryService capabilities;
    @Mock DeviceConnectionRegistry connections;
    @Mock DeviceTaskExecutor lanes;
    @Mock BusinessConfigService configs;
    @Mock PrimaryViewPublisher views;
    @Mock PlatformRequestService requests;
    @Mock SdCommandService correlated;
    @Mock AudioStreamService streams;
    @Mock AudioCommandService audio;
    @Mock AudioOperationControl audioControl;
    @Mock UplinkAudioCapture captures;
    @Mock ArtifactStore artifacts;
    @Mock InteractionAudioFiles audioFiles;
    @Spy InteractionDeviceGuard guard = new InteractionDeviceGuard();
    @InjectMocks WorkflowInteractionRuntime runtime;

    @AfterEach void clean() { runtime.shutdown(); GlobalContext.clear(); }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void exitingAnApplicationRebuildsItsLauncherPageAndKeepsTheLaunchersParent(boolean home) throws Exception {
        GlobalContext.set(GlobalContext.KEY_USER_ID,"owner");
        when(users.require("owner").enabled()).thenReturn(true);
        when(devices.ownsDevice("A")).thenReturn(true);
        when(capabilities.online("A")).thenReturn(true);
        when(capabilities.schemaOf("A")).thenReturn(Optional.of(mock(CapabilitySchemaV2.class)));
        when(connections.isCurrent(eq("A"),anyLong())).thenReturn(true);
        var parent=new PrimaryViewPublisher.SavedView(Map.of("sectionType","text_section"),null,null,null);
        when(views.capture("A")).thenReturn(parent);
        var currentScene=new String[]{"nexus-home"};
        var currentPage=new Object[1];
        when(views.currentSceneId("A")).thenAnswer(inv -> Optional.of(currentScene[0]));
        when(views.deliver(eq("A"),any(),anyString())).thenAnswer(inv -> {
            currentPage[0]=inv.getArgument(1); currentScene[0]=inv.getArgument(2);
            return PlatformRequestService.Outcome.success();
        });
        if(!home) when(views.restore(eq("A"),eq("nexus-home"),eq(parent))).thenReturn(
                CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        when(configs.applyPrepared(eq("A"),any())).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        when(configs.uninstallInstance(eq("A"),anyString())).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        doAnswer(inv -> CompletableFuture.completedFuture(((Supplier<?>)inv.getArgument(2)).get())).when(lanes).submit(eq("A"),anyString(),any());
        when(protocol.needsTarget(any())).thenReturn(true);
        when(protocol.resolve(any(),anyMap())).thenAnswer(inv -> new InteractionProtocol(mapper,actions).resolve(inv.getArgument(0),inv.getArgument(1)));
        var entries=new ArrayList<InteractionStore.Entry>();
        for(int index=0;index<4;index++) {
            var definition=mapper.readTree("""
                    {"name":"对讲机", "views":{"talk":{"title":"对讲机","text":"开始说话"}},
                     "handlers":{"open":[{"action":"display.view","view":"talk"}]}}
                    """);
            entries.add(new InteractionStore.Entry("app"+index,"A",1,definition,"B",true,false,index,1,mapper.createObjectNode()));
        }
        when(store.entries("A")).thenReturn(entries);

        when(sceneRegistry.enabled("A")).thenReturn(home);
        runtime.showEntries("A",1);
        for(int attempt=0;attempt<2;attempt++) {
            var launcher=mapper.valueToTree(currentPage[0]);
            assertThat(launcher.path("fields").path("title").asText()).isEqualTo("应用");
            var items=launcher.path("fields").path("items");
            assertThat(items.toString()).contains("上一页").doesNotContain("下一页");
            String open=items.get(0).path("token").asText();
            runtime.handleReport("A",open);
            var app=mapper.valueToTree(currentPage[0]);
            assertThat(app.path("fields").path("title").asText()).startsWith("对讲机");
            for(var item:app.path("fields").path("items")) {
                if(item.path("label").asText().equals("返回")) runtime.handleReport("A",item.path("token").asText());
            }
            assertThat(mapper.valueToTree(currentPage[0]).path("fields").path("title").asText()).isEqualTo("应用");
            assertThat(mapper.valueToTree(currentPage[0]).path("fields").path("items").get(0).path("token").asText()).isNotEqualTo(open);
            runtime.handleReport("A",open);
            assertThat(mapper.valueToTree(currentPage[0]).path("fields").path("title").asText()).isEqualTo("应用");
        }
        verify(views,never()).restore(anyString(),nullable(String.class),any());
        if(home) {
            assertThat(mapper.valueToTree(currentPage[0]).path("fields").path("items").toString()).doesNotContain("返回");
            return;
        }
        for(var item:mapper.valueToTree(currentPage[0]).path("fields").path("items")) {
            if(item.path("label").asText().equals("返回")) runtime.handleReport("A",item.path("token").asText());
        }
        verify(views).restore("A","nexus-home",parent);
    }

    @Test void homeLauncherDoesNotInstallRulesAndCanNavigateAgainWhenRuleCapacityIsFull() {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "owner");
        when(users.require("owner").enabled()).thenReturn(true);
        when(devices.ownsDevice("A")).thenReturn(true);
        when(capabilities.online("A")).thenReturn(true);
        when(capabilities.schemaOf("A")).thenReturn(Optional.of(mock(CapabilitySchemaV2.class)));
        when(sceneRegistry.enabled("A")).thenReturn(true);
        when(connections.isCurrent(eq("A"), anyLong())).thenReturn(true);
        when(views.capture("A")).thenReturn(new PrimaryViewPublisher.SavedView(null, null, null, null));
        when(views.currentSceneId("A")).thenReturn(Optional.of("nexus-home"));
        when(views.deliver(eq("A"), any(), eq("nexus-home"))).thenReturn(PlatformRequestService.Outcome.success());
        doAnswer(inv -> CompletableFuture.completedFuture(((Supplier<?>) inv.getArgument(2)).get()))
                .when(lanes).submit(eq("A"), anyString(), any());

        runtime.showHomeEntries("A");
        runtime.navigate("A");
        assertThat(runtime.inputContext("A")).containsEntry("sceneId", "nexus-home").containsEntry("pageActive", true);
        verify(views, times(2)).deliver(eq("A"), any(), eq("nexus-home"));
        verifyNoInteractions(configs);
    }

    @Test void managedDeviceReadyDoesNotScheduleASecondDelayedHomeRestore() {
        when(sceneRegistry.enabled("A")).thenReturn(true);
        runtime.ready(new com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent("A",true));
        runtime.maintain();
        verifyNoInteractions(lanes,views,configs);
    }

    @Test void retriesReturnPriorResultBeforeCheckingDeviceOrCreatingAnotherScreen() throws Exception {
        var definition=mapper.readTree("{\"name\":\"test\"}");
        var request=Map.of("deviceId","A","targetDeviceId","B","definition",definition);
        var previous=mapper.valueToTree(Map.of("request",request,"result",Map.of("interactionId","original")));
        when(store.findRequest("same")).thenReturn(previous);
        assertThat(runtime.start("same","A","B",definition)).containsEntry("interactionId","original");
        verifyNoInteractions(devices,views,configs,lanes);
        assertThatThrownBy(() -> runtime.start("same","A","C",definition)).hasMessageContaining("requestId");
    }

    @Test void pageTokensAreSingleUseAndOldConfirmCannotStartAnotherCapture() throws Exception {
        GlobalContext.set(GlobalContext.KEY_USER_ID,"owner");
        when(users.require("owner").enabled()).thenReturn(true);
        when(devices.ownsDevice(anyString())).thenReturn(true);
        when(capabilities.online(anyString())).thenReturn(true);
        when(capabilities.schemaOf(anyString())).thenReturn(Optional.of(mock(CapabilitySchemaV2.class)));
        when(connections.currentGeneration("A")).thenReturn(1L);
        when(connections.isCurrent("A",1L)).thenReturn(true);
        when(views.capture("A")).thenReturn(new PrimaryViewPublisher.SavedView(null,null,null,null));
        when(views.currentSceneId("A")).thenReturn(Optional.empty());
        when(store.create(anyString(),anyString(),any(),any())).thenReturn(true);
        when(configs.applyPrepared(eq("A"),any())).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        doAnswer(inv -> CompletableFuture.completedFuture(((Supplier<?>)inv.getArgument(2)).get())).when(lanes).submit(eq("A"),anyString(),any());
        when(views.deliver(eq("A"),any(),anyString())).thenReturn(PlatformRequestService.Outcome.success());
        when(requests.send(eq("A"),eq("audio.capture.start"),any())).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        when(protocol.needsTarget(any())).thenReturn(true);
        try(var input=getClass().getResourceAsStream("/workflow/interaction-intercom-example.json")) {
            runtime.start("request","A","B",mapper.readTree(input));
        }
        var section=ArgumentCaptor.forClass(Object.class); var scene=ArgumentCaptor.forClass(String.class);
        verify(views).deliver(eq("A"),section.capture(),scene.capture());
        when(views.currentSceneId("A")).thenReturn(Optional.of(scene.getValue()));
        String token=mapper.valueToTree(section.getValue()).path("fields").path("items").get(0).path("token").asText();
        assertThat(runtime.handleReport("A",token)).isTrue();
        assertThat(runtime.handleReport("A",token)).isTrue();
        verify(requests,times(1)).send(eq("A"),eq("audio.capture.start"),any());
        assertThat(runtime.handleReport("B",token)).isTrue();
    }

    @Test void openingRetryDoesNotDependOnChangedDefaultOrRemovedEntry() {
        var prior=mapper.valueToTree(Map.of("request",Map.of("deviceId","A","entryId","intercom"),"result",Map.of("interactionId","original")));
        when(store.findRequest("open-again")).thenReturn(prior);
        assertThat(runtime.open("A","intercom","open-again")).containsEntry("interactionId","original");
        verify(store,never()).entries(anyString());
        verifyNoInteractions(devices,definitions);
    }

    @Test void recipientCanReplyWithinOriginalInteractionWithoutAnApplicationEntry() throws Exception {
        when(protocol.resolve(any(),anyMap())).thenAnswer(inv -> new InteractionProtocol(mapper,actions).resolve(inv.getArgument(0),inv.getArgument(1)));
        GlobalContext.set(GlobalContext.KEY_USER_ID,"owner");
        when(users.require("owner").enabled()).thenReturn(true);
        when(devices.ownsDevice(anyString())).thenReturn(true);
        when(capabilities.online(anyString())).thenReturn(true);
        when(capabilities.schemaOf(anyString())).thenReturn(Optional.of(mock(CapabilitySchemaV2.class)));
        when(connections.isCurrent(anyString(),anyLong())).thenReturn(true);
        when(views.capture(anyString())).thenReturn(new PrimaryViewPublisher.SavedView(null,null,null,null));
        var scenes=new HashMap<String,String>();
        var pages=new HashMap<String,Object>();
        when(views.currentSceneId(anyString())).thenAnswer(inv -> Optional.ofNullable(scenes.get(inv.getArgument(0))));
        when(views.deliver(anyString(),any(),any())).thenAnswer(inv -> {
            scenes.put(inv.getArgument(0),inv.getArgument(2)); pages.put(inv.getArgument(0),inv.getArgument(1));
            return PlatformRequestService.Outcome.success();
        });
        when(store.create(anyString(),anyString(),any(),any())).thenReturn(true);
        when(configs.applyPrepared(anyString(),any())).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        when(configs.uninstallInstance(anyString(),anyString())).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        doAnswer(inv -> CompletableFuture.completedFuture(((Supplier<?>)inv.getArgument(2)).get())).when(lanes).submit(anyString(),anyString(),any());
        doAnswer(inv -> { ((Runnable)inv.getArgument(2)).run(); return true; }).when(lanes).execute(anyString(),anyString(),any());
        var definition=mapper.readTree("""
                {"name":"拍一下","roles":["local","target"],
                 "views":{"reply":{"title":"收到互动","text":"回应"}},
                 "handlers":{
                   "open":[{"action":"interaction.send","payload":{"message":"hello"}},{"action":"view.return"}],
                   "receive":[{"action":"display.view","view":"reply"}],
                   "reply.confirm":[{"action":"interaction.send","payload":{"message":"reply"}},{"action":"view.return"}]
                 }}
                """);
        when(protocol.needsTarget(definition)).thenReturn(true);
        var started=runtime.start("tap","A","B",definition);
        runtime.maintain();
        String accept=mapper.valueToTree(pages.get("B")).path("fields").path("items").get(0).path("token").asText();
        runtime.handleReport("B",accept);
        String reply=mapper.valueToTree(pages.get("B")).path("fields").path("items").get(0).path("token").asText();
        runtime.handleReport("B",reply);
        runtime.maintain();
        assertThat(mapper.valueToTree(pages.get("A")).path("fields").path("title").asText()).contains("发来互动");
        assertThat(started).containsEntry("deviceId","A").containsEntry("targetDeviceId","B");
        verify(store,never()).entries("B");
        verify(store,atLeastOnce()).update(eq((String)started.get("interactionId")),any());
    }
}
