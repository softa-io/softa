package io.softa.starter.permission.index;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.enums.OnDelete;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.startup.StartupSnapshot;
import io.softa.starter.permission.spi.PermissionEndpointSource;
import io.softa.starter.permission.spi.PermissionEndpointSource.PermissionEndpointDef;

/**
 * System-wide reverse index of HTTP endpoint → set of permission ids.
 *
 * <p>A {@link StartupSnapshot}: built once at startup by scanning the entire permission table, after the seed
 * files the build owns have loaded, and published as one immutable {@link Index} shared freely between request
 * threads.
 *
 * <h3>Per-row endpoint resolution</h3>
 * For each permission row:
 * <ul>
 *   <li>{@code permission.endpoints != null} → use values verbatim</li>
 *   <li>{@code permission.endpoints == null} → derive {@code POST /<Model>/<suffix>}
 *       via {@link #STANDARD_ACTION_MAP} plus L1/L2 lookup propagation
 *       for relational fields (see {@link #deriveLookupEndpoints}).</li>
 * </ul>
 *
 * <p>All tenants share a single index in memory; the URI → permissionId
 * mapping is a system fact (tenant-independent), only "does this user
 * have any of the matched permissions" varies per user. Permission rows
 * change only at startup, so the index never needs reloading.
 *
 * <h3>Request hot path</h3>
 * {@code PermissionInterceptor} calls {@link #lookup(String, String)} →
 * gets a {@code Set} of candidate permission ids → checks if
 * {@code user.permissions} intersects → allow / 403.
 *
 * <h3>Why Set, not single permission id</h3>
 * The same endpoint can be reachable from multiple business contexts.
 * Example: {@code /Department/searchList} is needed by:
 * <ul>
 *   <li>the dedicated Department admin page → granted via
 *       {@code department.view}</li>
 *   <li>the Employee list page's department-tree side panel → should also
 *       be allowed via {@code employee.view} (so HR-only users don't need
 *       a separate department permission)</li>
 * </ul>
 * Operators model this in {@code permission.endpoints} JSON column —
 * {@code employee.view}'s endpoints array can list both {@code /Employee/search*}
 * AND {@code /Department/searchList}. The interceptor allows the call if
 * the caller holds <em>any</em> of the permissions tied to the URL.
 *
 * <p>URL convention: in-app path (context-path stripped) →
 * {@code POST /<Model>/<actionSuffix>}. Pattern entries (URIs containing
 * {@code {}}, e.g. {@code onChange/{fieldName}}) fall through after
 * exact-index misses; multiple patterns matching the same URI all
 * contribute to the result set.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EndpointIndex implements StartupSnapshot {

    /** Standard CRUD action → framework endpoint(s). Each entry is "VERB suffix":
     *  the verb is required so detail/create/copy can register their GET-only
     *  helpers ({@code getDefaultValues}, {@code getCopyableFields}, unmask)
     *  alongside POST endpoints. One permission can map to multiple URLs when
     *  the semantic operation has variants. A suffix beginning with {@code /}
     *  is an absolute, model-agnostic endpoint — a shared controller whose
     *  model rides in a request param (e.g. {@code /export/dynamicExport}) —
     *  emitted verbatim; any other suffix is prefixed with {@code /<Model>/}.
     *  Custom (non-standard) actions fall
     *  through to {@code "POST <action>"} as the URL. */

    /** `view` covers the full read endpoint set — list-style + single-row
     *  + unmask helpers, all under one permission action. */
    private static final List<String> VIEW_ENDPOINTS = List.of(
            "POST searchPage", "POST searchList", "POST searchName",
            "POST searchSimpleAgg", "POST searchPivot", "POST count",
            "POST getOne", "POST getById", "POST getByIds", "POST searchOne",
            "GET getUnmaskedField", "GET getUnmaskedFields",
            // What a detail form asks before rendering: which sections and buttons this record allows.
            "POST getRecordAccess",
            // The records a record owns, read through it: a paged child table and a masked field on a section.
            "POST searchRelationPage", "GET getRelationUnmaskedFields");

    /** Minimum endpoint set a Picker widget needs to render:
     *  {@code searchName} lists the candidates for the dropdown,
     *  {@code getById} / {@code getByIds} resolve the persisted id(s)
     *  back to displayName for the rendered chip(s) on form load /
     *  selection. Used for L2 lookup derivation — expanding to the full
     *  view set would bloat the reverse index without unlocking any
     *  picker UI capability. */
    private static final List<String> PICKER_ENDPOINTS = List.of(
            "POST searchName", "POST getById", "POST getByIds");

    private static final Map<String, List<String>> STANDARD_ACTION_MAP = Map.ofEntries(
            Map.entry("view",   VIEW_ENDPOINTS),
            // getDefaultValues backs the new-record form, so it rides on the create perm.
            // Timeline addVersion(AndFetch) inserts a new slice row, so it rides on the create perm.
            // getCreateAccess tells the same form which sensitive sections it may show.
            Map.entry("create", List.of("POST createOne", "POST createOneAndFetch",
                                        "POST createList", "POST createListAndFetch",
                                        "GET getDefaultValues", "GET getCreateAccess",
                                        "POST addVersion", "POST addVersionAndFetch")),
            // onChange/{fieldName} is framework-generated per model; field-level change
            // handlers run while editing a record, so they fall under the update perm.
            // Timeline setEndDate rewrites an existing slice's end date, so it rides on the update perm.
            Map.entry("update", List.of("POST updateOne", "POST updateOneAndFetch",
                                        "POST updateList", "POST updateListAndFetch",
                                        "POST updateByFilter",
                                        "POST updateByIdAndFetch", "POST updateByIdsAndFetch",
                                        "POST onChange/{fieldName}",
                                        "POST setEndDate")),
            Map.entry("delete", List.of("POST deleteOne", "POST deleteList",
                                        "POST deleteById", "POST deleteByIds", "POST deleteBySliceId")),
            // Export/import are served by shared file-starter controllers whose
            // model rides in a request param (not the path), so these are
            // absolute endpoints (leading "/") emitted verbatim — not the
            // per-model /<Model>/<suffix> shape the CRUD actions use.
            // The export for re-import rides on the export too; the file-starter service then asks for
            // the import of the model as well, since such a file is for someone who can import it back.
            Map.entry("export", List.of(
                    "POST /export/dynamicExport", "POST /export/exportByTemplate",
                    "POST /export/countExportable", "POST /export/dynamicExportMultiSheet",
                    "POST /export/listImportTemplates", "POST /export/exportByImportTemplate",
                    "POST /ExportTemplate/listByModel", "POST /ExportHistory/myExportHistory")),
            Map.entry("import", List.of(
                    "POST /import/dynamicImport", "POST /import/importByTemplate",
                    "POST /import/validateImport",
                    "POST /ImportTemplate/listByModel", "GET /ImportTemplate/getTemplateFile",
                    "POST /ImportTemplate/getImportSettings",
                    "POST /ImportHistory/myImportHistory")),
            // getCopyableFields backs the copy dialog, so it rides on the copy perm.
            Map.entry("copy",   List.of("POST copy",
                                        "POST copyById", "POST copyByIdAndFetch",
                                        "POST copyByIds", "POST copyByIdsAndFetch",
                                        "GET getCopyableFields")));

    /** The per-model actions a row scope is asked for, by the action segment of a permission id. */
    private static final List<String> MODEL_ACTIONS = List.of("view", "create", "update", "delete");

    /** {@code "VERB suffix"} → the per-model standard actions whose endpoint list holds it. */
    private static final Map<String, Set<String>> ACTIONS_BY_ENTRY = actionsByEntry();

    private static Map<String, Set<String>> actionsByEntry() {
        Map<String, Set<String>> out = new HashMap<>();
        for (String action : MODEL_ACTIONS) {
            for (String entry : STANDARD_ACTION_MAP.get(action)) {
                out.computeIfAbsent(entry, k -> new HashSet<>()).add(action);
            }
        }
        Map<String, Set<String>> frozen = new HashMap<>(out.size());
        out.forEach((entry, actions) -> frozen.put(entry, Set.copyOf(actions)));
        return Collections.unmodifiableMap(frozen);
    }

    /** Every {@code "VERB suffix"} of a standard endpoint, whichever action it belongs to. */
    private static final Set<String> STANDARD_ENTRIES = STANDARD_ACTION_MAP.values().stream()
            .flatMap(List::stream).collect(java.util.stream.Collectors.toUnmodifiableSet());

    private final PermissionEndpointSource endpointSource;

    /**
     * The host app's {@code server.servlet.context-path}, or empty when it runs at the root.
     *
     * <p>Only used to reject an explicit endpoint that repeats it. Spring strips the context path
     * before {@code getServletPath()}, so an entry written as {@code POST /api/hcm/Employee/create}
     * can never match anything — that is the copy-from-the-browser-URL mistake this guards against.
     *
     * <p>It has to be the configured value rather than a hard-coded {@code "/api"}: a controller is
     * perfectly entitled to live under {@code /api} <i>inside</i> the context, and message-starter's
     * {@code MailApiController} / {@code SmsApiController} do exactly that — they are the external
     * integration API and own the {@code /api/mail} and {@code /api/sms} namespaces. Their
     * servletPath legitimately starts with {@code /api}, so a prefix test on the literal string
     * rejects three correct declarations along with the mistaken ones.
     *
     * <p>Package-private so the same-package test can set it; Spring injects it in production.
     * Not a constructor parameter because {@link RequiredArgsConstructor} already owns the only
     * constructor, and a second one would leave Spring with no unambiguous candidate.
     */
    @Value("${server.servlet.context-path:}")
    String contextPath = "";

    /**
     * The index, built once at startup by {@link #build()}; null before, when there is nothing safe to answer.
     *
     * @param exact        endpoint → the permission ids that grant it. Multiple permissions can list the same
     *                     endpoint in {@code permission.endpoints} (e.g. both {@code employee.view} and
     *                     {@code department.view} include {@code /Department/searchList} so an Employee-only
     *                     role still loads the department-tree side panel). The interceptor allows the call if
     *                     the caller's permission set intersects this set.
     * @param patterns     the endpoints holding a {@code {variable}}, matched after an exact miss
     * @param actions      {@code "<Model> <action>"} → the permission ids declaring that standard action on that
     *                     model. For the actions whose endpoints are shared across models and so cannot be told
     *                     apart by URL.
     * @param modelActions {@code "<Model> <action>"} → the permission ids reaching any standard endpoint of a
     *                     per-model action on that model, whether derived or hand-listed. See
     *                     {@link #modelActionPermissions}.
     * @param customWrites {@code <Model>} → the permission ids listing a custom write endpoint on that model.
     *                     See {@link #customWritePermissions}.
     * @param pageModels   the models some permission's navigation names. See {@link #hasPage}.
     * @param declaredViews the models some permission opens the view of on purpose: its own model, or one whose
     *                     endpoints it lists. See {@link #viewedOnlyByReference}.
     */
    private record Index(Map<String, Set<String>> exact, List<PatternEntry> patterns,
                         Map<String, Set<String>> actions, Map<String, Set<String>> modelActions,
                         Map<String, Set<String>> customWrites, Set<String> pageModels,
                         Set<String> declaredViews) {
    }

    private volatile Index index;

    @Override
    public Set<String> sourceModels() {
        return Set.of("Permission", "Navigation");
    }

    @Override
    public void build() {
        Map<String, Set<String>> exact = new HashMap<>();
        List<PatternEntry> patterns = new ArrayList<>();
        Map<String, Set<String>> actions = new HashMap<>();
        Map<String, Set<String>> modelActions = new HashMap<>();
        Map<String, Set<String>> customWrites = new HashMap<>();
        Set<String> pageModels = new HashSet<>();
        Map<String, Set<String>> declared = new HashMap<>();

        for (PermissionEndpointDef def : endpointSource.getPermissionEndpoints()) {
            if (def.model() != null && !def.model().isEmpty() && def.permissionId() != null) {
                pageModels.add(def.model());
                actions.computeIfAbsent(def.model() + " " + lastSegment(def.permissionId()), k -> new HashSet<>())
                        .add(def.permissionId());
            }
            List<String> endpoints = explicitOrDerive(def);
            boolean listed = def.explicitEndpoints() != null && !def.explicitEndpoints().isEmpty();
            for (String ep : endpoints) {
                indexModelAction(ep, def.permissionId(), modelActions);
                if (listed || ep.contains(" /" + def.model() + "/")) {
                    indexModelAction(ep, def.permissionId(), declared);
                }
                indexCustomWrite(ep, def.permissionId(), customWrites);
                if (ep.contains("{")) {
                    patterns.add(PatternEntry.compile(ep, def.permissionId()));
                } else {
                    // Accumulate, not overwrite — same endpoint can be
                    // listed by multiple permissions.
                    exact.computeIfAbsent(ep, k -> new HashSet<>()).add(def.permissionId());
                }
            }
        }
        // Freeze each inner Set, then publish the whole index at once: a reader sees the previous index or this
        // one, never half of each.
        Set<String> declaredViews = declared.keySet().stream().filter(key -> key.endsWith(" view"))
                .map(key -> key.substring(0, key.length() - " view".length())).collect(Collectors.toUnmodifiableSet());
        this.index = new Index(freeze(exact), List.copyOf(patterns), freeze(actions), freeze(modelActions),
                freeze(customWrites), Set.copyOf(pageModels), declaredViews);
        log.info("EndpointIndex built: {} exact + {} pattern entries",
                exact.size(), patterns.size());
    }

    private static Map<String, Set<String>> freeze(Map<String, Set<String>> map) {
        Map<String, Set<String>> frozen = new HashMap<>(map.size());
        map.forEach((key, ids) -> frozen.put(key, Set.copyOf(ids)));
        return Collections.unmodifiableMap(frozen);
    }

    private Index built() {
        Index built = index;
        if (built == null) {
            throw new IllegalStateException("EndpointIndex is read before it is built: it is built at startup, "
                    + "once the seed files the build owns have loaded, and nothing may ask it before.");
        }
        return built;
    }

    /**
     * @param uri    in-app request path (servletPath, e.g. {@code "/Employee/searchPage"})
     * @param method HTTP method (e.g. "POST")
     * @return all permission ids tied to this endpoint, empty when the
     *         endpoint isn't registered. Caller checks {@code
     *         user.permissions.intersect(result).isNotEmpty()} to allow.
     */
    public Set<String> lookup(String uri, String method) {
        Index built = built();
        String key = method + " " + uri;
        Set<String> hit = built.exact().get(key);
        if (hit != null) return hit;
        // Patterns are checked after exact misses. Multiple patterns can
        // match the same URI (e.g. /Foo/{id}/preview registered under two
        // permissions) — collect every match so the interceptor can grant
        // access via any one of them.
        Set<String> matched = null;
        for (PatternEntry p : built.patterns()) {
            if (p.matches(key)) {
                if (matched == null) matched = new HashSet<>();
                matched.add(p.permissionId);
            }
        }
        return matched == null ? Set.of() : matched;
    }

    /**
     * The permission ids that declare the standard {@code action} on {@code model} — for an action whose
     * endpoints every model shares (export, import), where {@link #lookup} by URL answers with every
     * model's permission at once.
     *
     * @param model  the model, as the permission's navigation names it
     * @param action the action segment of the permission id, e.g. {@code "export"}
     * @return the permission ids, empty when none declares it
     */
    public Set<String> actionPermissions(String model, String action) {
        return built().actions().getOrDefault(model + " " + action, Set.of());
    }

    /**
     * Whether {@code model} has a page of its own: some permission's navigation names it, so the page's
     * permissions say what may be done on it, and a standard action none of them declares was left out.
     *
     * @param model the model, as a navigation names it
     * @return true when at least one permission's navigation names the model
     */
    public boolean hasPage(String model) {
        return model != null && built().pageModels().contains(model);
    }

    /**
     * The permission ids that reach a standard endpoint of {@code action} on {@code model} — "who may
     * perform this action on this model", asked without a URL.
     *
     * <p>Covers every endpoint a permission registers, whichever way it got there: the standard set a
     * permission without explicit endpoints derives (its relation lookups included), and a hand-listed
     * {@code VERB /Model/suffix} whose suffix is one of the action's standard endpoints. A permission
     * listing only {@code POST /Employee/updateList} therefore counts for {@code update} on
     * {@code Employee}, as it does at the endpoint gate. Asking by one fixed URL per action missed it,
     * and a missed holder silently widened the action to the rows of every role.
     *
     * @param model  the model the endpoint path names
     * @param action one of {@code view}, {@code create}, {@code update}, {@code delete}
     * @return the permission ids, empty when none reaches any of them
     */
    public Set<String> modelActionPermissions(String model, String action) {
        return built().modelActions().getOrDefault(model + " " + action, Set.of());
    }

    /**
     * Whether every permission holding the view of {@code model} holds it only because its own model refers to
     * {@code model}: none has {@code model} for its page, and none lists its endpoints. Nobody was granted such
     * a view on purpose, so holding it says nothing about who else may read the model.
     *
     * @return false too when no permission holds the view at all
     */
    public boolean viewedOnlyByReference(String model) {
        return !modelActionPermissions(model, "view").isEmpty() && !built().declaredViews().contains(model);
    }

    /**
     * The permission ids listing a custom write endpoint on {@code model}: a {@code POST} / {@code PUT} /
     * {@code PATCH} / {@code DELETE} on {@code /Model/...} that is none of the standard endpoints — the
     * {@code POST /Contract/upload} a form saves through when the model's own update is not exposed.
     *
     * <p>Who writes such a model, asked without the request that writes it — a picker on the form, before
     * the save. Wider than the permission of any one endpoint (a role that may only void records counts),
     * narrower than every role the user holds. An endpoint named as a read does not count
     * ({@link #namedAsRead}): a role that may only preview a bank file does not choose companies by it.
     *
     * @return the permission ids, empty when none lists one
     */
    public Set<String> customWritePermissions(String model) {
        return built().customWrites().getOrDefault(model, Set.of());
    }

    /**
     * The verbs a custom {@code POST} that only reads is named by; see {@link #namedAsRead}. Short on purpose:
     * {@code check} is left out for {@code checkIn}, and {@code fetch} for the fetch that stores what it fetched.
     */
    private static final List<String> READ_VERBS = List.of("search", "preview", "list", "count", "export", "get",
            "query", "find");

    /**
     * Whether an endpoint's last path segment says it only reads: a read verb, alone or as the first word of
     * the name ({@code preview}, {@code searchByEmployee}), not merely as its first letters ({@code listen}).
     *
     * <p>A convention, because nothing better is on hand here: an endpoint reaches this index as a
     * {@code VERB /path} string from a permission row, and a {@code POST} says nothing by itself — reads travel
     * as {@code POST} when their parameters do not fit a query string. {@code @RequirePermission#accessType} says
     * what a handler does, but only the handlers carrying it, and with {@code READ} as its default it cannot
     * tell a read from a handler that never said. An endpoint this does not recognise stays a write, the
     * reading that was already in place, so the worst a misleading name costs is what it cost before.
     */
    static boolean namedAsRead(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        return READ_VERBS.stream().anyMatch(verb -> name.startsWith(verb)
                && (name.length() == verb.length() || Character.isUpperCase(name.charAt(verb.length()))));
    }

    /** Record {@code endpoint} under its model when it is a write endpoint none of the standard ones are. */
    private static void indexCustomWrite(String endpoint, String permissionId, Map<String, Set<String>> out) {
        if (permissionId == null) return;
        int space = endpoint.indexOf(' ');
        if (space <= 0 || endpoint.length() < space + 2 || endpoint.charAt(space + 1) != '/') return;
        String verb = endpoint.substring(0, space);
        if ("GET".equals(verb) || "HEAD".equals(verb) || "OPTIONS".equals(verb)) return;
        int slash = endpoint.indexOf('/', space + 2);
        if (slash < 0) return;
        String model = endpoint.substring(space + 2, slash);
        if (model.isEmpty() || STANDARD_ENTRIES.contains(verb + " " + endpoint.substring(slash + 1))) return;
        if (namedAsRead(endpoint)) return;
        out.computeIfAbsent(model, k -> new HashSet<>()).add(permissionId);
    }

    /** Record {@code endpoint} under each per-model standard action its {@code VERB /Model/suffix} is in. */
    private static void indexModelAction(String endpoint, String permissionId, Map<String, Set<String>> out) {
        if (permissionId == null) return;
        int space = endpoint.indexOf(' ');
        if (space <= 0 || endpoint.length() < space + 2 || endpoint.charAt(space + 1) != '/') return;
        int slash = endpoint.indexOf('/', space + 2);
        if (slash < 0) return;
        String model = endpoint.substring(space + 2, slash);
        Set<String> matched = ACTIONS_BY_ENTRY.get(endpoint.substring(0, space) + " " + endpoint.substring(slash + 1));
        if (model.isEmpty() || matched == null) return;
        for (String action : matched) {
            out.computeIfAbsent(model + " " + action, k -> new HashSet<>()).add(permissionId);
        }
    }

    /**
     * Returns explicit endpoints from permission.endpoints when present;
     * otherwise derives POST /&lt;Model&gt;/&lt;suffix&gt; via nav.model + action.
     *
     * <p>NOTE: keys do NOT include the {@code /api} prefix. The interceptor
     * looks up using {@code HttpServletRequest.getServletPath()} which
     * returns the path INSIDE the app context — Spring strips
     * {@code server.servlet.context-path} (e.g. {@code /api/hcm}) before
     * we see the request. This makes the convention app-context-agnostic:
     * the same {@code permission.json} seed works whether the host app
     * runs at {@code /} or {@code /api/hcm} or any other context root.
     */
    private List<String> explicitOrDerive(PermissionEndpointDef def) {
        List<String> explicit = def.explicitEndpoints();
        if (explicit != null && !explicit.isEmpty()) {
            List<String> out = new ArrayList<>(explicit.size());
            for (String ep : explicit) {
                // Reject entries that don't match the documented
                // "VERB /Model/action" format. The two common
                // misconfigurations are (a) a leading context path left over
                // from someone copying the browser's URL (EndpointIndex
                // matches servletPath, which already has the app context
                // stripped, so such entries never match anything) and (b) a
                // missing leading '/' after the VERB. Fail loud at startup —
                // silent misconfiguration turns permissions into inert entries
                // that grant nothing at runtime.
                validateExplicitEndpoint(def.permissionId(), ep, contextPath);
                out.add(ep);
                for (String companion : companionsOf(ep)) {
                    if (!out.contains(companion) && !explicit.contains(companion)) {
                        out.add(companion);
                    }
                }
            }
            return out;
        }
        return deriveStandardEndpoints(def);
    }

    /**
     * Endpoints a hand-listed endpoint brings with it on the same model.
     *
     * <ul>
     *   <li>A create brings the question its form asks before rendering — which sensitive sections
     *       it may show. A permission listing its endpoints by hand names the write its button
     *       makes, never that question, so every such form was refused on opening.</li>
     *   <li>A list read brings the reads by id. Both are the same view, filtered by the same row
     *       scope: a record the list returns is one a read by id may return, so naming one and not
     *       the other only breaks the page that opens a row it was just shown (a workflow page
     *       reopening its own draft).</li>
     *   <li>A read by id brings the question a detail form asks before rendering.</li>
     * </ul>
     * Each answers only within what the listed endpoint already allows; the standard actions bring
     * the same through {@link #STANDARD_ACTION_MAP}.
     */
    private static final Map<String, List<String>> COMPANIONS = Map.of(
            "POST createOne", List.of("GET getCreateAccess"),
            "POST createOneAndFetch", List.of("GET getCreateAccess"),
            "POST createList", List.of("GET getCreateAccess"),
            "POST createListAndFetch", List.of("GET getCreateAccess"),
            "POST searchList", List.of("POST getById", "POST getByIds", "POST getRecordAccess"),
            "POST searchPage", List.of("POST getById", "POST getByIds", "POST getRecordAccess"),
            "POST getById", List.of("POST getRecordAccess"),
            "POST getOne", List.of("POST getRecordAccess"));

    /** {@code POST /M/createOne} → {@code [GET /M/getCreateAccess]}; empty when it brings none. */
    static List<String> companionsOf(String endpoint) {
        int space = endpoint.indexOf(' ');
        int slash = endpoint.lastIndexOf('/');
        if (space <= 0 || slash <= space + 1) return List.of();
        String base = endpoint.substring(space + 1, slash);
        if (base.indexOf('/', 1) >= 0) return List.of();
        List<String> companions = COMPANIONS.get(endpoint.substring(0, space) + " " + endpoint.substring(slash + 1));
        if (companions == null) return List.of();
        return companions.stream().map(c -> {
            int sep = c.indexOf(' ');
            return c.substring(0, sep) + " " + base + "/" + c.substring(sep + 1);
        }).toList();
    }

    /**
     * Validate the shape of an explicit {@code permission.endpoints} entry.
     * Two common failure modes: (a) the app's context path written into the entry (EndpointIndex
     * matches servletPath, which is already context-stripped, so it could never match) and
     * (b) missing {@code '/'} after the verb.
     *
     * @param contextPath {@code server.servlet.context-path}; empty disables the (a) check, which
     *                    is correct for an app served at the root — there is no prefix to repeat.
     */
    static void validateExplicitEndpoint(String permissionId, String ep, String contextPath) {
        if (ep == null || ep.isBlank()) {
            throw new IllegalStateException(
                    "Permission " + permissionId + " has a blank endpoint entry");
        }
        int space = ep.indexOf(' ');
        if (space <= 0 || space == ep.length() - 1) {
            throw new IllegalStateException(
                    "Permission " + permissionId + " endpoint '" + ep + "' is malformed; expected 'VERB /path'");
        }
        String verb = ep.substring(0, space);
        String path = ep.substring(space + 1);
        if (!KNOWN_HTTP_VERBS.contains(verb)) {
            throw new IllegalStateException(
                    "Permission " + permissionId + " endpoint '" + ep + "' has unknown HTTP verb '" + verb + "'");
        }
        if (!path.startsWith("/")) {
            throw new IllegalStateException(
                    "Permission " + permissionId + " endpoint '" + ep + "' path must start with '/'");
        }
        if (contextPath != null && !contextPath.isBlank()
                && (path.startsWith(contextPath + "/") || path.equals(contextPath))) {
            throw new IllegalStateException(
                    "Permission " + permissionId + " endpoint '" + ep + "' must NOT include the '"
                            + contextPath + "' context path — EndpointIndex matches against servletPath, "
                            + "which already has the app context stripped");
        }
    }

    private static final Set<String> KNOWN_HTTP_VERBS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

    /** Expand a {@code "VERB suffix"} action-map entry into a {@code "VERB uri"}
     *  index token. A suffix starting with {@code /} is a shared, model-agnostic
     *  endpoint (model in a request param, e.g. {@code /export/dynamicExport})
     *  emitted verbatim; otherwise it is a per-model suffix prefixed with
     *  {@code /<model>/}. */
    private static String toEndpoint(String entry, String model) {
        int spaceIdx = entry.indexOf(' ');
        String verb = entry.substring(0, spaceIdx);
        String suffix = entry.substring(spaceIdx + 1);
        return suffix.startsWith("/")
                ? verb + " " + suffix
                : verb + " /" + model + "/" + suffix;
    }

    private List<String> deriveStandardEndpoints(PermissionEndpointDef def) {
        String model = def.model();
        if (model == null || model.isEmpty()) return List.of();

        String action = lastSegment(def.permissionId());
        // Standard action → list of "VERB suffix" entries. An action name
        // that's not in STANDARD_ACTION_MAP means "custom action with no
        // explicit endpoints" — the old fallback derived "POST /<Model>/<action>"
        // from the id's last segment, which sometimes matched the controller
        // and sometimes didn't (different verbs, kebab-vs-camel casing, path
        // parameters, etc.). Rather than guess, log ERROR and register
        // nothing — the permission stays inert but ops has a loud signal
        // to add explicit endpoints.
        List<String> entries = STANDARD_ACTION_MAP.get(action);
        if (entries == null) {
            log.error(
                    "Permission {} has a non-standard action '{}' and no explicit endpoints — refusing to register. "
                            + "Set permission.endpoints explicitly (e.g. ['POST /{Model}/{action}']) to make this permission "
                            + "match a real controller.",
                    def.permissionId(), action);
            return List.of();
        }
        List<String> out = new ArrayList<>(entries.size());
        for (String entry : entries) {
            out.add(toEndpoint(entry, model));
        }

        // Lookup auto-derivation — a business permission like Employee.create
        // implicitly grants the READ endpoints of related models referenced
        // through relational fields, so the admin doesn't have to grant
        // Department.view / LegalEntity.view separately just to populate
        // pickers in the form. Row-scope filter + field mask still
        // protect the underlying data.
        //
        // Lookup propagation per triggering action:
        //   delete / export / copy                   → no derivation
        //   view / create / update / import         → see deriveLookupEndpoints:
        //     L1 (direct relations)        : full view endpoint sets
        //     L2 (nested-through relations): picker subset (searchName +
        //                                    getById + getByIds)
        //
        // Why no related-model WRITE derivation: writes against the primary
        // model only carry FK ids in their payload (e.g. Employee.create with
        // departmentId="dept-123"); the related row already exists. Inline-
        // create dialogs ("+ new department" inside the Employee form) are a
        // per-page UX choice and should gate that specific button with
        // useActionPermission("Department","create") rather than fold the
        // write endpoint into Employee.create's permission.
        //
        // Why L2 is the picker subset (not full view): nested sub-form
        // pickers (e.g. LeavePolicy.leavePolicyDetailIds →
        // LeavePolicyDetail.leaveTypeId → /LeaveType/{searchName,getById})
        // need searchName for the dropdown options + getById/getByIds to
        // render the selected chip's displayName. searchPage / count /
        // unmask / etc. are unreachable from a picker, so leaving them out
        // keeps the reverse-index lean.
        //
        // Option / MultiOption fields are NOT derived here —
        // /SysOptionSet/getOptionItems/* is yml-whitelisted as tenant-public
        // dictionary metadata.
        out.addAll(deriveLookupEndpoints(model, action));
        return out;
    }

    private static final Set<String> LOOKUP_TRIGGERS =
            Set.of("view", "create", "update", "import");

    /**
     * Derive lookup endpoints for relational fields of {@code model}.
     * Returns an empty list when {@code action} isn't a lookup trigger
     * (delete / export / copy / unknown) so callers can append unconditionally.
     *
     * <p>Two-layer derivation:
     * <ul>
     *   <li><b>L1 (direct relations):</b> full {@code view} endpoint
     *       sets — needed when the parent form / list view displays the
     *       related row (searchPage / searchList / getById / etc.).</li>
     *   <li><b>L2 (relations of relations):</b> picker subset —
     *       {@code searchName} (dropdown options) +
     *       {@code getById} / {@code getByIds} (render selected chip).
     *       Covers nested sub-form pickers (e.g. LeavePolicy creates carry
     *       LeavePolicyDetail children whose own LeaveType picker hits
     *       /LeaveType/searchName then /LeaveType/getById when a value is
     *       chosen). Expanding L2 to full view would bloat the
     *       reverse-index without changing what the page can actually
     *       reach.</li>
     * </ul>
     *
     * <p>Cycles guarded by a visited set (LeavePolicy → LeavePolicyDetail →
     * LeavePolicy would otherwise loop). Models reachable in BOTH layers
     * (e.g. parent has both a direct LeaveType FK and a nested one through
     * LeavePolicyDetail) get the L1 treatment — visited tracks the first
     * appearance.
     *
     * <p><b>A {@code dynamic} relation derives the same L1 set as a stored one</b>, deliberately. Such a
     * field is joined at query time rather than picked in a form — a per-department statistic reaching
     * its company through {@code deptId.legalEntityId}, a countdown report reaching an employee's pass
     * type — so on the face of it the picker subset would be enough, and it would keep a report
     * permission from implying the target's full read surface. It is not narrowed because the targets
     * are business masters with pages of their own: {@code Department}, {@code Employee},
     * {@code JobPosition} and {@code LegalEntity} are all reached this way from leave, overtime,
     * document and report models. This frontend is metadata-driven, so any of those pages may start
     * issuing a list query against one of them — a filter panel, a tree side panel, a sidecar join —
     * and the resulting 403 would surface in a business screen with its cause two derivation layers
     * away. A slightly wide grant is the cheaper failure.
     *
     * <p>What that costs: a role holding only, say, the FTE-statistics view permission can also call
     * {@code /LegalEntity/searchPage}, {@code count} and {@code getUnmaskedField}. The row scope still
     * bounds what comes back (an unconfigured role hits {@code matchNone} and reads nothing), and the
     * unmask endpoints are inert today because none of these eight targets declares a
     * {@code maskingType} field — {@code getUnmaskedFields} fail-fasts on a field that has none.
     * <b>Re-evaluate this trade the moment one of them gains a masked or encrypted field</b>: the
     * implied grant becomes a real unmasking capability, and the endpoint carries no {@code @DataMask}.
     */
    private List<String> deriveLookupEndpoints(String model, String action) {
        if (!LOOKUP_TRIGGERS.contains(action)) return List.of();
        if (!ModelManager.existModel(model)) return List.of();

        List<MetaField> rootFields = readFieldsSafely(model);
        if (rootFields.isEmpty()) return List.of();

        List<String> out = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        visited.add(model);  // never re-derive self

        // L1: direct relations → full view. A record the root owns is reached through the root and gets no
        // endpoint of its own; its own relations still need their pickers, so it is walked like the others.
        boolean rootOwns = !ModelManager.isProjectionModel(model);
        List<String> l1Related = new ArrayList<>();
        for (MetaField field : rootFields) {
            if (!FieldType.RELATED_TYPES.contains(field.getFieldType())) continue;
            String related = field.getRelatedModel();
            if (related == null || related.isEmpty()) continue;
            if (!visited.add(related)) continue;
            if (!(rootOwns && ownsRecords(field))) {
                appendDerivedAction(out, related, "view");
            }
            l1Related.add(related);
        }

        // L2: relations of L1 relations → picker endpoint subset (searchName
        // for the dropdown + getById / getByIds to render the selected chip).
        for (String parent : l1Related) {
            List<MetaField> nestedFields = readFieldsSafely(parent);
            boolean parentOwns = !ModelManager.isProjectionModel(parent);
            for (MetaField field : nestedFields) {
                if (!FieldType.RELATED_TYPES.contains(field.getFieldType())) continue;
                String nestedRelated = field.getRelatedModel();
                if (nestedRelated == null || nestedRelated.isEmpty()) continue;
                if (parentOwns && ownsRecords(field)) continue;
                if (!visited.add(nestedRelated)) continue;
                for (String entry : PICKER_ENDPOINTS) {
                    int spaceIdx = entry.indexOf(' ');
                    String verb = entry.substring(0, spaceIdx);
                    String suffix = entry.substring(spaceIdx + 1);
                    out.add(verb + " /" + nestedRelated + "/" + suffix);
                }
            }
        }

        return out;
    }

    /** Defensive {@link ModelManager#getModelFields} wrapper — swallows
     *  metadata exceptions so a single corrupt model doesn't fail the
     *  whole index build, returns empty list on miss. */
    private List<MetaField> readFieldsSafely(String model) {
        try {
            List<MetaField> fields = ModelManager.getModelFields(model);
            return fields == null ? List.of() : fields;
        } catch (RuntimeException ex) {
            log.warn("EndpointIndex — lookup derivation skipped for model {}: {}", model, ex.getMessage());
            return List.of();
        }
    }

    /**
     * Expand a (model, action) pair to its concrete endpoint strings using
     * the shared {@link #STANDARD_ACTION_MAP}. Mirrors the suffix loop in
     * {@link #deriveStandardEndpoints} so lookup propagation and primary
     * derivation produce identical URL formats.
     */
    /**
     * Whether {@code field} makes the related records the model's own: a one-to-many child keyed back on the model,
     * or a one-to-one section not deleted along with the related record (a referrer deleted with it hangs off it,
     * as {@code PermissionServiceImpl.findReferencers} reads the same edge). Such records are read and written
     * through their owner — expanded on its reads, carried in its writes, paged with
     * {@code searchRelationPage}, unmasked with {@code getRelationUnmaskedFields} — so a permission on the owner
     * does not open their own endpoints, and their rows are never queried apart from the record they belong to.
     */
    private static boolean ownsRecords(MetaField field) {
        if (field.getFieldType() == FieldType.ONE_TO_MANY) {
            return field.getRelatedField() != null && !field.getRelatedField().isBlank();
        }
        return field.getFieldType() == FieldType.ONE_TO_ONE && field.getOnDelete() != OnDelete.CASCADE;
    }

    private void appendDerivedAction(List<String> out, String model, String action) {
        List<String> entries = STANDARD_ACTION_MAP.get(action);
        if (entries == null) return;
        for (String entry : entries) {
            out.add(toEndpoint(entry, model));
        }
    }

    private static String lastSegment(String permissionId) {
        int idx = permissionId.lastIndexOf('.');
        return idx < 0 ? permissionId : permissionId.substring(idx + 1);
    }

    private record PatternEntry(Pattern compiled, String permissionId) {

        static PatternEntry compile(String template, String permissionId) {
            // Convert e.g. "GET /api/Foo/{id}/preview" → regex "GET /api/Foo/[^/]+/preview"
            String regex = "^" + template.replaceAll("\\{[^/]+}", "[^/]+") + "$";
            return new PatternEntry(Pattern.compile(regex), permissionId);
        }

        boolean matches(String key) {
            return compiled.matcher(key).matches();
        }
    }
}
