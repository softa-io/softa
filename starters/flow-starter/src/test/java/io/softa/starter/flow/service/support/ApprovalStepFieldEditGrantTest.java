package io.softa.starter.flow.service.support;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.starter.flow.enums.FormFieldPermission;
import io.softa.starter.flow.runtime.bundle.CompiledFlowDefinition;
import io.softa.starter.flow.runtime.bundle.CompiledFlowNode;
import io.softa.starter.flow.runtime.bundle.FlowBundleRegistry;
import io.softa.starter.flow.runtime.nodeconfig.ApprovalNodeConfig;
import io.softa.starter.flow.runtime.state.FlowExecutionState;
import io.softa.starter.flow.runtime.state.FlowExecutionStatus;
import io.softa.starter.flow.runtime.state.PendingApproval;
import io.softa.starter.flow.service.FlowInstanceService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * An approver writes the fields their step has them edit, while the step waits on them — and nothing else, at no
 * other time.
 */
class ApprovalStepFieldEditGrantTest {

    private static final String MODEL = "ExpenseClaim";
    private static final Long ROW = 42L;
    private static final Long BUNDLE = 9L;
    private static final Long APPROVER = 7L;

    private final FlowInstanceService instances = mock(FlowInstanceService.class);
    private final FlowBundleRegistry bundles = mock(FlowBundleRegistry.class);
    private final ApprovalStepFieldEditGrant grant = new ApprovalStepFieldEditGrant(instances, bundles);

    @BeforeEach
    void setUp() {
        CompiledFlowDefinition definition = new CompiledFlowDefinition();
        definition.setNodeIndex(Map.of(
                "manager", step(Map.of("attachments", FormFieldPermission.EDITABLE,
                        "receipt", FormFieldPermission.REQUIRED, "contract", FormFieldPermission.READONLY)),
                "finance", step(Map.of("invoice", FormFieldPermission.EDITABLE))));
        when(bundles.getByBundleId(BUNDLE)).thenReturn(Optional.of(definition));
    }

    private static CompiledFlowNode step(Map<String, FormFieldPermission> fields) {
        ApprovalNodeConfig config = new ApprovalNodeConfig();
        config.setFormPermissions(fields);
        CompiledFlowNode node = mock(CompiledFlowNode.class);
        when(node.getParsedConfig()).thenReturn(config);
        return node;
    }

    private static PendingApproval waiting(String nodeId, List<String> approvers, List<String> approved) {
        return PendingApproval.builder().nodeId(nodeId).approvers(approvers).approvedActors(approved).build();
    }

    private static FlowExecutionState approval(FlowExecutionStatus status, PendingApproval... steps) {
        FlowExecutionState state = new FlowExecutionState();
        state.setBundleId(BUNDLE);
        state.setStatus(status);
        state.setPendingApprovals(List.of(steps));
        return state;
    }

    private void theRecordsApprovals(FlowExecutionState... approvals) {
        when(instances.recordApprovalStates(MODEL, "42")).thenReturn(List.of(approvals));
    }

    private boolean mayWrite(String fieldName) {
        Context context = new Context();
        context.setUserId(APPROVER);
        return ContextHolder.callWith(context, () -> grant.grants(MODEL, ROW, fieldName));
    }

    @Test
    void theFieldsTheStepHasTheApproverEdit_areTheirs_andNoOthers() {
        theRecordsApprovals(approval(FlowExecutionStatus.WAITING, waiting("manager", List.of("7", "8"), List.of("8"))));

        assertThat(mayWrite("attachments")).isTrue();
        assertThat(mayWrite("receipt")).isTrue();
        assertThat(mayWrite("contract")).isFalse();
        assertThat(mayWrite("notListed")).isFalse();
    }

    @Test
    void onlyWhoTheStepWaitsOn() {
        theRecordsApprovals(approval(FlowExecutionStatus.WAITING, waiting("manager", List.of("8"), List.of())));
        assertThat(mayWrite("attachments")).isFalse();

        // Approved already, the step still waiting on the others.
        theRecordsApprovals(approval(FlowExecutionStatus.WAITING, waiting("manager", List.of("7", "8"), List.of("7"))));
        assertThat(mayWrite("attachments")).isFalse();
    }

    @Test
    void ofStepsWaitingSideBySide_onlyTheFieldsOfTheApproversOwn() {
        theRecordsApprovals(approval(FlowExecutionStatus.WAITING,
                waiting("finance", List.of("8"), List.of()), waiting("manager", List.of("7"), List.of())));

        assertThat(mayWrite("attachments")).isTrue();
        assertThat(mayWrite("invoice")).isFalse();
    }

    @Test
    void anApprovalNoLongerWaiting_letsNobodyWrite_whateverStepItStillNames() {
        for (FlowExecutionStatus status : FlowExecutionStatus.values()) {
            theRecordsApprovals(approval(status, waiting("manager", List.of("7"), List.of())));
            assertThat(mayWrite("attachments")).as(status.name()).isEqualTo(status == FlowExecutionStatus.WAITING);
        }
    }

    @Test
    void aRecordSubmittedAgain_isWrittenThroughTheSubmissionThatWaits() {
        theRecordsApprovals(
                approval(FlowExecutionStatus.WAITING, waiting("manager", List.of("7"), List.of())),
                approval(FlowExecutionStatus.RETURNED));

        assertThat(mayWrite("attachments")).isTrue();
    }

    @Test
    void aRecordNeverSubmitted_letsNobodyWrite() {
        theRecordsApprovals();

        assertThat(mayWrite("attachments")).isFalse();
    }
}
