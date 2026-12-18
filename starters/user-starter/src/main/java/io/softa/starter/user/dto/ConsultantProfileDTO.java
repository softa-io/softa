package io.softa.starter.user.dto;

import java.time.LocalDate;
import java.util.List;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * What the platform's Consultant Profile form saves.
 *
 * <p>One payload for create and edit, because the form is one form: basic details plus whatever
 * changed in the authorization table. The table arrives as changes rather than as a replacement
 * set — see {@code ConsultantService.applyAuthorizations} for why.
 *
 * <p>One payload and one transaction, because the consultant's details and the grants have to land
 * or fail together: each grant makes an account carrying the mobile and the email in this same
 * payload, and a consultant saved without them is one nobody can sign in as.
 */
@Data
public class ConsultantProfileDTO {

    /** The consultant profile being edited; null creates one. */
    private Long id;

    /**
     * The consultant's name, and its column's width. Checked here so an over-long name is refused by
     * its own name — the column's check answered with the model and column it lands in.
     */
    @NotBlank(message = "Name is required")
    @Size(max = 128, message = "Name must be 128 characters or fewer")
    private String fullName;

    /**
     * Required, like {@link #mobile}: the two things the consultant signs in with — a code to either
     * opens their accounts.
     *
     * <p>Blank answers with the format message rather than a separate "required" one — an empty
     * address is not a valid address, and it is the sentence the form already shows for it.
     */
    @NotBlank(message = "Please enter a valid email address")
    @Email(message = "Please enter a valid email address")
    @Size(max = 256, message = "Email must be 256 characters or fewer")
    private String email;

    @NotBlank(message = "Mobile is required")
    @Size(max = 64, message = "Mobile must be 64 characters or fewer")
    private String mobile;

    /** Defaults to enabled on create — a consultant is made in order to be used. */
    private Boolean active;

    /**
     * What the operator did to the Authorized Tenants table, as changes rather than as a new table.
     *
     * <p>Sending the table whole made every save assert the whole truth, including about rows the
     * operator never touched — so two people with the form open overwrote each other without either
     * of them editing the same thing. Stating only the changes makes "I did not touch this" a thing
     * the payload can express, and an operator who changed nothing then writes nothing.
     */
    @Valid
    private AuthorizationPatch authorizations;

    /**
     * Added, re-dated and revoked grants.
     *
     * <p>The same three operations the generic OneToMany patch takes, in the same shape, so a
     * screen saving a child table does it one way everywhere.
     */
    @Data
    public static class AuthorizationPatch {

        /** Grants the operator added; no id, since the row does not exist yet. */
        @Valid
        private List<AuthorizationRow> create;

        /**
         * Grants whose end date the operator moved, each naming the row by id.
         *
         * <p>Only the date: a grant's tenant is not editable. Moving access from one tenant to
         * another is revoking one grant and adding another, which is what it is — the account in
         * the old tenant has to be closed either way.
         */
        @Valid
        private List<AuthorizationRow> update;

        /** Ids of grants the operator removed from the table. */
        private List<Long> delete;
    }

    /** One row of the Authorized Tenants table. */
    @Data
    public static class AuthorizationRow {

        /** The grant being re-dated; null on a row being added. */
        private Long id;

        @NotNull(message = "Every authorization needs a tenant")
        private Long tenantId;

        /**
         * Last day this grant admits, inclusive — <b>empty means open-ended</b>.
         *
         * <p>Optional, and there is no start date: a grant admits from the moment it is saved. See
         * {@code ConsultantAuthorization.endDate} for why both of those are the way they are.
         *
         * <p>On an {@code update} row this value is the new one whatever it is: empty means the
         * operator cleared the date and the grant is now open-ended, never "leave it alone". The
         * row carries one editable field, so there is nothing for absence to mean.
         */
        private LocalDate endDate;
    }
}
