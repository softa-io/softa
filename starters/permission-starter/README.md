# Permission Starter

Enforce-side permission SDK: a **route-admission interceptor** + a **data-scope
engine** + the data-plane `PermissionService` implementation + the **endpoint /
sensitive-field caches**. It carries **no login / RBAC** of its own — it consumes
a `PermissionInfo` snapshot and the RBAC config through SPIs, so a service can
enforce permissions without bundling user management.

```xml
<dependency>
  <groupId>io.softa</groupId>
  <artifactId>permission-starter</artifactId>
  <version>${softa.version}</version>
</dependency>
```

## Dependency & the hard invariant

`permission-starter` depends only on [`softa-web`](../../framework/softa-web/README.md)
(→ `softa-orm` → `softa-base`). It **must not** depend on
[`user-starter`](../user-starter/README.md).

```
softa-orm  ←  permission-starter  ←  user-starter
```

The layering is acyclic: `user-starter` depends on `permission-starter` (it uses
the engine + caches and implements the SPIs), never the reverse. The invariant
**`permission-starter ⊥ user-starter`** is what lets a pure-enforce microservice
ship the interceptor + engine with **zero** login / OAuth / RBAC.

## What you get

`PermissionStarterAutoConfiguration` is an `@AutoConfiguration` that
`@ComponentScan`s `io.softa.starter.permission`. Put the jar on the classpath and
you get, auto-wired:

- **`PermissionInterceptor`** — route admission (coarse: does this user hold a
  permission mapped to this endpoint?), registered on `/**`.
- **The scope engine** — `ScopeRuleCompiler` + `ScopeApplicabilityResolver` +
  `IdentityScopeCompiler` (data-driven identity scopes) + `ScopeContributor`
  implementations → row-level `Filters`.
- **`EndpointIndex`** (endpoint → required permission) and
  **`SensitiveFieldSetCache`** (model → masked fields), each a softa-orm
  `StartupSnapshot` built once from an SPI — after the seed files the build owns
  have loaded, before the web server takes traffic. Their rows change only at
  startup, so they never reload; read before they are built, they throw. The
  scope registries (`ScopeApplicabilityResolver`, `IdentityScopeCompiler`,
  `ModelDefaultScopeRegistry`) and the snapshot provider's navigation ancestry
  are startup snapshots too.
- **Cached permission snapshots** (`perm:{tenant}:user:{user}`) carry the build
  that computed them (`buildStamp`: version@buildTime, from build-info); the
  provider reads another build's entry as a miss, so during a rolling deploy
  neither version serves snapshots the other computed from its own startup state.
- **`EndpointCoverageValidator`** — startup (`ApplicationReadyEvent`) check that
  every Spring MVC handler URL is covered by a permission in the `EndpointIndex`
  (or a public / authenticated-bypass pattern); log-only, never fail-fast.
- **`PermissionServiceImpl`** — the data-plane `PermissionService` that
  `ModelServiceImpl` calls transparently at the CRUD boundary for scope
  row-filtering, field masking and write guards; registered via
  `@Bean @ConditionalOnMissingBean` (an app may override, e.g. a no-op stub).

## Principals

Three, and the third is not a third admin.

| | Endpoint gate | Row scope / field mask / write guard | Where its reach comes from |
|---|---|---|---|
| `SUPER_ADMIN` | platform + shared navs | skipped | the platform's own modules |
| `TENANT_ADMIN` | everything its tenant's plan entitles | skipped | that plan |
| `CONSULTANT` | everything its tenant's plan entitles | **skipped** | that plan, for as long as the grant lasts |

The line the whole design rests on is the split between two predicates on
`PermissionInfo`:

```java
isAdmin()            // SUPER_ADMIN or TENANT_ADMIN — asked by the ENDPOINT and NAV checks
hasFullDataAccess()  // isAdmin() or CONSULTANT     — asked by every DATA-plane check
```

A consultant reads the tenant's data unrestricted — that is what they were brought
in to work on — but the MENUS they get are whatever the tenant bought, no more.
Merging the two predicates would silently sell a tenant's entire menu to whoever
authorized a consultant into it.

`CONSULTANT` is **derived from the acting account, never stored as a `Role`
row**. A stored role would appear in the tenant's own role management, which this
one is explicitly not supposed to be visible in; and the entitlement cleanup
hard-deletes role grants on a plan downgrade without restoring them, so one
downgrade would strip every consultant in that tenant permanently, with no role
left for anyone to put back. Derived, an upgrade takes effect the moment it is
bought and a downgrade narrows on its own.

Whether the derived principal may still act **is not part of the snapshot** — see
`ConsultantAccessChecker` below and step 5 of route admission.

## The SPI seams

`permission-starter` defines the **contract**; someone else provides the
**data**. `PermissionService` lives in `softa-orm` (because `ModelServiceImpl`
calls it directly); the rest live in `io.softa.starter.permission.spi`.

| SPI | Location | Purpose | Default (this module) / real impl |
|---|---|---|---|
| `PermissionService` | `softa-orm` | data-plane scope / mask / write guard | `PermissionServiceImpl` |
| `ScopeContributor` | `permission-starter.spi` | one scope type → `Filters` | code contributors (Custom / DepartmentSubtree / ManagedDepartments) |
| `PermissionSnapshotProvider` | `permission-starter.spi` | `(tenantId, userId) → PermissionInfo` | `DefaultPermissionSnapshotProvider` (builds via 约定读) — or `RedisPermissionSnapshotProvider` (read-only) for pure-enforce |
| `PermissionEndpointSource` | `permission-starter.spi` | endpoint → permission rows | `DbPermissionEndpointSource` |
| `SensitiveFieldSetSource` | `permission-starter.spi` | sensitive-field-set defs | `DbSensitiveFieldSetSource` |
| `EntitlementService` | `softa-orm` | tenantId → the modules its plan entitles | tenant-starter; **optional** — absent = everything entitled |
| `ConsultantAccessChecker` | `softa-orm` | accountId → may this account still act, right now | user-starter; **optional** — absent = the question is never asked |

Every SPI ships a **`@ConditionalOnMissingBean` default in this module**, so
permission-starter is self-sufficient: `DefaultPermissionSnapshotProvider` builds
the per-user snapshot from the RBAC config models **by name** (约定读 into view
DTOs), and the `Db*` sources read the endpoint / sensitive-field-set config the
same way. An app that needs different behaviour (a pure-enforce microservice with
an RPC re-sourcer, a no-op stub, …) registers its own bean and the
`@ConditionalOnMissingBean` steps aside.

**`user-starter` and this module stay ⊥** — no compile dependency in *either*
direction, main or test. The last two rows are how a question can still cross that
line: they are declared in `softa-orm`, the layer both sides already depend on, and
injected `required = false`. The engine asks; whoever installed the starter that
knows the answer provides it; a deployment with neither still starts. That is also
why `ConsultantAccessChecker` names a business concept inside the framework — a
deliberate trade, taken because there is no third place for the contract to live,
and recorded on the interface itself.

## Package layout

```
config/       PermissionStarterAutoConfiguration
spi/          PermissionSnapshotProvider · PermissionEndpointSource(+Def)
              SensitiveFieldSetSource(+Def) · ScopeContributor
              PermissionInfo · ScopeRule · ScopeType   (snapshot + scope value types)
spi/support/  AbstractCacheAsideSnapshotProvider · RedisPermissionSnapshotProvider
              DefaultPermissionSnapshotProvider (约定读 build, monolith default)
              DbPermissionEndpointSource · DbSensitiveFieldSetSource
              (JSON columns coerced via softa-base JsonUtils.toStringList)
scope/        ScopeRuleCompiler · ScopeApplicabilityResolver · IdentityScopeCompiler · ScopeFilterTemplates
              DataScopeType (+ data-system/DataScopeType.Builtin.json) · DataScopeTypeReader
              + org-scope support (EmployeeContextEnricher, Department*Resolver, PermissionScopeConfig)
              SubtreeFilterRewriter · IdPath   (a caller-written CHILD_OF → the target's idPath)
scope/contributor/  Custom · DepartmentSubtree · ManagedDepartments
index/        EndpointIndex · EndpointCoverageValidator
sensitive/    SensitiveFieldSetCache
interceptor/  PermissionInterceptor · PermissionInterceptorProperties · PermissionWebMvcConfig
              AdmittedRequest   (the permissions the gate admitted this request on)
service/      PermissionServiceImpl
validation/   CompanyReferenceGrantValidator   (a company named by a field, judged by the write's grant)
              EmployeeIdentityCacheEvictor     (an employee's cached identity, dropped when a write moves them
                                                or changes who manages a department)
```

## Snapshot re-sourcing

The per-user snapshot is cached under a canonical key — the single source of
truth is `PermissionSnapshotProvider.userSnapshotKey(tenantId, userId)` →
`perm:{tenantId}:user:{userId}`. The producer (`DefaultPermissionSnapshotProvider`)
and every reader use it (user-starter mirrors the shape in `PermissionSnapshotKey`
for its own cache reads / evictions), so the key can never drift.

**Monolith default** — `DefaultPermissionSnapshotProvider` (standalone; its `get()`
carries `@SkipPermissionCheck` so the config reads bypass scope filtering) is a
3-tier cache-aside: request-scoped → Redis (`perm:`, TTL 1h) → **build** from the
RBAC config models by name (约定读 into view DTOs). A user with no active roles
gets a non-null empty-grants snapshot; only a build failure (RBAC models absent /
DB error) fails closed to null.

**Pure-enforce re-sourcing** — `AbstractCacheAsideSnapshotProvider` is the reusable
skeleton (`get()` is `final`):

```
read cache ─ hit  → return
           └ miss → single-flight → resolveOnMiss(t,u) → back-fill → return
                    (any failure → null → caller fails closed)
```

Its one shipped subclass, `RedisPermissionSnapshotProvider`, has `resolveOnMiss →
null` (a fail-closed cache reader — correct when a principal keeps the cache warm).
**Cross-process re-sourcing is deliberately out of the framework**: a pure-enforce
microservice provides its own subclass — forward to the principal's
`GET /me/uiContext`, an internal RPC, a local DB rebuild, … Transport, discovery
and service-to-service auth are **deployment** concerns; the SPI + template are the
framework's whole contribution.

`PermissionEndpointSource` / `SensitiveFieldSetSource` defaults
(`DbPermissionEndpointSource` / `DbSensitiveFieldSetSource`) read the
`Permission` / `SensitiveFieldSet` config by **model name** (convention read,
guarded by `ModelManager.existModel`). These are boot-time config reads, so a
standalone service with DB access needs no extra wiring.

## Scope engine

Scope **types are data**; their compilation is **code only where it must be**.

- **Type registry (data)** — `DataScopeType` (seed `data-system/DataScopeType.Builtin.json`; it and
  `data-system/ModelDefaultScope.Builtin.json` are platform files the app lists under `platform` in its
  `seed-manifest.yml`, since an unlisted file never loads)
  holds each scope type's metadata: `appliesToAll` (ALL / CUSTOM); for **identity
  types** a `filter` template (+ `identityModel` / `identityFilter` for the model-swap);
  for **code-contributor types** an explicit `applicableFields`.
  `ScopeApplicabilityResolver` reads it (via `DataScopeTypeReader`) to answer "which
  scope types apply to model X" — for identity types deriving the applicable fields
  from the `filter` template's field references (`ScopeFilterTemplates.fieldRefs`), so
  applicability and compilation share one source. The role wizard in user-starter
  derives the same answer by reading `DataScopeType` by name, with no engine dependency.
- **Identity scopes → data-driven filter template** — `SELF` / `DIRECT_REPORTS` /
  `CREATED_BY_SELF` are all `<field> = <a value from the caller's
  identity context>`, expressed as a `filter` template whose leaf value is an
  `EnvConstant` placeholder (e.g. `["employeeId","=","USER_EMP_ID"]`).
  `IdentityScopeCompiler` emits that template as a `Filters`; **the placeholder is
  resolved at SQL-build time by `FilterUnitParser`** — the same path `CUSTOM` uses, so
  there is no bespoke `principalSource → value` switch. Model-swap uses `identityFilter`
  on the `identityModel` (e.g. `SELF` filters `id` on `Employee`, `employeeId`
  elsewhere). It fails closed (`new Filters()`) when a required identity value is
  absent — an `EMP_INFO` token (`USER_EMP_ID` / `USER_COMP_ID` / …) with no `EmpInfo`,
  or `USER_ID` with no userId (object-presence check keyed on `EnvConstant`; the value
  itself stays with `FilterUnitParser`). Adding such a type = **an enum value + one
  seed row, no compilation code** (see [Adding a scope type](#adding-a-scope-type)).
- **Code contributors** — types needing runtime I/O or arbitrary expressions keep a
  `ScopeContributor`: `DepartmentSubtree` / `ManagedDepartments` (resolve deptId →
  idPath via `DepartmentIdPathResolver`, build a subtree prefix filter) and `Custom`
  (evaluate an admin-authored `scopeExpr`). These read `Employee` / `Department` by
  model name via `ModelService`; `ModelManager.existModel` lets a non-HR app degrade.
  The department anchor is the field named `departmentId`: a ToOne to `Department`
  (stored, or a dynamic cascade such as `employeeId.departmentId`) is filtered on its
  `idPath` through the join; a **plain department-id column** under that name — a framework model that
  cannot relate to the application's `Department`, such as `FlowInstance` — is
  filtered `departmentId IN (the subtree's department ids)`, the ids picked from the
  cached department tree (`DepartmentCascadePathResolver.resolveIdColumn`,
  `DepartmentIdPathResolver.subtreeIdsOf`). The same name is what makes the two types
  applicable to the model (`DataScopeType.applicableFields`), so the role wizard offers
  them either way.
  `AllReports` follows the reporting line down from the caller, every level, through
  `ReportingLineResolver` — the tenant's `{employeeId → piEmployeeId}` map, cached per tenant
  in Redis (`reporting-line:{tenantId}`) the way the department tree is, evicted by the app
  through `ReportingLineResolver.evict` whenever a manager changes, five minutes as the
  backstop — and compiles to the people found: `id IN (...)` on `Employee`, `employeeId IN (...)`
  on a model whose records belong to an employee. `DIRECT_REPORTS` is its first level only.

`ScopeRuleCompiler` dispatches each rule: `ALL` → no filter → a registered
`ScopeContributor` → its `compile` → the `IdentityScopeCompiler` data path →
fail-closed. Fail-closed for an inapplicable / empty rule is `WHERE 1=0`
(`ScopeRuleCompiler.matchNone()`), never "no filter".

### A subtree operator in the caller's own filter

Everything below narrows what a caller may see. `appendScopeAccessFilters` does one thing before any
of that, to the filter the caller *wrote*: a `CHILD_OF` naming a ToOne is rewritten onto the target's
`idPath`.

Left alone it is wrong rather than merely unsupported. `CHILD_OF` compiles to a `LIKE` on the column
it names, and that column holds an id, so `department_id LIKE '873%'` matches by numeric coincidence
rather than by tree position. `SubtreeFilterRewriter` moves the condition to where the tree actually
is and splits it into root + descendants — the same two branches `DepartmentSubtree` emits, and for
the same reason (a segment has no trailing separator, so `1/12` is otherwise a prefix of `1/120`).

A relation qualifies by **shape**, not by name: the target has a `STRING` field named `idPath` and a
ToOne back to itself. A second tree therefore works without an edit here, and a plain reference is
left exactly as the caller wrote it. Ids that resolve to nothing — unknown, soft-deleted, another
tenant's — become `matchNone()`, never a dropped condition.

It runs **before** the early returns below, not after. The rewrite answers what the caller asked; it
does not restrict. An administrator and anything under `@SkipPermissionCheck` ask the same question
and need the same answer, so placing it after the bypass would leave exactly them with the broken one.

`IdPath` holds what a materialized path looks like — the field name, the separator, the rule for
appending the suffix to a cascade path, and the two-branch condition itself — shared with the
contributors so they cannot drift. The ORM keeps its own copy of the separator for `PARENT_OF`
(`StringTools.splitIdPath` splits on it to turn a path back into ids), which is below this starter
and not reachable from here; the two have to be changed together.

**What a model must do to be a tree, and what nothing does for it.** The recognition above is the
whole contract: a `STRING idPath`, and a ToOne to itself. Nothing registers, and no annotation says
"tree". But nothing maintains `idPath` either — this starter only ever reads it. The model that owns
the tree computes it on create and, which is the part that gets forgotten, **rebuilds the whole
subtree when a node moves**. A stale path is not detected here; the filter simply answers about the
branch the node used to sit under. A prefix index on the column is likewise the model's business.

**Getting the name wrong fails silently.** `idpath`, `id_path`, `pathIds` — the shape check does not
match, no rewrite happens, and there is no warning. The `CHILD_OF` then reaches the database as
written, as a `LIKE` on the id column, and returns whatever shares leading digits. That is the cost
of recognising a tree by convention rather than by declaration, and the reason the name cannot be a
setting: recognition is built on it.

### No grant: what happens then

A model the caller holds no rule for does **not** simply open. `appendScopeAccessFilters` runs down a
fixed order, and each step is there because the one before it would answer the wrong question:

1. **An explicit rule wins.** Whatever an administrator configured — including a deliberate narrowing —
   is compiled and applied. Nothing below can override it.
2. **Real business data fails closed.** `hasForwardAnchor` asks the registry whether any non-universal
   scope type applies (an employee / department / company field a rule could restrict on). If one does,
   the model is data someone was supposed to grant, and no grant means no rows.
3. **A country value domain is readable.** `multiCountry` + not multi-tenant: a table whose rows are one
   country's allowed values for some field. Row-scoping one is meaningless — the rows are the domain of a
   dropdown, so anyone who can open the form needs all of them — and the country axis already narrows
   them, which is data correctness rather than authorization. **Writes are untouched**; maintaining a
   value domain is gated by the endpoint permission on its page. Seven models qualify today
   (`IdType`, `PassType`, `ResidenceStatus`, `EmploymentType`, `HighestEducationLevel`,
   `HighestEducationTrack`, `WorkPattern`); list them with
   `SELECT model_name FROM sys_model WHERE multi_country = 1 AND multi_tenant = 0` — note the column is
   `tinyint(1)`, so comparing it to `'true'` silently matches the complement.
4. **An anchorless child follows its owner.** `findReferencer` looks through the models the caller *was*
   granted for one pointing at this one, and re-enters scope for that parent. The join model of a
   many-to-many field counts as the granted record's child, through its left key (`joinLeft`): the links
   are that record's own, and are written as the caller, so without the edge a link could be added but
   never removed. A record a many-to-many field links to is a shared reference, as a many-to-one target
   is. A disabled owner counts as an enabled one does: it is still opened by id, and what hangs off it is
   read there — a closed account keeps showing its entries to whoever may read the account. The same goes
   for a condition on a related record's field, which reads the record enabled or not.
5. **Otherwise, closed.**

Step 3 exists because steps 2 and 4 between them left a hole. `IdType` is referenced only from
`EmployeeProfile`, which a role reaches *through* `Employee` rather than being granted in its own right
(the wizard does not offer OneToOne children as separately grantable), so step 4 finds no granted
referrer and the read returns nothing — an ID Type dropdown reading "No options available" with the rows
present and the country filter correct. Full write-up, including the three predicates that were measured
and rejected: wiki `Permission-Architecture-v2` 附录 B.

Deliberately **not** covered: `CountryRegion`, `Currency`, `CountrySubdivision`, `Bank`. The first three
are not `multiCountry` and must not be marked so — they *are* the country and currency masters, not data
partitioned by country. `Bank` should be (its rows are per-country) and is pending that change. Until
then they need an explicit grant, as they always have.

**There is no company scope type, and the company axis is not a scope rule.** A `LEGAL_ENTITY`
identity type existed — `["legalEntityId","=","USER_COMP_ID"]` — and was retired, because an identity
template resolves from *the caller*: one role scoped that way granted each holder their own company, so
an HR in company A saw all of A's records and the same role in B saw B's. Which companies a role may
reach is a property of the role. It is configured as the role's ordinary data scope **on the company
model itself** (`role_data_scope` where `model = ModelConstant.COMPANY_MODEL`), which
`DefaultPermissionSnapshotProvider.readGrantedCompanyIds` compiles through this same engine and
materialises into `PermissionInfo.grantedCompanyIds`; `PermissionServiceImpl.companyScope` then bounds every
`@Model(multiCompany)` read by it — the grant is the only company narrowing there is; the header-driven
selection that used to narrow within it went with the header switcher. The same build reads the **countries** behind the grant into `PermissionInfo.grantedCountries`
("my countries") — a concrete set even for an unrestricted grant (every company of the tenant),
because an administrator of an SG-only tenant works in SG whatever a value domain was seeded for. The
interceptor bridges both onto the framework `Context` (`grantedCompanyIds` / `grantedCountries`)
beside the role codes, so the ORM can read them without importing this module; `null` there means
"unknown — do not narrow", which is what public and bypass endpoints get. One row therefore bounds both the company switcher's own list and everything behind it —
before, a separate `RoleCompany` table held the grant and the two could disagree, so narrowing the
company scope while leaving the grant alone still showed every company's departments and reports.
A rule that genuinely wants "the caller's own company" is still expressible as a `CUSTOM` rule naming
`USER_COMP_ID`, where the per-user behaviour is visible in the configuration rather than implied by a
type name. Retiring the type needs its stored rows migrated **before** the new binary: `ScopeType.valueOf`
skips an unknown name silently, and a model left with no rule is not narrowed at all. An app upgrading
across the retirement ships that migration with its release; the MySQL script softa shipped for it is in
git history (`git show ae7d9570^:deploy/migrations/mysql/V40__retire_legal_entity_scope_type.sql`).

### Adding a scope type

**Identity-shaped** (`<field> = <a value from the caller's context>`) — no
compilation code, two declarations:

1. A `ScopeType` enum value (the stored `scopeType` string is validated by
   `ScopeType.valueOf`; unknown values are skipped, so this is required):
   ```java
   MY_PROJECTS("MyProjects", "Projects I lead")
   ```
2. A `DataScopeType.Builtin.json` seed row with a `filter` template:
   ```json
   { "id": "MY_PROJECTS", "name": "My Projects", "sortOrder": 35,
     "filter": ["projectLeadId", "=", "USER_EMP_ID"] }
   ```

A grant `{"scopeType":"MY_PROJECTS"}` on a model carrying `projectLeadId` then
compiles to `WHERE project_lead_id = <caller.empId>` via `IdentityScopeCompiler` +
`FilterUnitParser` — no contributor, no compiler change (applicability is derived
from the template's `projectLeadId` reference). Need a per-model anchor swap? add
`identityModel` + `identityFilter`. Need an admin-fixed value? author a `CUSTOM`
grant with the value baked into its `scopeExpr` (no longer a type-level column).

> **Why the enum too?** `parseScopeRules` validates the stored code via
> `ScopeType.valueOf` and `ScopeRuleCompiler` dispatches on an `EnumMap`, so a code
> with no enum value is silently dropped. Keeping the enum (rather than a plain
> String code — an intentionally-deferred design, see the split ADR's decision ④)
> is a deliberate trade: `DataScopeType` is **seed data the build owns (it loads at startup)**, so
> the enum value and the seed row are *both* build-time anyway — dropping the enum
> would save one line, not unlock runtime/no-deploy scope-type addition (that also
> needs `DataScopeType` writable at runtime). The enum buys compile-time safety for
> the code-referenced `ALL` / `CUSTOM` (special-cased in the compiler) and a
> canonical registry of the types the code knows.

The `filter` leaf placeholder must be one the framework already resolves — `USER_ID`
/ `USER_EMP_ID` / `USER_POSITION_ID` / `USER_DEPT_ID` / `USER_COMP_ID` / `NOW` /
`TODAY` / `YESTERDAY` (`EnvConstant` + `FilterUnitParser.convertEnvParameter`). A
**new** principal attribute needs a `Context` / `EmpInfo` field + an `EnvConstant`
token + a `FilterUnitParser` case first — one shared framework registry (also used by
`CUSTOM`), not a per-type switch.

**Anything else** (runtime DB lookup, subtree, arbitrary expression) — write a
`ScopeContributor` (`@Component`; `scopeType()` + `compile()`). The enum value is
still required; the `DataScopeType` row then carries only `applicableFields` (no
`filter`). See `DepartmentSubtreeScopeContributor`.

## Grant pairs: each role answers for itself

A role is a **grant pair** — the actions it holds, the rows it reaches and the sensitive field sets it
shows, taken together. A user with several roles gets each role's answer and the answers added up; the
roles are **not** first merged into one union of actions, one union of scopes and one union of sets.
Merged, a role seeing every employee and a role editing one department's would edit every employee.

The snapshot keeps both shapes: `PermissionInfo.roleGrants` (one `RoleGrant` per role: its permissions,
its scope rules per model with their `scopeCondition`, its sensitive sets, its company grant) for the
data plane, and the old unions for menus, endpoint admission and the "my companies / countries" domains.
"My companies" is the union of the roles' own company grants, unrestricted as soon as one role's is (a
role with no rule on the company model reaches every company), so the domain matches what the data
plane lets the user reach.
The shape changed, so **clear `perm:*` after deploying**; a snapshot cached before that reads by the old
union until it expires.

**Department grant conditions and exemptions.** Besides departments named once for everyone, the grant may
hold conditions worked out for the holder: `OWN_DEPARTMENT` and `MANAGED_DEPARTMENTS`, read from the request's
employee and each taken with everything under it; `REPORTS_MANAGED_DEPARTMENTS`, the departments managed by anyone
below the holder on the reporting line — every level, whatever their status — each with everything under it, worked
out by `ReportManagedDepartmentResolver` once per request; and `DIRECT_REPORTS`, a row whose manager is the holder. A
record has to meet any one of the rules in the grant. They are kept by name on the snapshot
(`RoleGrant.departmentConditions`) and resolved per request; without an employee they contribute nothing.
`DIRECT_REPORTS` applies where the type does (below); a model it does not apply to is judged by the rest.
A role's scope row can set `departmentGrantExempt`: the role views that model's records in every department
(`RoleGrant.departmentExemptModels`). Viewing only, in lists and on detail pages — creating, updating, deleting
and exporting stay within the grant, which is why the data plane computes a role's rows separately for those. It
can be set only on a model the grant bounds.

`DataScopeType.roleLevelOnly` marks a type the wizard offers at role level and on no model card
(`DEPT_SUBTREE`, `MANAGED_DEPARTMENTS`); a rule of the type already stored on a card still compiles.
An identity type applies to a model carrying the fields of its `filter`; failing that, for a type whose
`identityFilter` anchors on something other than `id`, to one carrying that anchor, or whose records belong to
an employee through `employeeId` — so `DIRECT_REPORTS` reaches `employeeId.piEmployeeId` on a leave request. Models
with neither do not take it (`ScopeFilterTemplates.forModel`, mirrored by the wizard).

**Department grant.** Beside its company grant a role may carry a department grant: the departments it
reaches, each with every department under it. It is stored on the role itself (`Role.departmentGrant`,
written by the role wizard's `roleUpdate`), not as a data scope on `Department` — that row is the role's
per-model rule for reading departments and stays one. The value is a JSON array of rules in the
data-scope form: `{"scopeType":"ALL"}`, `{"scopeType":"DEPT_SUBTREE","scopeExpr":{"deptId":"<id>"}}`, and the
conditions worked out for the holder above; three states as for companies — column `null` unrestricted, `ALL`
unrestricted, anything else exactly what it names (`[]` = none). The
snapshot keeps, per role, the `idPath` of each granted root (`RoleGrant.grantedDepartmentPaths`, roots read
past the department model's active control, so a disabled root still bounds what is under it), and
`PermissionServiceImpl` ANDs a subtree match on those paths onto that role's rows — `departmentId.idPath`
on every model with `departmentId` as a to-one onto `Department` (its cascade path when that field is
dynamic), `idPath` on `Department` itself — next to the company grant, per role, before the roles are
OR-ed. A model declares where its rows belong by declaring `departmentId`; one without it is not bounded by
the department grant. A record an employee owns through a one-to-one or one-to-many field needs none: it is
read and written through its owner (below) and follows the owner's rows. A record reached on its own that
belongs where its employee does declares `departmentId` as a dynamic cascade of `employeeId.departmentId`.
A `departmentId` that is no such anchor (a plain number column) bounds nothing. The read is live,
so a department created under, or moved into, a granted subtree is in it at once and one moved out leaves it at
once; a move also drops the tenant's snapshots, which hold the granted roots' paths, so a granted root that moves
keeps its subtree. An application's event adapter says which it is — `DepartmentIdPathResolver.evict(tenant, false)`
for a change that rewrites no stored path (a create, a delete, disabling, a rename) drops only the cached tree;
`evict(tenant)` or `evict(tenant, true)` for a move drops the snapshots as well. A snapshot built from the old paths
and written back after that clear removes itself (`PermissionSnapshotProvider.departmentPathsMarkKey`).
A sub-record the role holds no rule for follows the record that owns it, so an exemption on `Employee` also
shows that person's own sections. A department just inserted, whose path the application writes
after the insert, is judged by its parent's path, so a role may create one under a department it is
granted (not at the top). There is no user-level union.
Who may hand a grant on is judged by user-starter's `RoleGrantCeiling`, on a save and an assignment alike: a role
with no department grant is wider than a caller bounded by one.
The company grant is judged there by the companies named: a role may be given any of the ids a caller role's rules
list together, in any order and as one rule or several, the way the snapshot adds them up. A `CUSTOM` rule naming
no fixed ids (a predicate, a placeholder) is compared as written, since what it reaches can change.
A model whose department reference is configuration rather than ownership names that field otherwise
(not `departmentId`), and is not bounded. A person's own department and managed departments are read from the
request's employee (`emp-info:` cache), which `EmployeeIdentityCacheEvictor` drops after any write moving them or
creating, deleting or changing the managers of a department (`EmployeeContextEnricher.MANAGING_FIELDS`), for the
managers before and after, and which reads managed departments enabled or not, as the tree does. With no role carrying a grant, nothing changes.

**Rows, per action.** The row scope of an action on a model is the OR of the scopes of the roles that
hold that action (`holders`), each role bounded by its own company grant and its own `scopeCondition`
(an optional `Filters` AND-ed onto that role's rules for the model). Which action is asked:

- a read asks `READ`; a write by id checks the ids against `UPDATE` / `DELETE` holders;
- a record owned by another model (a one-to-one section, a keyed one-to-many row) is also read by the roles
  reading its owner when the only views of it come from pages that refer to it (`EndpointIndex.viewedOnlyByReference`):
  the owner's page registers no view of it, and a reference elsewhere must not shut its readers out. Each reaches the
  records of the owners in its own range. A model with a page of its own, or whose endpoints a permission lists,
  keeps to the holders of that view;
- a read made *for* another action carries it in `AccessScope` (`io.softa.framework.orm.service`) — an
  export reads under `AccessScope.callAs(AccessType.EXPORT, …)`, so it reaches only the rows the
  exporting roles reach, an exemption from the department grant not counting, which may be fewer than the list
  shows (`POST /export/countExportable` gives the number);
- a create is refused when the new row falls outside every creating role's scope
  (`The record is outside your data scope.`);
- `@RequirePermission` checks a custom endpoint's id / filters against the roles holding the permission
  that admitted the request — see *Custom endpoints and custom permissions* below — or, without one,
  against `accessType`.

A role holds an action on a model when one of its permissions reaches any standard endpoint of that
action on that model (`EndpointIndex.modelActionPermissions`): the endpoints a permission derives, its
relation lookups included, or a hand-listed `VERB /Model/suffix` whose suffix is in the action's
standard list — a permission listing only `POST /Employee/updateList` holds `update` on `Employee`.

When no role holds the action, or the action has no registered permission, the old union scope applies,
so a model nobody configured per action behaves as before. Export is the exception to the first case:
the export endpoints are shared by every model, so the gate cannot tell which model's export admitted
the caller, and an export of a model whose export permission is registered but held by none of the
caller's roles reaches no row (and shows no sensitive field).

**Companies named by a field, per action.** Row scope bounds a record by its `companyId`. Every other
stored to-one field onto the company model — the entity a contract is signed under, the one an employee
is employed by — is judged by `CompanyReferenceGrantValidator` at the write roots, so the generic
endpoints, custom ones and imports all meet it: on create when it is set, on update only when the write
changes it, against the company grants of the roles holding that write
(`PermissionService.getGrantedCompanyIds`) — on update only the roles among them reaching the row, as each role
answers for its own rows and companies together. The company list as the user reads it is no answer — it is
the union, and a role with no company grant reaches every company. A record already naming a company
outside the grant stays editable in its other fields; writes made without permission checks pass;
`dynamic` and cascaded fields and projections are not judged. A form's company picker
(`POST /Company/searchName` with a `sourceRecord`, on an update by the roles reaching that record) and an import
template's company column offer the same companies, none when the write is granted none.

**Departments chosen by a picker.** A picker reading `POST /Department/searchName` or `POST /Department/searchList`
with a `sourceRecord` (`{model, recordId}`) offers what that write may choose: the departments of the roles holding
the write on `model` — create when `recordId` is absent, update when it is set — exemptions left out, since they lift
the grant for viewing only (`PermissionService.getWritableDepartmentScope`). It narrows only where the picked
department places the record, on the department model and models with a `departmentId` of their own; an admin and a
holding role with no department grant are left as they read. So is a picker naming another
field in `sourceRecord.fieldName`: a department it names does not decide whose the record is. So is a holding role
with `DIRECT_REPORTS`, on a model the type applies to: the holder's reports can sit in any department, so the picker
cannot tell which the write will accept and the save's own check decides. On a model it does not apply to, the role
offers the departments it names or works out, none if there are none. A request naming no `sourceRecord` reads the
list as ever.

A model written only through custom endpoints — a contract saved through `POST /Contract/upload`
— has no holder of its standard write, and the fallback below would hand the choice to every role,
the self-service role's "every company" included. For the company grant only, no holder is read as:
the roles holding a permission that admitted the current request, when its path names the model
(`AdmittedRequest`, recorded by the endpoint gate); otherwise the roles holding a permission that lists a
custom write endpoint on the model (`EndpointIndex.customWritePermissions` — what a picker asks before the
save, leaving out endpoints whose name begins with a read verb: `search`, `preview`, `list`, `count`, `export`, `get`,
`query`, `find`, so a role that may only preview does not choose companies); every role only when neither names one. Row scope keeps the fallback as it is.

**Which model the shared export and import endpoints may serve.** `/export/*` and `/import/*` take the
model as a parameter, so the gate admits anyone holding the export (import) of *some* model;
`hasModelExportGrant` / `hasModelImportGrant` answer for the model named, before a row is read. The
caller must hold a permission registered for that model's export (import). Only the platform
administrator passes on its role. A tenant administrator is answered from its snapshot, which lists
exactly what its menus reach; passing it on its role would let it export or import, whole, a model
whose page is the platform's or outside its plan. A model with no such permission registered
stays granted, bounded by row scope — except to a caller who reads past row scope (a tenant
administrator, a consultant) when the model is not multiTenant: one table holds every tenant's rows.
An import is refused, too, when the model has a page of its own — some permission's navigation names
it (`EndpointIndex.hasPage`) — and that page registers no import: the page left it out, as the User
Accounts page does. Row scope bounds no created row, and an import writes through `ModelService`,
past the rules the model's own controller holds. A model no page names — a child record imported
only through a template — stays importable.

**Sensitive fields, per row.** A sensitive field is visible on a row only when a role that reaches the
row also holds the field's set; editable only when one role holds the write action, the set and the
row together. `fieldPlan` splits a model's sensitive fields into blocked (no reading role grants them),
perRow (some do) and open; only the per-row ones cost a query, so a single role, or roles
granting the same sets, mask model-wide as before. Within one request each field plan and each role's
rows are worked out once and remembered on the request (`PermissionServiceImpl.RequestMemo`); a role's
rows depend on data, so every write check forgets them, and off a request thread nothing is remembered.
Consequences:

- `maskRows(model, rows)` masks rows read outside the standard path (change logs);
- a filter on a per-row field matches only rows where it is visible; a sort on it is dropped; a
  grouping or aggregate on it is refused (`guardQuery`); a filter on a blocked field matches nothing.
  This holds on reads that ignore the row scope too (`searchName`);
- a path through relations, to-one or to-many, into another model's sensitive field
  (`employeeId.salary`, `payItems.amount`) is judged by that model's plan: blocked matches nothing;
  per-row becomes `employeeId IN` the target ids where the condition holds and the field is visible,
  read up front; sorts and groupings on such a path follow the same rules. Through a to-many relation
  a negative condition (`!=`, `NOT IN`, `NOT CONTAINS`, …) asks about every related row, hidden ones
  included, so on a per-row field it matches nothing. `conditionFieldsNotSeenEverywhere` judges both
  kinds of path alike, so a dynamic role's rule testing such a field is refused;
- a *selected* path into another model's sensitive field (`managerId.salary` in a list's fields, or a
  `dynamic` cascaded field declared over one) is masked by that model's plan with no extra step: the
  read pipeline fills it from the target rows it re-reads by id through `searchListIgnoringRowScope`,
  which waives the row range only — the target's blocked fields are dropped from that read and its
  per-row fields masked by the target rows' ids, so the value lands null unless a role granting the
  field there reaches the related row. The same holds for to-many expansions (sub-queries): the child
  rows are re-read and masked by the child model's plan;
- known limit: a *stored* cascaded field is a copy written onto the model
  that declares it, so only that model's own sensitive sets cover it — register the copy in a set of
  its own model if it must be masked;
- a write is judged by what it changes, not by the keys it carries: a sensitive field given as null
  on a create writes nothing and is not refused; on an update a null that clears a stored value needs
  the set, while a null over a stored null is not counted (`getWriteGuardedFields` tells `updateList`
  which stored values to read back);
- a batch update is judged row by row: rows are grouped by the sensitive fields each actually writes
  and each group is checked on its own ids, so a row that only renames is not refused because another
  row in the batch sets a field its editors may not;
- a refused write names the set by its `shortName` (falling back to its `name`), worded `update` inside an import (`ImportScope`)
  and `edit` elsewhere.

**Record access.** `POST /{model}/getRecordAccess` answers, per record, which sets are hidden or
read-only and which of `UPDATE` / `DELETE` the caller may perform — including the sets of owned children
shown on the record's form (`attachedTo`). `GET /{model}/getCreateAccess` answers which sets a new
record's form must not show. They describe only the caller's own access, and judge by fields as the mask
does: a set is hidden only when none of its fields is granted by a reading role that reaches the record
(through any set covering the field), and read-only when some are but none by an editing role — so a
section whose values the read returns is never reported hidden because another set also covers them.
Each answer also carries the same verdict **by field** — `hiddenFields` / `readonlyFields` (and
`hiddenFields` on a create), keyed by the model each field belongs to — for a screen that judges one
field at a time: a list cell, a form field outside any section that declares its set. These are judged
field by field, as the mask and the write check are, so a set counted editable because one of its fields
is can still list its other fields as read-only.

**Custom endpoints and custom permissions.** A custom endpoint stands for an action of its own — cancel a
termination, sign a payslip — that no standard endpoint does, so the roles holding a standard action
cannot say who may perform it. Judged by `READ`, every role that may view the model lent its rows: a
role that may cancel terminations in one department, held beside a directory role that views everyone,
cancelled anyone's. The roles that can answer are the ones holding the permission the endpoint gate let
the request in on, which `AdmittedRequest` keeps for the rest of the request. With
`permission.custom-endpoint-scope: enforce`, `@RequirePermission` checks ids
(`checkIdsAccessHeldBy`) and rewrites filters (`appendScopeAccessFiltersHeldBy`) against those roles'
rows — inferred, never declared on the annotation, so it cannot drift from the permission seed:

- an endpoint registered under several permissions is reached through the holders of any of them, as the
  gate lets in a holder of any;
- an endpoint every signed-in user may call is admitted on no permission and keeps `accessType`;
- a permission none of the caller's roles holds is refused, never answered with every role's rows — the
  gate already required one, so an empty set of holders is a misconfiguration, not "nobody said";
- a snapshot without per-role grants is one combined role, as everywhere else;
- an exemption from the department grant does not count: it lets a role view past the grant, and a custom
  permission is never just viewing, whatever `accessType` the endpoint declares.

`report` (the default) keeps judging by `accessType` and logs every call the admitting roles would
refuse (`Custom endpoint scope (report): would refuse …`), and every filtered query whose range they would
change (`… would change the rows of …`, whether or not today's rows differ). A call already running with
permission checks skipped is not logged, as `enforce` lets it through; a refused batch is logged by its size
and first ten ids. `off` drops the log. Switching every annotated
endpoint at once changes who may call them, so an app runs `report` until those warnings are accounted
for, then `enforce`.

A permission that guards fields or a step rather than an endpoint — who may fill in a form's HR section,
who may reassign a leaver's reports outside an approval — asks the same question in code:
`PermissionService.holdsOn(model, ids, permissionIds)`. It is asked of the person, as the field mask is, so it
answers the same inside work running with permission checks skipped — an approval's writes, a step taken on the
caller's behalf — and passes only a call with nobody behind it. For buttons, `getRecordAccess` takes the custom
permissions to answer for (`{ids, permissions}`) and returns, per record, those the caller may use on it
(`permissions`) — so a page offers the action only on the records it will work on. It is judged by the scope
`holdsOn` uses, permissions held by the same roles share one query, and one call asks about at most 50. Both
stay within the department grant, as the endpoint check does.

**Approvals.** An approver rarely holds update on what they approve, so per-action scope would refuse
the approval's own writes. Approval endpoints check once, at the entry, that the approver can see the
request (`@RequirePermission`), and run the approval's writes past their row scope; the flow engine does
the same after confirming the actor is the node's approver.

**Anchorless models by id.** A model with no scope anchor that nothing grants is refused by id — except
where it declares a default scope (`ModelDefaultScope`): there reads, updates and deletes by id follow
the declaration for every caller. An `ImportHistory` row belongs to whoever ran the import, so the
import that ran as them can write its outcome back.

## Configuration

`PermissionInterceptorProperties` (prefix `permission`):

```yaml
permission:
  public-uri-patterns:            # bypass the interceptor entirely (login / health / …)
    - /login
    - /actuator/health
  authenticated-bypass-patterns:  # authenticated but no permission needed
    - /me/**                      # returns the caller's own data
  platform-only-patterns:         # closed inside every customer tenant; SUPER_ADMIN and the platform tenant only
    - /Plan/**                    # billing / provisioning / cross-tenant Ops
  platform-nav-prefixes: navigation.system.,navigation.studio.
  shared-nav-prefixes: navigation.crm.          # an example: pages both sides work in, on multiTenant models
  custom-endpoint-scope: report   # off | report | enforce — whose rows a @RequirePermission endpoint checks (Grant pairs)
```

The two prefix lists are **separate, and answer different questions**:
`platform-nav-prefixes` is what a tenant admin is kept OUT of; `shared-nav-prefixes`
is what both audiences are let INTO. A tenant admin's nav set is *every* nav minus
the platform prefixes (fail-open); the platform admin's is *only* the platform
prefixes plus the shared ones (fail-closed). Folding the two lists into one would
name system and studio twice, once under each meaning — the shape that drifts.
A platform prefix may sit inside a shared one: a tenant admin is tested against the
platform list alone, so the subtree is carved out for it, and the platform admin
keeps the whole module.

**Share only pages on multiTenant models.** A shared page is the same page on two
tiers only when its model is isolated by tenant. A tenant admin (and a consultant)
reads past row scope, so a shared page on a model that is not multiTenant hands it
every tenant's rows. message-starter's platform pages are such pages — the send logs,
`DeadLetterMessage`, `TenantMessageQuota`, `TenantMessageUsage`, the `Platform*`
models — so they belong under a platform prefix.

**A tenant's own roles never reach platform menus.** The prefixes decide the menus a
tenant admin and a consultant are computed; a custom role holds what was granted to
it. For every tenant but the platform's own, the snapshot drops granted navigations
under a platform prefix, and the permissions that hang off them even when they sit in
another navigation's grant row — a grant saved before a menu became platform-only, or
written around the role wizard, opens nothing. The platform tenant's roles keep them.

Both are read twice, by `DefaultPermissionSnapshotProvider` here and by
user-starter's `UiContextBuilder`, which assembles the same answer for the client.

Framework infrastructure (`/error`, `/actuator/**`, `/swagger-ui/**`,
`/v3/api-docs/**`, `/favicon.ico`) is excluded from the interceptor out of the
box.

## Route admission (`PermissionInterceptor.preHandle`)

1. Public URI → allow.
2. No authenticated user → reject.
3. No tenant on the context → reject (`ConfigurationException`, so monitoring can
   tell a wiring fault from a permission one).
4. Authenticated-bypass pattern → allow (caller's own data).
5. **Consultant whose authorization has ended → 414** (`ConsultantAccessChecker`).
   Asked here, ahead of *every* bypass below, because a consultant's access ends on
   a DATE and the snapshot's own TTL would keep a lapsed one inside a customer's
   tenant. Deliberately after step 4: the client that just learned its authorization
   ended still has to reach `/me/**` and the tenant list to render that.
6. Principal branches — each **bounded**, none a blanket allow:
   - **SUPER_ADMIN** → platform-only patterns exempt, then matched against its own
     snapshot (which `platformAdminSnapshot` narrowed to the platform + shared navs).
   - **TENANT_ADMIN** → platform-only patterns denied, then matched against its
     snapshot (which the tenant's plan narrowed) — this is where 版本计费 is enforced
     for an admin, who holds no static grants for a downgrade to strip.
   - **CONSULTANT** → the same gate as a tenant admin, reached by its own rule: a
     consultant's menus are the tenant's subscription in full. Two rules that agree
     today, not one rule.
   An **unregistered** endpoint passes SUPER_ADMIN only — the platform's own
   operations (seed data loading, cron triggers, upgrades) are such endpoints. A
   tenant admin and a consultant are refused it like anyone else, so a new controller
   or model verb is closed inside a tenant until a permission lists it.
   `EndpointCoverageValidator` logs every endpoint no permission lists.
7. **Platform-only pattern inside a customer tenant → 403**, for everyone who reached
   this step, whatever their grants. A tenant role can hold a permission that lists
   such an endpoint without anyone granting it: a standard view derives the lookup
   endpoints of the models it references, so a page over accounts registers the full
   read surface of a shared model the accounts point at — one with no tenant column,
   whose reads no tenant narrows. The pattern list is what keeps such a model to the
   platform. Users of the platform tenant itself are not refused.
8. Endpoint → required permission via `EndpointIndex`; **unmapped endpoint → 403**
   (unknown URLs are denied, not opened) — for everyone who reached this step.
   A permission that lists its endpoints by hand also brings what its pages ask
   before rendering, on the same model: an explicit `createOne` / `createList`
   brings `getCreateAccess`; an explicit `searchList` / `searchPage` brings
   `getById`, `getByIds` and `getRecordAccess` (one view, one row scope); an
   explicit `getById` / `getOne` brings `getRecordAccess`. Writes are never
   brought — they stay listed by hand.
9. Snapshot holds a required permission? allow, else 403.

> **Changed:** the super-admin used to be step 4 and a blanket `return true`. It is
> now step 6, bounded by its snapshot. Tenant business work belongs to the consultant,
> who does it inside the customer that authorized them; the platform administrator
> keeps System and Studio. Matching against the snapshot is what makes that a
> boundary rather than a hidden sidebar — otherwise every tenant endpoint stays one
> typed URL away.

Fine-grained enforcement (row scope + field masking + write guards) then runs in
the data plane via `PermissionService`, transparently inside `ModelServiceImpl`.
