# User Starter

Accounts, authentication, and security policies for Softa applications. An account belongs to
**one tenant** and is complete in itself: its user name, email, mobile, password, sessions and
history are its own, and nothing links it to an account of another tenant. Handles sign-in (tenant
code + user name + password, an email or mobile verification code, third-party sign-in), the choice
of account that follows a code when it opens several, the invitation and `/join` flow by which an
account is joined, password management and lockout, login auditing, configurable password/session
policies, the RBAC config models the permission engine reads, and consultants — platform staff with
dated access into a customer tenant.

**There is no self-registration**: an administrator creates the account and invites its holder
into it.

## Dependency

```xml
<dependency>
  <groupId>io.softa</groupId>
  <artifactId>user-starter</artifactId>
  <version>${softa.version}</version>
</dependency>
```

Depends on `softa-web`, `reference-data-starter`, `message-starter`, and `cron-starter` (**optional** —
powers the built-in `UserMaintenanceCronConsumer` for the nightly `DynamicRoleSync` job; a deployment on
a different scheduler omits it, the consumer stays dormant via `@ConditionalOnClass`, and the app drives
`DynamicRoleSyncJob.syncAll()` itself. The job + Role / UserRoleRel entities live here). The cron row
ships in `data-system/SysCron.UserMaintenance.json`, which the app lists under `platform` in its
`seed-manifest.yml`; an unlisted file never loads, and the job never runs.
Auto-configured by `io.softa.starter.user.UserAutoConfiguration` (component-scans the
module — no enabling flag). Sessions require Redis. Login codes, invitation
links, account-change notices and subscription reminders are sent through
message-starter's `MessageService`; a send it rejects (an address that does not parse) is logged at
ERROR and never fails the change that triggered it — except the codes of the self-service password
and mobile changes, where it refuses that step.

## Entities

All under `io.softa.starter.user.entity`:

**An account is one tenant's, and there is nothing above it.** Somebody who works for two tenants
has two accounts that know nothing of each other:

- `UserAccount` — the account: what somebody signs in to, and everything they are in that tenant.
  Within the tenant its `username`, its `email` and its `mobile` each name one account (three
  unique indexes); another tenant's account with the same email or number is another account.
- `UserCredential` — that account's **password**, when it has one: one row per account, in the
  account's tenant. An account without a row signs in with a verification code. No endpoint serves
  it: its generic model endpoints are refused (`UserCredentialController`), and export, import and
  document generation refuse it too (`@Model(enableImportExport = false)`) — a tenant administrator
  reads past row scope, and would otherwise export the tenant's hashes or import a known one.

What connects two accounts of one person is only what they can prove at sign-in: a code sent to a
mobile or an email opens **every joined account registered with it**, in whichever tenants, and the
person picks one. A password opens the one account it belongs to. There is no person record, no
shared password, no shared lockout.

A session is one account's, so `Context.userId` is an account id.

| Entity | Purpose | Key fields |
|---|---|---|
| `UserAccount` | One tenant's account | `tenantId`, `username`, `email`, `mobile`, `preferredName`, `photoId`, `language`, `timezone`, `consultantId`, `policyId`, `status`, `closedStatus` (the status it closed with, given back when the termination is undone), `activationTime`, `reopenedTime` (when a closed account was last reopened for someone taken on again; the invitations before it were the previous employment's), `previousEmail`, `previousMobile`, `locked` (derived), `invitations` (read-only: the `UserInvitation` rows issued for it) |
| `UserCredential` | The account's password | `accountId`, `password`, `passwordSalt` (old hashes only), `passwordLockedUntil` |
| `UserInvitation` | An issued invitation | `tenantId`, `userId`, `email`, `mobile`, `purpose`, `tokenHash`, `status`, `invitedBy` (the account that issued it; empty when the system sent it), `sentAt`, `expiresAt`, `acceptedAt`. Expiry is read off `expiresAt`: a link past it is refused and its row stays `Pending` — nothing writes `Expired`, so a list shows it by comparing the time Kept out of export and import: an invitation is found by its token hash, so a row written from a file would be a password link nobody sent. |
| `ConsultantProfile` | A consultant: platform staff authorized into customer tenants | `fullName`, `email`, `mobile`, `active` |
| `ConsultantAuthorization` | One consultant's dated access to one tenant | `consultantId`, `tenantId`, `accountId`, `endDate` |
| `UserSecurityPolicy` | Per-account policy | `loginMethods`, `activeDeviceLimit`, `sessionDuration`, `sessionIdleDuration`, `passwordValidDays`, `passwordRetryLimit`, `minLength`, `minLowercase`, `minUppercase`, `minDigits`, `minSpecialChars` |
| `UserAuthProvider` | A third-party identity linked to one account | `userId`, `provider` (`APPLE`/`GOOGLE`/`TIKTOK`/`X`/`LINKEDIN`), `providerUserId` |
| `UserLoginHistory` | Login audit, per account | `userId`, `event`, `loginMethod`, `ipAddress`, `userAgent`, `location`, `status` |
| `UserSecurityLog` | Changes to how an account is signed in to and to its status, per account | `accountId`, `action`, `source`, `operatorId`, `reason`, `oldValue`, `newValue` (masked) |
| `UserAuthFailure` | Failed-auth audit | `userId`, `failureReason`, `ipAddress`, `userAgent` |
| `UiEntry` | An entry of the interface a tenant may hide; seeded by the application (see [Hidden entries](#hidden-entries)) | `id`, `name`, `description`, `moduleId`, `ignoresPlan`, `navigationIds`, `permissionIds`, `excludedPermissionIds`, `sortOrder` |
| `UiEntrySettings` | Which entries a tenant hides, one row per tenant | `tenantId`, `hiddenEntryIds` |
| `UserListViewPreference` | One account's arrangement of one list (see [List arrangements](#list-arrangements)) | `userId`, `viewStateKey`, `modelName`, `columns`, `exportFields`, `exportObjectFields`, `viewSettings` |

Wherever another row references an account or a picker lists accounts, the account
shows as `preferredName / username` (`@Model(displayName)`): the holder's name and the
user name that tells two people of one name apart; an empty one is left out. Either one
finds it in a search (`searchName`).

An account's `status` moves only through its operations (invite, revoke, freeze, unfreeze,
unbind and re-invite, re-hire, off-boarding): the update endpoints refuse a write that sets it,
by id or by filter. An account is never deleted — `/UserAccount/deleteById` and `deleteByIds`
refuse every call; one is created with each employee record, and someone who should not use the
app is not invited, or is frozen.

## Authentication & security

- **Three ways in, and what each opens.**
  - **Tenant code + user name + password** opens that one account. The tenant code (upper-case
    letters, digits and hyphens, the tenant module's) says whose user name it is: `E001` exists in every
    tenant. The session it opens has proven no mobile or email, so going to another tenant from it
    asks for a verification code first (`/login/sendSwitchCode`).
  - **A verification code** to a mobile or an email opens every joined account registered with it,
    across tenants: one is entered directly, several are offered to choose from
    (`/login/listTenants`, `/login/selectTenant`), and the session may switch among them for as
    long as it lasts.
  - **A third party** opens the one account its identity is linked to (*Configuration*).
- **Passwords** live on `UserCredential`, never stored or returned in clear text. A password is
  **one account's**: the same person's account in another tenant has its own, or none.
  - **Hashed slowly**: PBKDF2-HMAC-SHA256 at 600,000 iterations, stored as one string,
    `pbkdf2-sha256$<iterations>$<salt>$<hash>` (87 characters), the salt inside
    (`PasswordUtils` in softa-base). About 70 ms of one core per check. The count is a
    code constant; each hash records its own, so raising it strands nothing.
  - **Trimmed**: surrounding spaces are not part of a password; the clients send what was typed.
  - **Older hashes still sign in.** Rows carried over from before this scheme hold one round of
    SHA-512, with the salt in `passwordSalt`. The first successful check stores the
    password again in the current scheme and clears `passwordSalt` — only while the
    row still holds the hash that matched, so a password changed meanwhile on another
    device is not overwritten.
  - **One place each**: `UserCredentialService.setPassword` is the only write,
    `matchesPassword` the only check (and the upgrade).
  - **Same time whatever the answer**: an unknown tenant code or user name, an account with no
    password and an old-scheme hash each spend the same hash before saying no, so
    the time a refusal takes does not tell whether the user name is anyone's.
  - **Nobody sets a password for somebody else.** An administrator never sees one: an account with
    no contact a code can reach joins through its invitation link by setting its own
    (`/UserAccount/invitationLink`, *Joining* below), and an account in use that no code reaches either is
    given a link that sets it (Reset Password, `/UserAccount/resetPasswordLink`). Either link is copied by
    the administrator and handed over; using it is what sets the password. Everyone a code reaches resets
    with Forgot password and needs no administrator: a link in somebody else's hands is a way into the
    account that the code route never gives out.
  - **Every set, change or reset is told.** `user.password-changed` (mail and SMS, the platform's
    template) goes to the account's mobile and email except the one whose code proved the change —
    whoever took that code has just shown they hold it; the other contact is where a change by
    somebody else gets noticed. Proved by the current password or by an administrator's link, it goes
    to both; a password set while joining, or on the last screen of a join, to neither. The security log row
    records the channels and how each send went (`PasswordChangeNotices`). The time an account
    notice prints (`noticeTimeOf`: this one, `user.reset-user`, `user.enterprise-email-changed`) is
    to the minute on the clock of the legal entity on the employee record, with that zone's offset —
    `2026-11-12 13:00 (GMT+8)` — since its reader may be somewhere else.
  - **Who has none**: an account with no user name cannot be given or set a password, and neither
    can a consultant's or a platform account (*Administrator accounts*).
- **Mobiles and emails are matched in one spelling.** `LoginIdentifiers` is the rule — an email
  trimmed and compared case aside, a mobile in its canonical E.164 form — and it is applied wherever
  one is typed at sign-in, looked up or hashed for the attempt counters. `UserAccount.email` is
  stored in lowercase (`LoginIdentifiers.workContact`, on every write), so the tenant's unique index
  catches the same mailbox typed in another case; rows written before keep their case, which is why
  lookups still compare case aside.
- **Mobiles are E.164** (`+6591234567`). `UserAccount.mobile` declares
  `pattern = PhoneUtils.E164` and the `PHONE` widget, so a form, an import and the API refuse a
  number without its country code, or a changed one with the wrong number of digits for its country
  (softa-orm's `PhoneNumberWriteValidator`); `UserInvitation.mobile` is a copy of it and carries
  the widget only, so a row stored before these checks still copies.
  `/me/mobile/checkNew` also counts the digits for the number's country, and refuses a country no
  SMS route serves, or that has no `user.verification-code` template of its own
  (`MessageService.canSendSms(number, templateCode)`), before a code is sent and before the number counts
  toward the day's probes. The sign-in and join screens do not say so: they answer the same
  whoever asks. An account whose `mobile` predates the pattern keeps it until its next edit, which
  must give the number with its country code; find them with
  `SELECT id, tenant_id, mobile FROM user_account WHERE mobile IS NOT NULL AND mobile !~ '^\+[1-9][0-9]{6,14}$';`
  (PostgreSQL; MySQL `NOT REGEXP`).
- **One spelling per number, trunk prefix dropped.** Every `PHONE`-widget field is written in the form
  `PhoneUtils.canonical` gives it — before the write validators run, so a rule comparing it with stored
  numbers sees one spelling (softa-orm's `ModelServiceImpl`), and again as it is stored (`StringProcessor`) —
  and a number typed at sign-in is looked up
  in it (`LoginIdentifiers.normalize`): separators dropped, and the national trunk prefix typed after the
  calling code dropped too, by libphonenumber's metadata for the country — "+64 021 123 4678" is
  "+64211234678", as "+44 07700 900123" is "+447700900123"; Singapore has none. A person signs in with or
  without the 0. **Transition:** rows written before this keep the prefix ("+640211234678") until rewritten.
  Until then sign-in and the "already taken" checks ask for that spelling too
  (`PhoneUtils.withTrunkPrefix`), whether the person types the 0 or not — so an old row is neither
  locked out nor taken a second time. The deploying app rewrites them after the new jar starts, for
  `user_account.mobile`, `user_invitation.mobile` and its own phone fields: read each non-null value,
  compute `PhoneUtils.canonical(value)` in the application (a one-off job or a migration runner on the
  new jar) and update the rows where it differs — no list of calling codes in SQL, since which digit is
  a trunk prefix, and where it belongs to the number (Italy), is libphonenumber's metadata. A value
  whose canonical form collides with another account of the same tenant (unique) is somebody's to
  decide, not a row to overwrite: the job reports those and leaves them. Rerunning it is a no-op.
- **Sessions** are stored in Redis (`SOFTA_SESSION_<id>`). A session names one
  account — switching tenant opens a new one — and remembers the mobile or email its sign-in
  proved, if any: that is what decides which other accounts it may switch to.
- **A session belongs to the kind of client it was issued to.** A request that sends
  `X-App-Platform` or `X-App-Version` is the APP's; one that sends neither is Web's (H5
  included). Each carries its session one way only:

  | Client | Gets the session | Sends it back | Ignored |
  | --- | --- | --- | --- |
  | APP | `sessionToken` in the response body (no cookie) | `X-Session-Id` header | any cookie |
  | Web / H5 | `sessionId` cookie (never in the body) | the cookie | `X-Session-Id` |

  The Web cookie is `HttpOnly`, `Secure` and `SameSite=Lax`, kept 30 days: page scripts
  cannot read it, and the browser leaves it off any request another site starts (a form
  post, a fetch, an iframe) while still sending it when the user follows a link from
  elsewhere. A cross-site page therefore cannot act with the session; a page on another
  subdomain of the same registrable domain still counts as the same site.

  A session is also checked against the client using it, on every authenticated request
  and on `/login/myTenants`, `/login/switchTenant`, `/login/leaveTenant` and
  `/UserAccount/logout`: a Web session sent with the APP headers, or an APP session sent
  without them, is refused with `errorCode = SESSION_EXPIRED` (code 410) and is **not**
  ended — whoever sent it that way may not be its holder, and the holder's own client
  keeps working. The client goes back to its sign-in screen. A session stored before the
  client was recorded on it reads as a Web session; the release that brings this rule
  clears all sessions anyway.
- **The client type is self-reported.** Telling the APP from Web by request headers is a
  product rule (consultants and platform accounts on the Web only, the APP minimum
  version), not a security boundary: any caller can send or omit those headers. The
  source (`APP` / `WEB`) and device model recorded in the security log and the login
  history are what the client said about itself.
- **Device headers.** Besides `X-App-Platform` / `X-App-Version` the APP sends
  `X-Device-Model` (the hardware identifier, e.g. `iPhone12,3`) and `X-OS-Version` (the
  operating system's version, e.g. `18.1`) on every call. `ClientInfo` reads them; the
  session and the login history keep both (the push device keeps its own `deviceModel`
  from the registration body, in message-starter). Either may be absent.
- **Password lockout** is the account's (`UserCredential.passwordLockedUntil`): ten wrong
  passwords lock password sign-in to that account for 30 minutes, and to no other — the same
  person's account in another tenant has its own count. A verification code still signs in.
  `UserAccount.locked` is a **derived, read-only** projection of it for the account list — writes
  that carry it are silently dropped.
- **Where an account's links stand** is asked of `UserAccount.invitations`, its `UserInvitation` rows:
  a list reads them with a sub-query and filters on `invitations.purpose`, `invitations.status` and
  `invitations.expiresAt` (`NOW` is the server's clock). Conditions that must hold of one and the same
  link go in one group; across groups each may be met by a different link. A role that sees the account
  sees its rows, with no grant on `UserInvitation`. Read-only: writes that carry it are dropped, since a
  row written there would be a password link nobody issued.
- **Account status** is a single six-value axis (`AccountStatus`): `PENDING`,
  `INVITED`, `ACTIVE`, `FROZEN`, `LOCKED`, `DEACTIVATED`. Freeze/Unfreeze is an
  administrator's decision about an account; the password lockout is automatic,
  lives on the credential and expires by itself. They are two mechanisms for two
  different things and are deliberately not one field.
- **A closed account keeps its row and gives up its contacts.** Off-boarding moves `email` and
  `mobile` to `previousEmail` / `previousMobile`, ends the sessions, keeps the status it had in
  `closedStatus`, and leaves `username`. The number and the address are free for another account of
  the tenant at once. A read returns the four fields as they are stored: `email` and `mobile` empty,
  what the account closed with under its own names, so a list filters and sorts by what it shows. Two things reopen the row, each naming the account: undoing the termination and
  a re-hire. Creating an account is always a new row, even with the mobile a closed one left with —
  that number may be someone else's by now, and the old row carries the leaver's history.
- **Undoing a termination gives the account back as it was** (`reinstate`). The password and the
  roles stay on a closed account, as on a frozen one — it can be entered with neither — and the
  status, the email and the mobile come back, each contact unless another account took it meanwhile.
  An account that was only invited comes back `PENDING` (closing revoked its link), and so does one
  closed before `closedStatus` was kept, which may have been frozen or never joined. A re-hire
  (`rehire` / `reviveAccount`) clears the password and the roles instead. A consultant's account
  closes with neither: authorizing the consultant again reopens it with no step that would clear them.
  `reinstate` never fails for a contact it cannot give back — taken by another account, or a mobile no
  code can be sent to: the account comes back without it, and what it closed with is cleared either way.
  A joined account left with neither contact and no password comes back `PENDING` as well, since nobody
  could enter it. An account awaiting an invitation takes the contacts on its employee record, as a
  re-hire does. `closedStatus`, `previousEmail` and `previousMobile` are written by off-boarding only: the
  account endpoints drop them from a write. An application that opens another way to write `UserAccount`
  rows (an import, a flow) must keep them out of it, as it must `status`.

  **Transition.** `closedStatus` is a new column. Where the scanner-scope includes
  `io.softa.starter.user.entity` it applies itself at boot. An environment with an empty scanner-scope
  needs the column and its catalog row before the new jar starts — without them a close stores no
  status, silently, and every termination undone afterwards brings the account back `PENDING` with its
  password cleared:

  ```sql
  ALTER TABLE user_account ADD COLUMN closed_status VARCHAR(64);
  -- plus the sys_field row of UserAccount.closedStatus, copied from an environment the scanner manages
  ```

  Accounts closed before the upgrade have no `closedStatus` and no roles or password left: undone, they
  come back `PENDING`, and the application gives them whatever role everyone starts with.
- **The roles of a closed account make it nobody's holder.** Who is an administrator, an approver, or
  the last holder of a role someone must hold is read through `RoleHolders.inForce`, which leaves
  closed accounts out — and so must an application's own reads of `UserRoleRel` that ask who holds a
  role. The role pages list them, as they list a frozen account's; a role held by closed accounts only
  can be deleted, and their memberships go with it. A dynamic role is
  the exception: the sync takes it off a closed account as off a frozen one, and gives it back on the
  next sync after the account reopens. Closing the last administrator is not refused, only logged
  (WARN): the application ending the employment is the one to ask for a successor first.
- **Password/session policy is entity-driven**, not property-driven: create
  `UserSecurityPolicy` rows and assign them to accounts via `policyId`
  (complexity rules, expiry, device limits, allowed login methods).
- **Auditing** — every sign-in, failure, lock and unlock is recorded in `UserLoginHistory`
  with channel, method, failure reason, IP, user agent and device. (`UserAuthFailure` exists
  as a model but nothing writes it.) A row is about **one account** and is filed under that
  account's tenant: a wrong password against `ACME` / `E001` is that account's row, in ACME's
  history, and nobody else's. An attempt that names no account — an unknown tenant code or user
  name, a code for a mobile or an email no joined account has — is kept once, without a tenant,
  for the platform. A switch between tenants writes one row naming both accounts.
  `UserSecurityLog` keeps, the same way, the changes to how an account is signed in to: its
  mobile, its email, its password, its status, Update Login Contacts, Unbind & Re-invite.

### Administrator accounts

An account holding the Tenant Admin role opens everything in its tenant. It signs in like any other
account of the tenant — a verification code, or a password its holder set — and three rules keep
both in the holder's own hands (`AdministratorAccounts`). Decided by the role held when asked.

- **Its password is never set through a link somebody else holds.** `resetPasswordLink` is refused for
  it, and its invitation link is sent to its own mobile or email, never copied (`invitationLink`):
  whoever copied either link could sign in as the administrator. A forgotten password is reset with a code or a link to the account's own mobile
  or email, as for anyone.
- **The role needs somewhere a code can reach.** Granting Tenant Admin is refused unless the account
  has an email, or a mobile number a code can be texted to (`SmsCodeRoute.reaches`: a number in a
  country with no SMS route counts as none), and so is an edit that leaves an account holding the
  role with neither (`TenantAdminContactValidator`, a `ModelWriteValidator` on `UserRoleRel` and
  `UserAccount`, so the role wizard, a bulk grant, a dynamic role rule, an import and the account
  form are all covered). An account no code reached before the edit is not held to it — the rule
  refuses making things worse, and an application lists the accounts already in that state itself.
  Closing an account is not that: off-boarding moves both aside, and nobody signs in to a closed account.
- **Only an administrator moves an administrator's codes.** Update Login Contacts (`resetWorkContacts`) and
  Unbind & Re-invite on an account holding Tenant Admin are refused unless the caller holds Tenant
  Admin too, or is the platform's super-administrator — whatever the caller's permissions say
  (`AdministratorAccounts.requireAdministratorFor`). Both take the new mobile and email from the
  employee record, which HR edits; without this, HR writes their own number there, resets the
  administrator, and signs in as them with a code.
- **The same before the account is joined.** While an account holding Tenant Admin is Pending or
  Invited, its mobile and email are where the invitation goes, so moving them (the employee record
  through `syncInviteContacts`, or the account form) and sending the invitation (`invite`) are an
  administrator's too. Otherwise HR puts their own address on the
  record, invites, and joins as the administrator. A scheduled send has no user behind it and passes.
- An application that clears an account's email from its own records (`syncInviteContacts`, before the
  account is joined) meets the second rule too: the write is refused with the validator's sentence.
  The email and the mobile go in one write, so clearing one while filling in the other is not.

Every account of the platform tenant, and a consultant's, signs in with a verification code only
(`AdministratorAccounts.codeOnly`): no invitation or reset link is copied for it, and a reset by code does
not list it. The platform's first super-administrator keeps the password the bootstrap sets, for
the day mail and SMS are what is broken.

## REST API

**There is no self-registration.** An account is created by an administrator and
its holder is invited into it.

**Joining.** An invitation goes out by mail to the account's email and by SMS to its mobile. An
administrator can also copy the link (`/UserAccount/invitationLink`) and hand it over; a pending
account then becomes Invited, as sending would make it. **The link is all it takes to join** — no
code is asked for — so it is worth the account: it is copied for no tenant administrator's account and
for none that signs in with codes only. That is asked again when the link is opened: one copied while
the account was an ordinary one no longer joins once it is made a tenant administrator
(`JoinEntry.Reason.COPIED_LINK_REFUSED`), while a link sent to the account's own mobile or email still
does. The page shows whose account it is, with the login mobile and email masked, and Join Now makes it
Active. A link joins once and opens one session: a confirm repeated, or sent twice at the same moment, is
answered `signInRequired` with no session.

What the link does not do is prove that mobile or email: they are what an administrator entered. The
session a join opens (`LoginMethod.INVITATION_LINK`) is one of that account alone, and switching to an
account in another tenant asks for a code first, as after a password. Otherwise anybody who may create
an account could enter somebody else's number on it, open the link themselves, and walk into that
person's other tenants.

An account with no email and no mobile a code can be texted to (`SmsCodeRoute`) has no code to sign in
with: it joins by setting a password, and the copied link answers `setsPassword: true` with the Org ID
and Employee ID that password signs in with, for the administrator to pass on with it. Such a join is
refused for a tenant administrator's account, one that signs in with codes only, and one with no
Employee ID: the administrator adds a contact first.

`LoginController` (`/login/*`) — a sign-in proves something and enters **one account**. The answer
(`AuthenticationResult`) is either resolved — the session is issued — or pending: several accounts
to choose from, with a single-use sign-in token.

| Endpoint | Purpose |
|---|---|
| `loginByPassword` | `tenantCode` + `username` + `password` → that account. Refused with `PASSWORD_LOGIN_NOT_ALLOWED` for an account that signs in with codes only |
| `sendEmailCode` / `loginByEmailCode` | Email verification-code sign-in |
| `sendMobileCode` / `loginByMobileCode` | Mobile verification-code sign-in |
| `loginByApple` / `loginByOAuth2` | Third-party sign-in (Apple; Google / TikTok / X / LinkedIn): the one account the identity is linked to, answered like the other sign-ins; an identity linked to none is refused (`SOCIAL_NOT_LINKED`) — see *Configuration* |
| `listTenants` / `selectTenant` | After a code that opens several accounts: list them, enter one — spends the sign-in token for a session |
| `myTenants` / `switchTenant` | The same choice from inside a session, among the accounts its proven mobile or email opens. A session that has proven neither (password, third party) answers `SWITCH_NEEDS_VERIFICATION`. An account that can no longer be entered — frozen, in an organization that is not open, or no longer among them (deactivated since the list was shown) — answers `ORG_UNAVAILABLE`, as `selectTenant` does: the client lists again. It says nothing about the session the request came with, which stays as it was |
| `sendSwitchCode` / `verifySwitchCode` | Prove the signed-in account's own mobile or email with a code; the session may then switch for as long as it lasts |
| `leaveTenant` | Drop this tenant's session and return to the list of accounts, **still authenticated** — what the client calls on a 414 instead of signing the person out |
| `joinEntry` / `confirmJoin` | The `/join` flow: `joinEntry` says whether the link works and what the page shows (name, organization, `tenantCode`, `username`, masked contacts); `confirmJoin` takes `{token}`, makes the account Active and enters it. When `joinEntry` answers `setsPassword: true`, `confirmJoin` takes `{token, newPassword}` and `prefill.channel` is `"password"`. Otherwise no password is set, and `prefill.passwordTicket` lets the last screen set the first one through `/me/password/change` with no code and no notice. `NO_SIGN_IN` is a link to an account with nothing to sign in with (see *Joining*) |
| `inviteInfo` | What a set-password page may show for a token; a set-password link (an administrator's `AdminPasswordReset`) also carries `tenantName`, `tenantCode` and `username` — what the new password signs in with |
| `resetPassword` | Set the password with a set-password link — an administrator's (`resetPasswordLink`). There is no endpoint that mails one: a forgotten password is reset with a code (`checkResetCode` / `resetPasswordByCode`). `forgetPassword` is gone; a `PasswordReset` link it mailed before works until it expires. Every session of the account ends; the client then shows password sign-in filled in from `inviteInfo` |
| `checkResetCode` / `resetPasswordByCode` | Reset one tenant's account's password with a verification code. `checkResetCode` (the mobile or email, the code) checks the code without spending it, under the same attempt limits, and lists the accounts — one per organization (`tenantCode`, `tenantName`, `username`, `status`, `selectable`), the ones it can reset first, most recently entered first: joined, signing in with a password, with a user name to sign in with (a password set for an account without one could never be used), in an open organization. A frozen account is listed with `selectable: false`, so its holder learns where it went, and cannot be reset ("This account is frozen. Please contact your organization administrator."). The person picks one; `resetPasswordByCode` takes its `tenantCode` with the mobile or email, the code and the new password. Nobody types an Org ID. A right code stays good for fifteen minutes from the check, however little it had left from its sending: the person has the new password to think of yet. A right code that names nothing to reset is refused with a code the client reads as "nowhere to go from here" and answers with the message and a way back to signing in: `PASSWORD_LOGIN_NOT_ALLOWED` (the accounts sign in with codes only), `INVITATION_PENDING` (invited, not joined yet), `PASSWORD_RESET_UNAVAILABLE` (anything else — the administrator) |

`GET /me/account` carries `canSwitchTenant`, which tells the client whether to show the switcher:
the session's proven mobile or email opens another account, or the session has proven neither and
its account has one to prove.

A code send answers the same whether or not the identifier is anybody's. The send limits (one per minute, ten a day per identifier) are the exception that is said — "Too many requests. Try again later." — because they are spent before the lookup, for every identifier alike.

A code is not texted into a country no SMS route serves, or one that has a route and no `user.verification-code` template — a country is sent its own template or nothing, so the record would only fail: `sendMobileCode`, the mobile channel of `/me/sendCode`, `/me/mobile/checkNew` and `/me/mobile/sendOldCode` refuse with `errorCode = SMS_UNAVAILABLE` and `dialCode` in the error details, so the screen can offer another way (the email code, the password) instead of leaving the person waiting. It is decided from the number's country alone, before the send is counted and before anyone is looked up, so it is the same answer for anybody's number and nobody's. `joinEntry` shows a mobile only when a code can be texted to it. Screens can mark the countries ahead of time from `GET /SmsProviderRegion/listSupportedRegions` (message-starter).

`UserAccountController` (`/UserAccount/*`) — the generic CRUD endpoints are all
**shadowed** here so the roster scope applies to by-id reads and writes as well as
to lists, plus:

| Endpoint | Purpose |
|---|---|
| `invitationLink` | A fresh link to a Pending or Invited account's invitation, answered to the administrator to pass on themselves (`AccountLinkResult`: `link`, `expiresAt`, `employeeName`, `tenantName`, `tenantCode`, `username`, `setsPassword`); nothing is sent, the earlier link stops working (only a hash is kept) and a Pending account becomes Invited. Joining through it needs the code the join page sends to the account's own mobile or email — or, with `setsPassword`, sets a password instead (*Joining*). Refused for any other status: "Only a pending or invited account's link can be copied." |
| `resetPasswordLink` | Reset Password: a link that sets the password of an Active (or Locked) account no verification code reaches — no login email, and no mobile in a country texts go to — answered like `invitationLink` with `setsPassword: true` and a `/set-password` link; works once, for seven days, and replaces an earlier one. Nothing changes until it is used: the password in use keeps working and nobody is signed out. Using it ends every session of the account, and its mobile and email are told. Refused for the caller's own account, one not joined yet, a frozen or closed one, one that signs in with codes only, a tenant administrator's, one with no Employee ID, and one a code reaches ("They can reset it themselves: Forgot password on the login page sends a code to their login email." / "… login mobile."). Checked again when the link is opened and used: a contact a code reaches added since leaves it invalid. Each copy is a `PasswordResetLinkIssued` row in the security log |
| `invite` / `revokeInvitation` | Send or withdraw an invitation; `invite` is refused with "Failed to send. Please try again." — the account staying where it was — when none of the account's channels has a mail server or SMS provider to go out through. An account with a mobile and no email is refused before anything is issued when the text would not get them in — no invitation can be texted to the mobile's country (no route, or no `user.invitation` template of its own), or the country's template is written without `{{link}}` because its carriers block links — and is handed its link with `invitationLink` instead; beside an email the link-less text still goes out, and the mail carries the invitation. `UserInvitationService.invitationReaches(account)` answers the same question without sending |
| `freezeAccount` / `unfreezeAccount` / `unfreezeAccounts` | Suspend an account (not the password lockout, which is automatic) |
| `rehire` | Reopen a closed (`DEACTIVATED`) account on its own row: Pending again, with the contacts on its employee record (else the ones it closed with), no roles and no password |
| `resetWorkContacts` | Update Login Contacts: a joined account's mobile and email become the personal mobile and the Work Email on its employee record — that account alone; the same person's account in another tenant is another account. A value the record lacks leaves the account's; refused when neither would change (`CONTACTS_UNCHANGED`) or another account of the tenant has the number or the address — `MOBILE_TAKEN` / `EMAIL_TAKEN`, with a message that names the holder ("This email is already linked to Grace Hopper (E0077)."), since the administrator is the one who sorts it out; a consultant's account is not named, and the holder's own change (`/me`) never says whose. Every device of the account is signed out; the old number and the old email are told, one notice each (`user.reset-user` about the mobile, `user.enterprise-email-changed` about the email), and each value reset is a `ResetUser` row in the security log |
| `unbindAndReinvite` | An account the wrong person joined: sign them out, put the account back to Invited with the mobile and email on its employee record, and invite again — refused only when the record has neither ("Enter the employee's personal mobile or Work Email on their record before re-inviting."). On a Tenant Admin's account, an administrator's to do. Answers whether the invitation could be sent: `false` when the record has no email and its mobile is in a country no text reaches — the account is unbound all the same, and `invitationLink` gives the link to pass on |
| `logout`, `getMyAccount`, `changeMyPassword` | The caller's own account. Its name is not the holder's to change: the application that keeps the person's record writes it (`syncNames`) |

`GET /me/userInfo` returns the session's `UserInfo`, which sign-in also returns. Besides the
account's name, language, timezone and photo it carries `tenantId` and `tenantName`, the tenant's
display name, for the client to show which tenant the session is in.
`UserInfo` is cached for a month under `user-info:{accountId}` and `tenantName` is cached with it,
so serving a cached one reads no tenant.

The photo is cached as `photoId` only. `photoUrl` is filled by `AccountInfoService.withPhotoUrl`
where a `UserInfo` leaves for the client — `/me/userInfo` and every sign-in answer — as a
file key only that account can open, valid 30 to 31 days (softa-web README, File keys); in the
cache it is always null. An address built into the cached entry would have to outlive it: a storage
link cannot (seven days at most), and signing one for 90 days made every sign-in to an account
with a photo fail once the entry was rebuilt. Entries cached before `photoId` existed carry a dead
`photoUrl` and no `photoId`: delete the `user-info:*` keys once after upgrading.

The holder changes the photo with `POST /me/photo` (multipart `file`; JPG, PNG, WEBP or BMP): the
picture is stored against the account's own row and saved on it in one call. The general upload
(`/file/uploadFileToField`) asks for UPDATE on `UserAccount`, which an ordinary employee does not
hold, so it cannot serve here. `POST /me/profile` with `photoId: null` takes the photo away.

The holder changes what the account is called with `POST /me/preferredName` (`preferredName`, never
blank, at most 128 characters; the answer is the name as stored). It is the account's own column:
the record an application took the name from is not written, and that application carries a name
to the account again only when its own record changes (`syncNames`). A consultant's account is
refused — its name is the consultant's.

Two consequences of caching `tenantName`:

- Entries cached before `tenantName` existed carry none. Delete the `user-info:*` keys once after
  upgrading; the next request rebuilds each one.
- A renamed tenant keeps its old name until its cache entries expire: `user-info:*` and
  `tenant-info:{tenantId}`, which a rename does not evict either. Delete them to show it at once.

Keys sit under `spring.data.redis.root-key` when one is set.

`ConsultantController` (`/consultant/*`) — platform-side, not reachable from a
tenant. `list`, `save` (the consultant and the changes to their grants in one
transaction), `authorizations`, `setActive`, and `actors` (which of these acting
account ids are consultants, for a tenant's audit trail). See *Consultants*.

`MeController` (`/me/*`) — `uiContext` returns what the frontend's permission hook reads: role
codes, visible navigations, granted permission ids, the granted sensitive-field-set ids per model
(`modelSensitiveFieldSetsMap`), `modelHiddenFieldsMap` (per model, the sensitive fields none of the
caller's roles grants — empty for a caller with full data access, models with nothing hidden omitted;
only field names, never the set catalogue), the caller's `empId`, `entitledModules` when
entitlement is installed, and `hiddenEntries` / `hiddenNavigations` (see [Hidden entries](#hidden-entries)).
All but the first four are computed per request, not read from the cached snapshot. A field hidden
only on some records is not in `modelHiddenFieldsMap`; ask `POST /{model}/getRecordAccess` for those. The same fields are left out of what
`GET /metadata/getMetaModel` serves this caller (metadata-starter README).

The same controller lets the holder of the signed-in account change its password, its mobile and
its email, each a chain of steps over `MyCredentialService` in which every step hands back a ticket
only the next step accepts. Every step acts on that one account, in the tenant signed in to. Whatever
the holder sets here — a password, first or changed, a mobile or an email, added or replaced — ends
every other session of the account; the device making the change stays signed in.

| Endpoint | Body | Returns |
| --- | --- | --- |
| `GET /me/account` | — | `mobile`, `email` (in full: they are the caller's own), `maskedMobile`, `maskedEmail` (what the page shows until its holder asks to see the full value), `username`, `tenantName`, `tenantCode`, `accountStatus`, `passwordAllowed`, `hasPassword`, `canSwitchTenant` |
| `POST /me/sendCode` | `channel` (`mobile` or `email`) | a code sent to the account's own mobile or email |
| `POST /me/password/verifyCode` | `channel`, `verificationCode` | `ticket` for `/me/password/change`, fifteen minutes. A join proven with a code hands out the same ticket without a second code — `prefill.passwordTicket` on `confirmJoin`'s answer — so the join's last screen can offer a first password; none after a join by password, for an account that has a password already, or for one that may hold none |
| `POST /me/password/change` | `ticket`, `newPassword` | — ; every other device of the account is signed out |
| `POST /me/{contact}/verifyCurrent` | `method` (`code` or `password`), `verificationCode` / `password`, `channel` (where the code went; adding: the other contact) | `ticket` for `checkNew`, fifteen minutes |
| `POST /me/{contact}/checkNew` | `ticket`, `newValue` | `ticket` for confirming, `sync`, `tenants`; a code is sent to the new value |
| `POST /me/{contact}/resendCode` | `ticket` | another code to the new value, same ticket |
| `POST /me/{contact}/sendOldCode` | `ticket` | a code to the current value, to verify it before other tenants follow |
| `POST /me/{contact}/verifyOld` | `ticket`, `verificationCode` | `tenants`: the other tenants that can follow |
| `POST /me/{contact}/confirm` | `ticket`, `verificationCode`, `sync` | `synced`, `skipped` (`tenantName`, `reason`: `Taken` / `Failed`) |

`{contact}` is `mobile` or `email`; the two change the same way.

- **Proof.** `verifyCurrent` takes a code sent to the current value, or the account's password
  (only when it has one) — under the same lock and failure count as signing in. Adding a mobile or
  an email the account has none of asks for proof too: the password, or a code sent to the account's
  other contact (adding a mobile, its email; `channel` names it) — a contact added is a way in that
  outlives the session, so an unattended session must not be able to add one. An account with neither
  is told "Ask your organization administrator to add your login mobile." (or email). `checkNew`
  always takes the ticket.
- **The new value** must differ from the current one and be free in this tenant
  (`MOBILE_UNCHANGED` / `EMAIL_UNCHANGED`, `MOBILE_TAKEN` / `EMAIL_TAKEN`); another tenant's use of
  it is another account and is neither checked nor revealed. Five different values a day per
  account, mobiles and emails counted apart; ten proofs a day.
- **Other tenants.** `sync` says whether the same person's joined accounts in other tenants — the
  ones the *current* value opens — can follow: `None` (there are none), `Ready` (the current value
  took a code; `tenants` names them), `NeedsOldCode` (proved by password: `sendOldCode` +
  `verifyOld` first, and the tenants are named only then), `Unavailable` (the current mobile is in a
  country no SMS route serves, so it cannot take that code). `confirm` with `sync: true` and the old
  value unverified is refused with `SYNC_NEEDS_VERIFICATION`, the code for the new value unspent.
  The ticket keeps a digest of the value the change set out from, and every later step refuses it
  with `TICKET_EXPIRED` once the account holds another — HR's Update Login Contacts in between, say. Without
  that, the old value verified at the start would vouch for a number put on the account afterwards,
  and the joined accounts that number opens elsewhere, someone else's, would follow untold.
  A consultant's accounts are one identity: changing the mobile or the email of one changes the
  consultant profile and every other consultant account of theirs, asked or not (*Consultants*);
  `sync` then only decides whether their accounts as an employee elsewhere follow.
- **Confirming.** The signed-in account changes first, in a transaction of its own; if it cannot
  take the value nothing changes anywhere. Then each other tenant's account changes in that tenant,
  in a transaction of its own — one where the value is taken is skipped and reported, and undoes
  nothing else. Every account that changed has its other sessions ended (this device stays signed
  in). The account alone changes: the application's own copy of a mobile or an email — the
  personal phone or the work email on an employee record — is not written, and no event is
  published.
- **Notices.** Whoever took no part in proving the change is told once it commits, as a password
  change is. The old value is told unless a code from it proved the change — its holder then made
  it: a mobile change by SMS to the old number, an email change by mail to the old address. The
  account's other contact is told either way: a mobile change by mail to the account's email
  (`user.login-mobile-changed`), an email change by SMS to the account's mobile when texts reach it
  (`user.login-email-changed`, which therefore needs an SMS template beside its mail one). They are
  platform messages, recorded on the security log row (`LoginMobileChanged` / `LoginEmailChanged`)
  with how each send went. A first mobile or email added is told the same way: there is no old value
  to tell, so only the other contact hears, with the old value left empty. Only the signed-in
  account is told at its other contact; the same person's accounts in other tenants that follow the
  change are not told again.

They act on the caller only and carry no business permission: the application lists `/me/**` under
`permission.authenticated-bypass-patterns`, as `uiContext` already needs.

## Push devices

The APP's push-device registrations (`AppPushDevice`, `/app/devices`) live in message-starter (its README, *Push
devices*). The account flows here drop them: logout naming its token (`unregisterDevice`), Update Login Contacts and password
reset (`unregisterPerson`), an account frozen or closed (`unregisterAccount`); a revoked session drops its own.

## Consultants

Platform implementation staff, authorized into a customer tenant for a bounded
period. A **third principal**, not a third admin — the permission engine's
[README](../permission-starter/README.md#principals) has the gate's half; this
starter owns the data:

- `ConsultantProfile` is the consultant: `fullName`, `email`, `mobile` (each of the last two unique
  among consultants) and the one Enabled/Disabled switch covering all of their access at once. It is
  the master copy; there is no account in the platform's own tenant.
- `ConsultantAuthorization` is one grant: `(consultantId, tenantId, accountId, endDate)`, unique per
  consultant and tenant, admitting from the moment it is saved through `endDate` inclusive (empty =
  open-ended). Saving a grant makes the consultant's `UserAccount` in that tenant — its `consultantId`
  set (which is what makes it a consultant's account), Active, the profile's name, mobile and email, **no user name and no password** — and
  the grant names it (`accountId`).
- **A consultant signs in like anyone else**: a code to the mobile or the email finds their accounts
  — consultant accounts and, if they are also an employee somewhere, that account too — and they pick
  one. A consultant account is offered while its own grant stands (`grantStands(accountId)`: the
  grant naming the account covers today and the consultant is enabled), on the web only.
- Within a tenant a mobile names one account, so nobody is both employee and consultant of the same
  tenant: a grant is refused where another account of the tenant has the consultant's mobile, and an
  employee's account is refused the mobile of that tenant's consultant. The email is softer: where
  another account of the tenant has the address, the consultant's account simply goes without one.
- **The profile changes in two ways, and either reaches every account.** The platform edits it on the
  consultant form (`/consultant/save`); or the consultant changes the mobile or the email of one of
  their accounts themselves (`/me/{contact}/…`, the same flow as anyone — without a password it is
  proved with a code to the current value), and the change itself takes the new value onto the profile
  and the consultant's other accounts (`ConsultantService.adoptMobile` / `adoptEmail`), in the same
  transaction. Accounts whose mobile or email changed have their
  sessions ended. A change no account of an authorized tenant can take (the mobile is another
  account's there) is refused as a whole.
- Revoking a grant deletes it and closes the account the way off-boarding closes an employee's —
  mobile and email moved to `previousMobile` / `previousEmail`, sessions ended — keeping the row, because
  the tenant's audit log names it as the actor of what was done. Authorizing the same tenant again
  reopens that row with the profile's current values. An account the tenant itself froze is left
  frozen by both.
- Access expires **by the calendar**, with nobody pressing anything, which is why
  `ConsultantAccessCheckerImpl` answers the engine's per-request question rather
  than letting the permission snapshot's TTL decide. Disable, revoke and a moved end date take effect
  on the next request.
- A consultant's account **is on the tenant's account roster**, so the customer can freeze it without
  calling the platform; that is all a tenant may do to it — its details, roles and existence are the
  platform's (`UserAccountController` refuses the rest), and `consultantId` in a tenant-side write is
  dropped.

| Endpoint | Purpose |
|---|---|
| `POST /consultant/list?search=` | The consultants (`id`, `fullName`, `email`, `mobile`, `active`) with the tenants whose grant covers today |
| `POST /consultant/save` | Create (`id` empty) or edit a consultant: `fullName`, `email`, `mobile`, `active`, and `authorizations` as changes — `create` / `update` (`id`, `endDate`) / `delete` |
| `POST /consultant/authorizations?consultantId=` | A consultant's grants, lapsed ones included, each with its tenant's name and its account's status |
| `POST /consultant/setActive?consultantId=&active=` | Enable or disable across every authorized tenant |
| `POST /consultant/actors` | Which of a page's acting accounts are consultants, with the consultant's email, for a tenant's audit log |

**Transition (4.0.0).** The consultant used to be a person (`UserProfile` + `UserIdentity`) that
`ConsultantProfile.profileId` and `ConsultantAuthorization.profileId` pointed at. Before the new jar
starts, the deploying application's release SQL must: add `full_name`, `email`, `mobile` to
`consultant_profile` and fill them from that person; rewrite `consultant_authorization.profile_id` to
the consultant profile's id (the jar then renames the column to `consultant_id`); add
`user_account.consultant_id` and fill it on consultant accounts; put the consultant's mobile (and the
email, where free in that tenant) on each consultant account and clear its `username`; move the
contacts of closed consultant accounts to the closed columns; and make sure every grant has its
`account_id`.

## Role data scopes

`RoleDataScope` is one role's rules on one model (`dataScopes`, OR-combined) plus an optional
`scopeCondition` — a `Filters` expression AND-ed onto those rules, cascaded fields allowed (e.g. only
employees whose `employeeProfileId.employmentType` is not Contractor). It narrows that role's grant
on the model and nothing else: with permission-starter each role answers for itself, so a condition on
one role never narrows what another role grants. The role wizard saves menus, data scopes (with their
conditions) and sensitive field sets as separate fields of `WizardSaveDTO`, each replacing the stored rows.

## Role status

`Role.active` says whether a role grants anything: the permission snapshot reads active roles alone, and an
approval step naming a disabled role finds nobody. It defaults to `true`, so a role written without the flag is
in force. That is what lets an application's seed leave `active` out of its built-in roles: a reload then writes
only the fields the file names and keeps a role a tenant disabled disabled, where a seed naming `active: true`
enables it again on every overwrite.

**Transition.** Where the scanner-scope includes `io.softa.starter.user.entity`, the default applies itself at
boot. An environment with an empty scanner-scope needs it by SQL, run before the new jar starts and before any
seed that leaves `active` out loads:

```sql
UPDATE sys_field SET default_value = 'true'
 WHERE model_name = 'Role' AND field_name = 'active' AND (default_value IS NULL OR default_value <> 'true');
ALTER TABLE role ALTER COLUMN active SET DEFAULT true;   -- MySQL: SET DEFAULT 1
```

Rows stored without the flag are not touched: a role whose `active` is null grants nothing today, and turning
it on is a decision about that role, not part of this change. `SELECT id, tenant_id, name FROM role WHERE active
IS NULL` lists them.

## List arrangements

`UserListViewPreference` keeps what a person did to a list — its columns, the columns they added,
their Dynamic Export fields and the list's other view state — on their account, one row per
account and list. The list is named by the client's view-state key (`viewStateKey`), which the
server compares and never parses. The client builds it as `<view kind>|<model>|<route>|<tab>` —
the kind of view (`table`, `card`, `board`), the model it lists, the page's path as the browser has
it, and the active tab of a tabbed page (empty when there is none, so the key ends in `|`):

| `viewStateKey` | The list |
|---|---|
| `table\|Order\|/sales/order\|` | The order list, a page without tabs |
| `table\|Order\|/sales/order\|pending` | The same page's "pending" tab — its own row |
| `table\|Order\|/sales/order\|shipped` | Its "shipped" tab — another row |
| `card\|Order\|/sales/order\|` | The same orders shown as cards — another row |
| `board\|Task\|/projects/task\|` | A kanban board of tasks |
| `table\|OrderLine\|/sales/order/42\|` | A list inside the page of order 42: the path carries the id, so order 43's page keeps an arrangement of its own |

| Part | Holds |
|---|---|
| `columns` | The columns the person shows, left to right: `[{"id":"fullName","frozen":true},{"id":"code"},{"id":"employeeProfileId.passType"}]`. An id is a field of the list's model, a field one level into a one-to-one record, or a column of the list's own (a pivot column, a cascaded path the page declares); `frozen` is present only when true |
| `exportFields` / `exportObjectFields` | Dynamic Export fields in order, and each related object's, keyed by its collection field |
| `viewSettings` | Other view state (`sidePanelCollapsed` …), saved key by key; a key sent as `null` is removed |
| `columnWidths` | The widths the person dragged columns to, as a share of the table's width in percent: `{"fullName":18.5,"code":10}`. Saved key by key like `viewSettings`; each width is above 0 and at most 100, kept to two decimals. Filtered as the columns are, and cleared with them by `part = columns` |

`UserListViewPreferenceController` (`/UserListViewPreference/*`) has only three endpoints —
`getMyPreference`, `saveMyPreference`, `resetMyPreference` (`part = columns | export | settings`,
all when omitted) — and acts on the caller's own row only. The host registers them in
`permission.authenticated-bypass-patterns`. Every generic model endpoint (`/UserListViewPreference/searchPage`,
`updateOne`, `deleteByIds` …) is declared by the controller too, and refused: left to the generic
`/{modelName}/...` they would serve anyone's row to an admin's permission bypass.
Endpoints that take the model as a parameter rather than in the path — Dynamic Export
(`/export/dynamicExport?modelName=…`) and, with es-starter, the change log (`/ChangeLog/*`) — are
not covered: a caller who holds read or export on the model, an admin through the bypass, can still
read others' arrangements there, though not change them.

**A saved name is never a grant.** Every read and save drops what the caller may not see now: a
field of the list's model by the model's sensitive sets, a related object's field by that object's
model, and a dotted path in two steps — the one-to-one field by the list's model, the leaf by the
record's model and the caller's countries. A column id the metadata cannot judge — a
cascaded path, a column of the list's own such as a pivot column, a field since removed — is kept as
it is for the list to judge: it shows a column only where it can still render one. In the export lists
a path that is not one level into a one-to-one record is dropped, as is a field the metadata no longer has.

**Once saved, the columns are the person's.** Whatever the page declares later does not change them:
a column the page adds is not shown until the person ticks it, and one it stops declaring stays while
the field does. Freezing is marked on the columns, not counted, so a frozen column that goes does not
pull the next one in. Without saved columns, or after a reset, the list shows its own.

**Widths are not an arrangement.** They are kept apart from `columns`, so dragging a column wider on
a list whose columns the person never arranged leaves the list's own columns in charge. A share of
the table rather than pixels, so a column keeps its proportion on a narrower or wider screen.

**Not seeing is not deleting.** A column — or an export field — the caller cannot see *right now* (a
sensitive set withdrawn, a country no longer theirs) is not erased by their next save: it is put back
after the nearest one it followed, so it returns to its place when they can see it again.

**A save writes only the parts it carries**, and a reset only the parts it clears: the side tree and
the columns of one page save at once, and writing the whole row back would undo the other's save.

Limits: 500 names per list (columns included), 128 characters per name, 4000 characters of `viewSettings`.

## Hidden entries

A tenant can take entries it does not use out of the interface, for everyone in it, its administrators included.
It is presentation, not access control: roles keep their grants, the endpoints stay open to whoever holds them,
and scheduled work goes on. To close something, use the role or the plan.

- **The catalogue** is `UiEntry`, seeded by the application. An entry hides its `navigationIds` (pages and tabs; the
  groups above them stay) and the permissions registered under those, plus `permissionIds`, less
  `excludedPermissionIds`. With none of the three it is only a code, for a client whose entry asks no permission.
  The catalogue is a startup snapshot, so its seed file must be `mode: startup`, listed after the navigations and
  permissions. An application that seeds none has nothing to hide.
- **The settings** are one `UiEntrySettings` row per tenant, written at its version (`versionLock`): two
  administrators changing it at once do not undo each other. The generic model endpoints are refused for it.
- **`/me/uiContext`** leaves the hidden navigations and permissions out of its answer, on every request, and names
  them: `hiddenEntries` (every entry the tenant hides) and `hiddenNavigations` (those this caller's roles grant, for
  a role editor to still count as theirs). The cached permission snapshot, which endpoints are gated by, is left as
  it is. Nothing is hidden from the platform administrator.

| Endpoint | Body | Returns |
| --- | --- | --- |
| `GET /UiEntrySettings/current` | — | the entries the tenant may hide, in order: `id`, `name`, `description`, `moduleId`, `visible`. An entry of a module outside the plan is left out unless it `ignoresPlan` |
| `POST /UiEntrySettings/setVisible` | `entryId`, `visible` | — ; shows or hides that one entry and leaves the others as they are. An entry not offered is refused; a hidden one the plan stopped offering stays hidden and applies again when the plan does |

## Upgrading to 4.0.0

Before 4.0.0 a person was a row of their own (`UserProfile`), with one password and one login mobile
and email for all their tenants (`UserIdentity`), and each `UserAccount` pointed at it
(`profileId`). 4.0.0 has accounts only. The upgrade is **one step for the whole deployment** — the
sign-in requests and answers changed, so server and clients go together — and it **cannot be rolled
back by starting the old jar**: a password set afterwards exists only in `user_credential`.

**Before the new jar starts**, the deploying application's release SQL carries what the old rows
know onto the accounts. Softa ships no script; the order matters because the first boot under a
`scanner-scope` that covers these packages drops the old columns (below).

1. **The person's settings onto each account.** Add `photo_id`, `language`, `timezone`, `density`,
   `closed_mobile`, `consultant_id`, `last_entered_time` to `user_account`, and fill the first four
   from `user_profile` through `user_account.profile_id`.
2. **Passwords.** Create `user_credential` and give each joined account of a person who has a
   password its own row, copied from `user_identity` (`password`, `password_salt`,
   `password_locked_until`). None for the platform tenant's accounts and
   consultant accounts, the platform's first super-administrator excepted (*Administrator
   accounts*).
3. **Mobile.** A joined account's `mobile` becomes the person's `login_mobile` where the two
   differ; the email on the account is already what it signs in with.
4. **User names.** `username` must be unique within the tenant and is what a password sign-in
   types; the application decides what it is (an employee number). Accounts that sign in with a
   code only get none; the first super-administrator's is its email address.
5. **Closed accounts** give up their contacts: `mobile` to `closed_mobile`, `email` to
   `closed_email`, both cleared. The fields are named `previousMobile` and `previousEmail` since: the
   first boot of a jar that has them renames the two columns, values kept (`renamedFrom`), so this SQL
   goes on writing the old names and must not run again after that boot — a second `closed_mobile`
   beside the renamed column stops the next one. Stop the old jar before that boot: it reads every
   account by the old column names. Going back to it takes renaming both columns back first.
6. **Duplicates.** Within a tenant, no two open accounts with the same `mobile`, and no two accounts
   with the same `username`: resolve them, or the new unique indexes cannot be built.
7. **Consultants** — *Consultants*, Transition. **Tenant codes** — tenant-starter README.
8. **Security log.** Delete the `user_security_log` rows whose `action` is `JoinBlocked`,
   `DormantMobileReleased` or `WorkMobileReleased`: 4.0.0 has no such actions, and a row holding one
   cannot be read.

**At the first boot**, where the scanner manages `io.softa.starter.user.entity` and message-starter's
entities, the columns the model no longer declares are dropped: `user_account.profile_id`,
`former_profile_id` with the index `uk_user_account_tenant_profile`, and `consultant` (a consultant's
account is the one whose `consultant_id` is set — step 7 fills it), and `profile_id` on
`user_security_log`, `user_login_history` and `app_push_device`; and `user_account.nickname` is
renamed `preferred_name`, its values kept (`renamedFrom`). Where the scanner does not manage the
package, the same rename is done by hand before the new jar starts. The catalog gains
`sys_model.enable_import_export` (default on), and the rows of the models kept out of files turn it
off: `UserCredential` and `UserInvitation` here, and the models that store a credential (file-starter
README) — that is what keeps password hashes, password links and stored credentials out
of export and import; the boot does both wherever the scanner runs. An environment with an empty
`scanner-scope` adds the column and sets those rows' value to false itself, and a Studio adds the same
column to `design_model`. `UserAccountHistory` is gone — nothing ever wrote it — and its class with it;
its `sys_model` and `sys_field` rows and the table `user_account_history` stay, as a model without a
class, until the deploying app deletes the rows and drops the table after the new jar starts.
The tables `user_profile` and `user_identity` stay, with their `sys_model` rows, as models without a
class; dropping them is a later, manual cleanup. A deployment that wants the person-to-account links
afterwards — to check the migration against — copies `user_account (id, tenant_id, profile_id)` into a
table of its own in step 1's script: a table no model declares is left alone.

**With the new jar**: delete every session and the sign-in keys in Redis (everybody signs in
again; an old session would still open, with nothing proven), delete `user-info:*`, raise the APP's
minimum version (an older APP sends no tenant code with a password), and tell each tenant its code.

What clients change:

- **Signing in.** `loginByPassword` takes `tenantCode` + `username` + `password`;
  `resetPasswordByCode` takes `tenantCode`, `checkResetCode` answers the accounts to pick one from.
  `loginByApple` / `loginByOAuth2` answer an `AuthenticationResult` like the other sign-ins, not a bare
  `UserInfo`. `checkResetCode` lists a frozen account too, with `selectable: false`.
- **`AuthenticationResult`** has no `profileId` and no `mustSetPassword`: no sign-in asks for a
  password to be set first. `tenants`, and what `listTenants` / `myTenants` return, are
  `AccountOption`s, with `tenantCode`; `prefill` carries `tenantCode` and `username`. `leaveTenant` answers `signInRequired` for a session that proved no
  mobile or email (a password, a third party): it has no list to go back to.
- **Joining.** The link alone joins: `sendJoinCode`, `verifyJoinCode` and `setJoinPassword` are gone,
  and `confirmJoin` takes no `proof` and no `profileId`. A link to an account with no contact a code
  can reach joins by setting a password: `joinEntry` answers `setsPassword`, and `confirmJoin` takes
  `newPassword`. `joinEntry` always carries `tenantCode` and `username`, no longer `dialCode`,
  `countryName` or `mobileReachable`, and shows a mobile only when a code can be texted to it.
  `/UserAccount/invitationLink` answers an
  `AccountLinkResult`, not a bare link, and takes a Pending account too.
- **Switching tenant.** A session opened with a password or through a third party proves a code
  before switching tenant (`/login/sendSwitchCode`, `/login/verifySwitchCode`).
- **The account's holder** (*`/me`*). `UserInfo` has no `profileId`; `/UserProfile/*` is gone
  (`/me/userInfo`, `/me/profile`, `/me/photo`), and so are `/UserAccount/saveMyAccount`,
  `/UserAccount/mustSetMyPassword` and `/UserAccount/setMyFirstPassword` — a first password takes a
  code like a changed one (`/me/password/verifyCode`, `/me/password/change`); `GET /me/account` is new. `/me/password/sendCode` is
  `POST /me/sendCode` with a `channel`, and `/me/password/verifyCode` takes the same `channel`. The
  mobile change is `/me/{contact}/*`, for the email too: `checkNew` takes `newValue` (was `newMobile`)
  and answers `{ticket, sync, tenants}`, and always takes a ticket — adding a mobile or an email is
  proved with `verifyCurrent` first (the password, or a code to the other contact, named by
  `channel`); `confirm` takes `sync` and answers `{synced, skipped}`; `sendOldCode` / `verifyOld` are new.
- **Reset Password.** `/UserAccount/resetPasswordLink` (purpose `AdminPasswordReset`, security-log action
  `PasswordResetLinkIssued`) is the one way an administrator helps with a password, and only for an
  account no verification code reaches; everyone else resets with Forgot password.
- **Reset User is called Update Login Contacts.** Only the name people read changed: the endpoint
  (`/UserAccount/resetWorkContacts`), the security-log action and login event `ResetUser`, and the
  templates `user.reset-user` keep their codes. The login event now reads "Signed Out by
  Administrator", since Unbind & Re-invite and a re-hire end a session under it too.
- **`UserAccount.nickname`** is `preferredName`, on the generic model API as everywhere else.

## Programmatic API

Inject the service interfaces:

- `UserAccountService` — `registerInvitedUser(username, email, mobile, fullName)` (how an account
  comes into existence: Pending, no password, nobody contacted; always a new row), `newAccountRefusal(username, email, mobile)` (the
  same check, asked ahead), `reviveAccount(accountId, username, email, mobile, fullName)` / `rehire`,
  `offBoard(accountId)` (closes the account: sessions gone, email and mobile moved to `previousEmail` /
  `previousMobile`), `reinstate(accountId)` (undoes it, for a termination withdrawn), `syncInviteContacts` (the employee record's Work Email and
  personal mobile onto an account nobody has joined yet, in one write; `inviteContactsRefusal` asks
  ahead why it would be refused), `syncNames(accountId, username, fullName)` (its number and
  name onto the account's user name and name), `changeMobile` / `changeEmail`.
- `UserInvitationService` — `invitationLink(accountId, issuedBy)` / `resetPasswordLink(accountId, issuedBy)`
  (a link to hand over, with what the message carrying it says; see *REST API*).
- `LoginService` — `openSession(result)` for a resolved `AuthenticationResult`, or
  `openSession(accountId, method, provenIdentifier)` (creates the Redis session),
  `authenticateByThirdParty(accountId, method)`,
  `leaveTenant(session)`.
- `ConsultantService` — `canEnter(accountId, tenantId)` (grant **and** the tenant's own
  availability), `grantStands(accountId)` (the grant alone), `save(form)`, `setActive(...)`,
  `applyAuthorizations(...)`, `adoptMobile` / `adoptEmail` (a consultant account's own change,
  taken onto the profile and the consultant's other accounts).
- `OAuth2Service` — `loginByApple(idToken)`, `loginByOAuth2(credential)`: the `UserInfo` of the
  account the verified identity is linked to. The caller hands its id to
  `LoginService.authenticateByThirdParty`, which answers it as any sign-in.

An account's own mobile and email are the account's. A change its holder makes
(`/me/{contact}/confirm`) or HR's Update Login Contacts writes the account and nothing else — no event is
published for the application to copy the value onto its records. The other direction is the
application's to call, and only until the account is joined: `syncInviteContacts` carries
what HR wrote on the employee record onto an account nobody has joined yet,
where the invitation goes. Moving either one — there or on the account form — revokes the
invitation links still out (`revokeOutstandingLinks`): a link sent to the address that was wrong
must not go on working. The account stays as it is, Invited included; Resend or Copy Invitation
Link issues the next one. After that a change on the record reaches the account only through Reset
User.

Within a tenant `username`, `email` and `mobile` each name one account (unique indexes
`uk_user_account_tenant_username` / `_email` / `_mobile`); a closed account holds none of the last
two. On a database that already has accounts, duplicates must be resolved before the new jar adds
the two new indexes — the deploying application ships that check with its release.

## Configuration

Social login providers (prefix `social-oauth`, bound by `OAuthProperties`); each
provider has an `enable` flag and is off unless configured:

```yaml
social-oauth:
  google:   { enable: true,  client-id: ..., client-secret: ... }
  apple:    { enable: false, client-id: ... }
  tiktok:   { enable: true,  client-id: ..., client-secret: ... }
  x:        { enable: true,  client-id: ..., client-secret: ... }
  linkedin: { enable: false, client-id: ..., client-secret: ... }
  auto-register: false
```

A third-party identity is linked to **one account** (`UserAuthProvider`), so signing in through it
enters that account and no other. The session carries no proven mobile or email: moving to another
tenant from it asks for a verification code first (`/login/sendSwitchCode`), as after a password
sign-in. An identity linked to no account is refused with `SOCIAL_NOT_LINKED`.

`auto-register` (off by default) makes an account for an unlinked identity instead — Active, with a
generated user name (`google_<name>`), no mobile, no email and no password — and links it. It does so
only where multi-tenancy is off: in a multi-tenant deployment nothing says which tenant the account
would belong to, and the sign-in is refused whatever the switch says.

**Upgrade (4.0.0).** Before, a first sign-in through a third party always made an account where
multi-tenancy was off. A deployment that relies on that sets `social-oauth.auto-register: true`.

### Sign-in protection

Per-address limits and how the caller's address is read (prefix `softa.user.login-protection`,
bound by `LoginProtectionProperties`):

```yaml
softa:
  user:
    login-protection:
      trusted-proxies: 1                  # proxies in front of the app that append to X-Forwarded-For
      trust-real-ip: false                # read X-Real-IP when X-Forwarded-For is absent
      attempts-per-address-per-hour: 300  # codes sent + codes checked + passwords tried, together
```

`trusted-proxies` must match the deployment: the caller's address is read that many entries from
the right of `X-Forwarded-For`, and everything further left was written by the caller. Set it to 1
behind a single reverse proxy (or one that replaces the header), 2 behind a load balancer and a
reverse proxy that both append. Too low puts every caller behind one address into one bucket; too
high trusts an entry the caller wrote. **The gateway must append to `X-Forwarded-For`**: without
it the address is the socket peer — the proxy itself — unless `trust-real-ip` is on, which is right
only behind a proxy that sets `X-Real-IP` and drops one sent by the caller. Looking up an identifier nobody signs in with is limited
separately (30 misses per address per hour); a spent miss budget refuses misses only.

### First platform administrator

`PlatformAdminBootstrap` creates the platform's first super-administrator at startup, so a fresh
deployment needs no hand-run SQL (prefix `softa.user.platform-admin`, bound by `PlatformAdminProperties`):

```yaml
softa:
  user:
    platform-admin:
      enabled: ${PLATFORM_ADMIN_BOOTSTRAP:false}
      email: ${PLATFORM_ADMIN_EMAIL:}
      password: ${PLATFORM_ADMIN_PASSWORD:}   # from the environment — never commit it
```

- Runs on `ApplicationReadyEvent`, after the boot DDL, so every table it writes exists.
- **First deployment only.** Once the platform tenant has any account holding `SUPER_ADMIN`, it does
  nothing, whatever address is configured — changing the variable never mints a second platform
  administrator. Only a platform left with no super-administrator gets one again, under an address that has
  no account yet, which makes it the way back in.
- **Creates, never repairs.** An account with that address already in the platform tenant is never touched —
  its password above all, or the setting would reset it on every restart — and a revoked role is not
  re-granted.
- **Its user name is the configured address**, and its password is its own: the same address on an
  account of some other tenant is another account, with whatever password that one has. It is the
  one platform account that signs in with a password — platform tenant code, the address, the
  password — because it is how a deployment with no mail and no SMS configured yet gets configured.
- On a platform with no super-administrator, finding the address already on a platform account
  **fails the boot** and says what to do: carrying on would leave nobody able to administer the
  platform.
- Fails the boot when enabled without an email or password, or when the password fails the password
  policy. Several instances starting together on a fresh database race safely.
- Under multi-tenancy the admin belongs to the platform tenant, which it creates first through
  `TenantInfoService.ensurePlatformTenant` — see tenant-starter's `softa.tenant.platform`.
- The role and the grant are written through `ModelService`: the typed `RoleService` and
  `UserRoleRelService` refuse a coded role and a `SUPER_ADMIN` binding whoever asks, while the write root's
  validators let system paths through. Fields are added through the same services, so they get their
  defaults and validation from the metadata; only a new required field without a default on one of these
  models stops the boot, naming the field.

A fresh deployment, end to end:

1. Start with the three variables set, and under multi-tenancy `softa.tenant.platform`. The scanner creates
   the tables, then the platform tenant and the administrator are created.
2. Sign in as that administrator.
3. Load the platform seed data — the Seed Data page, or `POST /SeedData/platform/load` — and restart every
   instance (see seed-starter's *Platform load*). It loads no seed data itself; the administrator it creates
   is the one who does.
4. Unset the password, or set `PLATFORM_ADMIN_BOOTSTRAP` back to `false`. Startup does not depend on these
   keys afterwards: disabled, it returns before reading anything.

Apart from these, there are no `softa.user.*` keys. `UserSecurityPolicy` rows exist, but nothing
enforces them yet.
