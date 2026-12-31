# radiusward-console

[![CI](https://github.com/radiusward/radiusward-console/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/radiusward/radiusward-console/actions/workflows/ci.yml)
[![CodeQL](https://github.com/radiusward/radiusward-console/actions/workflows/github-code-scanning/codeql/badge.svg)](https://github.com/radiusward/radiusward-console/security/code-scanning)
[![Tests](https://img.shields.io/endpoint?url=https://radiusward.github.io/radiusward-console/badge.json)](https://radiusward.github.io/radiusward-console/)
[![Quality Gate](https://sonarcloud.io/api/project_badges/measure?project=radiusward_radiusward-console&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=radiusward_radiusward-console)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=radiusward_radiusward-console&metric=coverage)](https://sonarcloud.io/component_measures?id=radiusward_radiusward-console&metric=coverage)
[![Maintainability](https://sonarcloud.io/api/project_badges/measure?project=radiusward_radiusward-console&metric=sqale_rating)](https://sonarcloud.io/project/overview?id=radiusward_radiusward-console)
[![Java](https://img.shields.io/badge/dynamic/xml?url=https%3A%2F%2Fraw.githubusercontent.com%2Fradiusward%2Fradiusward-console%2Fmain%2Fpom.xml&query=%2F%2F%2A%5Blocal-name%28%29%3D%27maven.compiler.release%27%5D&label=Java&color=blue)](pom.xml)
[![Quarkus](https://img.shields.io/badge/dynamic/xml?url=https%3A%2F%2Fraw.githubusercontent.com%2Fradiusward%2Fradiusward-console%2Fmain%2Fpom.xml&query=%2F%2F%2A%5Blocal-name%28%29%3D%27quarkus.platform.version%27%5D&label=Quarkus&color=blue)](pom.xml)
[![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

The radiusward Admin Console: a web application for the operators of a
[radiusward](https://github.com/radiusward/radiusward-server) cluster. It holds the login, the page shell and
navigation, and builds in the modules: its own pages and [analytics](https://github.com/radiusward/radiusward-analytics).

Built with Quarkus, Qute templates and htmx, rendered on the server.

![The Login log: the rejected logins, one opened with its reason and what to do about it](docs/images/login-log.gif)

## Overview

The first page gathers what the others know, refreshed every ten seconds until you press Pause:

![The Overview: the health line, logins and rejects of the last hour, and what needs attention](docs/images/overview.webp)

- **Needs attention:** certificates about to expire or not loaded, home servers that do not answer, ports that do not
  listen, NAS clients that are silent, refused or log in without Message-Authenticator, unknown addresses, lost Stops,
  sinks that are behind, TACACS+ rules that differ between the servers. The critical ones come first. What could not be
  read is named as not checked. Everyone sees the list; only admins get the buttons that change something.
- **Health line:** each part with how it fares: how many RADIUS servers report, home servers answer, whether the exports
  are up to date.
- **The time buttons** (last hour, today, 7 days) apply to every login figure on the page: the tiles with the time before
  to compare, logins over time, by kind, why they were rejected, and the virtual servers, the busiest first. Sessions and
  requests a second are always now.
- **What the team changed**, from the audit log, for admins; everyone else sees their own changes. Logins, password
  confirmations and tests are left out, and a bulk action is one line ("Deleted 12 devices").

A reading is shared by all open pages for some seconds, so more people looking does not mean more questions to the
RADIUS servers or the database.

## Logins and sessions

Each login is a session in PostgreSQL; the cookie holds only its random token (HttpOnly, SameSite=Lax, HTTPS only),
and the database keeps only the token's SHA-256. Every request reads the session together with the operator's row, so:

- logging out deletes the session: even a copy of the cookie stops working, on every replica;
- a removed, disabled or deleted operator is logged out at once, and a changed role applies at the next request;
- all sessions of an operator can be ended at once (log out everywhere).

| Setting | Default | |
|---|---|---|
| `console.session.idle-timeout` | `15M` | a session unused this long ends |
| `console.session.max-age` | `12H` | a session ends this long after login |
| `console.session.secure-cookie` | `true` | `false` only for `http://localhost` |
| `console.store` | `jdbc` | where operators, sessions and the audit log are kept; `memory` (one process, lost at restart) is for development and tests only — a production run with it does not start |

## Security from Quarkus

The console uses Quarkus' security wherever it can and adds its own code only where Quarkus has nothing to offer:

- **Password check:** a Quarkus `IdentityProvider` (`ConsoleIdentityProvider`); bcrypt from Elytron.
- **Access:** `@RolesAllowed` on every page, roles mapped in `application.properties`. An endpoint without a security
  annotation is refused (`quarkus.security.jaxrs.deny-unannotated-endpoints`), so a forgotten annotation never opens a
  page. Basic authentication is off.
- **CSRF:** every form POST carries a token checked against its cookie (`quarkus-rest-csrf`).
- **Headers:** Content-Security-Policy (no inline scripts or styles, no framing), X-Frame-Options, X-Content-Type-Options,
  Referrer-Policy, Strict-Transport-Security, Permissions-Policy.
- **Sessions — the console's own:** Quarkus' form login keeps its session in an encrypted cookie that the server cannot
  end, so logout, disabling an operator and "log out everywhere" could not work at once. The console keeps sessions in
  PostgreSQL instead, through Quarkus' authentication plug-in point (`HttpAuthenticationMechanism`).

Over plain `http://localhost` only, let the browser send the cookies without HTTPS:
`CONSOLE_SESSION_SECURE_COOKIE=false QUARKUS_REST_CSRF_COOKIE_FORCE_SECURE=false`.

## Signing in

The console's rules for a login (in the identity provider): every refusal shows the same words, and an unknown name costs as much
time as a wrong password, so the login page does not tell which names exist, are locked or are disabled. The audit log
(table `console_audit`) records the real reason, the time and the address of every login, refusal and logout.

- **Lock per operator:** 5 wrong passwords in a row lock the operator for 15 minutes, on every replica. A good login
  starts the count again.
- **Wait per address:** after 3 wrong passwords from one address (any names), that address waits 1 s before the next
  try, then twice as long each time, at most a minute; the page says so. Kept per console process.

| Setting | Default | |
|---|---|---|
| `console.login.lock-after` | `5` | wrong passwords in a row that lock an operator |
| `console.login.lock-for` | `15M` | how long a lock lasts |
| `console.login.throttle-after` | `3` | wrong passwords from one address before it has to wait |

Behind a reverse proxy, let the console see the client's address, trusting forwarded headers only from the proxy:

```properties
quarkus.http.proxy.proxy-address-forwarding=true
quarkus.http.proxy.allow-x-forwarded=true
quarkus.http.proxy.trusted-proxies=10.0.0.5
```

## One-time codes

Operators can add a 6-digit code from an authenticator app (RFC 6238; Google Authenticator, Microsoft Authenticator,
1Password …) to their password. **Optional by default:** anyone turns it on in My account — a QR code (drawn in the
browser) and the key as text; one code typed back turns it on, and 10 recovery codes are shown once, each working once
in place of a code. From then on every login asks for the code after the password. Wrong codes count towards the lock
like wrong passwords, and a code works only once.

- **Mandatory for roles, by configuration only:** `console.codes.required-for=admin,operator`
  (`CONSOLE_CODES_REQUIRED_FOR`; default `none`). Those operators set a code up at their next login, and someone
  promoted to such a role at their next click.
- "Confirm it's you" asks for the code too when the operator has one. In My account: move the code to a new phone,
  make new recovery codes. Admins reset someone's code on the Team page; the admin tool has `reset-code <name>`.
- Code secrets are stored encrypted (AES-256-GCM) with the key in `console.secrets.key-file` (default
  `<data-dir>/secrets.key`, made at the first start). **Back it up with the database**; with several replicas give them
  all the same file (a Docker or Kubernetes secret). Recovery codes are stored only as hashes.

## Team

Everyone who can sign in to the console is on the **Team** page (`/team`; old `/operators` links redirect there). The
word *operator* is only the middle role: viewer, operator, admin. Admins add a member (a temporary password is shown once; the first login sets a
new one), change the full name, role and e-mail address (optional; where a password reset link goes), reset a password, disable and enable, delete (restorable for 30 days, then
purged every night), unlock after wrong passwords, and see or end someone's sessions.

A member's status is one of: **active**; **new** (added, has not chosen their own password yet); **reset** (an admin
reset the password, they choose a new one at the next login); **expired** (a temporary password older than
`console.password.temporary-valid`, 7 days by default: sign-in is refused until an admin resets the password, which
makes a fresh one); **locked** (too many wrong passwords, until the lock ends or an admin unlocks); **disabled**; and
**deleted** (restorable for 30 days). New and reset turn active as soon as the member saves their own password.

- **Confirm it's you:** granting or removing admin, resetting a password, disabling, deleting, restoring and
  "log out everywhere" ask for the admin's password, at most once every 5 minutes.
- **Rules in the server, not only on the page:** nobody changes their own row there, and one active admin always
  remains — two admins removing each other at the same moment leave one (the check holds a PostgreSQL lock until the
  change is committed).
- **Audit:** every change is saved together with its audit entry, in one transaction, or not at all.

| Setting | Default | |
|---|---|---|
| `console.operators.purge-cron` | `0 15 3 * * ?` | when operators deleted more than 30 days ago are purged |

## Password reset by e-mail

Off by default: then "Forgot your password?" says to ask an admin, and the last admin uses
`radiusward-console admin reset-password <name>`. Turned on, members ask for a link instead:

- **Who:** active members of the roles in `console.password-reset.roles` (viewer and operator; never admins, who are
  reset by another admin or the admin tool — a stolen mailbox must never open an admin account) who have an e-mail address, set by an admin
  on the Team page or with the admin tool (`set-email`). Members see their address in My account but don't change it
  there: an address that can reset a password is an admin's decision.
- **The same answer for every name**, whether it exists, has an address, may reset or not; the audit log records what
  really happened ("No password reset link sent for x: no e-mail address").
- **The link** is built from `console.public-url`, never from the request, so a forged `Host` header can't point it
  elsewhere. It holds 32 random bytes; only their SHA-256 is stored.
- **A link works once**, for 30 minutes, and only the newest one; it stops when the password changes another way, the
  address is removed or the member is disabled. Every reason shows the same "This link has expired" page.
- **Opening it changes nothing** (mail scanners open links); only Save does. Saving sets the password, ends a lock and
  every session, writes an audit entry and mails the member "Your console password was changed".
- **One-time codes are never reset this way**: with a code, a stolen mailbox alone is not enough.
- **Limits:** at most 3 links an hour per name and 10 requests an hour per address; past them the answer is the same
  and nothing is sent. Links are purged a day after they were made.

Turn it on in **Settings → Sign-in and security** (with the mail server and the console's address in **Settings → Mail
server**), or in the configuration:

| Setting | Default | |
|---|---|---|
| `console.password-reset.enabled` | `false` | turn it on |
| `console.public-url` | — | the address people open, `https://…` (needed when on) |
| `console.password-reset.roles` | `viewer,operator` | who may reset by e-mail (viewer, operator; admin is refused) |
| `console.password-reset.link-valid` | `30M` | how long a link works (at most 24H) |
| `console.password-reset.per-name-per-hour` | `3` | links per name and hour |
| `console.password-reset.per-address-per-hour` | `10` | requests per address and hour, counted per replica |

The mail server is set in **Settings → Mail server** (applies at once, with "Send a test mail") or in the
configuration:

```properties
console.mail.host=smtp.example.org          # CONSOLE_MAIL_HOST
console.mail.port=587
console.mail.security=starttls              # starttls (required), tls (port 465) or none (trusted network only)
console.mail.username=console@example.org
console.mail.from=radiusward console <console@example.org>
# the password as a file: CONSOLE_MAIL_PASSWORD_FILE=/run/secrets/mail_password
```

Sending never holds up a page; a failure is logged (never the link). In development and tests mails stay in memory
(`console.mail.mock`). To try it locally with a real SMTP server, run a mail catcher such as Mailpit
(`docker run -p 1025:1025 -p 8025:8025 axllent/mailpit`) and set the mail server to `127.0.0.1`, port `1025`, security
`none`, and the console's address to `http://localhost:8080`.

## Settings

Admins change the console's own settings at run time on **Settings** (`/settings`): sign-in and security (session
length, which roles need a one-time code, password length and bcrypt cost, the lock after wrong passwords, password
reset by e-mail), the mail server, keeping data (how long the audit log is kept, `console.audit.keep`, at least 30
days) and modules. A change applies at once on this console and within 5 seconds on every other one
(`console.settings.poll`); no restart — except modules, which are decided when the console starts: the Modules card
shows what runs now and what runs after a restart (`console.modules.<id>.enabled`). Team, Audit log and Settings are
core and always on.

- **Three layers.** A setting's value is the built-in default, unless it was saved on the page, unless the
  installation fixes it in the configuration (environment, `config/application.properties`, a system property or an
  `X_FILE` secret). A fixed value wins and is shown read-only, naming where it comes from — for installs that keep
  their configuration in Git or Kubernetes.
- **Checked before saving.** Every value has its bounds (bcrypt cost 10–14, sessions at most 8 h unused…); a reset by
  e-mail needs the mail server and an `https://` console address. Nothing is saved while a field is wrong; the typed
  values stay on the page.
- **Weakening asks for your password** (and code): longer sessions, fewer roles needing a code, shorter passwords, a
  lower bcrypt cost, a shorter or later lock, reset by e-mail turned on or for more roles, unencrypted mail — and a
  shorter audit retention, which first says how many entries the next nightly clean-up removes for good. A password
  confirmed in the last 5 minutes counts, as on the Team page.
- **Nobody overwrites another admin unseen:** a save from a page made before someone else's save is refused, with the
  typed values kept.
- **Secrets** (the mail password) are stored encrypted with `console.secrets.key-file`, never shown ("set · type to
  replace"), and the audit log says only "changed". Every change is in the audit log (area Settings), with before and
  after.
- **Send a test mail** uses the mail server as typed, before saving. The Mail server card shows how the last mail or
  test went on this console since it started ("last mail sent 15 Dec, 10:20", or failed, with the reason on hover).
- **Reset to default** beside a saved setting puts the default back in the field; Save applies it like any change
  (removing the saved value), asking for your password where the default is weaker.
- **Connections** checks, when the page opens or on "Check again", whether the console's database, the RADIUS
  servers' management API (`/ready`), the mail server (a TCP connection; the test mail checks the login) and the
  sign-on provider (its discovery document) answer, each within 3 seconds and at the same time. Read-only: the
  addresses come from the configuration and the cards above.

The admin tool applies the same layers to the settings it uses (bcrypt cost, password length, session lengths).

## Sign-in with Keycloak

Team members can sign in through Keycloak or any other OpenID Connect provider (Entra ID, Okta, Authentik…), set up
in **Settings → Sign-in with Keycloak**: the provider's issuer (for Keycloak `https://host/realms/name`), a
confidential client and its secret (stored encrypted), the claim with the roles (`realm_access.roles` for Keycloak's
realm roles) and which of the provider's roles make an admin, an operator or a viewer. Enter
`https://<console>/login/sso` and `https://<console>/login/sso/test` as the client's valid redirect addresses and
`https://<console>/login` as its valid post-logout redirect address.

- **Test first.** "Test sign-in…" signs you in at the provider with the saved settings and shows the console role that
  comes out. Sign-in can only be turned on with settings such a test worked with; while it is on, a change is allowed
  but marked "not tested" until the next test.
- **Signing in.** The login page shows "Sign in with Keycloak". Quarkus' OIDC extension does the authorization code flow
  on `/login/sso` only; then the console starts its own session, as for a password, so logging out, ending sessions
  and the idle and maximum times work the same. The provider's session cookie is dropped. When the console's address
  is set (`console.public-url`), sign-in always starts there, so the provider sends the browser back to an address
  it knows even when the console was opened under another name (`127.0.0.1` for `localhost`, an internal host).
- **Logging out** a member from the provider ends their provider session too (OpenID Connect RP-initiated logout,
  through the provider's `end_session_endpoint`), then comes back to the login page. Keycloak asks "Do you want to log
  out?" there, because the console keeps no provider token to prove who asks. Members with a console password log out
  of the console only.
- **Members from the provider.** A first sign-in adds the member to the Team (marked "from Keycloak"); every sign-in
  brings the role, full name and e-mail address up to date from the provider, which is their source: the Team page
  doesn't edit them and offers no password or code reset. The highest mapped role wins; someone with none can't sign in.
  A username like an e-mail address that isn't a console name gives its part before the `@`.
- **Never joined, never locked out.** A provider account is never joined to a console account of the same name, nor
  to a name another provider account has; a disabled or deleted member stays out; the last admin stays admin. The
  audit log says why each refusal happened.
- **Passwords.** Members from the provider have no console password. While sign-in is on, console passwords work for
  admins only (the break-glass when the provider can't be reached), unless set to "everyone". One-time codes are the
  provider's business for its members.
- Every change in this card asks for your password.

## Time zones

Times are stored as absolute moments (`timestamptz`, UTC), in the console's tables as in radiusward's. Each operator
sees them in their own zone: the one chosen in My account, else their browser's (sent by the page's script), else
`console.time-zone` (an IANA name such as `Europe/Berlin`; default `UTC`) — never the zone of the machine the console
runs on. Pages say which zone they show ("times in Europe/Berlin, +01:00"), date filters follow it, and CSV exports
are always in UTC (`2026-12-14T09:46:12Z`).

## Audit log

Admins read the **Audit log**: every sign-in, refusal and change, in plain words, with who, from where and when. Filter
by kind (changes, actions, security, sign-ins, deletes), operator (also deleted ones, `system`, failed sign-ins), area,
text and period (up to 400 days, or from … to … with dates and times in your zone, the end minute included); page back with "Older"; open an entry for its details (before and
after for changes) and links to everything by the same operator, from the same address or about the same object.
The search box looks in the sentence, the operator, the object and the address, anywhere and in any case, and shows
results as you type (from 3 characters, 300 ms after typing stops; Enter always works). A trigram index (`pg_trgm`,
created by the migrations; a trusted extension since PostgreSQL 13 — on a locked-down database a DBA runs
`CREATE EXTENSION pg_trgm` once) keeps it fast: measured on 2 million entries, under 70 ms instead of 0.6–1.6 s. The
count stops at 10,000 ("10,000+ entries").
"Export these entries" downloads what the filters match as CSV, times in UTC (at most 10,000 entries; the export is itself recorded;
cells that a spreadsheet would run as a formula are defused).

Entries are kept 400 days (`console.audit.keep`) and purged every night (`console.audit.purge-cron`, default
`0 30 3 * * ?`); nothing in the console edits or deletes them otherwise. For a stricter setup, let the console's
database user only `INSERT` and `SELECT` on `console_audit`, and run the purge as a separate user.

## My account

Every operator opens **My account** from their name in the top bar: change the password (the current one first,
counted like a login; the other sessions end, this one stays), edit the full name, and see where they are logged in —
end one session or all the others. Only one's own account; every change is in the audit log.

## Modules

The console is a shell; its features are modules, built in from their own jars (`ConsoleModule` in
radiusward-console-common). Each, except Team, Audit log and Settings, can be switched off without a new build:

```properties
console.modules.analytics.enabled=false   # environment: CONSOLE_MODULES_ANALYTICS_ENABLED=false
```

A switched-off module has no navigation entry and its pages answer 404. A setting that names no module stops the
console from starting, so a typo does not go unnoticed.

| Module | Path | Menu | Who sees it |
|---|---|---|---|
| `analytics` | `/analytics` | Monitor | everyone (from radiusward-analytics; a placeholder until its charts are built) |
| `sessions` | `/sessions` | Monitor | everyone |
| `logins` | `/logins` | Monitor | everyone |
| `traces` | `/traces` | Monitor | everyone |
| `accounting` | `/accounting` | Monitor | everyone |
| `vservers` | `/vservers` | Network | everyone |
| `users` | `/users` | Network | everyone |
| `nas` | `/nas` | Network | everyone |
| `cert` | `/certs` | Network | everyone |
| `realm` | `/realms` | Network | everyone |
| `tacacs` | `/tacacs` | Network | everyone |
| `team` | `/team` | Admin | admins; always on |
| `audit` | `/audit` | Admin | admins; always on |
| `settings` | `/settings` | Admin | admins; always on |

Who may change something on a page is set by the page itself: see [Roles](#roles).

## Virtual servers

**Network → Virtual servers** (`/vservers`) shows the RADIUS services a radiusward cluster runs on ports of their own
(radiusward ADR 0074): each one's UDP ports and whether they listen, its NAS clients, requests per second (from the
next refresh on: the table reloads every 10 seconds) and packets from addresses that are no NAS client of it, a NAS
pointed at the wrong port. Each virtual server has a General, NAS clients, Authentication, Authorization and Accounting
tab.

- **An admin creates, changes and deletes** those kept in the RADIUS servers' configuration database (radiusward's
  `config.sql.url`): ports, NAS clients, authentication settings with their identity stores, limits, the catch-all's
  shared secret and an API token of its own. The servers apply a change within seconds, without a restart. An address
  or port that moved keeps answering on the old one until an admin closes it.
- **Those of the servers' configuration file** (`virtual-server.<name>.*`), `default` among them, are marked `file` and
  are changed there. NAS clients can be added to them here.
- **Operators and viewers** see them and change nothing.
- **Setup:** `RADIUSWARD_API_URL` (the management port of a RADIUS server) and `RADIUSWARD_CONFIG_API_TOKEN` (its
  `config.api.token`). Without the token, or with a server from before virtual servers, the page says what is missing.
  The page shows what that one RADIUS server reports.

## Active sessions

An operator disconnects or changes (CoA) one session, those ticked in the list, or every session a filter matches. For
ticked ones, at most a page of 50, the result says what each NAS answered, each has an audit entry of its own, and one
its NAS no longer has can be closed in radiusward. Every matching session is a run in the background at
`console.coa.rate` a second (50), with counts and one audit entry. Each asks for your password when it was not typed in
the last five minutes; without a filter, nothing goes to every session.

## Login log

Monitor → **Login log** (`/logins`) lists every accept and reject of people and devices with the reason, read-only:
the last hour, today or 7 days, with a count of logins and rejects compared with the hour before. A search finds a user,
a MAC address, an SSID or a switch port; quick filters pick rejects, wrong passwords, unknown users, Wi-Fi, wired, VPN,
network admins (TACACS+) and their commands; **Group repeats** folds a device that tries again and again into one line.
Why they fail, where they fail and who fails most are counted beside the list.

A login opens in a panel: what was decided and by which store and group, what the device got, where it connected, the
logins before it, and advice under a reject reason (for example what to do about a revoked or expired certificate).
**Test this login** fills in a login test with the same user, NAS and device; the user's traces are listed below, and
a new one starts from there. **Export CSV** downloads what the filters show. It reads the servers' authentication log
(`auth.log.sql.url`).

## Accounting

Monitor → **Accounting** (`/accounting`) reads the PostgreSQL export of the cluster, in four tabs, each exported as CSV:

- **Records:** every committed Start, Interim-Update and Stop with its attributes, newest first, refreshed until you
  press Pause.
- **Ended sessions:** how long they lasted, how they ended (those that ended badly first), where and who drops most.
- **Usage:** each user's time and traffic, summed over the sessions of the period.
- **TACACS+:** the commands network admins ran on switches and routers, with their arguments and the task's other
  records.

## Realms and pools

Network → **Realms and pools** (`/realms`) shows the proxy realms with where they go and how each RADIUS server sees
their home servers (answering, rejecting, timing out, drained), and the IP pools with how full they are. Those of the
configuration database are added, changed and deleted here by an admin; those of the configuration file are read-only.
An admin drains a home server for maintenance (no new request goes to it, on every server within seconds) and resumes
it.

A pool's panel lists the addresses in use, the first 100 or those a search finds. One **held** (given
with an Access-Accept, its session not started) can be released, alone or several selected at once; each release has an
audit entry of its own, and an address whose session has started meanwhile stays. One with a session is freed by its
Accounting-Stop: Disconnect ends the session. Releasing several asks for your password when it was not typed in the last
five minutes.

## NAS clients

**NAS clients** lists the devices of every virtual server that may send requests. An admin ticks some of those kept in the
database and gives them a vendor or deletes them, at most 100 at once; those of the servers' configuration file and the
catch-alls are changed there. Deleting asks for your password every time and says how many sent a request within the last
hour. One that someone changed meanwhile is left as it is, and each has an entry of its own in the audit log.

## Certificates

Network → **Certificates** (`/certs`) shows the certificates the RADIUS servers present to devices and the CAs they trust
from them, from the configuration database and from files alike: each with its dates, the virtual servers using it and
what every server loaded, its PEM to download. An admin adds, renews and deletes those of the database; a new one is
checked before it is saved. A virtual server without certificates of its own says so.

## Users

People, devices and groups of the RADIUS servers' SQL identity store, through their `/users` API (radiusward's
ADR 0083): only a store the servers allow it, `auth.store.<name>.writable = true` (PostgreSQL), in the FreeRADIUS
tables the servers read.

- **People**: added with a password the servers generate (shown once) or that you type (at least 8 characters), that works with PEAP and PAP (kept as
  an NT hash) or PAP only (bcrypt), or with a certificate (EAP-TLS, no password); groups in order, allowed hours,
  devices at once, expiry, an address pool and what is sent on accept. Reset password, Disable, Enable and Delete ask
  for your password every time; disabling or deleting someone online offers to disconnect them (CoA). What changes
  someone's access asks for it when it was not typed in the last five minutes: adding a user or a device, changing
  their groups or what is sent on accept, and changing a group.
  The panel shows what a user gets, from which group and why that value won, and tests a login in place. A search looks
  in every store; the list is sorted by name, last login or expiry (sorting and the quick filters read a store's first
  2,000 people).
- **Several people at once**: selected in the list, then added to a group, given an expiry, disabled or enabled, each
  with an audit entry of their own; disabling and enabling ask for your password every time, the others when it was not
  typed in the last five minutes.
- **Devices (MAC)**: let in by MAC authentication, the MAC kept in the store's `mac.format`; the MACs the
  authentication log refused as unknown on the virtual servers that ask the store are listed to register — a guest
  portal's never, and one that also logged in as a person is marked so. The list has pages of 50; under the first,
  the latest 50 refused MACs that no device of the store has.
- **Several devices at once**: refused MACs selected and registered into one group, each with a name of its own, or
  registered devices given another group or none, blocked, unblocked or deleted; an audit entry each. Blocking,
  unblocking and deleting ask for your password every time, the others when it was not typed in the last five minutes.
- **Groups**: a VLAN (the three tunnel attributes together), allowed hours, devices at once, session time, address pool,
  conditions ("only when", such as VPN logins) and other attributes; a delete asks for your password.
  A group only named on users is marked as not defined, and an address pool that does not exist is said before saving.
- **A directory** (an `ldap` store, Active Directory): its people read-only, found by name; **Block here** refuses one at
  once through a writable store asked before the directory, when there is one on every virtual server that asks it.
- **Import CSV**: people (`name,full_name,groups,expires,logs_in_with,password_works_with`) or devices
  (`mac,name,group`), from a template to download, every row checked before anything is written, users already there left as
  they are, imported with your password; the first passwords
  are downloaded once, kept five minutes in memory, never stored.

Every change is in the audit log under "Users", never a password.

## Traces

Monitor → **Traces** (`/traces`) shows step by step why a login was accepted or refused. An operator or admin starts a
trace for a user, a device (its MAC address in any notation) or a whole NAS client, for 15 minutes, an hour or a day,
saying why; the RADIUS servers record the next logins that match and stop by themselves. Starting one asks for the
password again and is in the audit log. Everyone who may read the login log reads the traces.

- **Running now:** who started each, why, how many logins it caught, how long it has left, and Stop.
- **Traced logins:** one line a login (an EAP login's rounds together) with the reason it was refused; found by user,
  MAC or NAS client, by result, and by the step it stopped at.
- **One login:** how far it got, in the order the server took the steps, then round by round; Copy for a ticket.

  ![A traced PEAP login: each step it passed, then round by round](docs/images/trace.webp)
- A NAS client with many logins is recorded as a sample: each server records at most `trace.max.per.second` requests.

It needs `RADIUSWARD_TRACE_API_TOKEN` (the servers' `trace.api.token`) to start and stop traces, and the accounting
database to read them (the servers' `auth.log.sql.url`). Passwords, keys and EAP payloads are kept only as their length,
for the servers' `trace.retention` (7 days).

## TACACS+

Network → **TACACS+** (`/tacacs`) shows who may log in to which switch or router, with what privilege, and which
commands they may run: the rules as written, the command sets and device groups, and which rules file every RADIUS
server runs, whether it is the same on all of them, and a change a server refused with its line. **Check** answers
who may do what for a user, a device and a command, as the servers would decide. Recent commands are listed, and an
admin reads the rules file itself.

## Roles

| Role | May |
|---|---|
| `viewer` | read sessions, accounting, analytics and the cluster's state |
| `operator` | also disconnect sessions, send CoA, start and stop traces, release addresses of a pool |
| `admin` | also change configuration and the console's users |

## Run

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)   # JDK 25
./mvnw quarkus:dev      # needs radiusward-console-common and radiusward-analytics installed
```

Open <http://localhost:8080>. In development the operators `vera` (viewer), `otto` (operator) and `ada` (admin) are
kept in memory (`console.memory.operators.<name>=<role>`) and log in with their name as the password; no database is
needed. The console refuses to start with such operators outside development and tests.

In production the operators, their sessions and the audit log are in PostgreSQL. The console creates and updates its
tables itself at start ([`src/main/resources/db/migration`](src/main/resources/db/migration), with Flyway; one replica
does it while the others wait). A database made before these migrations is taken over as it is.

## Install

The console needs **Java 25**, its own **PostgreSQL 14+** database (not radiusward's accounting database: other
owner, backups and retention) and **HTTPS** in front: its cookies are HTTPS-only (browsers allow them on
`http://localhost`). It comes in two forms:

| Form | Built with | For |
|---|---|---|
| `radiusward-console-<version>-dist.tar.gz`: one runnable jar, the `radiusward-console` command, a systemd unit and settings | `./mvnw -Pdist package` | servers and VMs (systemd) |
| the image (`deploy/docker/Dockerfile`), Temurin 25 JRE pinned by digest, user 10001, port 8080, data volume `/var/lib/radiusward-console` | `./mvnw package` then `docker build -f deploy/docker/Dockerfile -t radiusward-console:<version> .` | Docker, Compose, Kubernetes |

`radiusward-console` runs the console (`start`, the default), the admin tool (`radiusward-console admin <command>`)
or a health check for containers (`radiusward-console health`).

**Secrets from files.** Every setting can also be given as a file: an environment variable `X_FILE` naming a file
sets `X` to its content (one trailing line break dropped), e.g. `QUARKUS_DATASOURCE_PASSWORD_FILE=/run/secrets/console_db`
or `RADIUSWARD_COA_API_TOKEN_FILE`. This works for variables starting with `QUARKUS_`, `CONSOLE_` and `RADIUSWARD_`,
under systemd, Docker and Kubernetes alike, and for the admin tool. A missing, unreadable or empty file, or both `X`
and `X_FILE` set, stops the start with a message naming the variable and the path, never the content.

### With systemd

```bash
sudo useradd --system --home-dir /var/lib/radiusward-console --shell /usr/sbin/nologin radiusward-console
tar xzf radiusward-console-<version>-dist.tar.gz && cd radiusward-console-<version>
sudo install -D -m 0644 radiusward-console.jar /opt/radiusward-console/radiusward-console.jar
sudo install -m 0755 bin/radiusward-console /usr/local/bin/radiusward-console
sudo install -D -m 0640 -g radiusward-console systemd/console.env /etc/radiusward-console/console.env
sudo install -d -m 0700 /etc/radiusward-console/credentials
sudo sh -c 'umask 077; cat > /etc/radiusward-console/credentials/db-password'   # the database password, then Ctrl-D
sudo install -m 0644 systemd/radiusward-console.service /etc/systemd/system/
sudo systemctl daemon-reload && sudo systemctl enable --now radiusward-console
```

Fill `console.env` first (database, listening address, server API). Secrets stay in `credentials/`, readable by root
only; systemd hands each one to the console (`LoadCredential`, see the unit), so no password is in the environment
file. The unit runs the console as its own user with a read-only system, the data folder
`/var/lib/radiusward-console` (0700) as its only writable place. Then make the first admin (below): in setup mode the
token is in `/var/lib/radiusward-console/setup-token`.

### With Docker Compose

[`deploy/compose/compose.yaml`](deploy/compose/compose.yaml) runs the console with its own PostgreSQL:

```bash
cd deploy/compose
mkdir -m 0700 secrets && openssl rand -base64 24 > secrets/console_db && chmod 0644 secrets/console_db
docker compose up -d --wait
docker compose exec console cat /var/lib/radiusward-console/setup-token    # then open http://localhost:8080/setup
```

The secret files must be readable inside the container (0644), so keep them in a folder only you can open (0700);
`secrets/` is ignored by git. The console listens on localhost only; for other machines, put a reverse proxy with HTTPS
in front and set `QUARKUS_HTTP_PROXY_*` as in `console.env`. The admin tool:
`docker compose exec console radiusward-console admin list`.

### Upgrades and backups

Install the new jar or image and restart: the schema is updated at start (Flyway; with several replicas one does it,
the others wait). Back up the console's database, and the data folder if it holds the generated `secrets.key` (it
decrypts the one-time code secrets; or give `console.secrets.key-file` a key of your own, kept with the backups).

### The first admin

There is no default password. When no active admin exists, the console gets its first one in one of these ways:

1. **From the settings** (Docker, Compose, Kubernetes, configuration management): the admin's name and a file holding
   its password, e.g. a secret. The admin must choose a new password at the first login. Once any admin exists the
   settings are ignored, so they can stay in place.

   ```properties
   console.initial-admin.name=admin                                # CONSOLE_INITIAL_ADMIN_NAME
   console.initial-admin.password-file=/run/secrets/console_admin  # CONSOLE_INITIAL_ADMIN_PASSWORD_FILE
   ```

2. **Setup mode**, without those settings: the console writes a one-time token to `setup-token` in its data directory
   (`console.data-dir`, default `/var/lib/radiusward-console`), readable only by the console's user, and logs where it
   is (never the token). Every page leads to `/setup`, which asks for the token and the admin's name and password. The
   token works once, for 24 hours (`console.setup.token-valid`); a restart makes a new one. In a container:
   `docker exec <console> cat /var/lib/radiusward-console/setup-token`. With several replicas, use the settings above.

3. **The admin tool**, at any time (below).

### The admin tool

For a lost password or a locked last admin, the console carries a tool that works directly in the database, with
the console's own settings (environment with `X_FILE` secrets, `config/application.properties`), without starting the
web server:

```bash
# systemd: as root, with the console's settings and its database password
sudo sh -c 'set -a; . /etc/radiusward-console/console.env
  QUARKUS_DATASOURCE_PASSWORD_FILE=/etc/radiusward-console/credentials/db-password radiusward-console admin <command>'
# in a container
docker compose exec console radiusward-console admin <command>
```

| Command | |
|---|---|
| `list` | every operator and its state (locked, temporary password, disabled) |
| `create <name> --role <role> [--full-name "…"] [--email <address>]` | a new operator with a temporary password, shown once |
| `reset-password <name>` | a temporary password; ends the operator's sessions and any lock |
| `reset-code <name>` | removes the one-time code (lost phone); the next login sets a new one up |
| `unlock <name>` | ends a lock after wrong passwords |
| `enable <name>` | a disabled or deleted operator can log in again |
| `set-email <name> <address>` | sets the e-mail address (where a password reset link goes) |
| `remove-email <name>` | removes it: no reset by e-mail for that member |

Every change is in the audit log with the host and the user who ran the tool. A temporary password works for one
login within 7 days (`console.password.temporary-valid`); that login must choose a new password before anything else
opens.

### Passwords

Passwords are stored only as bcrypt hashes with a random salt each: there is no way back from a hash to the password,
only guessing, and bcrypt makes every guess slow. New hashes use cost 12 (`console.password.bcrypt-cost`, 10 to 16);
a weaker hash is redone the next time its operator logs in. New passwords need 12 characters
(`console.password.min-length`) and at most 72 bytes, all bcrypt reads; a longer password is refused at login rather
than cut short.

| Variable | |
|---|---|
| `QUARKUS_DATASOURCE_JDBC_URL`, `QUARKUS_DATASOURCE_USERNAME`, `QUARKUS_DATASOURCE_PASSWORD` | the operators' database |
| `CONSOLE_INITIAL_ADMIN_NAME`, `CONSOLE_INITIAL_ADMIN_PASSWORD_FILE` | the first admin, if there is none yet |
| `CONSOLE_DATA_DIR` | where the setup token is written (default `/var/lib/radiusward-console`) |
| `RADIUSWARD_API_URL` | a radiusward server's management port, e.g. `http://server-a:9190` |
| `RADIUSWARD_COA_API_TOKEN` | the server's `coa.api.token` |
| `RADIUSWARD_CONFIG_API_TOKEN` | the server's `config.api.token`, for the Virtual servers pages |
| `RADIUSWARD_ACCOUNTING_DB_URL`, `_USER`, `_PASSWORD` | the PostgreSQL the RADIUS servers write to (the sink's tables, the authentication log), read with a user that may only read them: TACACS+ commands, login log, sessions. Without it those pages stay empty; Settings → Connections warns when the user could write |

## Build

It is built on [radiusward-console-common](https://github.com/radiusward/radiusward-console-common) and
[radiusward-analytics](https://github.com/radiusward/radiusward-analytics): `./mvnw install` each of them first.

```bash
./mvnw verify                    # build and tests, no Docker
./mvnw -Pcoverage clean verify   # the same, and what the tests cover: target/jacoco-report/index.html; needs the database below
./mvnw -Playout test             # the pages' layout and script in a headless Chromium, installed on the first run; needs the database below
./mvnw -Pdist package            # target/radiusward-console.jar and the -dist.tar.gz
scripts/check-packages.sh        # the image with Compose (setup mode, first admin from settings) and the jar; needs Docker
```

The migrations and the PostgreSQL stores (operators, sessions, audit log, setup token) are tested too when a database is named
(each test works in its own schema and drops it):

```bash
CONSOLE_TEST_DB_URL=jdbc:postgresql://localhost:5433/console CONSOLE_TEST_DB_USER=console \
CONSOLE_TEST_DB_PASSWORD=... ./mvnw verify
```

CI (`.github/workflows/ci.yml`) runs the tests, with their coverage and in a browser, on every push to `main` and every
pull request, against a PostgreSQL 17 of its own, with CodeQL and SonarQube Cloud
([dashboard](https://sonarcloud.io/project/overview?id=radiusward_radiusward-console)) beside it. After each merge it
publishes the [test report](https://radiusward.github.io/radiusward-console/) with the history of the last 30 runs;
`scripts/test-report.sh` builds the same report locally.

## Contributing

[CONTRIBUTING.md](CONTRIBUTING.md) says how to set up, which rules a change follows and how to send it.
Report security problems privately: [SECURITY.md](SECURITY.md).

## License

Apache License 2.0, see [LICENSE](LICENSE).
