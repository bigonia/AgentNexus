package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.v2.business.BusinessClearedEvent;
import com.zwbd.agentnexus.sdui.v2.business.BusinessScenesAppliedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 规则组随主视图生效的协调规则。
 *
 * <p>固定住两件终端的硬约束如何被平台兜住：{@code business.scenes.replace} 会取消激活组，而规则组
 * 只能随视图下发才生效，所以每次替换之后都必须重推一次视图；以及"该激活哪一个"在信息不足时宁可不做，
 * 也不猜一个把 A 业务的规则挂到 B 业务界面上。</p>
 */
class SceneActivationListenerTest {

    private static final String DEVICE = "dev-1";

    private PrimaryViewPublisher publisher;
    private ScreenOwnershipStore ownership;
    private SceneActivationListener listener;

    @BeforeEach
    void setUp() {
        publisher = mock(PrimaryViewPublisher.class);
        ownership = mock(ScreenOwnershipStore.class);
        listener = new SceneActivationListener(publisher, ownership);
    }

    @Test
    @DisplayName("替换规则后沿用当前界面原有的规则组")
    void reusesSceneAlreadyOnScreen() {
        when(publisher.currentSceneId(DEVICE)).thenReturn(Optional.of("wf-abc123"));

        listener.onScenesApplied(new BusinessScenesAppliedEvent(DEVICE, 7L, List.of("wf-abc123", "wf-other")));

        verify(publisher).reactivateScene(DEVICE, "wf-abc123");
    }

    @Test
    @DisplayName("原有规则组已不在新规则集时，退回本次唯一的那个")
    void fallsBackToOnlySceneWhenOwnIsGone() {
        when(publisher.currentSceneId(DEVICE)).thenReturn(Optional.of("wf-stale"));

        listener.onScenesApplied(new BusinessScenesAppliedEvent(DEVICE, 8L, List.of("wf-new")));

        verify(publisher).reactivateScene(DEVICE, "wf-new");
    }

    @Test
    @DisplayName("当前界面未绑定规则组时，用本次唯一的那个把它挂上")
    void activatesOnlySceneWhenScreenHasNone() {
        when(publisher.currentSceneId(DEVICE)).thenReturn(Optional.empty());

        listener.onScenesApplied(new BusinessScenesAppliedEvent(DEVICE, 9L, List.of("wf-first")));

        verify(publisher).reactivateScene(DEVICE, "wf-first");
    }

    @Test
    @DisplayName("无法判断该激活哪一个时不动主视图，而不是猜一个")
    void doesNotGuessAmongMultipleScenes() {
        when(publisher.currentSceneId(DEVICE)).thenReturn(Optional.empty());

        listener.onScenesApplied(new BusinessScenesAppliedEvent(DEVICE, 10L, List.of("wf-a", "wf-b")));

        // 猜错会把 A 业务的规则挂到 B 业务的界面上，比"没有生效规则"更难排查
        verify(publisher, never()).reactivateScene(anyString(), anyString());
    }

    @Test
    @DisplayName("规则集被清空时无需重推视图")
    void emptySceneSetNeedsNoReactivation() {
        listener.onScenesApplied(new BusinessScenesAppliedEvent(DEVICE, 11L, List.of()));

        verify(publisher, never()).reactivateScene(anyString(), anyString());
    }

    @Test
    @DisplayName("业务被清理时丢弃主视图快照，避免旧界面被重新推回设备")
    void clearsSnapshotWhenBusinessCleared() {
        listener.onBusinessCleared(new BusinessClearedEvent(DEVICE, BusinessClearedEvent.Reason.RESET_REQUESTED));

        verify(publisher).forget(DEVICE);
        verify(ownership).clear(DEVICE);
    }
}
