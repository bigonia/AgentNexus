package com.zwbd.agentnexus.sdui.workflow;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class InteractionDeviceGuardTest {
    @Test void latestPageReplacesPreviousWithoutReservingDevice() {
        var pages = new InteractionDeviceGuard();
        assertThat(pages.claim("device","old")).isTrue();
        assertThat(pages.claim("device","new")).isTrue();
        pages.release("device","old");
        assertThat(pages.held("device")).isTrue();
        pages.release("device","new");
        assertThat(pages.held("device")).isFalse();
    }
}
