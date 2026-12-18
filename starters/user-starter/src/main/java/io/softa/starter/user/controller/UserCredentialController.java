package io.softa.starter.user.controller;

import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.softa.framework.base.exception.PermissionException;
import io.softa.framework.web.response.ApiResponse;

/**
 * No endpoint serves {@code UserCredential}, and this class is what makes that so.
 *
 * <p>Spring resolves any {@code /UserCredential/<x>} no controller declares to
 * {@code ModelController}'s templated {@code /{modelName}/<x>}, which serves any registered model to a
 * role granted it — and to a super-admin's permission bypass without one. A password hash is not
 * something to list, export or overwrite from there, so each generic endpoint is declared here and
 * refused. Passwords are set and checked through the sign-in, {@code /me} and account endpoints only.
 */
@Tag(name = "UserCredential")
@RestController
@RequestMapping("/UserCredential")
public class UserCredentialController {

    private static final String NOT_SERVED = "Passwords are not served by the model endpoints.";

    /** The generic model endpoints, refused: see the class comment. Pinned by a test against ModelController. */
    @GetMapping({"/getCopyableFields", "/getCreateAccess", "/getDefaultValues", "/getRelationUnmaskedFields",
            "/getUnmaskedField", "/getUnmaskedFields"})
    public ApiResponse<Void> refuseGenericRead() {
        throw new PermissionException(NOT_SERVED);
    }

    /** The generic model endpoints, refused: see the class comment. Pinned by a test against ModelController. */
    @PostMapping({"/createList", "/createListAndFetch", "/createOne", "/createOneAndFetch",
            "/copyById", "/copyByIdAndFetch", "/copyByIds", "/copyByIdsAndFetch",
            "/count", "/getById", "/getByIds", "/getRecordAccess", "/searchList", "/searchName", "/searchPage", "/searchPivot",
            "/searchRelationPage",
            "/searchSimpleAgg", "/onChange/{fieldName}",
            "/updateByFilter", "/updateList", "/updateListAndFetch", "/updateOne", "/updateOneAndFetch",
            "/deleteById", "/deleteByIds"})
    public ApiResponse<Void> refuseGenericWrite() {
        throw new PermissionException(NOT_SERVED);
    }
}
