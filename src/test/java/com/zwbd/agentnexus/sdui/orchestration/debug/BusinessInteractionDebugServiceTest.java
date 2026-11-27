package com.zwbd.agentnexus.sdui.orchestration.debug;

import com.zwbd.agentnexus.sdui.orchestration.runtime.FlowRuntimeService;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class BusinessInteractionDebugServiceTest {

    @Test
    void rejectsMissingRequiredFieldsWithTypedEmptyResult() {
        FlowRuntimeService runtime = mock(FlowRuntimeService.class);
        BusinessDeploymentStore deployments = mock(BusinessDeploymentStore.class);
        BusinessInteractionDebugService service = new BusinessInteractionDebugService(runtime, deployments);

        BusinessInteractionDebugService.Result result = service.continueFlow(
                new BusinessInteractionDebugService.ContinueRequest(null, "device-1", "flow-1", null));

        assertEquals(BusinessInteractionDebugService.Status.INVALID_REQUEST, result.status());
        assertNull(result.data());
        verifyNoInteractions(runtime, deployments);
    }
}
