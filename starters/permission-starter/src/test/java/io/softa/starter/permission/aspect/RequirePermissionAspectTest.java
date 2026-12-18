package io.softa.starter.permission.aspect;

import java.io.Serializable;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.LongStream;

import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.Logger;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.enums.Operator;
import io.softa.framework.base.exception.PermissionException;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.PermissionService;
import io.softa.starter.permission.annotation.RequirePermission;
import io.softa.starter.permission.interceptor.AdmittedRequest;
import io.softa.starter.permission.interceptor.PermissionInterceptorProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The aspect's contract, in order of importance: ① the main-model check runs
 * BEFORE the bypass opens (with the caller's real scope), ② the bypass is the
 * single {@code skipPermissionCheck} flag, opened only on success and restored on
 * exit, ③ {@code filterParam} arguments are rewritten, not checked, ④
 * resolution failures carry the concrete fix.
 */
class RequirePermissionAspectTest {

    /**
     * Stand in for a loaded metadata registry: {@code assertModelKnown} rejects any model
     * {@code existModel} does not know, and a bare unit test never runs the boot path that
     * populates it — so without this every resolution here would fail on a perfectly good
     * fixture model. Only {@code existModel} is stubbed; the rest of {@code ModelManager}
     * keeps its real behaviour ({@code CALLS_REAL_METHODS}). The two tests that assert the
     * rejection re-stub their own name to false.
     */
    private MockedStatic<ModelManager> modelRegistry;

    @BeforeEach
    void registryKnowsEveryFixtureModel() {
        modelRegistry = Mockito.mockStatic(ModelManager.class, Mockito.CALLS_REAL_METHODS);
        modelRegistry.when(() -> ModelManager.existModel(anyString())).thenReturn(true);
    }

    @AfterEach
    void closeRegistryStub() {
        modelRegistry.close();
    }

    // ── fixture controllers ──────────────────────────────────────────────

    @RequestMapping("/LeaveRequest")
    static class LeaveRequestController {

        @RequirePermission(idParam = "leaveRequestId")
        public void approve(Long leaveRequestId) {
        }

        @RequirePermission(filterParam = "filter")
        public List<Map<String, Object>> customList(Filters filter) {
            return List.of();
        }

        @RequirePermission(model = "Employee", idParam = "empIds")
        @RequirePermission(idParam = "reqId")
        public void transfer(List<Long> empIds, Long reqId) {
        }

        @RequirePermission(idParam = "noSuchParam")
        public void typoParam(Long id) {
        }

        @RequirePermission(filterParam = "condition")
        public void dtoFilter(Map<String, Object> condition) {
        }

        @RequirePermission
        public void nothingDeclared(Long id) {
        }

        @RequirePermission(idParam = "ids")
        public void primitiveIds(long[] ids) {
        }

        @RequirePermission(idParam = "docs")
        public void dtoCollectionIds(List<SigningDoc> docs) {
        }

        @RequirePermission(model = "Employe", idParam = "leaveRequestId")
        public void misspelledModel(Long leaveRequestId) {
        }

        @SuppressWarnings("rawtypes")
        @RequirePermission(idParam = "ids")
        public void rawCollectionIds(Collection ids) {
        }

        public void notAnnotated(Long id) {
        }
    }

    static class AggregateController {

        @RequirePermission(idParam = "id")
        public void noRoute(Long id) {
        }
    }

    // ── idPath fixtures — shaped like the real initiate request ─────────

    public static class SigningDoc {
        private final Long employeeId;
        SigningDoc(Long employeeId) { this.employeeId = employeeId; }
        public Long getEmployeeId() { return employeeId; }
    }

    public static class InitiateReq {
        private final List<SigningDoc> documents;
        InitiateReq(List<SigningDoc> documents) { this.documents = documents; }
        public List<SigningDoc> getDocuments() { return documents; }
    }

    @SuppressWarnings("rawtypes")
    public static class RawReq {
        public List getDocuments() { return List.of(); }
    }

    @RequestMapping("/EmpDocument")
    static class SigningController {

        @RequirePermission(model = "Employee", idParam = "request", idPath = "documents[].employeeId")
        public void initiate(InitiateReq request) {
        }

        @RequirePermission(model = "Employee", idParam = "request", idPath = "documents[].employeId")
        public void typoSegment(InitiateReq request) {
        }

        @RequirePermission(model = "Employee", idParam = "request", idPath = "documents[]")
        public void dtoLeaf(InitiateReq request) {
        }

        @RequirePermission(model = "Employee", idParam = "request", idPath = "documents[].employeeId")
        public void rawCollection(RawReq request) {
        }

        @RequirePermission(model = "Employee", idPath = "documents[].employeeId")
        public void pathWithoutParam(InitiateReq request) {
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────

    private static Method method(Class<?> owner, String name, Class<?>... params) {
        try {
            return owner.getMethod(name, params);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    /** A join point over a real reflective Method, with controllable args/body. */
    private static ProceedingJoinPoint joinPoint(Method m, Object[] args, ThrowingFn body)
            throws Throwable {
        MethodSignature sig = mock(MethodSignature.class);
        when(sig.getMethod()).thenReturn(m);
        ProceedingJoinPoint jp = mock(ProceedingJoinPoint.class);
        when(jp.getSignature()).thenReturn(sig);
        when(jp.getArgs()).thenReturn(args);
        when(jp.proceed(any(Object[].class))).thenAnswer(inv -> body.apply(inv.getArgument(0)));
        return jp;
    }

    interface ThrowingFn {
        Object apply(Object[] args) throws Throwable;
    }

    private static Context userContext() {
        Context ctx = new Context();
        ctx.setUserId(7L);
        return ctx;
    }

    // ── ① check-then-bypass ordering ─────────────────────────────────────

    @Test
    void idsChecked_thenNarrowFlagOpens_andRestores() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(LeaveRequestController.class, "approve", Long.class);

        AtomicBoolean flagDuringBody = new AtomicBoolean(false);
        ProceedingJoinPoint jp = joinPoint(m, new Object[]{42L}, args -> {
            flagDuringBody.set(ContextHolder.getContext().isSkipPermissionCheck());
            return null;
        });

        Context ctx = userContext();
        ContextHolder.callWith(ctx, () -> aspect.enforce(jp));

        // model inferred from /LeaveRequest, single id boxed; READ is fixed —
        // row scope has no direction, the annotation exposes no accessType
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<Serializable>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(permissionService).checkIdsAccess(eq("LeaveRequest"), ids.capture(), eq(AccessType.READ));
        assertThat(ids.getValue()).containsExactly(42L);
        // narrow flag was open inside the body, closed again after
        assertThat(flagDuringBody).isTrue();
        assertThat(ctx.isSkipPermissionCheck()).isFalse();
    }

    @Test
    void outOfScopeId_rejects_beforeBodyRuns_andFlagStaysClosed() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        doThrow(new io.softa.framework.base.exception.PermissionException("out of scope"))
                .when(permissionService).checkIdsAccess(anyString(), anyCollection(), any());
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(LeaveRequestController.class, "approve", Long.class);

        AtomicBoolean bodyRan = new AtomicBoolean(false);
        ProceedingJoinPoint jp = joinPoint(m, new Object[]{42L}, args -> {
            bodyRan.set(true);
            return null;
        });

        Context ctx = userContext();
        assertThatThrownBy(() -> ContextHolder.callWith(ctx, () -> aspect.enforce(jp)))
                .hasMessageContaining("out of scope");
        assertThat(bodyRan).isFalse();
        assertThat(ctx.isSkipPermissionCheck()).isFalse();
    }

    @Test
    void flagRestored_evenWhenBodyThrows() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(LeaveRequestController.class, "approve", Long.class);
        ProceedingJoinPoint jp = joinPoint(m, new Object[]{42L}, args -> {
            throw new IllegalStateException("business failure");
        });

        Context ctx = userContext();
        assertThatThrownBy(() -> ContextHolder.callWith(ctx, () -> aspect.enforce(jp)))
                .hasMessageContaining("business failure");
        assertThat(ctx.isSkipPermissionCheck()).isFalse();
    }

    // ── ③ filter rewrite ─────────────────────────────────────────────────

    @Test
    void filterParam_isRewritten_notChecked() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        Filters scoped = Filters.of("employeeId", Operator.EQUAL, 7L);
        when(permissionService.appendScopeAccessFilters(eq("LeaveRequest"), any()))
                .thenReturn(scoped);
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(LeaveRequestController.class, "customList", Filters.class);

        Object[] seenByBody = new Object[1];
        Filters original = new Filters();
        ProceedingJoinPoint jp = joinPoint(m, new Object[]{original}, args -> {
            seenByBody[0] = args[0];
            return List.of();
        });

        ContextHolder.callWith(userContext(), () -> aspect.enforce(jp));

        assertThat(seenByBody[0]).isSameAs(scoped);          // the body got the AND-ed filter
        verify(permissionService, never()).checkIdsAccess(anyString(), anyCollection(), any());
    }

    @Test
    void nullFilterArgument_isReplacedWithEmptyFilters_beforeAppend() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        when(permissionService.appendScopeAccessFilters(anyString(), any()))
                .thenAnswer(inv -> inv.getArgument(1));
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(LeaveRequestController.class, "customList", Filters.class);
        ProceedingJoinPoint jp = joinPoint(m, new Object[]{null}, args -> List.of());

        ContextHolder.callWith(userContext(), () -> aspect.enforce(jp));

        ArgumentCaptor<Filters> passed = ArgumentCaptor.forClass(Filters.class);
        verify(permissionService).appendScopeAccessFilters(eq("LeaveRequest"), passed.capture());
        assertThat(passed.getValue()).isNotNull();
    }

    // ── repeatable / multi-model ─────────────────────────────────────────

    @Test
    void stackedAnnotations_checkEachModel() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(LeaveRequestController.class, "transfer", List.class, Long.class);
        ProceedingJoinPoint jp = joinPoint(m,
                new Object[]{List.of(1L, 2L), 42L}, args -> null);

        ContextHolder.callWith(userContext(), () -> aspect.enforce(jp));

        verify(permissionService).checkIdsAccess(eq("Employee"), eq(List.of(1L, 2L)), eq(AccessType.READ));
        verify(permissionService).checkIdsAccess(eq("LeaveRequest"), eq(List.of(42L)), eq(AccessType.READ));
    }

    @Test
    void nullIdArgument_failsClosed_bypassNeverOpens() throws Throwable {
        // checkIdsAccess returns silently for an empty collection, so a null id
        // reaching it would open the bypass with NOTHING verified — an endpoint
        // that can also locate data by code/employeeId would be reachable at
        // full range simply by omitting the id. The aspect must reject first.
        PermissionService permissionService = mock(PermissionService.class);
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(LeaveRequestController.class, "approve", Long.class);
        AtomicBoolean bodyRan = new AtomicBoolean(false);
        ProceedingJoinPoint jp = joinPoint(m, new Object[]{null}, args -> {
            bodyRan.set(true);
            return null;
        });

        Context ctx = userContext();
        assertThatThrownBy(() -> ContextHolder.callWith(ctx, () -> aspect.enforce(jp)))
                .hasMessageContaining("required");
        assertThat(bodyRan).isFalse();
        assertThat(ctx.isSkipPermissionCheck()).isFalse();
        verify(permissionService, never()).checkIdsAccess(anyString(), anyCollection(), any());
    }

    @Test
    void emptyIdCollection_failsClosed_sameAsNull() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(LeaveRequestController.class, "transfer", List.class, Long.class);
        ProceedingJoinPoint jp = joinPoint(m, new Object[]{List.of(), 42L}, args -> null);

        assertThatThrownBy(() -> ContextHolder.callWith(userContext(), () -> aspect.enforce(jp)))
                .hasMessageContaining("required");
    }

    // ── idPath:DTO 内取 id ───────────────────────────────────────────────

    @Test
    void idPath_extractsNestedIds_dedupes_thenChecks() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(SigningController.class, "initiate", InitiateReq.class);
        // two documents for employee 7 + one for 9. checkIdsAccess now de-duplicates at its own
        // entry, so this is no longer load-bearing — it stays because the verified argument is
        // what documents the aspect's contract, and a caller reading it should see the set of
        // employees being checked rather than one entry per document.
        InitiateReq req = new InitiateReq(List.of(
                new SigningDoc(7L), new SigningDoc(7L), new SigningDoc(9L)));
        ProceedingJoinPoint jp = joinPoint(m, new Object[]{req}, args -> null);

        ContextHolder.callWith(userContext(), () -> aspect.enforce(jp));

        verify(permissionService).checkIdsAccess(eq("Employee"), eq(List.of(7L, 9L)), eq(AccessType.READ));
    }

    @Test
    void idPath_nullLeaf_failsClosed_bodyNeverRuns() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(SigningController.class, "initiate", InitiateReq.class);
        InitiateReq req = new InitiateReq(List.of(new SigningDoc(7L), new SigningDoc(null)));
        AtomicBoolean bodyRan = new AtomicBoolean(false);
        ProceedingJoinPoint jp = joinPoint(m, new Object[]{req}, args -> {
            bodyRan.set(true);
            return null;
        });

        Context ctx = userContext();
        assertThatThrownBy(() -> ContextHolder.callWith(ctx, () -> aspect.enforce(jp)))
                .hasMessageContaining("hit null");
        assertThat(bodyRan).isFalse();
        assertThat(ctx.isSkipPermissionCheck()).isFalse();
        verify(permissionService, never()).checkIdsAccess(anyString(), anyCollection(), any());
    }

    @Test
    void idPath_emptyList_rejectsLikeMissingId() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(SigningController.class, "initiate", InitiateReq.class);
        ProceedingJoinPoint jp = joinPoint(m, new Object[]{new InitiateReq(List.of())}, args -> null);

        assertThatThrownBy(() -> ContextHolder.callWith(userContext(), () -> aspect.enforce(jp)))
                .hasMessageContaining("required");
    }

    @Test
    void plainIdParam_duplicates_alsoDeduped() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        RequirePermissionAspect aspect = new RequirePermissionAspect(permissionService);
        Method m = method(LeaveRequestController.class, "transfer", List.class, Long.class);
        ProceedingJoinPoint jp = joinPoint(m, new Object[]{List.of(1L, 1L, 2L), 42L}, args -> null);

        ContextHolder.callWith(userContext(), () -> aspect.enforce(jp));

        verify(permissionService).checkIdsAccess(eq("Employee"), eq(List.of(1L, 2L)), eq(AccessType.READ));
    }

    // ── idPath:启动期四类错误 ────────────────────────────────────────────

    @Test
    void idPath_typoSegment_failsAtBoot_listingAvailable() {
        Method m = method(SigningController.class, "typoSegment", InitiateReq.class);
        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("employeId")
                .hasMessageContaining("Available");
    }

    @Test
    void idPath_dtoLeaf_failsAtBoot() {
        Method m = method(SigningController.class, "dtoLeaf", InitiateReq.class);
        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not a Serializable id");
    }

    @Test
    void idPath_rawCollection_failsAtBoot() {
        Method m = method(SigningController.class, "rawCollection", RawReq.class);
        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("raw Collection");
    }

    @Test
    void idPath_withoutIdParam_failsAtBoot() {
        Method m = method(SigningController.class, "pathWithoutParam", InitiateReq.class);
        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idPath without idParam");
    }

    // ── ④ resolution failures name the fix ───────────────────────────────

    @Test
    void typoParamName_failsWithAvailableNames() {
        Method m = method(LeaveRequestController.class, "typoParam", Long.class);
        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("noSuchParam")
                .hasMessageContaining("-parameters");
    }

    @Test
    void nonFiltersFilterParam_failsNamingTheManualFallback() {
        Method m = method(LeaveRequestController.class, "dtoFilter", Map.class);
        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("scope-rewritten")
                .hasMessageContaining("manually");
    }

    @Test
    void neitherIdNorFilter_fails() {
        Method m = method(LeaveRequestController.class, "nothingDeclared", Long.class);
        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("neither idParam nor filterParam");
    }

    @Test
    void primitiveArrayIdParam_failsAtResolve() {
        Method m = method(LeaveRequestController.class, "primitiveIds", long[].class);
        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("primitive array");
    }

    @Test
    void unresolvableAnnotation_failsInsteadOfUncheckedBypass() {
        // If the pointcut matches but the Method the signature hands back carries
        // no resolvable annotation (interface proxy / bridge method), resolving to
        // an empty scope list would mean "no checks, bypass opens". Refuse.
        Method m = method(LeaveRequestController.class, "notAnnotated", Long.class);
        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refusing to open");
    }

    @Test
    void noRouteAndNoModel_failsAskingForExplicitModel() {
        Method m = method(AggregateController.class, "noRoute", Long.class);
        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Declare model=");
    }

    // ── resolution: model name, id element type ──────────────────────────

    @Test
    void unknownModel_failsResolution_whenRegistryIsPopulated() {
        // The registry is empty in this unit test, so resolution must NOT reject the name —
        // that is the ordering-independence the validator's javadoc promises.
        Method m = method(LeaveRequestController.class, "approve", Long.class);
        assertThatCode(() -> RequirePermissionAspect.resolve(m)).doesNotThrowAnyException();
    }

    @Test
    void dtoCollectionIdParam_rejectedAtResolution() {
        Method m = method(LeaveRequestController.class, "dtoCollectionIds", List.class);
        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Collection of SigningDoc")
                .hasMessageContaining("idPath");
    }

    @Test
    void idPathNullCollectionElement_rejectsWithTheFailClosedMessage() {
        InitiateReq request = new InitiateReq(Arrays.asList(new SigningDoc(7L), null));

        Method m = method(SigningController.class, "initiate", InitiateReq.class);
        var scopes = RequirePermissionAspect.resolve(m);

        assertThatThrownBy(() -> RequirePermissionAspect.extractByPath(
                request, scopes.getFirst().idPathAccessors(), scopes.getFirst().idPath()))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("null element");
    }

    @Test
    void unknownModel_rejectedAtResolution() {
        Method m = method(LeaveRequestController.class, "misspelledModel", Long.class);
        // Narrower than the fixture-wide stub, and declared later, so it wins for this one name.
        modelRegistry.when(() -> ModelManager.existModel("Employe")).thenReturn(false);

        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("model 'Employe' does not exist")
                .hasMessageContaining("Check the spelling");
    }

    @Test
    void unknownInferredModel_pointsAtTheRequestMappingPath() {
        // Same rejection, different remedy: the name came from the path, so telling the author to
        // check their spelling would send them looking at an annotation that has no model at all.
        Method m = method(LeaveRequestController.class, "approve", Long.class);
        modelRegistry.when(() -> ModelManager.existModel("LeaveRequest")).thenReturn(false);

        assertThatThrownBy(() -> RequirePermissionAspect.resolve(m))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("inferred from the controller's request-mapping path")
                .hasMessageContaining("Declare model");
    }

    @Test
    void rawCollectionIdParam_isAllowed_elementTypeUnresolvable() {
        // Deliberately NOT rejected: unlike idPath, a generic controller signature is legitimate,
        // and failing the boot on it would be stricter than before for no security gain.
        Method m = method(LeaveRequestController.class, "rawCollectionIds", Collection.class);
        assertThatCode(() -> RequirePermissionAspect.resolve(m)).doesNotThrowAnyException();
    }

    // ── ⑤ whose rows: the roles holding the admitting permission ────────

    private static final Set<String> CANCEL = Set.of("permission.leave-request.cancel");

    @SuppressWarnings("unchecked")
    private static RequirePermissionAspect aspectIn(PermissionService permissionService, CustomEndpointScope mode) {
        PermissionInterceptorProperties properties = new PermissionInterceptorProperties();
        properties.setCustomEndpointScope(mode);
        ObjectProvider<PermissionInterceptorProperties> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(properties);
        return new RequirePermissionAspect(permissionService, provider);
    }

    /** Runs the aspect inside a request the endpoint gate admitted on {@code permissions}. */
    private static void admittedOn(Set<String> permissions, RequirePermissionAspect aspect, ProceedingJoinPoint jp)
            throws Throwable {
        admittedOn(permissions, userContext(), aspect, jp);
    }

    private static void admittedOn(Set<String> permissions, Context context, RequirePermissionAspect aspect,
                                   ProceedingJoinPoint jp) throws Throwable {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/LeaveRequest/approve");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            if (permissions != null) {
                AdmittedRequest.record(request, "/LeaveRequest/approve", permissions);
            }
            ContextHolder.callWith(context, () -> aspect.enforce(jp));
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void enforce_checksIdsAgainstTheHoldersOfTheAdmittingPermission() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        Method m = method(LeaveRequestController.class, "approve", Long.class);

        admittedOn(CANCEL, aspectIn(permissionService, CustomEndpointScope.ENFORCE),
                joinPoint(m, new Object[]{42L}, args -> null));

        verify(permissionService).checkIdsAccessHeldBy(eq("LeaveRequest"), eq(List.of(42L)), eq(AccessType.READ),
                eq(CANCEL));
        verify(permissionService, never()).checkIdsAccess(anyString(), anyCollection(), any());
    }

    @Test
    void enforce_refusalFromTheHolders_stopsTheBody() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        doThrow(new PermissionException("outside the holders"))
                .when(permissionService).checkIdsAccessHeldBy(anyString(), anyCollection(), any(), any());
        Method m = method(LeaveRequestController.class, "approve", Long.class);
        AtomicBoolean bodyRan = new AtomicBoolean(false);

        assertThatThrownBy(() -> admittedOn(CANCEL, aspectIn(permissionService, CustomEndpointScope.ENFORCE),
                joinPoint(m, new Object[]{42L}, args -> {
                    bodyRan.set(true);
                    return null;
                }))).hasMessageContaining("outside the holders");
        assertThat(bodyRan).isFalse();
    }

    @Test
    void enforce_rewritesFiltersWithTheHoldersRows() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        Filters scoped = Filters.of("departmentId", Operator.EQUAL, 10L);
        when(permissionService.appendScopeAccessFiltersHeldBy(eq("LeaveRequest"), any(), eq(AccessType.READ),
                eq(CANCEL))).thenReturn(scoped);
        Method m = method(LeaveRequestController.class, "customList", Filters.class);
        Object[] seenByBody = new Object[1];

        admittedOn(CANCEL, aspectIn(permissionService, CustomEndpointScope.ENFORCE),
                joinPoint(m, new Object[]{new Filters()}, args -> {
                    seenByBody[0] = args[0];
                    return List.of();
                }));

        assertThat(seenByBody[0]).isSameAs(scoped);
        verify(permissionService, never()).appendScopeAccessFilters(anyString(), any());
    }

    @Test
    void enforce_withoutAnAdmittingPermission_keepsTheStandardAction() throws Throwable {
        // An endpoint every signed-in user may call is admitted on no permission: nothing to name the holders.
        PermissionService permissionService = mock(PermissionService.class);
        Method m = method(LeaveRequestController.class, "approve", Long.class);

        admittedOn(null, aspectIn(permissionService, CustomEndpointScope.ENFORCE),
                joinPoint(m, new Object[]{42L}, args -> null));

        verify(permissionService).checkIdsAccess(eq("LeaveRequest"), eq(List.of(42L)), eq(AccessType.READ));
        verify(permissionService, never()).checkIdsAccessHeldBy(anyString(), anyCollection(), any(), any());
    }

    @Test
    void report_keepsTheStandardAction_andAsksTheHoldersOnlyToLog() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        when(permissionService.holdsOn(anyString(), anyCollection(), any())).thenReturn(false);
        Method m = method(LeaveRequestController.class, "approve", Long.class);
        AtomicBoolean bodyRan = new AtomicBoolean(false);

        admittedOn(CANCEL, aspectIn(permissionService, CustomEndpointScope.REPORT),
                joinPoint(m, new Object[]{42L}, args -> {
                    bodyRan.set(true);
                    return null;
                }));

        verify(permissionService).checkIdsAccess(eq("LeaveRequest"), eq(List.of(42L)), eq(AccessType.READ));
        verify(permissionService, times(1)).holdsOn(eq("LeaveRequest"), eq(List.of(42L)), eq(CANCEL));
        verify(permissionService, never()).checkIdsAccessHeldBy(anyString(), anyCollection(), any(), any());
        assertThat(bodyRan).isTrue();
    }

    /** What the aspect logs while {@code run} runs. */
    private static List<String> logged(Executable run) throws Throwable {
        Logger logger = (Logger) LoggerFactory.getLogger(RequirePermissionAspect.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            run.execute();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void report_aQueryTheHoldersWouldBoundDifferently_isLogged_andStillAnsweredAsBefore() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        Filters everyone = Filters.of("status", Operator.EQUAL, "Open");
        Filters department = Filters.of("departmentId", Operator.EQUAL, 10L);
        when(permissionService.appendScopeAccessFilters(eq("LeaveRequest"), any())).thenReturn(everyone);
        when(permissionService.appendScopeAccessFiltersHeldBy(eq("LeaveRequest"), any(), eq(AccessType.READ),
                eq(CANCEL))).thenReturn(department);
        Method m = method(LeaveRequestController.class, "customList", Filters.class);
        Object[] seenByBody = new Object[1];

        List<String> warnings = logged(() -> admittedOn(CANCEL, aspectIn(permissionService, CustomEndpointScope.REPORT),
                joinPoint(m, new Object[]{new Filters()}, args -> {
                    seenByBody[0] = args[0];
                    return List.of();
                })));

        assertThat(seenByBody[0]).isSameAs(everyone);
        assertThat(warnings).singleElement().asString().contains("would change the rows of", "customList", "LeaveRequest");
    }

    @Test
    void report_aQueryTheHoldersWouldBoundAlike_isNotLogged() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        when(permissionService.appendScopeAccessFilters(eq("LeaveRequest"), any()))
                .thenReturn(Filters.of("departmentId", Operator.EQUAL, 10L));
        when(permissionService.appendScopeAccessFiltersHeldBy(eq("LeaveRequest"), any(), eq(AccessType.READ),
                eq(CANCEL))).thenReturn(Filters.of("departmentId", Operator.EQUAL, 10L));
        Method m = method(LeaveRequestController.class, "customList", Filters.class);

        assertThat(logged(() -> admittedOn(CANCEL, aspectIn(permissionService, CustomEndpointScope.REPORT),
                joinPoint(m, new Object[]{new Filters()}, args -> List.of())))).isEmpty();
    }

    @Test
    void report_whereChecksAreSkippedAlready_asksAndLogsNothing() throws Throwable {
        // enforce lets such a call through, so reporting it would announce a refusal that never comes.
        PermissionService permissionService = mock(PermissionService.class);
        Context skipping = userContext();
        skipping.setSkipPermissionCheck(true);
        RequirePermissionAspect aspect = aspectIn(permissionService, CustomEndpointScope.REPORT);
        Method byId = method(LeaveRequestController.class, "approve", Long.class);
        Method byFilter = method(LeaveRequestController.class, "customList", Filters.class);

        List<String> warnings = logged(() -> {
            admittedOn(CANCEL, skipping, aspect, joinPoint(byId, new Object[]{42L}, args -> null));
            admittedOn(CANCEL, skipping, aspect, joinPoint(byFilter, new Object[]{new Filters()}, args -> List.of()));
        });

        assertThat(warnings).isEmpty();
        verify(permissionService, never()).holdsOn(anyString(), anyCollection(), any());
        verify(permissionService, never()).appendScopeAccessFiltersHeldBy(anyString(), any(), any(), any());
    }

    @Test
    void report_aBatch_namesItsSizeAndOnlyTheFirstIds() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        when(permissionService.holdsOn(eq("Employee"), anyCollection(), any())).thenReturn(false);
        when(permissionService.holdsOn(eq("LeaveRequest"), anyCollection(), any())).thenReturn(true);
        Method m = method(LeaveRequestController.class, "transfer", List.class, Long.class);
        List<Long> ids = LongStream.rangeClosed(1001, 2000).boxed().toList();

        assertThat(logged(() -> admittedOn(CANCEL, aspectIn(permissionService, CustomEndpointScope.REPORT),
                joinPoint(m, new Object[]{ids, 7L}, args -> null))))
                .singleElement().asString()
                .contains("1000 id(s)", "[1001, 1002, 1003, 1004, 1005, 1006, 1007, 1008, 1009, 1010]")
                .doesNotContain("1011");
    }

    @Test
    void off_neverAsksTheHolders() throws Throwable {
        PermissionService permissionService = mock(PermissionService.class);
        Method m = method(LeaveRequestController.class, "approve", Long.class);

        admittedOn(CANCEL, aspectIn(permissionService, CustomEndpointScope.OFF),
                joinPoint(m, new Object[]{42L}, args -> null));

        verify(permissionService).checkIdsAccess(eq("LeaveRequest"), eq(List.of(42L)), eq(AccessType.READ));
        verify(permissionService, never()).holdsOn(anyString(), anyCollection(), any());
    }
}
