package io.softa.starter.flow.dto;

import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import io.softa.starter.flow.enums.FlowDelegationStatus;

/**
 * A delegation rule as the lists show it: its delegator and delegate named, not only their user ids.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "FlowDelegationView")
public class FlowDelegationView {

    @Schema(description = "Rule id")
    private Long id;

    @Schema(description = "The approver whose tasks the rule routes, a user id")
    private String delegatorId;

    @Schema(description = "The delegator's name: their employee name, else their account's preferred name or username")
    private String delegatorName;

    @Schema(description = "Whom the tasks go to, a user id")
    private String delegateId;

    @Schema(description = "The delegate's name, as the delegator's")
    private String delegateName;

    @Schema(description = "Why the tasks are delegated")
    private String reason;

    @Schema(description = "Which tasks: All, Flow or Node")
    private String scope;

    @Schema(description = "The flow, when the scope is flow- or node-specific")
    private String flowId;

    @Schema(description = "The flow's name")
    private String flowName;

    @Schema(description = "The node, when the scope is node-specific")
    private String nodeId;

    @Schema(description = "From when the rule applies; empty from its creation")
    private LocalDateTime startTime;

    @Schema(description = "Until when the rule applies; empty until it is cancelled")
    private LocalDateTime endTime;

    @Schema(description = "Where the rule stands now: Scheduled — its start time ahead; Active — tasks arriving now go "
            + "to the delegate; Ended — its end time passed; Cancelled")
    private FlowDelegationStatus status;

    @Schema(description = "How many tasks the rule has routed")
    private Integer delegatedTaskCount;

    @Schema(description = "When the rule last routed a task")
    private LocalDateTime lastDelegationTime;

    @Schema(description = "When the rule was created")
    private LocalDateTime createdTime;

    @Schema(description = "Who set the rule up, by name: the delegator, or an administrator on their behalf")
    private String createdBy;
}
