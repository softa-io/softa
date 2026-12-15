package io.softa.starter.permission.aspect;

/**
 * Whose rows a {@code @RequirePermission} endpoint checks its ids and filters against
 * ({@code permission.custom-endpoint-scope}).
 *
 * <p>A custom endpoint stands for an action no standard endpoint does — cancel a termination, sign a
 * payslip — so the roles holding a standard action cannot say who may perform it. The roles holding the
 * permission that admitted the request can: the endpoint gate let the request in on one of them. Judged by
 * them, a role that may only view the model no longer lends its rows to another role's custom action.
 *
 * <p>Switching every annotated endpoint over at once changes who may call them, so it goes in two steps:
 * {@link #REPORT} first, to find out who would be refused, then {@link #ENFORCE}.
 */
public enum CustomEndpointScope {

    /** The rows of the roles holding the standard action the annotation names ({@code accessType}). */
    OFF,

    /**
     * As {@link #OFF}, and a warning logged for every call the roles holding the admitting permission would
     * not let through, and for every query whose rows they would bound differently.
     */
    REPORT,

    /** The rows of the roles holding the permission that admitted the request. */
    ENFORCE
}
