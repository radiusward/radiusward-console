# Security policy

## Supported versions

Nothing is released yet: fixes go to `main`.

## Reporting a vulnerability

Please do not open a public issue. Report it privately with GitHub's
[Report a vulnerability](https://github.com/radiusward/radiusward-console/security/advisories/new) form on this
repository (Security → Advisories). Helpful to include: the affected commit, the settings involved, the role of the
person signed in, the steps to reproduce, and what an attacker gains. Leave out real passwords, tokens and customer
data.

- You get an answer within 7 days, and an assessment with a plan for a fix within 30 days.
- The fix is on `main` before the advisory is published; we agree the disclosure date with you and credit you unless
  you prefer otherwise.

## In scope

- Getting in without a valid sign-in: past the password, the one-time code, the lock or the provider's sign-in.
- Doing or seeing more than one's role allows, or keeping access after a logout, a changed role or a disabled account.
- Learning from the sign-in or password reset pages which names exist.
- Text from a device, a user or a server that runs as script in a page, or a form that another site can send.
- Reading a password, a shared secret, a key or a token from a page, a log, the audit log or an export.
- An action that changes something and leaves no entry in the audit log, or changing the entries.
- SQL that a search or a form can alter.

## Report elsewhere

- The RADIUS and TACACS+ servers and their management API:
  [radiusward-server](https://github.com/radiusward/radiusward-server/security/policy).
- The page layout, navigation and roles shared with other modules:
  [radiusward-console-common](https://github.com/radiusward/radiusward-console-common/security/policy).

If you are not sure, report it here.

## Out of scope

- What an admin may do by design, such as reading settings or weakening them after typing the password.
- Findings that need access to the hosts, their files, the console's database or a management token.
- Denial of service by volume.

## Running it securely

The [README](README.md) says how the console protects sign-ins, sessions and pages. What is left to you:

- **HTTPS in front of it.** Its cookies are sent over HTTPS only; keep it so outside `http://localhost`.
- **The servers' management port on a trusted network.** The console talks to it over plain HTTP with the tokens
  `RADIUSWARD_CONFIG_API_TOKEN` and `RADIUSWARD_COA_API_TOKEN`, which can change the servers. Give them to it from the
  environment or a secret store, not from a file under version control.
- **A database of its own,** and a user that may only read for the accounting database. Settings → Connections warns
  when that user can write.
- **One-time codes** at least for admins, and as few admins as you need (Settings).
