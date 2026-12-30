package io.softa.starter.user.entity;

import org.junit.jupiter.api.Test;

import io.softa.framework.orm.annotation.Field;
import io.softa.framework.orm.enums.FieldType;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The links issued for an account, read through the account. They are {@code UserInvitationService}'s to
 * issue and cancel: a row written through the account would be a password link nobody issued, and an empty
 * list would delete the ones that were.
 */
class AccountInvitationsFieldTest {

    @Test
    void theAccountReadsItsLinksAndNeverWritesThem() throws NoSuchFieldException {
        Field invitations = UserAccount.class.getDeclaredField("invitations").getAnnotation(Field.class);

        assertThat(invitations.fieldType()).containsExactly(FieldType.ONE_TO_MANY);
        assertThat(invitations.relatedModel()).isEqualTo(UserInvitation.class);
        assertThat(invitations.readonly()).isTrue();
    }

    @Test
    void theLinksAreFoundByTheAccountTheyNameAsTheirs() throws NoSuchFieldException {
        String backReference = UserAccount.class.getDeclaredField("invitations").getAnnotation(Field.class).relatedField();

        Field account = UserInvitation.class.getDeclaredField(backReference).getAnnotation(Field.class);
        assertThat(account.fieldType()).containsExactly(FieldType.MANY_TO_ONE);
        assertThat(account.relatedModel()).isEqualTo(UserAccount.class);
    }
}
