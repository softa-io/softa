package io.softa.framework.orm.service;

import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.domain.CreateAccess;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.RecordAccess;
import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.ModelManager;

/**
 * Permission check service interface
 */
public interface PermissionService {

    /**
     * Check the access permission of multiple models and fields at the same time.
     * Check whether the user has access to the specified {domain: [fields]} model name and its field list.
     *
     * @param model model name
     * @param accessModelFields {modelName: Set(fields)} dictionary structure,
     *                          used to check access permissions when cascading read.
     * @param accessType operation type, default is READ, that is, check whether it has "read operation" permission
     */
    void checkModelCascadeFieldsAccess(String model, Map<String, Set<String>> accessModelFields, AccessType accessType);

    /**
     * Check the ids range and field level operation permission.
     *
     * @param model model name
     * @param ids data ids, check model and field level permissions when empty
     * @param fields field set
     * @param accessType   operation type, default is READ
     */
    void checkIdsFieldsAccess(String model, Collection<? extends Serializable> ids, Set<String> fields, AccessType accessType);

    /**
     * Model permission check
     *
     * @param model model name
     * @param accessType  access type
     */
    void checkModelAccess(String model, AccessType accessType);

    /**
     * Model fields permission check
     *
     * @param model  model name
     * @param fields field set
     * @param accessType   access type
     */
    void checkModelFieldsAccess(String model, Collection<String> fields, AccessType accessType);

    /**
     * Model data permission check
     *
     * @param model      model name
     * @param id         data ID
     * @param accessType operation type, default is READ
     */
    void checkIdAccess(String model, Serializable id, AccessType accessType);

    /**
     * Ids data range permission check.
     * When checking the ids operation permission, first query according to the permission,
     * and check whether the ids exist in the database when there is no permission.
     * If the ids exist, report no data access permission,
     * and if the ids do not exist, report that the data to be read does not exist.
     *
     * @param model model name
     * @param ids data ids, check model and field level permissions when empty
     * @param accessType operation type, default is READ
     */
    void checkIdsAccess(String model, Collection<? extends Serializable> ids, AccessType accessType);

    /**
     * {@link #checkIdsAccess} judged by the roles holding one of {@code permissionIds}, rather than by the roles
     * holding the standard {@code accessType}: every id must lie in the rows of a role holding one of them. For a
     * custom permission — an action no standard endpoint stands for — which would otherwise borrow the rows of every
     * role that may merely view the model. Refused when none of the caller's roles holds one.
     *
     * <p>Default: {@link #checkIdsAccess}, for a service that keeps no per-role grants.
     *
     * @param model         model name
     * @param ids           data ids
     * @param accessType    the action the call performs on them, for how a role reaches rows of its own
     * @param permissionIds the permissions whose holders decide
     */
    default void checkIdsAccessHeldBy(String model, Collection<? extends Serializable> ids, AccessType accessType,
                                      Collection<String> permissionIds) {
        checkIdsAccess(model, ids, accessType);
    }

    /**
     * Whether every id lies in the rows of the caller's roles that hold one of {@code permissionIds}: the question
     * {@link #checkIdsAccessHeldBy} asks, answered instead of thrown. For a permission that guards fields or a step
     * rather than an endpoint. False when none of the caller's roles holds one. Asked of the person: it answers the
     * same with permission checks skipped, and true only when nobody is behind the call.
     *
     * <p>Default: true, for a service that keeps no row scope.
     *
     * @param model         model name
     * @param ids           data ids
     * @param permissionIds the permissions whose holders decide
     * @return whether a role holding one of them reaches every id
     */
    default boolean holdsOn(String model, Collection<? extends Serializable> ids, Collection<String> permissionIds) {
        return true;
    }

    /**
     * {@link #appendScopeAccessFilters} narrowed to the rows of the caller's roles that hold one of
     * {@code permissionIds}; nothing matches when none of them holds one.
     *
     * <p>Default: {@link #appendScopeAccessFilters}.
     *
     * @param model           model name
     * @param originalFilters original filter conditions
     * @param accessType      the action the call performs on the rows
     * @param permissionIds   the permissions whose holders decide
     * @return merged filter conditions
     */
    default Filters appendScopeAccessFiltersHeldBy(String model, Filters originalFilters, AccessType accessType,
                                                   Collection<String> permissionIds) {
        return appendScopeAccessFilters(model, originalFilters);
    }

    /**
     * Check the route access permission
     *
     * @param route route
     */
    void checkRouteAccess(String route);

    Set<String> getUserBlockedModelFields(String model, AccessType accessType);

    /**
     * Append data permission filters.
     *
     * @param model model name
     * @param originalFilters original filter conditions
     * @return merged filter conditions
     */
    Filters appendScopeAccessFilters(String model, Filters originalFilters);

    /**
     * The part of {@link #appendScopeAccessFilters} that is a REWRITE of what the caller asked for
     * rather than a restriction added on top — today, turning a subtree condition into the id-path
     * condition it means.
     *
     * <p>Always applies, to every caller: an admin, a system-level read and a relation expansion ask
     * the same question as anyone else and need the same answer. A {@code CHILD OF} left unrewritten
     * does not widen or narrow the result, it compiles to a pattern match against an id and matches
     * by coincidence.
     *
     * <p>{@link #appendScopeAccessFilters} runs this first and then adds the caller's row range on
     * top. A read that legitimately crosses that range — see
     * {@link ModelService#searchListIgnoringRowScope} — calls this one instead, so it keeps the
     * rewrite and drops only the range.
     *
     * @param model the model being queried
     * @param originalFilters the filters as assembled so far
     * @return the filters with scope-independent rewrites applied
     */
    default Filters rewriteScopeFilters(String model, Filters originalFilters) {
        return originalFilters;
    }

    /**
     * Everything {@link #appendScopeAccessFilters} does except adding the caller's row range: the
     * rewrite of {@link #rewriteScopeFilters}, and the guard on conditions the caller wrote against
     * fields it may not see on every row.
     *
     * <p>Used by a read that legitimately crosses the caller's row range — see
     * {@link ModelService#searchListIgnoringRowScope}. Crossing the range to resolve a label says
     * nothing about which values the caller may test: {@code searchName} accepts the caller's own
     * filters, so without the guard a condition such as {@code salary > 5000} would sort every row of
     * the table by a figure the caller is never shown.
     *
     * <p>Default: the rewrite alone, which is what an implementation without field guards needs.
     *
     * @param model the model being queried
     * @param originalFilters the filters as assembled so far
     * @return the filters with the rewrite and the condition guard applied, without the row range
     */
    default Filters appendScopeAccessFiltersIgnoringRowScope(String model, Filters originalFilters) {
        return rewriteScopeFilters(model, originalFilters);
    }

    /**
     * The fields {@code filters} tests on {@code model} that the caller may not see on every row: a
     * sensitive field no role of the caller grants, or one granted on only some of the rows — the
     * fields {@link #appendScopeAccessFilters} would guard. A dotted path is named as written.
     *
     * <p>Asked of a condition that is about to be run past the caller's own range, where the guard
     * cannot narrow it row by row: a dynamic role's membership rule, whose matches are the whole
     * tenant's. Run as written, such a rule would count the employees above a salary the caller is
     * never shown. Depends on the caller's grants only, never on data, so refusing it tells nothing.
     *
     * <p>Default: none, which is what an implementation without field guards needs.
     *
     * @param model   the model the conditions are on
     * @param filters the conditions
     * @return the fields as the conditions name them — an alias or {@code searchName} as written, not the
     *         fields it stands for — in the order they are met; empty when every one is seen on every row
     */
    default Set<String> conditionFieldsNotSeenEverywhere(String model, Filters filters) {
        return Set.of();
    }

    /**
     * Whether the caller's row range on {@code model} stands on its own — an anchor, a declared scope
     * or a rule the caller holds for it — rather than coming only from the parent that owns its rows.
     *
     * <p>Asked by {@link ModelService#searchRelatedRows}, for a relation expansion that reads more of a
     * related row than its label. A model whose rows are visible only through their owner — a one-to-one
     * profile, the lines of a document — has to be read across the range: its visibility is that of the
     * parent row being expanded, which the caller already sees, and applying the range to it would fail
     * closed and blank the parent's sub-rows. Any other model is read as a direct read would read it,
     * because a sub-query names its own fields and filters, and with the range crossed it reads rows the
     * caller could never open.
     *
     * <p>Default {@code true}: an implementation that cannot tell keeps the range, the closed side.
     *
     * @param model the related model being read
     * @return true when the caller's row range applies to {@code model} in its own right
     */
    default boolean hasOwnRowScope(String model) {
        return true;
    }

    /**
     * Silently drop blocked-for-{@code accessType} fields from the caller's
     * requested field set. Used inside read entry points
     * ({@code searchList}/{@code searchPage}/etc.) before the SELECT clause
     * is built, so the DB never returns blocked columns.
     *
     * <p>Complements — and should be invoked BEFORE —
     * {@link #checkModelFieldsAccess}: {@code filter} returns a sanitized
     * subset without throwing; {@code checkModelFieldsAccess} then
     * verifies the sanitized subset. Together they let users see the
     * fields they DO have access to, rather than 403-ing on any single
     * blocked field.
     *
     * <p>Default no-op returns {@code requested} unchanged.
     *
     * @param model       model name
     * @param requested   fields the caller asked for (may be empty →
     *                    "all stored fields" — implementations decide
     *                    whether to expand here or downstream)
     * @param accessType  usually {@link AccessType#READ}
     * @return the sanitized set; never null; may equal {@code requested}
     *         if nothing is blocked.
     */
    default Collection<String> filterReadableFields(String model,
                                                     Collection<String> requested,
                                                     AccessType accessType) {
        return requested;
    }

    /**
     * Mask blocked-field values on a response value in place, recursively.
     * Called at the tail of every read entry point in
     * {@code ModelServiceImpl}; complements
     * {@link #filterReadableFields} (which prevents blocked columns from
     * being SELECTed at all).
     *
     * <p>{@code filterReadableFields} + {@code checkModelFieldsAccess}
     * cover only the top-level requested projection; cascaded child
     * objects (e.g. {@code Employee.department.name} on a fetch of
     * Employee) can only be masked after the query returns because their
     * blocked-field set belongs to a different model. This method is the
     * one that recurses into nested cascade objects.
     *
     * <p>Expected to handle these shapes without unwrapping errors:
     * {@link java.util.Optional}, {@link java.util.Collection},
     * {@code io.softa.framework.orm.domain.Page}, cascade nested
     * {@code Map<String,Object>}, and pass-through for POJO / primitive
     * / null returns.
     *
     * <p>Default no-op returns the value unchanged.
     *
     * @return the (potentially masked in place) same reference — the
     *         return exists so implementations can substitute a wrapping
     *         type if they need to.
     */
    default <T> T maskResponseValue(String model, T value, AccessType accessType) {
        return value;
    }

    /**
     * Mask sensitive fields on rows of {@code model} that were not read through this service's read
     * path — the before / after values of a change log entry, say — exactly as a read would have
     * masked them. Each row is judged by its {@code id}: a row without one shows only what the caller
     * may see on every row.
     *
     * <p>Default no-op.
     *
     * @param model the model the rows belong to
     * @param rows  the rows, masked in place
     */
    default void maskRows(String model, List<Map<String, Object>> rows) {
        // no-op default
    }

    /**
     * Keep a query from learning, through its ordering or grouping, what its masking hides: a sort on
     * a sensitive field the caller cannot see on every row is dropped, and grouping or aggregating by
     * one is refused. Called on the query before it runs; may modify it.
     *
     * <p>Default no-op.
     */
    default void guardQuery(String model, io.softa.framework.orm.domain.FlexQuery flexQuery) {
        // no-op default
    }

    /**
     * Reject writes touching blocked-for-write fields in the payload map.
     * Called by every write entry point in {@code ModelServiceImpl}
     * ({@code createOne}/{@code createList}/{@code updateOne}/
     * {@code updateList}/{@code updateByFilter}/{@code createOrUpdate}/etc.)
     * before the row is written.
     *
     * <p>Complementary to {@link #checkIdsFieldsAccess} — that one takes a
     * pre-computed field-name set and existing row ids; this one takes
     * the raw payload map so implementations can also inspect cascade
     * nested writes (e.g. {@code {"department": {"name": "..."}}} on an
     * Employee update). Implementations should call
     * {@link #checkIdsFieldsAccess} first if row-level access is also
     * needed, then this method for payload field-name check.
     *
     * <p>Throw {@code PermissionException} on violation.
     *
     * <p>Default no-op — business implementations override.
     *
     * @param model    model name
     * @param payload  the write payload map — keys are field names being
     *                 written, values are the new field values (may
     *                 include cascade nested Maps for ToOne / ToMany
     *                 fields)
     */
    default void checkWritePayload(String model, Map<String, Object> payload) {
        // no-op default
    }

    /**
     * The endpoint gate's question, asked without a URL.
     *
     * <p>{@code PermissionInterceptor} resolves a request by matching its URL against the endpoint
     * index. The file upload endpoints cannot be matched that way — their model arrives as a request
     * <em>parameter</em>, so {@code /file/...} resolves to no model — and they are reachable only
     * because they are whitelisted, which means the gate never runs for them at all. They ask here
     * instead, naming the model and the action, and the same index answers from every standard endpoint
     * of that action on that model.
     *
     * <p><b>Two defaults point opposite ways, and confusing them is easy.</b> The endpoint gate denies
     * an unregistered URL — an endpoint nobody wrote a permission for is unreachable. This grants an
     * unregistered model: a model whose CRUD nobody wrote a permission for is still usable, because
     * denying would break every such model at once. So a model with no permission item has its
     * attachments ungated here, and that is the deliberate cost of not breaking the majority.
     *
     * @param model the model being written
     * @param accessType the operation being performed
     * @return true when the caller may perform it, or when no permission covers it
     */
    boolean hasModelActionGrant(String model, AccessType accessType);

    /**
     * Whether the caller holds the export of {@code model}. The export endpoints are shared by every model,
     * so the endpoint gate admits anyone holding the export of some model; the export asks here, naming
     * the model, before it reads a row. Only the platform administrator passes on its role — a tenant
     * administrator is answered from the permissions its menus give it, like everybody else.
     *
     * <p>A model with no export permission registered is granted, its rows bounded by the caller's row
     * scope — except to a caller who reads past row scope (a tenant administrator, a consultant) when the
     * model is not multiTenant: its one table holds every tenant's rows.
     *
     * <p>Default: granted.
     *
     * @param model the model being exported
     * @return true when the caller may export it, or when no permission covers it and the read stays bounded
     */
    default boolean hasModelExportGrant(String model) {
        return true;
    }

    /**
     * Whether the caller holds the import of {@code model}.
     *
     * <p>The import endpoints are shared by every model — the model rides in a template or a request
     * part — so the endpoint gate admits anyone holding the import of <em>some</em> model and cannot
     * have authorized this one. The import service asks here, naming the model, before it reads a row.
     * Answered as {@link #hasModelExportGrant} is: from the caller's permissions for everyone but the
     * platform administrator, an unregistered model granted unless the caller reads past row scope and
     * the model is not multiTenant — and unless the model has a page of its own whose permissions leave
     * the import out: an import writes through {@code ModelService}, past the rules the model's own
     * controller holds, and that page left it out on purpose.
     *
     * <p>Default: granted.
     *
     * @param model the model being imported
     * @return true when the caller may import it, or when no permission and no page covers it and the write
     *         stays bounded
     */
    default boolean hasModelImportGrant(String model) {
        return true;
    }

    /**
     * What the caller may do with each of these existing records: which sensitive sets are hidden or
     * read-only on it, and which of {@code UPDATE} / {@code DELETE} it may perform.
     *
     * <p>Default: nothing hidden, nothing read-only, and every action the caller holds on the model.
     *
     * @param model the model
     * @param ids   the records
     * @return one entry per id, in the order given
     */
    default List<RecordAccess> getRecordAccess(String model, Collection<? extends Serializable> ids) {
        Set<AccessType> actions = java.util.EnumSet.noneOf(AccessType.class);
        for (AccessType action : List.of(AccessType.UPDATE, AccessType.DELETE)) {
            if (hasModelActionGrant(model, action)) {
                actions.add(action);
            }
        }
        return ids.stream().map(id -> new RecordAccess(id, Set.of(), Set.of(), actions)).toList();
    }

    /**
     * {@link #getRecordAccess}, telling also which of {@code permissionIds} the caller may use on each record: a
     * role holding the permission reaches it — for the buttons of custom actions, which a form reading the user's
     * merged permissions would offer on records they then fail on.
     *
     * <p>Default: every one asked about, on every record.
     *
     * @param model         the model
     * @param ids           the records
     * @param permissionIds the custom permissions to answer for; none answers as {@link #getRecordAccess}
     * @return one entry per id, in the order given
     */
    default List<RecordAccess> getRecordAccess(String model, Collection<? extends Serializable> ids,
                                               Collection<String> permissionIds) {
        Set<String> asked = permissionIds == null ? Set.of() : Set.copyOf(permissionIds);
        return getRecordAccess(model, ids).stream().map(access -> access.withPermissions(asked)).toList();
    }

    /**
     * The fields of {@code model} whose writes this service judges field by field — the ones for which
     * a null that merely echoes a stored null must not count as a write.
     *
     * <p>A write is judged by the fields it names. For most fields naming one with a null is harmless,
     * but for a field only some callers may write it decides whether the write is refused: an update
     * that sends back a whole record, nulls included, would be refused for a field the caller never
     * changed. {@code updateList} reads the stored values of these fields where the payload carries a
     * null, and leaves a null over a null out of what it hands {@link #checkIdsFieldsAccess}.
     *
     * <p>Default: none, which costs no read.
     *
     * @param model the model being written
     * @return the field names; empty when no field of the model is guarded for the caller
     */
    default Set<String> getWriteGuardedFields(String model) {
        return Set.of();
    }

    /**
     * The sensitive fields the caller can never see, per model: on each model that has sensitive
     * fields, those no role of the caller grants on any row. A screen can leave them out altogether
     * instead of rendering columns and inputs that would always come back empty or be refused.
     *
     * <p>Fields some role grants are not listed, even where they are hidden on some rows — that is
     * per record, answered by {@link #getRecordAccess}. Models with nothing hidden are omitted.
     *
     * <p>Default: nothing hidden.
     *
     * @return model name → field names; empty for a caller with full data access
     */
    default Map<String, Set<String>> getHiddenSensitiveFields() {
        return Map.of();
    }

    /**
     * Which sensitive sets a form creating a record of {@code model} must not show.
     *
     * <p>Default: none.
     */
    default CreateAccess getCreateAccess(String model) {
        return new CreateAccess(Set.of());
    }

    /**
     * The companies the caller may perform {@code accessType} on {@code model} for: the company grants
     * of the roles holding that action, together.
     *
     * <p>For a write that names a company in a field the company axis does not read — a signing entity
     * beside the {@code companyId} the record belongs to. Row scope bounds the record by its
     * {@code companyId}; nothing bounds such a field, and checking it by reading the company list is no
     * answer either, since that read reaches the companies of <em>every</em> role the user holds (any
     * role without a company grant reaches them all). This asks only the roles that may perform the write.
     *
     * <p>Default: {@code null}.
     *
     * @return {@code null} when unrestricted (an admin, a bypassed caller, or a holding role with no
     *         company grant); empty when the caller reaches no company; otherwise exactly those
     */
    default Set<Long> getGrantedCompanyIds(String model, AccessType accessType) {
        return null;
    }

    /**
     * {@link #getGrantedCompanyIds(String, AccessType)} for a write to one stored row: the company grants of
     * the holding roles that reach that row. A role answers for its own rows and its own companies together,
     * so a role that may edit one department's records in company A and another that may edit every record in
     * company B do not add up to moving the first department's records to company B.
     *
     * <p>Default: the answer for the model. A null {@code id} — a record with none yet — is that answer too.
     *
     * @return as {@link #getGrantedCompanyIds(String, AccessType)}; empty when no holding role reaches the row
     */
    default Set<Long> getGrantedCompanyIds(String model, AccessType accessType, Serializable id) {
        return getGrantedCompanyIds(model, accessType);
    }

    /**
     * Which departments a write of {@code model} may put a record in, as a filter on the department model:
     * the department grants of the roles holding that write, together. An exemption does not count, since it
     * lifts the grant only for viewing.
     *
     * <p>For a picker choosing a record's department. The department list as the user reads it answers for what
     * they may view, so it offered departments the write would then refuse.
     *
     * <p>Default: {@code null}.
     *
     * @return {@code null} when the choice is not bounded: an admin, a bypassed caller, a holding role with no
     *         department grant or with a condition on direct reports that applies to the model, whose reports
     *         can sit anywhere and leave the save to decide, or a model whose rows the picked department does not place — one belonging to
     *         a department by no field, or through its employee
     */
    default Filters getWritableDepartmentScope(String model, AccessType accessType) {
        return null;
    }

    /**
     * {@link #getWritableDepartmentScope(String, AccessType)} for a write to one stored row: the department grants
     * of the holding roles that reach that row, since the save of that row is judged by them alone. A holding role
     * the row is beyond — another company's, say — would otherwise widen the choice past what the save allows.
     *
     * <p>Default: the scope for the write as a whole.
     *
     * @param id the stored row; {@code null}, or a create, reads as the write as a whole
     * @return as {@link #getWritableDepartmentScope(String, AccessType)}; a filter matching nothing when no holding
     *         role reaches the row
     */
    default Filters getWritableDepartmentScope(String model, AccessType accessType, Serializable id) {
        return getWritableDepartmentScope(model, accessType);
    }

    /**
     * Whether {@code fieldName} is what places a record of {@code model} in a department: its
     * {@code departmentId}, or the parent of a department. Only such a field is bounded by
     * {@link #getWritableDepartmentScope}. Any other field naming a department (where a person is being moved
     * to, say) does not decide whose the record is, so what the write's department grant reaches says nothing
     * about it.
     */
    static boolean placesInDepartment(String model, String fieldName) {
        return ModelConstant.DEPARTMENT_FIELD.equals(fieldName)
                || (ModelConstant.DEPARTMENT_MODEL.equals(model) && "parentId".equals(fieldName));
    }

    /**
     * Whether {@code fieldName} names a company a write of {@code model} is bounded by: a stored to-one field onto the
     * company model — the {@code companyId} the record belongs to, bounded by row scope, or another company it names,
     * judged on save against {@link #getGrantedCompanyIds}. A projection is never written, a {@code dynamic} field is
     * not stored, and a cascaded field copies the company of the record it follows rather than naming one: nothing
     * bounds what those name, and a picker for one reads as any other.
     */
    static boolean namesCompany(String model, String fieldName) {
        return ModelManager.existModel(model) && !ModelManager.isProjectionModel(model)
                && namesCompany(ModelManager.getModelFieldOrNull(model, fieldName));
    }

    /** {@link #namesCompany(String, String)} for a field of a model that is written, already looked up. */
    static boolean namesCompany(MetaField field) {
        return field != null
                && FieldType.TO_ONE_TYPES.contains(field.getFieldType())
                && ModelConstant.COMPANY_MODEL.equals(field.getRelatedModel())
                && !field.isDynamic() && field.getCascadedField() == null;
    }

}
