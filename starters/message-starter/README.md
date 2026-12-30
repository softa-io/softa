# Message Starter

Provides unified messaging capabilities for Softa applications:

- **Email**: send emails, receive emails, and render email templates
- **SMS**: send SMS messages, batch send, render templates, and retry on failure
- **Inbox**: push in-app notifications to users

Every mail and SMS is a **send record**, and the record is the delivery queue: a
delivery loop claims due records through an **optimistic-lock CAS** state machine,
so concurrent instances never send a record twice and an in-flight crash loses
nothing (at-least-once: a crash between the provider accepting a message and the
record being marked sent re-sends it once). No broker sits in the delivery path.

## Dependency

```xml
<dependency>
  <groupId>io.softa</groupId>
  <artifactId>message-starter</artifactId>
  <version>${softa.version}</version>
</dependency>
```

## Application API

`MessageService` is the only message-submission service exposed to business
modules:

| Channel | Single | Batch |
|---|---|---|
| Mail | `sendMail(SendMailDTO)` | `sendMailBatch(List<SendMailDTO>)` |
| SMS | `sendSms(SendSmsDTO)` | `sendSmsBatch(List<SendSmsDTO>)` |
| Inbox | `sendInbox(SendInboxDTO)` | `sendInboxBatch(List<SendInboxDTO>)` |

One DTO always represents one independent message. Batch methods accept 1..500
items, join the caller's transaction, and return record IDs in input order. A
mail DTO may address multiple `to` recipients in one MIME message; an SMS DTO
always contains exactly one phone number.

A templated send is built with `SendMailDTO.ofTemplate` / `SendSmsDTO.ofTemplate` —
from a map, or from an object of a declared set of template variables; see *Where a
template's variables come from*.

Delivery is asynchronous, so a send that cannot go out as configured is only
known on its record. A caller that must tell its user at once — "Failed to
send" rather than a success that never arrives — asks first with
`requireMailRoute(MessageScope)` / `requireSmsRoute(phoneNumber)`: each throws
a `BusinessException` naming what is missing (no send server for the tier, a
number that does not parse, no enabled provider for its country)
and writes nothing. What only delivery can learn — a provider rejecting the
number, a bounce, a used-up quota — is not checked.
Asking decides what to tell the user, not whether to send: send anyway, and a
send with no route is recorded FAILED with the reason, as every send is. A
channel skipped because the check failed leaves nothing to trace it by.

## Requirements and Configuration

The tables are declared by the starter's `@Model` classes: an application whose
`system.metadata.scanner-scope` covers `io\.softa\.starter\.message.*` gets them
created and kept current at boot. Runtime writes use the framework
ORM/versionLock path, so claiming a record does not depend on database-specific
row-lock SQL.

### Hard dependencies

`message-starter` deliberately treats Redis and the relational database as
**hard dependencies**. There is no fail-open / local-fallback path for them —
if either is unavailable the operation that depends on it surfaces an
exception to the caller. This keeps the runtime simple and matches how the
rest of the Softa stack already behaves (cache, distributed lock, session,
etc.). The trade-off and the operational expectations:

| Dependency | Used by | Failure behaviour | Operational expectation |
|---|---|---|---|
| Database | All paths (send records, framework versionLock) | Operation throws; caller sees 5xx | HA-Database (replicated MySQL / managed PG); migrations applied. |
| Redis | `RateLimiter` (per-config delivery rate windows), `MailConfigCache` | Operation throws; caller sees 5xx | Sentinel or Cluster setup. K8s `readinessProbe` should include `/actuator/health/redis` so the load balancer routes traffic away while Redis is unreachable. |
| Pulsar broker | `CronTaskMailFetchConsumer` (scheduled mail fetch), `DeadLetterConsumer` (archiving other consumers' poison messages) | Fetching and poison archiving pause until the broker is back. Sending is unaffected: delivery reads the send records directly. | Optional for sending. |
| SMTP / SMS provider | Outbound send | Per-record fails; classified by `ErrorClassifier`; retried with exponential back-off (`ExponentialBackoffPolicy`) — for SMS only a failure certain not to have sent anything, and never a one-time code (*Delivery pipeline*). | Configure provider-side rate limits below provider's quota. |

**Why no in-process fallback for Redis?** A local Guava limiter would silently
let one node burst past the cross-node quota during Redis outages, which on a
long enough outage can blow through provider day-quotas and cost real money
(Twilio / Aliyun / SES). It's safer to fail closed at the load-balancer level
via the readiness probe than to silently fan out under partial failure.

### Multi-tenancy

With `system.enable-multi-tenancy` on, the platform's and the tenants' messaging
data live in separate tables, by two rules:

- **Data that belongs to one side only is split by owner.** The platform's copy is
  a `Platform*` model — not multi-tenant, shown on platform menus only — and a
  tenant's is the original model, `multiTenant`, isolated to the caller's tenant
  and stamped by the ORM:

  | Concept | Platform | Tenant |
  |---|---|---|
  | Send server | `PlatformMailSendServer` | `MailSendServerConfig` |
  | Receive server | `PlatformMailReceiveServer` | `MailReceiveServerConfig` |
  | Received mail | `PlatformMailReceiveRecord` | `MailReceiveRecord` |
  | IMAP watermark | `PlatformMailFetchWatermark` | `MailFetchImapWatermark` |
  | Mail template | `PlatformMailTemplate` | `MailTemplate` |
  | SMS provider, country routing, template, registered template id | `SmsProviderConfig`, `SmsProviderRegion`, `SmsTemplate`, `SmsTemplateProviderBinding` — not multi-tenant, no tenant column: SMS is a platform service | — |
  | Inbox notification | — | `InboxNotification` |

  Each pair shares its fields through an abstract base class
  (`AbstractMailSendServer` etc.). No read falls back from one table to the other,
  and there is no `@CrossTenant` lookup of a "platform tier" any more.
- **Data the platform handles for everyone is one table that is not
  multi-tenant**, with `tenantId` as an attribution column only: the send
  records (`MailSendRecord`, `SmsSendRecord` — they are the delivery queue), dead
  letters, quotas and usage. The platform's pages read them whole; a tenant reads
  its own mail send log through `TenantMailSendRecord`, a read-only projection
  over `mail_send_record` marked `multiTenant`, which leaves out the bodies and
  template variables. The SMS log has no tenant view.

Behaviour that follows:

- **One code, one tier.** A tenant template may not take a code the platform uses
  (`MailTemplateWriteValidator`, on every write path including seed loading and
  import). A send names the tier it expects with `MessageScope`: `TENANT` renders
  the current tenant's template, `PLATFORM` the platform's — no fallback. A code
  that lives in the other tier fails the record with `TEMPLATE_NOT_RESOLVABLE`
  and a message naming the scope it needs. Tenants receive their templates at
  provisioning from the APPLICATION's tenant seed files (the tenant files of its
  `seed-manifest.yml`, run by seed-starter when the tenant is set up — e.g. by
  hcm's `TenantSeedListener`) and own them from then on; a new template reaches
  existing tenants when the application gives its file `mode: append`, and new
  wording for one they already have goes out as a data migration. The platform
  tenant (`-1`) is a tenant here too: a `TENANT` send it makes (the invitation of
  a new platform staff account) reads its own `MailTemplate` rows. It runs no
  tenant seed files, so those rows go in the application's `data-platform` files.
- **Sending crosses one way only.** A `TENANT` send goes out through the tenant's
  enabled default send server or, when it has none, is relayed through the
  platform's default. A `PLATFORM` send goes out through the platform's only,
  never through tenant-controlled SMTP. The record keeps the server's owner
  (`serverOwner`) with its id, and retries replay the same owner's server.
- **Receiving never crosses.** Received mail belongs to the owner of the server it
  arrived through: the platform's receive servers fill `PlatformMailReceiveRecord`,
  a tenant's fill that tenant's `MailReceiveRecord`. A tenant without a receive
  server of its own gets "not configured" — never the platform's mailbox. Bounces
  and read receipts mark only the send records the same owner's send servers
  carried: the platform's receive server marks the platform's mail and tenants'
  relayed mail (a tenant sees in its send log that a relayed mail bounced, the
  bounce itself stays with the platform, which watches the bounce rate of its own
  servers); a tenant's receive server marks only that tenant's mail sent through
  its own servers. A tenant with a send server but no receive server gets no
  bounces for that mail.
- **Record ownership.** `tenantId` on a send record says whom it is filed under:
  the tenant the send is made for — the calling context's — whatever the scope. The
  scope picks the template and the servers, not the owner: a `PLATFORM` notice about
  a tenant's account, a sign-in code for someone in one company, a subscription
  reminder are that tenant's sends, listed in its send log (without bodies) and
  counted against its quota. A send no tenant can be named for — no context, as for
  the codes of someone in several companies, or the platform's own — is filed under
  `-1`. It is written at acceptance, not stamped by the ORM.
- **Visibility of the shared tables.** The platform's pages — the `Platform*`
  models, `MailSendRecord`, `SmsSendRecord`, the SMS configuration — belong on
  platform menus, and the permission layer is what keeps tenants out of every route
  of them: list them under the application's `permission.platform-nav-prefixes`,
  and permission-starter drops those navigations, and the permissions under them,
  from tenant admins, consultants and a tenant's own roles alike. As a second line
  behind it, the two send logs' list and detail reads and retries refuse a tenant
  caller in code (`TenantScopes.requirePlatformCaller`) — their other generic
  model routes are left to the permission layer — and the status endpoints
  (`/api/mail/status`, `/api/sms/status`) answer a tenant only for its own records.
  An application may also list these models' paths in
  `permission.platform-only-patterns`, which bars tenant admins and consultants at
  the path.
- **A tenant's servers stay on the internet.** A tenant send or receive server
  whose host is, or resolves to, an address inside the deployment (loopback,
  link-local including `169.254.169.254`, private ranges, carrier-grade NAT,
  multicast, IPv6 ULA) is refused on save (`TenantMailServerHostValidator`) and
  again before every connection (`TenantMailHostGuard`), which also catches a name
  that later resolves inward. A host that does not resolve is not refused: the
  connection fails on it and the delivery retries, as for any connection error.
  `softa.message.mail.block-private-tenant-hosts` turns the check off.
- Background jobs scan across tenants and execute per record in the owner's
  context: the delivery loop claims and sends each due record inside its record's
  tenant (and under the trace id of the request that submitted it), the scheduled
  mail fetch runs the platform's receive servers in the platform's context and
  each tenant's in that tenant's, and the zombie sweeper revives each stuck mail
  record (and fails each stuck SMS record) inside its record's tenant.

With multi-tenancy disabled there is one owner: no filtering or stamping occurs,
the scope stops mattering, and every send takes the deployment's own server and
template first, then the platform table's; a pinned server id is looked up in
whichever of the two tables holds it.

### Enable / disable (framework active control)

The config/template models — `MailTemplate` / `PlatformMailTemplate`,
`MailSendServerConfig` / `PlatformMailSendServer`, `MailReceiveServerConfig` /
`PlatformMailReceiveServer`, `SmsTemplate`, `SmsProviderConfig`,
`SmsProviderRegion`, `SmsTemplateProviderBinding` — declare
`@Model(activeControl = true)` with the framework's `active` field — there is
no hand-rolled `isEnabled` switch and no service hand-writes an
`active = true` condition: `WhereBuilder` appends it to every FlexQuery read,
so resolution, dispatch and list surfaces filter consistently and a new query
cannot forget it. Disabling retires a row from every read WITHOUT deleting it,
which is what rows referenced by send records need. Consequences worth
knowing:

- A disabled row leaves the default list view, so each admin page is a two-tab
  MultiView — **Active** (framework default) and **All**
  (`active IN (true, false)`, which names the field and therefore suppresses
  the automatic condition). Without that second tab, disabling a row would
  make it vanish from its own admin page. The column-header filter on `active`
  works the same way for ad-hoc queries.
- Reads that must reach disabled rows use `FilterControl.bypassActiveControl()`
  and say why: authoring tooling (`resolveAny` / `findAnyByCode` — preview and
  variable extraction work before a template is activated) and default demotion
  (`demoteOtherDefaults` — a skipped disabled row would resurface as a second
  default when re-activated). Id-addressed replay needs no bypass: `getById`
  never carries the filter, so an accepted record resolves the server it was
  routed through even after that server is disabled.
- The SMS dispatcher's by-id provider read comes from the config cache, so its
  disabled-route check stays an explicit in-memory guard.

### Send quotas (monthly and daily)

`TenantMessageQuota` (deliberately NOT `multiTenant` — a platform-owned
registry ABOUT tenants, writable only from the platform scope on every write
path — single rows, batches, imports — because `TenantMessageQuotaWriteValidator`
runs at the model service's write roots) sets
per-tenant ceilings for mail/SMS sends: a monthly allowance
(`mailMonthlyLimit` / `smsMonthlyLimit`) and a daily cap (`mailDailyLimit` /
`smsDailyLimit`). The daily cap is there because the platform's send servers and
SMS providers are shared and their own `dailySendLimit` counts every tenant
together: without a day of its own, one tenant's burst could take the whole day
and leave the others nothing until midnight. `SendQuotaGuard` charges a send to
both when it is **prepared** — its first delivery attempt, after its template
rendered and its server or provider resolved, so a send that cannot go out
costs nothing. An over-quota send fails its record with
`DAILY_QUOTA_EXCEEDED` or `MONTHLY_QUOTA_EXCEEDED` (logged at ERROR) — a
commercial ceiling, not rate limiting: nothing queues or retries it — and
retries of a prepared record never touch either count. Retry the record the
next day, or after raising the limit, to send it. Only sends through the platform's
infrastructure are charged: every SMS, and mail a platform send server carries
(the platform's own, and tenants' relayed). A tenant's mail through its own send
server costs the platform nothing and is not counted. The bucket is the tenant
the record is filed under, whatever the scope: a `PLATFORM` notice made for a
tenant draws on that tenant's row and is refused once its quota is spent, like any
of its sends. Sends filed under no tenant draw on the platform's own
`tenantId = -1` row (set it very large; it exists to cap runaway or malicious mass
sending — its daily caps included, set on its row so it never falls back to
the tenants' daily default). Missing rows fall back to
`softa.message.quota.mail-monthly-default` / `sms-monthly-default` /
`mail-daily-default` / `sms-daily-default` (null = unlimited; the counts still
advance for reporting).

The counters live in the **database**: one `TenantMessageUsage` row per
bucket per calendar month (server default zone), check-and-incremented via
the ORM's optimistic-lock CAS — the same `versionLock` pattern as the
delivery state machine — with each attempt in its own `REQUIRES_NEW`
transaction (a lost race retries on a fresh read and can never poison the
delivery attempt; consequence: a preparation that is not written back keeps its
increment — a rare, reconcilable over-count). Every delivery worker of every
instance charges the same row while one bucket's sends are being prepared, so a
lost race is ordinary: after five in a row the attempt gives up as transient
and the record goes to `RETRY` — never `FAILED` as over quota. There is no reset job — a new
month simply starts a new row — and rows are never expired, so per-tenant
consumption history is a plain model query, with the ceiling in force
snapshotted onto each row. The daily count lives in **Redis**: one key per
bucket per channel per calendar day (`quota:{channel}:daily:{tenantId}:{date}`,
expiring after two days), checked and incremented in one Lua script. The day is
charged before the month, so a send the day refuses costs the month nothing; a
send the month refuses — or gives up on over counter contention — is handed back
to the day. A Redis flush forgets the day's count; daily usage keeps no history.
`GET /TenantMessageQuota/usage?tenantId=` serves one bucket's usage this month
and today vs the currently-resolved limits (a tenant session may read only its
own bucket). The per-config `dailySendLimit` / `rateLimitPerMinute`
windows are a different axis — delivery-time infrastructure protection, counted
per server or provider config across every tenant it carries (a platform server
relaying for many tenants stops at its own daily limit, not at that limit once
per tenant). A send over the per-minute window is put off to the next minute
without spending a retry; one over the daily window fails, as the tenant's daily
cap does (*Rate limits*).

### Async delivery (the only delivery model)

Every `MessageService.sendMail(...)` / `sendSms(...)` call follows the same path:

1. **Acceptance** — in the caller's thread and transaction — checks only what
   the caller got wrong: a recipient, well-formed addresses or an E.164 number,
   content or a template to render it from. It writes one `MailSendRecord` /
   `SmsSendRecord` per message, `status = PENDING`, holding the request as it was
   made: any explicit content, the template and its variables, the scope, the
   caller's trace id. The method returns the record id(s) at once; the records
   commit or roll back with the caller's transaction. A rejection throws before
   anything is written and does not mark the caller's transaction rollback-only.
2. The **delivery loop** (`DeliveryPoller`) runs each channel on a worker pool
   (`softa.message.{mail,sms}.send-concurrency`, by default 4 mail and 10 SMS
   workers per instance). A worker
   claims a due record — `PENDING`, or `RETRY` whose `next_retry_at` has passed —
   across tenants with a CAS `PENDING|RETRY → SENDING` through framework
   `versionLock`, sends it in the record's tenant and trace, and goes straight on
   to the next due record. It idles only when nothing is due; every 500 ms the
   poll hands newly due records to idle workers. A backlog therefore drains at concurrency ÷ time
   per send on each instance; raise `send-concurrency` for more, within the mail
   server's limit on concurrent connections per account (each mail worker holds
   one). Each scan reads a few due records per worker and tries them in random
   order, so a claim lost to another worker or instance moves on to the next
   record. A scan is two reads — `PENDING` oldest first by `updated_time`, due
   `RETRY` by `next_retry_at` — each along the index that starts with its status,
   so its cost does not grow with the send log. One `status = … OR …` query
   ordered by id would: on PostgreSQL the generic plan a prepared statement
   settles on walks the primary key through the whole history, idle or not.
3. The channel's `DeliveryProcessor` **prepares** a record on its first attempt:
   it renders the template and applies its defaults, chooses the server (mail)
   or routes the number to a provider (SMS), and charges the day's and the month's quota, last.
   It writes the result back, so retries replay it verbatim. Then it rate-limits,
   sends, and marks the record `SENT` — or hands the failure to
   `SendFailureHandler`: `RETRY` with a back-off `next_retry_at`, `FAILED`, or
   `DEAD_LETTER`.

**A send that cannot go out as configured still has its record.** No server or
provider, a missing or broken template, the daily or monthly quota used up, a
template that renders nothing: the record fails `FAILED` with a marker code
(`CONFIG_NOT_RESOLVABLE`, `TEMPLATE_NOT_RESOLVABLE`, `DAILY_QUOTA_EXCEEDED`,
`MONTHLY_QUOTA_EXCEEDED`, `CONTENT_INVALID`) and the reason, and every terminal failure is logged at ERROR
with the record id and tenant, so log-based alerting reaches a developer. Fix the
configuration, then use the record's Retry action: a record that failed before it
was prepared is prepared afresh. `POST /MailSendRecord/retry?id=` requeues one
record and `POST /MailSendRecord/retryByIds` (body `{"ids": [...]}`) the selected
ones, skipping `SENT` and in-flight `SENDING` records; the SMS endpoints are the
same under `/SmsSendRecord`. The caller never sees these errors — `sendMail`
returned the record id when the request was accepted. Such a record keeps none of
what the failed attempt worked out: the rendered subject, body or SMS text and the
route are written back only when preparation completes, so its content is empty and
its template code and variables — stored at acceptance — say what it was.

**The records keep no change log.** `MailSendRecord` and `SmsSendRecord` (and the
`TenantMailSendRecord` projection over the mail table), the usage ledger
`TenantMessageUsage` and the two fetch watermarks declare `enableAuditLog = false`:
the delivery and fetch loops write them several times per message or fetch, and
their own fields are the history. A change log would also copy the rendered bodies,
sign-in links and codes included, into the change-log store. Their pages show no
Audit Log panel, and no change-triggered flow can start from them. Receive records
and dead letters keep theirs: an arriving mail is something a flow may react to,
and a dead letter is resolved or discarded by a person.

Instances polling the same tables never send a record twice: of two claims
holding the same version only one wins. There is no outbox table and no broker in
the delivery path; Spring `@Async` is not used.

**Calling MessageService.** Every module that sends mail or SMS — user-starter's
login codes, invitations, account notices and subscription reminders included —
depends on message-starter and calls `MessageService` directly; there is no
request event in between. A send is filed under, and counted against, the tenant
the call is made in, whatever its scope; to send for another tenant — a scheduled
job, an anonymous link that names its tenant, a platform notice about one of its
accounts — make the call inside `ContextUtils.inTenantContext(tenantId, …)`. A
send from a context with no tenant is filed under the platform (`-1`). A rejection (`BusinessException`) leaves
the caller's transaction usable; a caller whose own change must not fail because
of a notice catches it and logs it at ERROR, as user-starter's notices do.

### Broker topics

Delivery uses no topic. message-starter consumes three, all optional: `cron-task`
drives the scheduled mail fetch (see *Scheduled Fetch*) and the nightly push-device
cleanup, `push-send` carries APP pushes (see *Push notifications*), and
`softa.message.dlq.topic` collects other consumers' poison messages into the
dead-letter store. Send dead-lettering is a terminal record state (`DEAD_LETTER`)
plus a row archived into the unified `dead_letter_message` store (see *Dead
letter store* below), not a separate queue.

```yml
mq:
  topics:
    cron-task:
      topic: dev_demo_cron_task
      mail-fetch-sub: dev_demo_cron_task_mail_fetch_sub
```

### Upgrading to the split platform and tenant tables

The platform's configuration moves out of the tenants' tables (their `tenant_id = -1`
rows) into `Platform*` tables, and the SMS tables stop being multi-tenant. The
deploying application moves the data; in zingkey-hcm it is
`Release-20261113/20261111-message-split-by-owner`.

- **Before the new jar starts** (old jar stopped): create the five `Platform*` tables
  from their tenant tables without `tenant_id` and move the `-1` rows across with
  their ids — templates only for the codes that become the platform's (a `-1` row with
  any other code is the platform tenant's own tenant template and stays); delete the
  tenants' rows of the four SMS config tables; move the moved rows' `sys_pre_data`
  bindings (to system scope) and their attachments' `file_record.model_name` along;
  add `mail_send_record.server_owner` and backfill it from the table each record's
  `server_config_id` is in. None of it can wait for the scanner: the new jar reads
  only the `Platform*` tables and replays a prepared record's server by
  `server_owner`, and the SMS tables' new unique keys fail on tenant rows.
- **After the new jar**: delete the tenants' templates that use a platform code, and
  `user.contact-reset`; the write validator refuses them from then on.
- Password resets and the three security notices are `PLATFORM` sends now, and the
  platform's pages are new models (`PlatformMail*`, the platform's `MailSendRecord`)
  while a tenant's send log is `TenantMailSendRecord`: menus and role grants follow.

### Upgrading to SMS routing without a default provider

`SmsProviderConfig.isDefault` and `SmsProviderConfig.priority` are removed. A country
is served only by its `sms_provider_region` rows; a number from a country without one
now fails with `CONFIG_NOT_RESOLVABLE` instead of going out through a default
provider. Route rows of equal priority are ordered by config id.

- **Before the new jar**: give each country a default provider was serving a route
  row of its own. The configs that were defaults:
  `SELECT id, name, provider_type FROM sms_provider_config WHERE is_default AND active;`
  — none, and nothing changes.
- The columns `is_default` and `priority` and the index `idx_sms_provider_cfg_default`
  are dropped by the scanner where `scanner-scope` covers message-starter; elsewhere
  they stay, nullable and unread, and can be dropped with the release. No data moves.

### Upgrading to template variable sources

Three nullable columns, no data to move:

| Table | Column |
|---|---|
| `mail_template` | `variable_set_name VARCHAR(100)` |
| `platform_mail_template` | `variable_set_name VARCHAR(100)` |
| `sms_template` | `variable_set_name VARCHAR(100)` |

A runtime with a non-empty `scanner-scope` adds them at boot; elsewhere the deploying
application ships the `ALTER TABLE`s, **before the new jar** — the new entities read
the columns on every template query.

Nothing changes until a template names a set: an empty `variable_set_name` is a template
that is not checked. An application then backfills
`variable_set_name` on its existing system templates by code — the platform's rows once,
each tenant's copies per tenant — at any time after the jar. A tenant may have edited
its copy to use a variable the set does not have; such a row keeps sending as before
(a send is checked against the set's name, not the content) but is refused the next
time it is saved, so list those rows before backfilling.

### Upgrading to the SMS message category and Aliyun Global

Two nullable columns, no data to move:

| Table | Column |
|---|---|
| `sms_template` | `category VARCHAR(64)` |
| `sms_send_record` | `category VARCHAR(64)` |

A runtime with a non-empty `scanner-scope` adds them at boot; elsewhere the deploying
application ships the `ALTER TABLE`s **before the new jar** — the new entities read the
columns. An empty category sends none, as before; set it on the templates whose provider
routes or prices by it (Aliyun Global).

The provider type `AliyunGlobal` is new (Aliyun Global SMS, `SendMessageToGlobe`), and the
existing `Aliyun` keeps its stored code, shown as "Aliyun Mainland". Both Aliyun adapters
now sign with Alibaba Cloud's V3 algorithm (`ACS3-HMAC-SHA256`) and send every parameter in
the query; the mainland adapter no longer reads `regionId` from `extConfig` — the endpoint
is the region, and a `regionId` left there is ignored.

### Upgrading to SMS templates by country

`SmsTemplate` gets a required country (`region_code VARCHAR(2)`), and its unique key
becomes (`code`, `region_code`) — `uk_sms_template_code_region` in place of
`uk_sms_template_code`. Every existing row becomes the row of one country.

- **Before the new jar** (old jar stopped): add the column and fill it with the
  country the rows have been sent to — the new jar resolves a template by code and
  country, and the scanner adds a required column as `NOT NULL`, which fails on rows
  without a value:
  ```sql
  ALTER TABLE sms_template ADD COLUMN IF NOT EXISTS region_code varchar(2);
  UPDATE sms_template SET region_code = 'SG' WHERE region_code IS NULL;
  ```
  A deployment sending one code to several countries needs a row for each of them
  before their numbers can be sent it (see *Template resolution*).
- `uk_sms_template_code` is dropped by the scanner where `scanner-scope` covers
  message-starter; elsewhere drop it with the release — until then a second country's
  row of a code is refused.
- `sms_send_record.region_code` is new and nullable: written at acceptance, empty on
  older records, which take the country from their number if they are prepared after
  the upgrade.

`SmsTemplateProviderBinding` keeps only the registered template id: `region_code`,
`priority` and `sign_name` are no longer read, and its three indexes become
`uk_sms_tmpl_provider` (`template_id`, `provider_config_id`). An installation without
bindings (`SELECT count(*) FROM sms_template_provider_binding` is 0) has nothing to
move. One that sends through Aliyun Mainland or Tencent Cloud, before the new jar:

- a binding with a country: point it at that country's template row;
- the signature: put it on the provider config's Sender ID. A config used with several
  signatures becomes one config per signature, each with its own bindings;
- priority: gone — the routes' order decides; deactivate a binding to make a row bypass
  its provider;
- keep one binding per (template row, provider), and delete those for other providers:
  the new unique key refuses duplicates, and the write validator any other provider.

The scanner drops the three columns and the old indexes where `scanner-scope` covers
message-starter; elsewhere they stay, unread, until the release drops them.

### Push notifications

An inbox message whose sender sets `SendInboxDTO.push` is also pushed to the recipient's APP devices: APNs (HTTP/2,
token authentication) for iOS, FCM (HTTP v1) for Android. Nothing else is pushed, and nothing is recorded beyond the
log: a push is an instant reminder, and the inbox message holds what it said. flow-starter's approval messages set it,
all but an approval's failure (its text is the system's error, and administrators get it too). A sender may word the
push apart from the message with `pushTitle` / `pushBody`, neither stored: a lock screen shows one line of title, so
flow-starter puts what happened there ("Pending approval") and what it is about in the body, where the inbox
message's title carries both.

```
sendInbox(push = true) ─► InboxNotificationsCreated ─► AppPushDispatcher ─► push-send ─► AppPushSendConsumer
  (the writer's tx)          (in that tx)                (after commit)        (Pulsar)      └─► AppPushProcessor
                                                                                                └─► PushSender
```

- **Dispatch** (`AppPushDispatcher`): once the inbox commits — rolled back, nothing is pushed — each message asked for
  goes to the `push-send` topic carrying its recipient, title, content and what it refers to, so sending never reads
  the notification back. Off while no platform has credentials or `mq.topics.push-send.topic` is unset, which the
  startup log says once.
- **Consume** (`AppPushSendConsumer`): a Shared subscription, so a large batch spreads over the consumers of every
  instance. Where `softa.message.dlq.topic` is set, a message that cannot even be read goes to the dead letters.
- **Send** (`AppPushProcessor`): the recipient's live devices (`AppPushDeviceService.liveDevices`), each sent to once.
  A token the service disowns loses its registration; **every other failure is logged as an ERROR with its cause and
  never tried again** — a blocked network or a wrong key fails the same way on every try, and one timeout lost costs
  one reminder. Each line carries the notification id, the tenant, the platform and the token's last six characters,
  never the title, the body or a whole token. Alerting groups by the cause: a network down logs one ERROR per device.
- **What it says**: its title — the sender's `pushTitle`, else the message's title — cut to 200 bytes, and its body —
  `pushBody`, else the message's content — made one line and cut to 100 characters, about what a lock screen shows;
  the body is left out when empty or the title again. Its data is
  `notificationId`, `tenantId`, `sourceModel` and `sourceId`, all strings: the APP decides from the model which page
  opens. `apns-collapse-id` and FCM's `android.notification.tag` are the notification id, so a message delivered twice
  shows once; `thread-id` is the source model. A device offline keeps it for 24 hours.

```yml
mq:
  topics:
    push-send:
      topic: hcm-push-send-topic
      sub: hcm-push-send-sub
      concurrency: 16        # consumers per instance
```

#### Credentials

Each platform is on when its credentials are configured, and off otherwise; with neither, nothing is queued. An
unusable key logs an ERROR and leaves that platform off: it never stops startup.

| `softa.message.push.` | Meaning |
| --- | --- |
| `log-only` | Log each notification instead of sending it, on both platforms |
| `concurrency` | Most requests in flight per platform, per instance (default 100) |
| `apns.private-key`, `apns.key-id`, `apns.team-id`, `apns.topic` | The `.p8` key (PEM, or PEM base64-encoded), its ids, the bundle id |
| `apns.environment` | `production` (default; TestFlight and store builds) or `sandbox` (builds installed from Xcode) |
| `apns.sandbox-fallback` | Try `sandbox` when `production` calls a token bad, for an environment with both kinds of build |
| `fcm.service-account-json` | The service account key (JSON, or JSON base64-encoded) |
| `fcm.android-channel-id` | The Android notification channel; blank leaves it to the app's default |
| `apns.proxy-host`, `apns.proxy-port`, `fcm.proxy-host`, `fcm.proxy-port` | An HTTP CONNECT proxy for that platform, for a server that cannot reach the service directly |
| `apns.base-url`, `apns.sandbox-base-url`, `fcm.base-url`, `fcm.token-url` | Override the service addresses, for testing |

#### Outcomes

`PushSender.send` returns a result and never throws: `SENT`; `TOKEN_INVALID` — only APNs 410 `Unregistered` and FCM
`UNREGISTERED`, the two answers that say so for certain (APNs `BadDeviceToken` is also what a token of the other APNs
environment gets, so it is `REJECTED`); `FAILED` — the network, a 5xx, or a 429, which is one device's rate limit;
`CONFIG_ERROR` — credentials or target are wrong, the token says nothing; `REJECTED` — FCM `SENDER_ID_MISMATCH` among
them, the token belonging to another Firebase project. The reason reads `HTTP 503 UNAVAILABLE`,
`HTTP 429 TooManyRequests`, `ConnectException: Connection refused`. `Retry-After` is not read: nothing is tried again.

After 10 failures in a row — network or 5xx — a platform pauses for a minute and its sends fail at once, saying what
paused it, so a blocked network costs about ten timeouts a minute instead of one per device; the other platform is
never affected. When FCM's token endpoint refuses the key or cannot be reached, Android sends fail for a minute without
asking it again — those queued behind the failed exchange included. A token not shaped like one
(`[A-Za-z0-9:_-]`, at most 512) is `REJECTED` without a request. APNs' signed token is renewed every 40 minutes; an
`ExpiredProviderToken` for a token signed less than 20 minutes ago is a `CONFIG_ERROR` pointing at the server's clock,
since re-signing sooner would only earn `TooManyProviderTokenUpdates`. `log-only` logs the platform, the token's last
six characters and the ids at INFO, and what the notification says only at DEBUG.

#### Push devices

`AppDeviceController` (`/app/devices`) — the APP registers after signing in, after switching company, when its push
token changes and when the person allows notifications: `POST /app/devices` with `platform` (`ios` / `android`),
`deviceToken`, `appVersion`, `deviceModel`, `locale`. It drops the registration when the person turns notifications
off: `DELETE /app/devices/{deviceToken}`, only the caller's own.

- **An application using permission-starter lists `/app/devices/**` in `permission.authenticated-bypass-patterns`**:
  the endpoints need a signed-in account and nothing more, and without the entry an ordinary employee cannot register.
- An application with an APP version floor lists `DELETE /app/devices/*` in `app.upgrade-exempt-paths` (softa-web
  README) so an APP stuck on the upgrade screen can still stop notifications.
- The table is `app_push_device` (`AppPushDevice`). An application whose `scanner-scope` covers
  `io.softa.starter.message` gets it from the scanner; any other creates it itself.

The token must look like its platform's: hex, 64 to 200 characters, for `ios`; `[A-Za-z0-9:_-]`, at most 512, for
`android`. A registration belongs to the account and the session it was made under, never to the request: one token
is one row, moved to whoever registers it next (a token moving to another tenant gets a new row, since a row's tenant
is fixed once written; the delete and the insert share one transaction). It goes when its session does — signed out,
revoked (`SessionRevokedEvent`) — and when user-starter's account flows say so: the account frozen, closed,
reset or handed to somebody else (`unregisterAccount`), a logout naming its token (`unregisterDevice`). A session that simply runs out announces nothing, so `lastSeenAt` moves on with each renewal
(`SessionRenewedEvent`; only `lastSeenAt`, and only on rows still under that session) and a row not seen for
`SessionStore.TTL_SECONDS` is dead: `liveDevices` skips it and the `DropStalePushDevices` cron (CrossTenant, nightly,
`data-system/SysCron.MessageMaintenance.json`, subscription `mq.topics.cron-task.push-device-sub`) removes it.

A registration follows the account the person is signed in to: someone with accounts in two tenants gets only the
current one's pushes. When a push service says a token no longer exists, `dropInvalid(token, accountId)` removes the row only while
it is still that account's — the token may just have moved to whoever signed in on the device.

#### Upgrading

No earlier release had any of this: the device registrations (`AppPushDevice`, `AppPushDeviceService`), their
endpoints (`AppDeviceController`), the nightly `DropStalePushDevices` cleanup and the push pipeline are new, all in
`io.softa.starter.message.push`, and the `app_push_device` table is created by the scanner. An application with a
seed manifest lists `data-system/SysCron.MessageMaintenance.json` for the cleanup. An application that pushed by
listening for `InboxNotificationsCreated` itself, with device registrations of its own, drops both, sets `push` on
the messages it sends instead and has its APP register through the endpoints above.

### Message-starter properties

Bound under `softa.message` from `MessageProperties` and the DLQ `@Value` keys.
Only what differs between deployments is configurable. Every instance with
message-starter sends — the delivery loop and the stale-send sweep always run.
SMTP connection reuse is a switch on each server config
(`connectionReuseEnabled`, on by default), not a property. The retry back-off,
the stale-send window, the poll interval, the mail body cap, the SMTP pool's
idle cut-off and messages per connection, and the mail-fetch batch, lease and
size limits are constants in the code that uses them.

```yml
softa:
  message:
    quota:
      mail-monthly-default: 10000   # monthly ceiling for buckets with no TenantMessageQuota row; unset = unlimited
      sms-monthly-default: 10000
      mail-daily-default: 2000      # daily cap for buckets with no TenantMessageQuota row; unset = unlimited
      sms-daily-default: 2000
    dlq:
      topic: dev_demo_message_dlq   # unset = broker-poison archiving disabled
      max-redeliver: 2              # broker nacks before dead-lettering
      alert:
        recipients: ops@example.com # comma-separated; empty = no alert mail
    mail:
      debug: false                  # Jakarta Mail protocol debug, sends and fetches — never enable in prod (leaks AUTH)
      send-concurrency: 4           # mails one instance sends in parallel (each worker holds an SMTP connection)
      block-private-tenant-hosts: true  # refuse a tenant's mail server on an address inside the deployment (multi-tenant only)
      transport:                    # connect + read at most 2m30s, neither zero (checked at startup)
        connection-timeout: 5s      # SMTP/IMAP/POP3 connect timeout
        read-timeout: 30s           # SMTP/IMAP/POP3 read timeout
    sms:
      send-concurrency: 10          # SMS one instance sends in parallel
      transport:                    # same limit as mail
        connection-timeout: 5s      # HTTPS RestClient connect timeout
        read-timeout: 30s           # HTTPS RestClient read timeout
```

### Mail authentication

Mail servers authenticate with **username + password**. Where a provider issues
an API key as its SMTP/IMAP credential, supply that key as the `password`.
Common setups:

- an **ESP / SMTP relay** with an API-key credential (SendGrid, Amazon SES,
  Postmark, Mailgun): set the key as the `password` on `mail_send_server_config`;
- a **provider app password**, where the account issues one;
- a **self-hosted MTA** (e.g. Stalwart, Postfix).

## Email

### Core Logic

#### Config resolution

Email sending uses the following default lookup order:

```text
scope = TENANT   -> 1. the tenant's enabled default send server (MailSendServerConfig)
                    2. the platform's default (PlatformMailSendServer) — the relay for a
                       tenant with none of its own
scope = PLATFORM -> the platform's default only — platform mail never routes
                    through tenant-controlled SMTP
none found       -> BusinessException, logged at ERROR
```

If several rows of one owner are marked default, the one with the smallest
`sequence` is used. Config objects are cached in Redis for 5 minutes, per owner
(`MailConfigCache` keyed by tenant, `PlatformMailConfigCache`), and every write
of a server — whatever endpoint it comes through, the admin pages' generic saves
included — evicts its entry and its owner's default once it commits
(`ConfigCacheEvictor`, a write validator that never refuses anything). A tenant's
server found in the by-id cache is checked to be the caller's own before use.

#### Template resolution

Email templates are resolved by `code` in the tier the send's scope names — one
code lives in one tier, and there is no fallback:

```text
scope = TENANT (default) -> MailTemplate, the current tenant's (code + enabled)
scope = PLATFORM         -> PlatformMailTemplate (code + enabled)
code in the other tier   -> TEMPLATE_NOT_RESOLVABLE, "send it with scope PLATFORM / TENANT"
missing in both          -> TEMPLATE_NOT_RESOLVABLE
```

Template placeholders use the unified Softa syntax: `{{ variable }}`. A date or
time variable is passed as the object itself (`LocalDateTime.now()`, never its
`toString()`) and prints as the API writes it: `2026-11-12 13:00:40` — server
local time, no zone. The record keeps the variables as JSON, so the template
receives that text; another format names it:
`{{ time | date("dd/MM/yyyy", existingFormat="yyyy-MM-dd HH:mm:ss") }}`.

#### Where a template's variables come from

A template may name the set of variables it is written against in `variableSetName`
(`MailTemplate`, `PlatformMailTemplate`, `SmsTemplate`): a record carrying
`@TemplateVariableSet`, which code fills and sends as an object with
`SendMailDTO.ofTemplate(to, code, variables, scope)`. The editor offers the set's
fields (`GET /TemplateVariableSet/get?name=`). A template that names no set takes
whatever map it is sent with, as before. Once saved, a template's set cannot be
changed: code fills it with that set's values. The templates read no records — every
value comes from the sender.

**Declaring a set.** A record, one component per variable; label, description and
sample value come from the component's `@Schema` (`title` / `description` /
`example`). A component is text, a number, a boolean, a date or time, an enum, a
nested record (`sender.fullName`) or a list of records (a loop).

```java
@TemplateVariableSet(name = "flow.approval-notice", label = "Approval notice")
public record ApprovalNoticeVariables(
        @Schema(title = "Record code", example = "LR-0012") String recordCode,
        @Schema(title = "Link", description = "Opens the request") String link) {}
```

**Naming a set.** A set's name is stored beside the template's `code` and is written
the same way: `<module>.<words>`, lowercase, words joined by hyphens, the module being
the one that declares the set (`user`, `flow`, `subscription` in softa). A set filled
for one template takes that template's code (`user.verification-code`,
`user.login-mobile-changed`). A set several templates share is named after what they
have in common: `flow.approval-notice` for the eight approval notices,
`user.account-link` for the invitation, by mail and by SMS, `subscription.reminder`
for the four contract reminders. The record is named after the set and ends in
`Variables` (`ApprovalNoticeVariables`). Templates store the name, so renaming a set
ships SQL that rewrites their `variable_set_name`, like any stored code.

Sets are collected at startup into `TemplateVariableSetRegistry` (softa-orm) and held
in memory — nothing is stored. Two classes declaring one name, a class that is not a
record, or a component of another type stop the application, naming the class.
`SoftaCatalogBootCheckTest` registers every softa set; an application repeats that
check over its own packages so a duplicate name fails in CI, not at deployment.

**On save** (`MailTemplateWriteValidator`, `SmsTemplateWriteValidator` — every
write path, seed loading included), a template that names a set may only use what
the set has (`VariableSetRules`): an unknown variable, a loop over something that
is not a list, a condition that does not fit its field's type are refused, listing
what is wrong, and so is moving a saved template to another set. Whatever the set, a
mail body the template engine cannot compile is refused. Only what can be recognised as a
name is checked: `{{ a + b }}` is not, `{{ name | upper }}` is.

**On send**, an object sent through a template that names another set is refused at
acceptance with a `BusinessException`; nothing is stored. A plain map is never
checked. `SendMailDTO.variableSetName` is set by code only and never read from a
request body. In a mail a component left null is sent empty — a list as an empty list,
a nested set as a set with no values.

In an SMS a component left null is not sent at all, instead of sent empty: a provider
that fills its own registered template is handed the variables, some by position. A
value an SMS template prints must therefore not be null — the sender passes `""` —
or the text goes out with the literal `{{ name }}`.

#### Blocks: loop tables and conditions

A mail body may carry two blocks, written by the template editor as plain HTML with
attributes and translated into the engine's `for` / `if` just before rendering
(`TemplateBlocks`, softa-base):

```html
<table data-tpl-loop="lines">
  <thead><tr><th data-tpl-field="name">Name</th></tr></thead>
  <tbody><tr><td>{{name}}</td></tr></tbody>
</table>
<div data-tpl-if="amount" data-tpl-op="gt" data-tpl-value="1000" data-tpl-value-type="number">…</div>
```

They are attributes rather than `{% %}` because a rich-text editor — any HTML parser —
moves a `{% for %}` out from between `<tbody>` and `<tr>`, and writes a `>` in a
condition back as `&gt;`, which the engine refuses. Comparisons: `isTrue`, `isFalse`,
`isEmpty`, `isNotEmpty`, `eq`, `ne`, `gt`, `ge`, `lt`, `le`; the condition is built
from the three attributes, so an author cannot put an expression of their own into a
template through it. The comparison is decided in code (`TemplateCondition.holds`), not by
the engine's operators: a number or boolean that arrives as text — from a preview form, a
mapped flow variable — is compared as what it spells, and a value that is no number is
simply not greater, rather than an error that fails the send. A condition reads its
field under `_raw`, which for a mail sent with template variables is the variables
themselves.

Hand-written `{% %}` and `{{ }}` may sit beside the blocks — in text, in a table,
inside a start tag, in a comment: the HTML is parsed only to find where the blocks are,
and the output is the body's own text with the generated tags inserted there. A body
without blocks is not parsed at all. A field inserted by the editor is a `<span data-tpl-field … data-tpl-label …>`
around `{{ name }}`; the two attributes are for the editor only, and a mail goes out
with them.

#### Body modes

`bodyMode` declares the MIME shape a template (and every record sent from it)
produces — the UI picks editors and the send path picks parts off the same
`BodyMode` vocabulary:

| bodyMode | Sends | bodyHtml | bodyText |
| --- | --- | --- | --- |
| `HTML` | single `text/html` | authored | — |
| `PLAIN` | single `text/plain` | — | authored |
| `HTML_WITH_DERIVED_PLAIN` | `multipart/alternative` | authored | derived from the HTML at accept time (`HtmlUtils.toText`) |
| `HTML_WITH_AUTHORED_PLAIN` | `multipart/alternative` | authored | authored (an empty value falls back to derived and the record is truthfully re-marked `DERIVED`) |

Switching `bodyMode` in the template editor is wired to an onChange handler
(`MailTemplateBodyModeOnChangeHandler`): the existing body is migrated into
the editor the new mode actually sends (HTML → text via `HtmlUtils.toText`,
text → escaped HTML paragraphs; a non-empty target is never overwritten) and
the column the new mode ignores is cleared. Form state only — nothing
persists until save, and Cancel restores the loaded record.

#### Template tooling (editor endpoints)

The Preview & Send Test dialog is backed by three id-addressable operations.
`id` targets the **exact row being edited** — no resolution semantics, no
active-control filter, so a disabled template stays fully inspectable and
testable *before* being enabled; `code` resolves within the caller's own
tier for programmatic callers:

- `GET /api/mail/templates/variables?id=|code=` — the template's distinct
  input tokens in first-appearance order, each classified for the input UI
  (`TemplateVariableKind`): `VARIABLE` (simple names, unicode and dotted
  paths included → one text input), `COLLECTION` (a Pebble `{% for %}`
  iterable → JSON value input), `EXPRESSION` (operands supplied as raw
  JSON), `RESERVED_FIELD` (resolved server-side). Template-local names —
  loop variables, Pebble's builtin `loop`, `{% set %}` targets — are
  excluded: a `{{ item.name }}` inside a loop is not an input.
- `POST /api/mail/templates/preview` — renders subject / bodyHtml / bodyText
  with the given variables, without sending.
- `SendMailDTO.templateId` — a test send addressing the exact row through the
  full production pipeline (record → render → SMTP): what was previewed is
  what goes out. A platform template's test send names `scope = PLATFORM`.

The two `/api/mail/templates/...` endpoints read the tenant's templates; the
platform's template editor uses `GET /PlatformMailTemplate/variables` and
`POST /PlatformMailTemplate/preview`, the same operations over
`PlatformMailTemplate`.

#### Delivery pipeline

Every accepted send produces exactly one `MailSendRecord`. State transitions go
through CAS helpers, so a claim that lost a race self-rejects without a dedupe
table:

```text
PENDING → SENDING → SENT
               ↓
               RETRY → SENDING → SENT
                   ↓
                   DEAD_LETTER (retries exhausted)
               FAILED (permanent: bad recipient, malformed input, auth failure,
                       no server or template, quota used up — first failure,
                       no retry burn)
```

The first attempt prepares the record (see *Async delivery* above): a template
it cannot load or render, a server it cannot resolve, a used-up daily or monthly
quota or an empty rendered body fails it with `TEMPLATE_NOT_RESOLVABLE`,
`CONFIG_NOT_RESOLVABLE`, `DAILY_QUOTA_EXCEEDED`, `MONTHLY_QUOTA_EXCEEDED` or
`CONTENT_INVALID`.

On failure, `ErrorClassifier` maps the error to an `ErrorCategory`
(TRANSIENT / OUTCOME_UNKNOWN / PERMANENT / INVALID_INPUT / AUTH / CONFIG / QUOTA / UNKNOWN), and
the retry policy (`ExponentialBackoffPolicy`) decides:

- **Retry** → `markRetry(nextRetryAt = now + backoff)`; the delivery loop claims
  the record again once `next_retry_at` has passed
- **Fail** → `markFailed` (terminal; no retry) for PERMANENT / INVALID_INPUT /
  AUTH / CONFIG — none of them heals by retrying: fix the cause, then use the
  manual Retry action — and for OUTCOME_UNKNOWN: the provider may have sent the
  message, so sending it again could deliver it twice; check the provider's
  console, then Retry by hand if it did not go out
- **A one-time code is never retried.** An SMS record whose category is `OTP`
  fails on any failure: a retry would arrive as the code expires, or after the
  person asked for another code that replaced it. They ask again themselves.
- **DeadLetter** → `markDeadLetter` + archive a `dead_letter_message` row
  (`source = SendExhausted`) once the retry budget is spent

A failed SMTP send is coded with the server's reply when it has one:
`SmtpMailTransport` digs the reply code out of Spring's `MailSendException`
(its failed messages, then each cause chain) and records `SMTP_550`,
`SMTP_451`…; without one the code is `SMTP_` + the exception type
(`SMTP_MailAuthenticationException` for a failed login). `ErrorClassifier` reads
an SMTP reply by its class: 4xx TRANSIENT, 5xx PERMANENT, except 552
(message too large) INVALID_INPUT and 530 / 534 / 535 / 538 AUTH.

A failed SMS send is coded by its adapter. Sending a text is not idempotent, so
a failure is retried only when nothing can have gone out. A call that got no
answer is coded by `AbstractSmsProviderAdapter`: `CONNECT_FAILED` when it never
reached the provider (host not found, connection refused, connect timeout —
`ConnectFailures`), TRANSIENT; `OUTCOME_UNKNOWN` for everything else — a read
timeout, a connection reset halfway, a body that could not be read, an
exception the adapter did not expect, an answer the provider does not document
— which fails the record. An HTTP error response is coded
`HTTP_<status>` unless the adapter reads a provider code from the body (the
Infobip adapter keeps `HTTP_<status>` and puts Infobip's `errorCode`,
`description` and first violation in the message). `ErrorClassifier` reads
`HTTP_<status>` by the status — 401 / 403 AUTH, 429 QUOTA, 400 / 404 / 413 / 422
INVALID_INPUT, 408 and 503 TRANSIENT, any other 5xx (500, 502, 504: the provider
failed while it handled the request) OUTCOME_UNKNOWN — and Infobip's refusal statuses by name:
the account's (`REJECTED_SOURCE`, `REJECTED_NOT_ENOUGH_CREDITS`,
`REJECTED_ROUTE_NOT_AVAILABLE`, …) CONFIG, the number's or content's
(`REJECTED_PREFIX_MISSING`, `REJECTED_DESTINATION`, `MISSING_TO`, …)
INVALID_INPUT, a blocked recipient or sender (`REJECTED_DND`,
`REJECTED_DESTINATION_BLOCKLISTED`, `REJECTED_FLOODING_FILTER`, …) PERMANENT,
and only Infobip's platform failures (`REJECTED_SYSTEM_ERROR`,
`UNDELIVERABLE_REJECTED_PLATFORM`) TRANSIENT. Other providers' codes go through
the word heuristics (LIMIT, AUTH, INVALID…), and an unmatched code is UNKNOWN,
which is retried: the provider answered, so it refused the message rather than
sending it.

Below the record, the shared `smsRestClient` retries too: its Resilience4j
instance `sms-provider` (`SmsRestClientConfig`) tries a call that failed to
connect once more after 500 ms, and nothing else — not a timeout, not a 5xx.
A `resilience4j.retry.instances.sms-provider` block in the application's
configuration replaces this; without either, the registry's defaults would
retry every exception three times.

Logging is once per outcome, not per attempt. An adapter logs a failed attempt
at WARN (ERROR, with the stack, only for an exception it did not expect);
`SendFailureHandler` logs a retry at WARN and every terminal outcome — FAILED or
DEAD_LETTER, whatever the category — at ERROR. With sentry-starter, those ERROR
lines are the Sentry events, one per record that will not go out, and while
they are logged the channel, provider, category and code are `tag.*` MDC
entries, so the events carry the tags `message_channel`, `message_provider`,
`error_category` and `error_code` to filter and alert on. Error codes
and messages are cut to their columns (100 / 1000 characters, ending in "…")
before a transition writes them, so an over-long provider message cannot fail
the write that records the failure; `dead_letter_message.last_error_msg` is
1000 characters wide and cut the same way.

Business code usually does not need to choose a mail server explicitly. Defaults
should be prepared by the platform or tenant admin.

### Mail Server Selection

Like SMS, **mail server selection is single-pick with no provider switching
after a send failure**. The selection chain at send time:

```text
SendMailDTO.serverConfigId          (1) explicit call-site override
  ↓ null
preferredServerConfigId              (2) template-level soft preference
  ↓ null
MailServerDispatcher.resolveSend()   (3) tenant default → platform default (relay)
  ↓ none found                           (PLATFORM scope: platform default only)
BusinessException

(1) and (2) are looked up in the scope's own table: a TENANT send pins one of the
tenant's servers, a PLATFORM send one of the platform's.
```

Once a config is chosen, that's it — there is no "primary failed, try
secondary" behaviour. SMTP failure goes through the normal retry policy
(retry against the same server with backoff), not server-switching.

#### What the fields mean

| Field | Used for | NOT used for |
|---|---|---|
| `isDefault` (send / receive server) | Marks the owner's default — the tenant's or the platform's. The standard write endpoints keep it unique per owner — saving a server as default demotes the previous one | Failover (only the first default is ever picked) |
| `sequence` (send server) | Tie-break among multiple `isDefault=true` rows (only reachable via batch/copy/init-script writes) + UI list order | Failover priority |
| `sequence` (receive server) | Cron polling order (all active servers polled each tick) + UI list order | Failover priority |
| `preferredServerConfigId` (template) | Per-template preferred SMTP (e.g. marketing→SendGrid, transactional→Postmark). Checked on every write: a tenant template pins one of its tenant's servers, a platform template one of the platform's | Hard binding — DTO can still override |

Send resolution failure is loud: when no default of the owners the scope allows
exists, `resolveSend()` logs an ERROR (with the tenant id) and rejects
the request with a `BusinessException` — an ops-actionable signal that the
deployment is missing its default server config. `resolveReceive()` only
rejects: a tenant without a receive server of its own is a valid setup, not a
deployment gap.

> Naming note: the field is called `sequence` (not `priority`) because the
> mail side uses the value for UI / default ordering, not a retry chain. The SMS
> side keeps `priority` because country routing uses it as the explicit
> provider-selection order.

#### Use cases for `preferredServerConfigId`

- **Marketing vs transactional split**: marketing templates → tracking-pixel
  SMTP (SendGrid), transactional → high-deliverability SMTP (Postmark)
- **From-domain alignment**: HR templates from `hr@company.com` via corporate
  Exchange, brand templates from `noreply@brand.com` via SendGrid
- **Compliance**: legal disclosure templates locked to internal SMTP
- **Multi-tenant white-label**: each tenant's welcome template points at their
  own configured SMTP

Soft preference (not hard binding) because callers occasionally need an
override path — e.g. ops cuts all outbound to the backup SMTP during a
provider outage by setting `SendMailDTO.serverConfigId` at the call site
without touching every template row.

### Sending Email

Inject the single application-facing `MessageService`:

```java
@Autowired
private MessageService messageService;

// Plain text
SendMailDTO plain = new SendMailDTO();
plain.setTo(List.of("alice@example.com"));
plain.setSubject("Hello");
plain.setTextBody("Welcome to Softa.");
Long recordId = messageService.sendMail(plain);

// Full control. Multiple `to` recipients share one MIME message and one record.
SendMailDTO dto = new SendMailDTO();
dto.setTo(List.of("a@x.com", "b@x.com"));
dto.setCc(List.of("manager@example.com"));
dto.setSubject("Offer Letter");
dto.setHtmlBody("<p>Dear Alice...</p>");
dto.setAttachments(List.of(attachment));
Long fullRecordId = messageService.sendMail(dto);
// IDs point at PENDING records; the delivery loop moves them on to SENT/FAILED.
// To check terminal status, query MailSendRecordService.getById(recordId).
```

> **All mail sends are asynchronous.** `sendMail / sendMailBatch` persist a
> `MailSendRecord (PENDING)` in the caller's transaction and return
> immediately; rendering and SMTP delivery happen in the delivery loop.
> There is deliberately no synchronous variant: an SMTP `250 OK` is **not** the
> same as "user has the email" — the user still waits seconds-to-minutes for the
> provider to deliver, so the ≤500ms poll is invisible, while a single async path
> avoids blocking HTTP threads. A missing server or template therefore shows on
> the record (FAILED, with the reason), not as an exception at the caller.

#### Address rules

Addresses are validated at **acceptance** (`MailAddresses`) — a bad address is
a synchronous 4xx naming the field and the offending entry, never an
asynchronous SMTP failure discovered later on the send record:

- `to` / `cc` / `bcc`: each list entry is exactly ONE strict RFC822 mailbox.
  Display-name form (`Alice <alice@x.com>`) is allowed; an embedded list in a
  single entry (`"a@x.com, b@y.com"`) is rejected — one entry, one mailbox.
- `replyTo`: one string carrying an RFC822 **address-list** — one or more
  mailboxes. Comma / semicolon / newline separators are all accepted and
  normalized to a comma list at acceptance; the record stores the normalized
  form, so retries replay it verbatim. Pure comma input is never rewritten,
  which keeps quoted display-names with embedded commas
  (`"Smith, John" <j@x.com>`) intact — that form cannot be mixed with
  semicolon/newline separators.

### Independent Batch

```java
SendMailDTO alice = new SendMailDTO();
alice.setTo(List.of("alice@example.com"));
alice.setTemplateCode("ORDER_CONFIRMATION");
alice.setTemplateVariables(Map.of("orderNo", "SO-1001", "name", "Alice"));

SendMailDTO bob = new SendMailDTO();
bob.setTo(List.of("bob@example.com"));
bob.setTemplateCode("ORDER_CONFIRMATION");
bob.setTemplateVariables(Map.of("orderNo", "SO-1002", "name", "Bob"));

List<Long> ids = messageService.sendMailBatch(List.of(alice, bob));
```

### Attachments

```java
FileInfo attachment = fileService.uploadFromStream(uploadRequest);
SendMailDTO mail = new SendMailDTO();
mail.setAttachments(List.of(attachment));
```

Upload bytes through `file-starter` first, then pass the resulting `FileInfo`. Only its `fileId` is used: the transport streams each attachment from storage by id when the mail goes out, so a `FileInfo` read in any context works — never put a file's `url` in a mail body instead, it is dead long before the mail is read. In a flow, the Send Email node's `attachments` takes file ids.

### Email Templates

Use templates when business content should be reusable:

```java
@Autowired
private MessageService messageService;

Map<String, Object> vars = Map.of(
    "name", "Alice",
    "activationUrl", "https://app.example.com/activate/abc123"
);

SendMailDTO mail = new SendMailDTO();
mail.setTo(List.of("alice@example.com"));
mail.setTemplateCode("USER_WELCOME");
mail.setTemplateVariables(vars);
messageService.sendMail(mail);
```

#### Template example

```bash
POST /MailTemplate/createOne
{
  "code": "USER_WELCOME",
  "name": "User Welcome Email",
  "subject": "Welcome, {{ name }}!",
  "bodyHtml": "<h1>Welcome, {{ name }}</h1><p><a href='{{ activationUrl }}'>Activate</a></p>",
  "bodyMode": "HTML",
  "active": true
}
```

### Receiving Email

If the business needs inbound mail processing, inject `MailReceiveService`:

```java
@Autowired
private MailReceiveService mailReceiveService;

// The current tenant's receive servers
int fetched = mailReceiveService.fetchNewMails();
int fetchedByServer = mailReceiveService.fetchNewMails(serverConfigId);
mailReceiveService.markAsRead(recordId);

// The platform's receive servers
int platformFetched = mailReceiveService.fetchPlatformMails();
mailReceiveService.markPlatformAsRead(List.of(id1, id2));
```

Received mail belongs to the owner of the server it arrived through, and neither
side falls back to the other:

- `fetchNewMails()` (`POST /MailReceiveRecord/fetch`) reads the tenant's default
  receive server; a tenant with none fails with "No receiving mail server is
  configured for this tenant". `fetchNewMails(serverConfigId)`
  (`POST /MailReceiveRecord/fetchByServer`) finds only the tenant's own servers —
  a platform server's id is "not found".
- `fetchPlatformMails(...)` (`POST /PlatformMailReceiveRecord/fetch` /
  `fetchByServer`) reads the platform's receive servers into
  `PlatformMailReceiveRecord`.

Messages are deduplicated by `(server_config_id, message_id)` within the owner's
table, so repeated polling is safe. Attachments are uploaded under the receiving
record's own model. Bounce and read-receipt classification matches inbound mails
against the send log in a single batched `IN()` query, restricted to the records
the same owner's send servers carried (`findByMessageIds(ids, carriedBy)`); the
matched `MailSendRecord` is updated via CAS (see `markBounced` /
`markReadReceiptReceived`). How the original `Message-ID` is found is described in
*Inbound delivery status*.

### Scheduled Fetch

- Scheduled fetch is optional and requires `cron-starter`
- The current consumer listens to `mq.topics.cron-task.topic`
- When it receives a cron whose name starts with `mail-fetch`, it polls every
  active receive server — the platform's in the platform's context, every
  tenant's in that tenant's context
- Cadence is governed by a single global `mail-fetch` cron registered in
  `cron-starter`; per-inbox cadence is not supported in this module

### Email Status Reference

#### MailSendRecord

```text
Pending -> Sending -> Sent
                  -> Retry -> Sending -> Sent
                          -> DeadLetter
                  -> Failed
```

- `Pending` — record created, waiting for the delivery loop
- `Sending` — claimed by the delivery loop via CAS; preparation or SMTP send in flight
- `Sent` — SMTP server accepted the message
- `Retry` — transient failure; re-driven after `next_retry_at` elapses
- `Failed` — permanent SMTP reject, auth failure, or a send that could not be prepared (no server, template missing or broken, quota used up, empty content)
- `DeadLetter` — retry budget exhausted; ops intervention required

A record can transition `Sent → Failed` when an inbound bounce is correlated.

`serverOwner` (`Tenant` / `Platform`) records whose send server carried the mail;
with `serverConfigId` it names the server a retry replays.

`fromAddress` is the sender. Unlike the content, it is not replayed: every attempt
takes it from the server config as it is then (`fromAddress`, else `username`), so
correcting a sender the SMTP server refused (`501 … not allowed to send from this
address`) is enough for the record's Retry to go out. Preparation writes the address
it resolved; each SMTP attempt then writes the one it used together with its outcome —
`SENT`, or the `errorCode` / `errorMessage` of a failure — so a refusal and the address
it is about always come from the same attempt. A failure before anything was sent
(no server, daily limit reached) leaves it as it was.

#### MailReceiveRecord

```text
Unread -> Read -> Archived
               -> Deleted
```

## SMS

### Core Logic

#### Config resolution

SMS is a platform service: providers, country routing, templates and their
registered template ids exist once, for every tenant, in tables that are not multi-tenant.
Provider selection is by the recipient's country (see *SMS Provider Routing*); a
country without a route fails with a `BusinessException`. Provider configs are cached in Redis (5 min TTL) and evicted
after every committed write, from any endpoint (`ConfigCacheEvictor`).

A provider that sends only templates registered with it (Aliyun Mainland, Tencent Cloud —
`SmsProvider.isRegisteredTemplatesOnly()`) is sent the registered template id and the
record's template variables, not the rendered text: Aliyun fills them by name, Tencent by
position. Every other provider, Aliyun Global included, is sent the rendered text and needs
no registered id (see *Registered template ids*). Positions
follow the order the softa template's content names the variables (`{{ code }}`
before `{{ expiryMinutes }}` makes `code` `{1}`); preparation fixes that order on
the record, so every retry sends the same.

#### Template resolution

An SMS template is one row per country: `SmsTemplate` is unique on (`code`,
`regionCode`), and a send of a code is rendered from the row of the recipient's
country — the country libphonenumber places the number in, the same one that picks the
provider. Acceptance stores that country on the record (`SmsSendRecord.regionCode`); a
record accepted before it carried one takes it from its number when it is prepared.

A country's row is its own text, written for its rules — Malaysia forbids links and
phone numbers in an SMS and wants the `RM0.00` prefix, for instance — so the rows of a
code may differ in everything but the code and its variables: the sender passes one set
of variables for the code, so the write validator refuses a row naming a different
variable set from another country's row of the same code. A country without a row for a
code cannot be sent it: the record fails at its first attempt with
`TEMPLATE_NOT_RESOLVABLE` ("No SMS template 'user.invitation' for country MY."), and
adding the row and retrying the record recovers it. `requireSmsRoute` and
`canSendSms(phoneNumber)` look at the routes only; a sender that needs to know before it
promises anything asks about the template too:

- `canSendSms(phoneNumber, templateCode)` — routed, and the number's country has an active
  row of that code.
- `smsCarries(phoneNumber, templateCode, variable)` — that, and the row's text has the
  `{{variable}}` placeholder. For a message that is only worth sending with something in it:
  an invitation texted to Malaysia arrives without its link, because the row is written
  without one, and whether it does is read off the row instead of being stated a second
  time somewhere that could disagree with what is sent.

For a code sent with no mail to fall back on — a sign-in code — give a country its rows
before its route. To add a country, duplicate an existing row,
change the country and the text, and save.

There is one tier, and the send's `MessageScope` changes nothing for SMS beyond being
recorded: the record is filed under, and draws on the quotas of, the tenant the send is
made for (the calling context's; the platform when there is none).

Template placeholders use the unified Softa syntax: `{{ variable }}`. A date or
time variable is passed as the object itself and prints as the API writes it
(`2026-11-12 13:00:40`), as in mail templates.

#### Delivery pipeline

Identical to mail. Each recipient becomes one `SmsSendRecord`; the state machine
is the same six-state CAS flow (`PENDING → SENDING → SENT / FAILED / RETRY /
DEAD_LETTER`). Provider routing happens when the record is prepared (its first
delivery attempt), and retry replays the same provider/template parameters
stored on the record. No provider for the recipient's country fails the record
with `CONFIG_NOT_RESOLVABLE`.

#### Message category

`MessageCategory` — `OTP`, `Transactional`, `Marketing` — says what a message is for, in
the terms carriers and regulators sort traffic by. A template carries a default
(`SmsTemplate.category`), a sender may override it (`SendSmsDTO.category`, the only way to
give one to direct content), and preparation fixes the result on the record
(`SmsSendRecord.category`) so a retry sends the same. Each adapter says it in its
provider's words: Aliyun Global sends it as `Type` (`OTP` / `NOTIFY` / `MKT`; none sent is
`NOTIFY`); the other adapters ignore it. Empty is allowed everywhere and sends none.

### Sending SMS

Use the same `MessageService` for SMS:

```java
@Autowired
private MessageService messageService;

// Plain text to a single recipient
SendSmsDTO dto = new SendSmsDTO();
dto.setPhoneNumber("+6591234567");
dto.setContent("Order #1234 has been shipped.");
Long id = messageService.sendSms(dto);

// Independent batch: one DTO and one send record per phone number.
SendSmsDTO first = new SendSmsDTO();
first.setPhoneNumber("+6591234567");
first.setContent("System maintenance tonight at 10pm.");
SendSmsDTO second = new SendSmsDTO();
second.setPhoneNumber("+6581234567");
second.setContent("System maintenance tonight at 10pm.");
List<Long> ids = messageService.sendSmsBatch(List.of(first, second));
// ids point at PENDING records; the delivery loop moves them on to SENT/FAILED.
```

> **All SMS sends are asynchronous** — same contract as Mail. `sendSms /
> sendSmsBatch` persist an `SmsSendRecord (PENDING)` in the caller's
> transaction and return immediately; the delivery loop renders, routes and
> performs the provider call.

#### Phone numbers

`phoneNumber` carries its country code: `+6591234567`, or typed with spaces, dashes or brackets
(`+65 9123-4567`), which acceptance drops — the record, the routing and the provider all see E.164.
Acceptance refuses, before anything is written, a number without its country code (`91234567`,
`006591234567`), one with letters or an extension, one with the wrong number of digits for its
country, and one whose shared calling code (+1, +7, +44, +61) the bundled number ranges cannot place.

The checks are `PhoneUtils` (softa-base). The digits are counted as a mobile or a
landline of the country has them (`PhoneUtils.hasDigitsOfItsCountry`); the country's assigned ranges are not checked (`isValidNumber`), so a range a
country opens after the bundled libphonenumber version is still accepted, and a number in an
unassigned range is the provider's to refuse. Keeping the library current matters most for the
shared calling codes, whose new ranges cannot be placed in a country until it knows them.

A country without an SMS route is not refused at acceptance: that is configuration, and the record
fails at its first attempt (`CONFIG_NOT_RESOLVABLE`), where adding the route and retrying recovers
it. A screen about to text a code to a number the person just typed asks
`MessageService.canSendSms(phoneNumber, templateCode)` first, so it can say so before sending.

### Send Modes

| Mode | Main fields | Description |
|---|---|---|
| Single | `sendSms(SendSmsDTO)` | One recipient and one record |
| Batch | `sendSmsBatch(List<SendSmsDTO>)` | 1..500 independent messages, atomic and ordered |
| Template | `templateCode` + `templateVariables` on each DTO | Render then send |

### Per-recipient template variables

```java
SendSmsDTO first = new SendSmsDTO();
first.setPhoneNumber("+6591234567");
first.setTemplateCode("ORDER_STATUS");
first.setTemplateVariables(Map.of("orderId", "A001", "status", "Shipped"));

SendSmsDTO second = new SendSmsDTO();
second.setPhoneNumber("+6581234567");
second.setTemplateCode("ORDER_STATUS");
second.setTemplateVariables(Map.of("orderId", "B002", "status", "Delivered"));

messageService.sendSmsBatch(List.of(first, second));
```

### SMS Templates

```java
Map<String, Object> vars = Map.of("code", "123456", "minutes", 5);

SendSmsDTO sms = new SendSmsDTO();
sms.setPhoneNumber("+6591234567");
sms.setTemplateCode("VERIFY_CODE");
sms.setTemplateVariables(vars);
messageService.sendSms(sms);
```

#### Template example

```bash
POST /SmsTemplate/createOne
{
  "code": "VERIFY_CODE",
  "regionCode": "SG",
  "name": "Verification Code",
  "content": "Your verification code is {{ code }}. Valid for {{ minutes }} minutes.",
  "category": "OTP",
  "active": true
}
```

The same code for Malaysian numbers is a second row with `"regionCode": "MY"` and
Malaysia's text.

### SMS Provider Routing (by country)

`SmsProviderDispatcher` picks the provider(s) for an outbound SMS based on
the recipient's country, parsed from the E.164 phone number via
[libphonenumber](https://github.com/google/libphonenumber). The country's route
rows are the whole answer — **a country without one is not supported**, and there
is no default provider to fall back to:

```text
parseRegion(+8613800138000) -> "CN"

  ┌──────────────────────────────┐            ┌──────────────────────────┐
  │ Enabled sms_provider_region  │  none  ──▶ │ BusinessException        │
  │ rows for CN whose config is  │            │ "No SMS provider serves  │
  │ enabled, by priority, then   │            │  region CN"              │
  │ config id                    │            └──────────────────────────┘
  └──────────────────────────────┘                        │
                │                                         ▼
                ▼                                   Send fails;
        Ordered candidate list              add a route row to recover
```

The country comes from libphonenumber's number ranges, not from
`country_region.dial_code`: dial codes are shared (`+1` US/CA/UM, `+7` RU/KZ,
`+44` GB/GG/IM/JE, `+61` AU/CC/CX, `+64` NZ/PN), so a dial code cannot name the
country of a number.

**Which countries can be texted**: `GET /SmsProviderRegion/listSupportedRegions`
returns one row per country with an enabled route to an enabled provider —
`code` (ISO alpha-2, the same value `/CountryRegion/listDialCodes` calls `code`),
`dialCode`, and `templates`: the country's active templates, each code with the
variables its text carries (`{"user.invitation": ["companyName", "link", "expiryDays"]}`)
— never a text or a value, and nothing about providers. It is for dial-code pickers, so a
screen can say "we cannot text a code there" before the person asks for one — a country
with a route and no verification-code row is one of those — and for a screen about to
offer a text that has to carry a link, which a country's row may be written without.
It runs without a session (the login screen needs it); an application whose
gateway only lets listed paths through must add it to its anonymous paths,
next to `/CountryRegion/listDialCodes`. The list is cached under one Redis
key (5 minutes) and dropped when a route, provider or template is saved. It is a
hint: code that sends still asks `MessageService.canSendSms`, `smsCarries` or
`requireSmsRoute`, which read the routes and the template themselves.

#### Configuration model

| Table | Purpose | Per-row data |
|---|---|---|
| `sms_provider_config` | Provider accounts and credentials | API key, sender number / sender ID, rate limits |
| `sms_provider_region` | Per-country routing rules | `region_code` (ISO 3166-1 alpha-2 string), `dial_code` (denormalized), `priority` |

Two tables intentionally — one provider account commonly serves N countries
(Twilio US/CA/MX/UK/AU/…). 1-to-N relationship is normalised into a routing
table; per-region priority is a column on the routing row, not on the config.
The relation is declared both ways: `SmsProviderRegion.providerConfigId` is a
many-to-one onto `SmsProviderConfig` with `onDelete = CASCADE` (deleting a
provider deletes its routes), and `SmsProviderConfig.regions` is the
one-to-many, so a provider's page edits its routes as its own rows while the
routing list queries them by country. `SmsProviderConfig.regions` is
required: a new provider names at least one route, and saving a provider
whose routes were all removed on its page is refused. Routes deleted or
disabled on the routing list itself are not judged — a provider left with no
active route is simply never chosen. `uk_sms_provider_region`
(provider, country) refuses a second route for the same pair with a message of
its own; it counts disabled routes too — re-enable one instead. The provider
reference on `SmsSendRecord` is many-to-one as well (no delete strategy), so lists
show the provider's name; a registered template id (`SmsTemplateProviderBinding`)
is deleted with its provider.

`region_code` is the ISO 3166-1 alpha-2 country code (`CN`, `TW`, `US`, …),
validated on every write path — the routing page, a provider's page, import,
seed, a direct call — against `country_region.code` in
`reference-data-starter` by `SmsProviderRegionWriteValidator`. The reference table holds all 249 ISO 3166-1
territories with English name, alpha-3 code, E.164 dial code, default
currency, continent, EEA flag, and subdivisions flag. **`reference-data-starter`
must be on the classpath** for SMS provider routing to function — `message-starter`
depends on it as a hard dependency.

`dial_code` is a framework-maintained **stored cascade** of
`regionCode.dialCode` (`CountryRegion` is code-as-id, so the region FK stores
the alpha-2 code itself). It lets admin list views render "CN (+86) → Aliyun"
without joining `country_region`. Operators must not edit `dial_code`
directly — the framework derives it from `region_code`.

#### Resolution rules

1. **Only route rows send** — a provider serves a country only through an
   enabled `sms_provider_region` row for that country, pointing to an enabled
   config. There is no magic `region_code='*'` row and no default provider:
   `region_code` is always an ISO 3166 alpha-2 value.
2. **Order** — the candidates are ordered by the row's `priority` (lower first),
   then by config id, and the first that can send the message is used. Every
   provider can send rendered text; Aliyun Mainland and Tencent Cloud send only
   templates registered with them, so for a template row they are skipped unless
   the row has a registered id for them (see *Registered template ids*).
3. **Backup is manual** — a record keeps the provider chosen at its first
   delivery. A lower-priority row is used only once the rows above it, or their
   configs, are disabled, or cannot send the message.

This keeps misrouting impossible by omission: a country nobody configured is
refused rather than sent through a provider chosen for somewhere else (e.g. TW
traffic should never route through a mainland-CN-only line).

#### Failure mode

If no enabled route row points to an enabled config, the dispatcher throws
`BusinessException` with the unresolved region in the message, and the record
fails with `CONFIG_NOT_RESOLVABLE`. The same holds when the country has rows but
every config they point to is disabled. Operators recover by adding a route row
(or enabling a config) and retrying the record.

#### Example configuration

| `sms_provider_config` | id | name | provider_type |
|---|---|---|---|
|  | 1 | Aliyun-China  | ALIYUN  |
|  | 2 | Tencent-China | TENCENT |
|  | 3 | Twilio-Global | TWILIO  |

| `sms_provider_region` | provider_config_id | region_code | priority |
|---|---|---|---|
|  | 1 | CN | 10 |
|  | 2 | CN | 20 |
|  | 3 | TW | 10 |
|  | 3 | US | 10 |

Dispatch behaviour:

| Recipient | Resolved provider list | Notes |
|---|---|---|
| `+8613800138000` (CN) | `[Aliyun, Tencent]` | Tencent is used only while Aliyun is disabled, or for a template row with a registered id for Tencent and none for Aliyun |
| `+886912345678` (TW)  | `[Twilio]`           | |
| `+33123456789` (FR)   | throws `BusinessException` | No FR row: France is not supported until one is added |

#### Tenant scoping

None: routing is the platform's, one set of rows for every tenant.

#### Registered template ids

Aliyun Mainland and Tencent Cloud send only templates registered with them: the
text is approved on their side, and a send names the id they issued for it, its
variables and the approved signature. `SmsTemplateProviderBinding` holds those ids —
one per (template row, provider), unique on the pair — and a template's page edits
them as its **Registered Templates** (`SmsTemplate.registeredTemplates`, a
one-to-many onto the binding's `templateId`). A row is one country's text, and each
of the two registers it under its own id, so a row may have both: a country then
moves from one to the other by reordering its routes, or sends some templates
through each. The write validator (`SmsTemplateProviderBindingWriteValidator`)
refuses an id for any other provider, which would never be read. Register a row's
content as it is: the provider fills the same variables into its copy.

The signature sent with the id is the provider config's `senderId`. One provider
account with several signatures is several provider configs, one per signature.

Bindings do not choose the provider; the country's routes do, in order. Routing only
skips Aliyun Mainland or Tencent Cloud for a row that has no enabled binding for it,
so deactivating a binding sends that row through the next route. When every route is
skipped, the record fails with `CONFIG_NOT_RESOLVABLE` naming the row and the
providers ("SMS template 'user.verification-code' (CN) has no registered template id
for Aliyun Mainland #12 or Tencent #13."); adding the id and retrying recovers it.

| To | Configure |
|---|---|
| Send CN through Aliyun only | CN routes: Aliyun. Each CN row: an Aliyun id |
| Move CN to Tencent | Register the CN rows with Tencent, add their Tencent ids, then put Tencent's route first. Keep the Aliyun ids: moving back is reordering the routes |
| Send the sign-in code through Tencent, the rest through Aliyun | Aliyun's route first; the sign-in code's row has no Aliyun id, or its Aliyun id deactivated |

### SMS Provider Selection and Retry

Planning at the first delivery attempt (`SmsRoutingPlanner`) takes the country's
routes in order — or only the provider the sender pinned (`SendSmsDTO.providerConfigId`) —
and selects the first that can send the message:

```text
country route candidates -> first that can send -> selected provider
  text providers:                  always
  Aliyun Mainland, Tencent Cloud:  with a registered id — the sender's, else the row's
```

The registered id is the sender's `externalTemplateId` when given, else the row's
binding for the provider; the signature is the sender's `signName` when given, else
the provider config's `senderId`.

- `SmsSendRecord` stores the selected provider's `provider_config_id`,
  `provider_type`, `external_template_id`, and `sign_name`.
- If the provider call fails, `ExponentialBackoffPolicy.decide(...)` determines
  the next step (RETRY / FAILED / DEAD_LETTER) — same contract as mail, except
  that a failure after which the provider may have sent the text
  (OUTCOME_UNKNOWN) and any failure of a one-time code (`OTP`) fail the record
  rather than retry it (*Delivery pipeline*).
- During retry, the record replays the same provider and template parameters.

### SMS Status Reference

#### SmsSendRecord

```text
Pending -> Sending -> Sent
                  -> Retry -> Sending -> Sent
                          -> DeadLetter
                  -> Failed
```

Semantics match `MailSendRecord`. The `deliveryStatus` /
`deliveryStatusUpdatedAt` columns hold the provider-reported delivery outcome;
they stay `UNKNOWN` unless your application feeds provider delivery receipts
(DLR) back into the record.

## Inbox

### Core Logic

- Inbox is used for in-app communication rather than external channel delivery
- `InboxNotification` is read-only information sent to users
- `flow-starter` pushes notifications during approval or review steps

### Inbox Notifications

Self-service endpoints for the signed-in user (always scoped to
`ContextHolder.getContext().getUserId()`):

| Method | Path | Purpose |
|---|---|---|
| GET | `/InboxNotification/myCountUnread` | Unread badge count |
| GET | `/InboxNotification/myRecent?limit=` | Recent list (max 50) |
| POST | `/InboxNotification/myMarkAsRead?id=` | Mark one owned row read |
| POST | `/InboxNotification/myMarkAllAsRead` | Mark all owned rows read |
| POST | `/InboxNotification/myMarkAsReadBySource?sourceModel=&sourceId=` | Mark the owned unread rows about one object read — an approval its recipient opened |
| POST | `/InboxNotification/mySearch` | One page of the owned rows for a table: body `{ filters, orders, pageNumber, pageSize }`, newest first by default |
| POST | `/InboxNotification/myMarkAsReadByIds` | Mark the owned unread rows among the ids in the body (a JSON array) read; another user's ids are passed over. Returns how many were marked |

`mySearch` serves a metadata-driven table over `InboxNotification` — a notification center with search, column filters, sort and paging. The request's `filters` are ANDed onto the caller's own rows, so a filter naming another recipient finds nothing; `searchName` matches `title` and `content` (the model's `searchName`). Row scope is waived on every `my*` endpoint, so `filters` and `orders` may name only fields the model stores: a dotted path (`createdId.…`) or an unknown name is refused with 400 rather than answered from rows the caller could not read. A sort of the caller's ends on `id` in the direction of its first, so pages never overlap. The index `(recipientId, createdTime)` serves the default order.

Grant the FE `my-inbox` custom permission (or whitelist these paths under
`permission.authenticated-bypass-patterns`) so every employee can use the
header bell without Message-module admin rights.


Use `MessageService` to submit read-only notifications. Query/read operations
remain on `InboxNotificationService` because they are not message submission:

```java
@Autowired
private MessageService messageService;
@Autowired
private InboxNotificationService inboxNotificationService;

SendInboxDTO notification = new SendInboxDTO();
notification.setRecipientId(userId);
notification.setTitle("Order shipped");
notification.setContent("Your order #1234 has been dispatched.");
Long notificationId = messageService.sendInbox(notification);

int unread = inboxNotificationService.countUnread(userId);
inboxNotificationService.markAsRead(notificationId);
inboxNotificationService.markAllAsRead(userId);
```

A recipient, a title and content are required. The content has no width (`TEXT`): it is free text — an approval's
comment, an automation's template, the error that stopped a step. A title longer than its column (200) is cut to fit,
ending in "…", rather than refused: senders tell users past the action that sends, where a refusal is only logged
and the message was lost.

## Operations

### Metrics

When Micrometer is on the classpath, `MessageMetrics` emits two counter
families:

| Name | Tags | When incremented |
|---|---|---|
| `softa.message.sent` | `channel` (mail/sms), `provider` | Provider call succeeded |
| `softa.message.failed` | `channel`, `provider`, `outcome` (retry/failed/dead_letter) | A send attempt failed, preparation included |

`softa.message.failed{outcome=dead_letter}` is emitted by `SendFailureHandler`
when a send record transitions to DEAD_LETTER.

### Delivery timing

Delivery is asynchronous, so its latency is read from persisted timestamps on the
send record, not in-process timers:

| Moment | Column |
|---|---|
| Accepted | `created_time` |
| Retry scheduled for | `next_retry_at` (latest retry) |
| Attempt started (delivery loop claim) | `attempt_started_at` — latest attempt |
| Provider accepted | `sent_at` |
| Provider call length | `send_duration_ms` — the successful attempt |

For a record sent on its first attempt: queue wait = `attempt_started_at` −
`created_time` (at most the poll interval, unless every worker was busy);
provider time = `send_duration_ms`; end to end = `sent_at` − `created_time`. A
failed attempt ends at the record's `updated_time`, so its length is
`updated_time` − `attempt_started_at` until the next claim overwrites it.
`created_time` is taken inside the accepting transaction, so a long caller
transaction shows up as queue wait. MySQL `DATETIME` columns hold whole seconds
(PostgreSQL `TIMESTAMP` keeps microseconds); `send_duration_ms` is exact to the
millisecond on both.

### Inbound delivery status

Mail bounce and read-receipt status is derived from **inbound mail** on the
IMAP receive path — DSN report emails (`DsnRule` / `MailerDaemonRule` →
`BounceReceiptLinker` → `markBounced`) and MDN emails (`ReadReceiptRule`). No
inbound HTTP callback is provided; for provider-pushed delivery events (SMS
DLR, ESP mail events) add a controller in your application that calls the
record services' CAS transitions.

A report reaches its send record by the original mail's `Message-ID`, which
`MailClassificationSupport.extractOriginalMessageId` reads for all three paths
(standard DSN, read receipt, non-standard bounce), first found wins:

1. the report's own `In-Reply-To`, then the first entry of `References`;
2. a read receipt's `Original-Message-ID` field, in its
   `message/disposition-notification` part (RFC 8098);
3. the returned original's `Message-ID`, in a `text/rfc822-headers` or
   `message/rfc822` part — the third part of a DSN (RFC 3464 asks a DSN for
   neither header of step 1), or the original a non-standard bounce attaches.

The id is taken in the form the send record stores it — JavaMail's
`<id@host>`, angle brackets kept, case untouched — since `findByMessageIds`
matches it exactly. Steps 2 and 3 read the direct parts of the report and skip a
part that cannot be read. A bounce whose original is in none of these places —
or a relay that rewrote the `Message-ID` — is kept as received mail but reaches no
send record.

Only a DSN that reports a failure (`Action: failed` for a recipient) is linked.
A `delayed` DSN warns that the MTA is still retrying, and `delivered` /
`relayed` / `expanded` report success; linking would mark the send record
bounced and `Failed`, so they are kept as received mail only. The DSN fields are
read from the `message/delivery-status` part's text: Jakarta Mail has no content
handler for that type, so its `getContent()` is a raw stream.

### Rate limits

`MailSendServerConfig` and `SmsProviderConfig` carry two quota columns:

- `daily_send_limit` — cumulative sends per day
- `rate_limit_per_minute` — sends per minute (smooths bursts)

Either can be left null/zero to disable that window. Counters live in Redis
(`rl:{<channel>:<configId>}:daily:<yyyy-MM-dd>` and
`rl:{<channel>:<configId>}:min:<yyyyMMddHHmm>`, under `spring.data.redis.root-key`),
so multi-instance deployments share one budget. One Lua script checks and counts
both windows, and Redis Cluster runs a script only when all its keys hash to the
same slot: the shared `{<channel>:<configId>}` hash tag is what puts them there,
so keep it on both keys, and keep `{` out of the root key (the first `{…}` in a
key is the one hashed).

A limit is handled by when it lifts. Six kinds stop a send:

| Limit | Set by | Code | Handling |
|---|---|---|---|
| Tenant's daily cap | platform, per tenant (`TenantMessageQuota`) | `DAILY_QUOTA_EXCEEDED` | FAILED (CONFIG) — lifts tomorrow |
| Tenant's monthly allowance | platform, per tenant | `MONTHLY_QUOTA_EXCEEDED` | FAILED (CONFIG) — lifts next month |
| Server's / provider config's `daily_send_limit` | the config (`RateLimiter`) | `SEND_LIMIT_DAILY_EXCEEDED` | FAILED (CONFIG) — lifts tomorrow |
| Server's / provider config's `rate_limit_per_minute` | the config (`RateLimiter`) | `SEND_LIMIT_MINUTE_EXCEEDED` | deferred: RETRY, due at the next minute (plus up to 10 s of spread), `retry_count` unchanged (`markDeferred`) |
| The provider's throttling | the provider: HTTP 429, Aliyun `Throttling.User` (per second), `isv.BUSINESS_LIMIT_CONTROL` (per number) | as answered | QUOTA — retried, at least 5 minutes apart |
| The provider's daily limit | the provider: Aliyun `isv.DAY_LIMIT_CONTROL`, `DayLimitControl` | as answered | FAILED (CONFIG) — lifts tomorrow |

The per-minute window is not a failure: it opens again within a minute, so a
batch larger than a minute's allowance drains over the following minutes
instead of spending — and, past five, exhausting — its records' retries. A
deferred one-time code waits too; a minute is well inside its five. Retrying a
daily limit within the retry schedule's quarter hour cannot succeed, so those
fail at once and say so; Retry them the next day or after raising the limit.
An unrecognized provider code with LIMIT, QUOTA or THROTTL in it is still read as
QUOTA.

### Zombie record sweeper

`ZombieRecordSweeper` runs every minute. Mail records stuck in `SENDING` whose
`updated_time` is older than five minutes — far longer than any send, whose
connect and read timeouts are seconds — are versionLock-transitioned back to
`RETRY` with `next_retry_at = now`,
which makes them due for the delivery loop again. This covers JVM crashes
between claiming a record and finishing the provider call.

**An SMS record stuck in `SENDING` is failed, not revived.** It may already be
on the phone — the provider accepted it and only the bookkeeping failed, or the
call was cut off after it arrived — and a second copy (a second sign-in code)
is worse than a missing one. The sweep hands it to `SendFailureHandler` as
`OUTCOME_UNKNOWN`, which marks it `FAILED` and logs it at ERROR; check the
provider's console, then Retry it by hand if it did not go out. Everything
below about revival is mail.

The window holds only while every send finishes well inside it, so the sweeper
refuses to start when a channel's `connection-timeout` plus `read-timeout` is
more than half of it (2m30s), or either is zero — no timeout to Jakarta Mail: a
send that is only slow would otherwise be revived while still in flight and sent
twice. The window itself stays a constant.

Each revival counts as a retry and is held to the same budget as a failed send:
a stuck record whose `retry_count` has reached the retry policy's five attempts
is moved to `DEAD_LETTER` (error code
`ZOMBIE_EXHAUSTED`, archived to `dead_letter_message`) instead of being revived.
An attempt that never finishes — a crash or hang on every try — never reaches the
failure handler, so without this check it would be revived every stale window,
forever.

It also covers a send the provider accepted but whose `SENT` write failed (a
database error right after the call). That is not a send failure, so it is never
handed to the retry policy: the record stays `SENDING`, the delivery processor
logs it at ERROR with the record id and the provider message id, and the sweep
re-sends it once after the stale window — the price of at-least-once delivery —
or dead-letters it if its retry budget is already spent.

It runs wherever message-starter runs, alongside the delivery loop.

### Sensitive field encryption

The credential columns of the config tables — the mail servers' `password`
(tenant and platform tables) and `sms_provider_config.api_key` / `api_secret` —
are declared `encrypted = true` and `maskingType = ALL`: AES-encrypted at rest,
masked in API reads, kept when an update leaves them out. A value stored as
plaintext before the flag was declared is still read as it is, with a WARN
naming the rows; saving the secret again encrypts it. An export would read
them decrypted and unmasked, so these five models keep out of export and
import (`enableImportExport = false`, file-starter README).

## Extension Points

### Mail transport

Mail sending is SMTP-only. `MailSendServerConfig` is the complete outgoing
server configuration. `SmtpMailTransport` keeps authenticated connections open
between sends, one small pool per server config, so a run of mails through one
server pays the TCP connect, TLS handshake and AUTH once instead of per message.
An idle connection is probed with `NOOP` before reuse. A connection that saw a
failure, carried 100 messages, or sat idle past 30 seconds is closed instead.
The idle cut-off stays below that of any NAT or load balancer in front of the
SMTP server: a connection dropped silently would only answer the probe with a
read timeout.

Each pool is keyed by the settings its connections were opened with, so an
edited config (new host, rotated password) opens fresh connections on its next
send, and config changes still only need the Redis config cache evicted
(automatic after every committed write, see `ConfigCacheEvictor`). Connectivity tests always open a new
connection.

A server that does not take a second message on one connection has
`connectionReuseEnabled` turned off on its config (on by default): every send
through it opens and closes its own connection, and the pool it had is closed
on its next send.

### Mail classification rules

`MailClassifier` is a chain-of-responsibility over `MailClassificationRule`
beans. The four stock rules (read-receipt → DSN → mailer-daemon → keyword) run
in `@Order` sequence; the first rule that returns a classification wins. Add
provider-specific detection — e.g. legacy Exchange NDRs, Chinese ISP bounce
shapes — with a new rule:

```java
@Component
@Order(25)  // between DsnRule (20) and MailerDaemonRule (30)
public class ExchangeNdrRule implements MailClassificationRule {
    @Override
    public Optional<MailClassification> match(MimeMessage message) throws Exception {
        // ... return MailClassification.bounce(info) if it matches
        return Optional.empty();
    }
}
```

### Dead letter store

Dead letters from both layers converge into a single `dead_letter_message`
table for triage, discriminated by a `source` column:

- `SendExhausted` — a mail / SMS send record exhausted its provider retry
  budget; archived by `SendFailureHandler` (record id in `event_id`, failure
  detail in the JSON `payload`).
- `BrokerPoison` — a Pulsar consumer could not process a message after the
  broker's max redeliveries; the raw envelope is routed to the DLQ topic and
  archived by `DeadLetterConsumer`. Opt a listener in with
  `@PulsarListener(deadLetterPolicy = "commonDlqPolicy")` and set
  `softa.message.dlq.topic`.

Triage the rows via `DeadLetterMessageController` (status `Pending` →
`Resolved` / `Discarded`). For custom alerting (Slack, PagerDuty), consume the
DLQ topic or watch the table — there is no in-process listener SPI.

### Retry policy

Failed sends are retried by `ExponentialBackoffPolicy` — exponential back-off of
30 s, 60 s, 120 s, 240 s and 480 s, each ±50% jitter. The error category from
`ErrorClassifier` decides the disposition: TRANSIENT / QUOTA / UNKNOWN retry
(QUOTA waits at least 5 minutes) until five retries are used up and the record
is dead-lettered, about a quarter of an hour after the first failure; PERMANENT / INVALID_INPUT / AUTH / CONFIG
and OUTCOME_UNKNOWN fail immediately without retry, and so does any failure of
an `OTP` SMS. The per-minute rate limit is not a failure and is not retried
but deferred (*Rate limits*). `RetryDecision` is a sealed type (`Retry` / `Fail` / `DeadLetter`) so the
failure handler's `switch` stays exhaustive.
