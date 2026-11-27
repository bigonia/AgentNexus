package com.zwbd.agentnexus.sdui.v2.display;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class DisplayClaimCodePresenterTest {
    @Test
    void convertsClaimIntentToTheSystemSectionAndPublishesIt() {
        PrimaryViewPublisher publisher = mock(PrimaryViewPublisher.class);
        DisplayClaimCodePresenter presenter = new DisplayClaimCodePresenter(publisher);

        presenter.show("device-1", "abc123");

        verify(publisher).publishSection(eq("device-1"), argThat((Map<String, Object> section) ->
                "claim_code_screen".equals(section.get("sectionId"))
                        && "text_section".equals(section.get("sectionType"))
                        && ((Map<?, ?>) section.get("fields")).get("text").toString().contains("ABC 123")));
    }
}
