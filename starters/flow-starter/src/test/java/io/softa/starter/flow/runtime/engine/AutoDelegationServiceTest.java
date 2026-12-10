package io.softa.starter.flow.runtime.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.starter.flow.entity.FlowDelegation;
import io.softa.starter.flow.enums.FlowNodeType;
import io.softa.starter.flow.runtime.NoopApprovalActionLedger;
import io.softa.starter.flow.runtime.bundle.CompiledFlowNode;
import io.softa.starter.flow.runtime.state.FlowExecutionState;
import io.softa.starter.flow.runtime.state.FlowExecutionTraceEntry;
import io.softa.starter.flow.runtime.state.PendingApproval;
import io.softa.starter.flow.service.FlowDelegationService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * A delegation in force applies whatever its delegate's account has become since it was made — a task it routes to
 * someone who cannot sign in waits on them until an administrator moves it — followed to the end of its chain, each
 * step said in the trace and counted as a use.
 */
class AutoDelegationServiceTest {

    private static final String ANN = "2001";
    private static final String BOB = "2002";
    private static final String CAT = "2003";

    private final FlowDelegationService delegations = mock(FlowDelegationService.class);
    private final AutoDelegationService service = new AutoDelegationService();
    private final CompiledFlowNode node = CompiledFlowNode.builder()
            .nodeId("manager").type(FlowNodeType.APPROVAL).label("Manager approval").build();
    private final FlowExecutionState state = FlowExecutionState.builder()
            .instanceId("inst-1").flowId("leave").trace(new ArrayList<>()).build();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "delegationService", delegations);
        ReflectionTestUtils.setField(service, "auditService",
                new FlowAuditService(new ApprovalAuditReader(new NoopApprovalActionLedger())));
    }

    @Test
    void aDelegationAppliesWhateverItsDelegatesAccount() {
        // Bob's account was frozen after Ann delegated to him: the service never asks.
        delegates(ANN, BOB, 1L);
        PendingApproval pending = pending(ANN);

        service.applyAutoDelegation(pending, state, node, true);

        assertEquals(List.of(BOB), pending.getApprovers());
        assertEquals(List.of("Auto-delegated from 2001 to 2002 at node manager"),
                state.getTrace().stream().map(FlowExecutionTraceEntry::getMessage).toList());
        verify(delegations).recordDelegationUsage(1L);
    }

    @Test
    void theChainIsFollowedToItsEnd() {
        delegates(ANN, CAT, 1L);
        delegates(CAT, BOB, 2L);
        PendingApproval pending = pending(ANN);

        service.applyAutoDelegation(pending, state, node, true);

        assertEquals(List.of(BOB), pending.getApprovers());
        verify(delegations).recordDelegationUsage(1L);
        verify(delegations).recordDelegationUsage(2L);
    }

    @Test
    void aPreviewDelegatesWithoutCountingAUse() {
        delegates(ANN, BOB, 1L);
        PendingApproval pending = pending(ANN);

        service.applyAutoDelegation(pending, state, node, false);

        assertEquals(List.of(BOB), pending.getApprovers());
        verify(delegations, never()).recordDelegationUsage(anyLong());
    }

    private void delegates(String delegator, String delegate, Long id) {
        FlowDelegation delegation = new FlowDelegation();
        delegation.setId(id);
        delegation.setDelegatorId(delegator);
        delegation.setDelegateId(delegate);
        when(delegations.findActiveDelegation(eq(delegator), eq("leave"), eq("manager"), any()))
                .thenReturn(Optional.of(delegation));
    }

    private static PendingApproval pending(String approver) {
        return PendingApproval.builder().flowId("leave").nodeId("manager")
                .approvers(new ArrayList<>(List.of(approver))).build();
    }
}
