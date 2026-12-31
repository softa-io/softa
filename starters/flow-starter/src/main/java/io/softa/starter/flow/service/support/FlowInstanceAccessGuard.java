package io.softa.starter.flow.service.support;

import java.io.Serializable;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.base.exception.PermissionException;
import io.softa.framework.base.utils.LambdaUtils;
import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.utils.IdUtils;
import io.softa.starter.flow.entity.FlowApprovalTask;
import io.softa.starter.flow.entity.FlowInstance;
import io.softa.starter.flow.runtime.engine.ApprovalAuditReader;
import io.softa.starter.flow.runtime.engine.FlowParticipants;
import io.softa.starter.flow.runtime.exception.FlowAuthorizationException;
import io.softa.starter.flow.runtime.spi.RecordApprovalViewer;
import io.softa.starter.flow.runtime.state.FlowExecutionState;
import io.softa.starter.flow.service.FlowInstanceService;

/**
 * Who may see a flow instance, a record's approval history, and the record an instance approves.
 *
 * <p>Two grants need no configuration: the initiator sees what they submitted, and the people an
 * instance gives or gave a task to — its approvers, pending or done, CC recipients, the targets of a
 * transfer, a delegation or an added signature, and the pending approvers a termination cleared — see
 * the instances behind their tasks. Together they are the instance's participants ({@link #isParticipant}).
 * Its state and approval history name most of them ({@link FlowParticipants}). An approver whose step
 * closed without them — a termination cleared it, the others' votes carried it — is named only by their
 * task, which stays, closed: the instance's {@code FlowApprovalTask} rows, CC tasks included, are asked
 * whenever the state and history name nobody, in one query however many instances are asked about.
 * Administrative actions make nobody a participant: urging or terminating an instance, or reassigning one
 * of its tasks (the history records the administrator as the transfer's operator), gives the administrator
 * no task.
 *
 * <p>Everyone else goes through the standard role and data-scope configuration: they see an instance
 * when their own permissions let them read its {@code FlowInstance} row (the monitoring console's
 * administrators hold that through their roles) or, for a record's approval, read the record.
 *
 * <p>A record's approval is one, however many times the record was submitted: each submission is an
 * instance of it ({@link #authorizeRecordApprovals}). Whoever sees one submission sees them all — whoever
 * took part in any of them, whoever reads the record, and whoever's roles read any of their
 * {@code FlowInstance} rows.
 *
 * <p>Reading the approved record through its instance ({@link #requireRecordAccess(FlowExecutionState, String)})
 * is narrower. Its participants read it past their own row permissions, field by field as the approval's
 * steps say. Anyone else reads it only when their own permissions read the record, and then
 * through the model's ordinary permission-checked read — exactly what the model's own API would return
 * them, so an approval page shows them the record without the model's menu being theirs. Reading the
 * {@code FlowInstance} row is not enough. A page keyed by the record reads it the same way through the
 * newest of its approvals the caller took part in, whichever is current
 * ({@link #requireRecordAccess(String, String, String)}).
 *
 * <p>Last, an application may let someone else view a record's approval ({@link RecordApprovalViewer}). They see it,
 * and the record through it, as a participant without a step does, and are no participant.
 *
 * <p>Every refusal is a {@link FlowAuthorizationException} (HTTP 403), said to the person refused: it names neither
 * the instance nor the record, which {@code FlowExceptionHandler} logs with the request.
 */
@Component
public class FlowInstanceAccessGuard {

    private static final String FLOW_INSTANCE_MODEL = FlowInstance.class.getSimpleName();

    private static final String INSTANCE_ID_FIELD = LambdaUtils.getAttributeName(FlowInstance::getInstanceId);

    private static final String TASK_MODEL = FlowApprovalTask.class.getSimpleName();

    private static final String TASK_INSTANCE_ID_FIELD = LambdaUtils.getAttributeName(FlowApprovalTask::getInstanceId);

    private final FlowInstanceService instanceService;

    private final ApprovalAuditReader auditReader;

    private final ModelService<Serializable> modelService;

    private final ObjectProvider<RecordApprovalViewer> viewers;

    @SuppressWarnings("unchecked")
    public FlowInstanceAccessGuard(FlowInstanceService instanceService, ApprovalAuditReader auditReader,
                                   ModelService<?> modelService, ObjectProvider<RecordApprovalViewer> viewers) {
        this.instanceService = instanceService;
        this.auditReader = auditReader;
        this.modelService = (ModelService<Serializable>) modelService;
        this.viewers = viewers;
    }

    /**
     * Authorizes a caller to view a business record's approval — every submission of it, each with its steps.
     *
     * <p>They see it when they take part in one of its submissions — submitted it, wait to approve it, acted on it
     * other than as an administrator, were its target ({@link FlowParticipants}), or hold a task of it, an approver it
     * closed without them included — when they can read the record with their own permissions, as anyone who sees a
     * record also sees its approval, when their own permissions read the {@code FlowInstance} row of one of its
     * submissions, as the monitoring console's administrators do, or when the application lets them view it
     * ({@link RecordApprovalViewer}). The submissions and their histories come as they
     * were read for the record's approval; the record, the tasks and the instance rows are asked once each at most,
     * however many submissions, and none once a cheaper check passed.
     *
     * @param modelName   the record's model
     * @param rowId       the record
     * @param approvals   the record's submissions, each with its whole approval history
     * @param requesterId the authenticated caller's user id
     * @throws FlowAuthorizationException if the caller may not see the record's approval
     */
    public void authorizeRecordApprovals(String modelName, String rowId,
                                         List<FlowInstanceService.RecordApproval> approvals, String requesterId) {
        requireAuthenticated(requesterId);
        boolean named = approvals.stream()
                .anyMatch(approval -> FlowParticipants.isParticipant(approval.state(), approval.history(), requesterId));
        if (named || canReadRecord(modelName, rowId)) {
            return;
        }
        List<String> ids = presentIds(approvals.stream().map(approval -> approval.state().getInstanceId()).toList());
        if (!instancesGivingTaskTo(ids, requesterId).isEmpty() || !administrableInstanceIds(ids).isEmpty()
                || letInByApplication(modelName, rowId)) {
            return;
        }
        throw new FlowAuthorizationException("You do not have access to this record's approval.");
    }

    /**
     * Authorizes a caller to preview a business record's approval: they can read the record with their own
     * permissions, or its approval is in progress and they take part in it ({@link #isParticipant}) — an approver or
     * a CC recipient asked to act on it is told it is in progress, as a reader would be, without the record being
     * read past them. Taking part in the record's earlier approvals is not enough: with none in progress the preview
     * is about its next one.
     *
     * @param modelName   the record's model
     * @param rowId       the record
     * @param running     the record's approval in progress, or null when it has none; asked only of an
     *                    authenticated caller who cannot read the record. Its state is checked here as well: a state
     *                    without a status, or one that has ended, is no approval in progress and lets no one in
     * @param requesterId the authenticated caller's user id
     * @return the approval in progress the caller was let in on by taking part in it, or null when they read the
     *         record themselves. A caller let in this way may be told of that approval and nothing else.
     * @throws FlowAuthorizationException if neither holds
     */
    public FlowExecutionState requirePreviewer(String modelName, String rowId, Supplier<FlowExecutionState> running,
                                               String requesterId) {
        requireAuthenticated(requesterId);
        if (canReadRecord(modelName, rowId)) {
            return null;
        }
        FlowExecutionState approval = running.get();
        if (isInProgress(approval) && isParticipant(approval, requesterId)) {
            return approval;
        }
        throw new FlowAuthorizationException(
                "You do not have access to this record, so you cannot preview its approval.");
    }

    private static boolean isInProgress(FlowExecutionState state) {
        return state != null && state.getStatus() != null && !state.getStatus().isTerminal();
    }

    /**
     * Authorizes a caller to view an instance's cross-actor approval data — its task list or its
     * approval records. The rows name some participants already; any other caller is admitted as the
     * initiator, as the holder of a task of the instance — an approver who has not acted yet, or one a
     * termination cleared — or by their roles.
     *
     * @param instanceId          the runtime instance id being queried
     * @param requesterId         the authenticated caller's user id
     * @param participantInResult whether the loaded rows already name the caller as a participant: a task
     *                            of theirs, an approval action they made other than as an administrator (an
     *                            urge, a termination), or one made toward them
     * @throws FlowAuthorizationException if the caller is neither a participant, nor the initiator,
     *                                    nor permitted by their roles
     */
    public void requireInstanceViewer(String instanceId, String requesterId, boolean participantInResult) {
        requireAuthenticated(requesterId);
        if (participantInResult) {
            return;
        }
        Optional<FlowInstance> instance = ContextUtils.withoutPermissionChecks(
                () -> instanceService.findByInstanceId(instanceId));
        if (instance.isPresent() && (requesterId.equals(instance.get().getInitiatorId())
                || holdsTaskIn(Collections.singletonList(instanceId), requesterId)
                || permittedByRoles(instanceId, instance.get().getRecordApproval(),
                        instance.get().getModelName(), instance.get().getRowId())
                || (Boolean.TRUE.equals(instance.get().getRecordApproval())
                        && (seesThroughAnotherSubmission(instance.get().getModelName(), instance.get().getRowId(),
                        instanceId, requesterId)
                        || letInByApplication(instance.get().getModelName(), instance.get().getRowId()))))) {
            return;
        }
        throw new FlowAuthorizationException("You do not have access to this request.");
    }

    /**
     * Authorizes a caller against the full persisted runtime state before detail endpoints expose it: a
     * participant ({@link #isParticipant}), or whoever their roles permit — and, for a submission of a record, whoever
     * sees the record's approval through another of its submissions ({@link #authorizeRecordApprovals}).
     */
    public void requireInstanceViewer(FlowExecutionState state, String requesterId) {
        String instanceId = state == null ? null : state.getInstanceId();
        requireAuthenticated(requesterId);
        if (state != null && (isParticipant(state, requesterId)
                || permittedByRoles(instanceId, state.isRecordApproval(), state.getModelName(), state.getRowId())
                || (state.isRecordApproval()
                        && (seesThroughAnotherSubmission(state.getModelName(), state.getRowId(), instanceId,
                        requesterId)
                        || letInByApplication(state.getModelName(), state.getRowId()))))) {
            return;
        }
        throw new FlowAuthorizationException("You do not have access to this request.");
    }

    /**
     * Whether the caller sees a record's approval through one of its submissions other than {@code instanceId}: they
     * take part in it, or their own permissions read its {@code FlowInstance} row. The submissions are read past the
     * caller's permissions; their histories and tasks only as far as the first that names the caller.
     */
    private boolean seesThroughAnotherSubmission(String modelName, String rowId, String instanceId,
                                                 String requesterId) {
        if (!StringUtils.hasText(modelName) || !StringUtils.hasText(rowId)) {
            return false;
        }
        List<FlowExecutionState> others = ContextUtils.withoutPermissionChecks(
                () -> instanceService.recordApprovalStates(modelName, rowId)).stream()
                .filter(FlowExecutionState::isRecordApproval)
                .filter(approval -> !Objects.equals(approval.getInstanceId(), instanceId))
                .toList();
        return !others.isEmpty() && (newestTakenPartIn(others, requesterId) != null
                || !administrableInstanceIds(others.stream().map(FlowExecutionState::getInstanceId).toList()).isEmpty());
    }

    /**
     * How a caller reads the record an instance approves: see {@link #requireRecordAccess(FlowExecutionState, String)}.
     */
    public enum RecordAccess {

        /**
         * A participant — the initiator or a task holder — or whom the application lets view the approval
         * ({@link RecordApprovalViewer}): past their own row permissions, as the approval's steps show it.
         */
        GRANTED,

        /** Anyone else whose own permissions read the record: the model's ordinary read, nothing more. */
        OWN_PERMISSIONS
    }

    /**
     * Authorizes a caller to read the record an instance approves, and says how. The initiator and the
     * people the instance gives or gave a task to — its participants ({@link #isParticipant}) — read it past
     * their own row permissions ({@link RecordAccess#GRANTED}).
     * Anyone else who can read the record with their own permissions reads it through them
     * ({@link RecordAccess#OWN_PERMISSIONS}) — the instance lends them nothing. Whom the application lets view the
     * approval ({@link RecordApprovalViewer}) reads it as a participant without a step does.
     *
     * <p>Only a record's approval lends its record: its record was submitted, checked with the submitter's
     * own permissions; any other start names its record freely, and must not become a way to read past row
     * permissions — nor a way to learn which record a run they may not see works on.
     *
     * @param state       the instance
     * @param requesterId the authenticated caller's user id
     * @return how the caller reads the record
     * @throws FlowAuthorizationException if the instance is not a record's approval, or the caller is none of these
     */
    public RecordAccess requireRecordAccess(FlowExecutionState state, String requesterId) {
        requireAuthenticated(requesterId);
        if (state != null && !state.isRecordApproval()) {
            throw new FlowAuthorizationException("This instance is not a record's approval: its record is read "
                    + "through the record's own permissions.");
        }
        if (state != null && isParticipant(state, requesterId)) {
            return RecordAccess.GRANTED;
        }
        if (state != null && canReadRecord(state.getModelName(), state.getRowId())) {
            return RecordAccess.OWN_PERMISSIONS;
        }
        if (state != null && letInByApplication(state.getModelName(), state.getRowId())) {
            return RecordAccess.GRANTED;
        }
        throw new FlowAuthorizationException("Only the submitter, the people this request gives a task to and those "
                + "who can read the record can see the record through it.");
    }

    /**
     * How a caller reads a business record through its approvals
     * ({@link #requireRecordAccess(String, String, String)}): {@link RecordAccess#GRANTED} through {@code approval},
     * the newest of them that lends it to them, or {@link RecordAccess#OWN_PERMISSIONS} through none
     * ({@code approval} null). A record without approvals that the application lets the caller view
     * ({@link RecordApprovalViewer}) is {@link RecordAccess#GRANTED} through none.
     */
    public record RecordAdmission(RecordAccess access, FlowExecutionState approval) {
    }

    /**
     * Authorizes a caller to read a business record through its approvals, whichever of them is current, and says
     * how. The record's approvals are walked newest first; the first in which the caller holds the record grant —
     * its initiator or a person it gives or gave a task to, as {@link #requireRecordAccess(FlowExecutionState, String)}
     * rules — lends it to them past their own row permissions, as that instance would
     * ({@link RecordAccess#GRANTED}): an approver it waits on reads the record as their step shows it, someone who took
     * part only in an earlier submission as that one shows it to a participant with no waiting step. Anyone else who
     * can read the record with their own permissions reads it through them ({@link RecordAccess#OWN_PERMISSIONS}) —
     * the way a record never submitted is read here. Whom the application lets view it ({@link RecordApprovalViewer})
     * reads it as a participant without a step does, through the newest approval, or through none when it has none.
     *
     * <p>The approvals are read past the caller's permissions, as every lookup here is: who may read what is decided
     * by the rule above, not by the caller's grants on {@code FlowInstance}. Their states and histories are asked
     * first; then, in one query, the tasks of the approvals newer than the first of them that names the caller — of
     * all of them when none does — since a terminated approval's cleared approver, say, is named by nothing else.
     * Whoever this lends the record to, or lets read it, sees its approval history requireRecordViewer.
     *
     * @param modelName   the record's model
     * @param rowId       the record
     * @param requesterId the authenticated caller's user id
     * @return how the caller reads the record, and through which approval
     * @throws FlowAuthorizationException if the caller took part in none of its approvals, cannot read it and is not
     *                                    let in by the application
     */
    public RecordAdmission requireRecordAccess(String modelName, String rowId, String requesterId) {
        requireAuthenticated(requesterId);
        List<FlowExecutionState> approvals = ContextUtils.withoutPermissionChecks(
                () -> instanceService.recordApprovalStates(modelName, rowId)).stream()
                .filter(FlowExecutionState::isRecordApproval)
                .toList();
        FlowExecutionState lending = newestTakenPartIn(approvals, requesterId);
        if (lending != null) {
            return new RecordAdmission(RecordAccess.GRANTED, lending);
        }
        if (canReadRecord(modelName, rowId)) {
            return new RecordAdmission(RecordAccess.OWN_PERMISSIONS, null);
        }
        if (letInByApplication(modelName, rowId)) {
            return new RecordAdmission(RecordAccess.GRANTED, approvals.isEmpty() ? null : approvals.getFirst());
        }
        throw new FlowAuthorizationException("Only those who took part in an approval of this record and those who "
                + "can read it can see it through its approvals.");
    }

    private static void requireAuthenticated(String requesterId) {
        if (!StringUtils.hasText(requesterId)) {
            throw new FlowAuthorizationException("Authentication is required");
        }
    }

    /**
     * Authorizes an administrator's action on an instance — what the monitoring console does to it: the
     * caller's own permissions let them read its {@code FlowInstance} row, with the data scope of their
     * roles. Taking part in the instance is not enough; the console's actions are not a participant's.
     *
     * @throws FlowAuthorizationException if their permissions do not reach the instance
     */
    public void requireInstanceAdministrator(String instanceId, String requesterId) {
        requireAuthenticated(requesterId);
        if (canReadInstance(instanceId)) {
            return;
        }
        throw new FlowAuthorizationException("You do not have access to administer this instance.");
    }

    /**
     * Whether the user takes part in the instance — the default grants: its initiator, or a person it gives or gave a
     * task to. Its state and approval history are asked first ({@link FlowParticipants}); its tasks, CC tasks and
     * closed ones included, only when they name nobody, since an approver whose step closed without them is named by
     * nothing else. Read past the caller's permissions, as every lookup here is. Who may comment on an instance
     * follows the same rule.
     *
     * @param state  the instance
     * @param userId the user
     */
    public boolean isParticipant(FlowExecutionState state, String userId) {
        return namedByInstance(state, userId)
                || holdsTaskIn(Collections.singletonList(state == null ? null : state.getInstanceId()), userId);
    }

    /**
     * Whether the instance's state and approval history name the user a participant: no query of its tasks, and none of
     * its history when the state already names them — its initiator, an approver of the step it waits on.
     */
    private boolean namedByInstance(FlowExecutionState state, String userId) {
        return FlowParticipants.namedByState(state, userId)
                || FlowParticipants.isParticipant(state, auditReader.fullHistory(state), userId);
    }

    /**
     * Of a record's approvals, newest first, the newest the user takes part in, or null. Their states and histories
     * are walked newest first until one names the user; the approvals newer than that one may still have given the
     * user a task since closed, and their tasks are asked in one query — none when the newest names the user.
     */
    private FlowExecutionState newestTakenPartIn(List<FlowExecutionState> approvals, String userId) {
        int named = 0;
        while (named < approvals.size() && !namedByInstance(approvals.get(named), userId)) {
            named++;
        }
        List<FlowExecutionState> newer = approvals.subList(0, named);
        Set<String> withTask = instancesGivingTaskTo(
                newer.stream().map(FlowExecutionState::getInstanceId).toList(), userId);
        for (FlowExecutionState approval : newer) {
            if (withTask.contains(approval.getInstanceId())) {
                return approval;
            }
        }
        return named < approvals.size() ? approvals.get(named) : null;
    }

    /**
     * Whether any of these instances gives or gave the user a task: an approval task, open or closed, or a CC. One
     * query however many instances; none for no instance.
     */
    private boolean holdsTaskIn(Collection<String> instanceIds, String userId) {
        List<String> ids = presentIds(instanceIds);
        if (ids.isEmpty() || !StringUtils.hasText(userId)) {
            return false;
        }
        return ContextUtils.withoutPermissionChecks(() -> modelService.count(TASK_MODEL, taskFilters(ids, userId))) > 0;
    }

    /** Of these instances, the ones that give or gave the user a task. One query however many; none for no instance. */
    private Set<String> instancesGivingTaskTo(Collection<String> instanceIds, String userId) {
        List<String> ids = presentIds(instanceIds);
        if (ids.isEmpty() || !StringUtils.hasText(userId)) {
            return Set.of();
        }
        FlexQuery query = new FlexQuery(taskFilters(ids, userId));
        query.setFields(List.of(TASK_INSTANCE_ID_FIELD));
        return ContextUtils.withoutPermissionChecks(() -> modelService.searchList(TASK_MODEL, query)).stream()
                .map(row -> Objects.toString(row.get(TASK_INSTANCE_ID_FIELD), null))
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    /** The user's tasks on these instances, whatever their type and status. */
    private static Filters taskFilters(List<String> instanceIds, String userId) {
        return new Filters()
                .in(FlowApprovalTask::getInstanceId, instanceIds)
                .eq(FlowApprovalTask::getAssigneeId, userId);
    }

    private static List<String> presentIds(Collection<String> instanceIds) {
        return instanceIds.stream().filter(StringUtils::hasText).distinct().toList();
    }

    /**
     * The standard permissions: the caller's roles let them read the instance's row, or — for a
     * record's approval — the record itself.
     */
    private boolean permittedByRoles(String instanceId, Boolean recordApproval, String modelName, String rowId) {
        return canReadInstance(instanceId)
                || (Boolean.TRUE.equals(recordApproval) && canReadRecord(modelName, rowId));
    }

    /**
     * Of these instances, the ones the caller may administer: those whose FlowInstance row their own permissions
     * read — the monitoring console's data scope. One query however many.
     */
    public Set<String> administrableInstanceIds(Collection<String> instanceIds) {
        if (instanceIds == null || instanceIds.isEmpty()) {
            return Set.of();
        }
        FlexQuery query = new FlexQuery(new Filters().in(FlowInstance::getInstanceId, List.copyOf(instanceIds)));
        query.setFields(List.of(INSTANCE_ID_FIELD));
        try {
            return modelService.searchList(FLOW_INSTANCE_MODEL, query).stream()
                    .map(row -> Objects.toString(row.get(INSTANCE_ID_FIELD), null))
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());
        } catch (PermissionException e) {
            return Set.of();
        }
    }

    private boolean canReadInstance(String instanceId) {
        if (!StringUtils.hasText(instanceId)) {
            return false;
        }
        try {
            return modelService.count(FLOW_INSTANCE_MODEL, new Filters().eq(FlowInstance::getInstanceId, instanceId)) > 0;
        } catch (PermissionException e) {
            return false;
        }
    }

    /** Whether the application lets the caller view the approval of this record: asked once every other rule refused. */
    private boolean letInByApplication(String modelName, String rowId) {
        if (!StringUtils.hasText(modelName) || !StringUtils.hasText(rowId)) {
            return false;
        }
        try {
            return viewers.orderedStream().anyMatch(viewer -> viewer.mayView(modelName, rowId));
        } catch (PermissionException e) {
            return false;
        }
    }

    /** Whether the caller can read the record under their own row scope. */
    private boolean canReadRecord(String modelName, String rowId) {
        if (!StringUtils.hasText(modelName) || !StringUtils.hasText(rowId) || !ModelManager.existModel(modelName)) {
            return false;
        }
        try {
            return modelService.getById(modelName, IdUtils.formatId(modelName, rowId), List.of(ModelConstant.ID))
                    .isPresent();
        } catch (PermissionException e) {
            // No access to the model at all.
            return false;
        }
    }

}
