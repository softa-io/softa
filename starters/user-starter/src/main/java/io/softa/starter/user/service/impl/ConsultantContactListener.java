package io.softa.starter.user.service.impl;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import io.softa.starter.user.event.LoginEmailChangedEvent;
import io.softa.starter.user.event.LoginMobileChangedEvent;
import io.softa.starter.user.service.ConsultantService;

/**
 * A consultant who changes the mobile or the email of one of their accounts has changed the
 * consultant's: the profile is the master copy, so it takes the value and every other consultant
 * account of theirs follows. Runs inside the change's transaction, like every listener of these
 * events — a refusal here undoes the change that raised it.
 */
@Component
public class ConsultantContactListener {

    @Autowired
    private ConsultantService consultantService;

    @EventListener
    public void onMobileChanged(LoginMobileChangedEvent event) {
        consultantService.adoptMobile(event.accountId(), event.loginMobile());
    }

    @EventListener
    public void onEmailChanged(LoginEmailChangedEvent event) {
        consultantService.adoptEmail(event.accountId(), event.email());
    }
}
