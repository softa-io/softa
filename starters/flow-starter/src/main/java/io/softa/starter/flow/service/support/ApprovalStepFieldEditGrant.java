package io.softa.starter.flow.service.support;

import java.io.Serializable;
import java.util.List;
import org.springframework.stereotype.Component;

import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.orm.service.RecordFieldEditGrant;
import io.softa.starter.flow.runtime.bundle.CompiledFlowDefinition;
import io.softa.starter.flow.runtime.bundle.FlowBundleRegistry;
import io.softa.starter.flow.runtime.engine.FormPermissionService;
import io.softa.starter.flow.runtime.state.FlowExecutionState;
import io.softa.starter.flow.runtime.state.FlowExecutionStatus;
import io.softa.starter.flow.runtime.state.PendingApproval;
import io.softa.starter.flow.service.FlowInstanceService;

/**
 * Lets an approver write the fields their step has them edit, while the step waits on them. The approval writes those
 * fields back past the approver's own permissions on the model, whatever they are; a file for one of them is uploaded
 * before the approval is sent, and is taken on the same terms.
 *
 * <p>The terms are those of the approval itself: the record's approval is waiting, the caller is an approver of a step
 * it waits on and has not approved it yet, and the step marks the field Editable or Required.
 */
@Component
public class ApprovalStepFieldEditGrant implements RecordFieldEditGrant {

    private final FlowInstanceService instanceService;

    private final FlowBundleRegistry bundleRegistry;

    public ApprovalStepFieldEditGrant(FlowInstanceService instanceService, FlowBundleRegistry bundleRegistry) {
        this.instanceService = instanceService;
        this.bundleRegistry = bundleRegistry;
    }

    @Override
    public boolean grants(String modelName, Serializable rowId, String fieldName) {
        Long userId = ContextHolder.getContext().getUserId();
        if (userId == null) {
            return false;
        }
        // Read past the caller's permissions, as every lookup that decides who may act is.
        List<FlowExecutionState> approvals = ContextUtils.withoutPermissionChecks(
                () -> instanceService.recordApprovalStates(modelName, rowId.toString()));
        return approvals.stream()
                .filter(approval -> FlowExecutionStatus.WAITING.equals(approval.getStatus()))
                .anyMatch(approval -> letsEdit(approval, userId.toString(), fieldName));
    }

    /** Whether a step the approval waits on is still the approver's to decide and lets them edit the field. */
    private boolean letsEdit(FlowExecutionState approval, String approverId, String fieldName) {
        List<PendingApproval> steps = approval.getPendingApprovals() == null ? List.of()
                : approval.getPendingApprovals().stream().filter(step -> waitsOn(step, approverId)).toList();
        if (steps.isEmpty()) {
            return false;
        }
        CompiledFlowDefinition definition = bundleRegistry.getByBundleId(approval.getBundleId()).orElse(null);
        return definition != null && steps.stream()
                .map(step -> definition.getNodeIndex().get(step.getNodeId()))
                .anyMatch(node -> FormPermissionService.isEditable(node, fieldName));
    }

    private static boolean waitsOn(PendingApproval step, String approverId) {
        return step.getApprovers() != null && step.getApprovers().contains(approverId)
                && (step.getApprovedActors() == null || !step.getApprovedActors().contains(approverId));
    }
}
