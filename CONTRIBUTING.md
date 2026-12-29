# Contributing to radiusward-console

Thanks for helping. This page says how the console is built, which rules a change follows and how to send it. What the
console does and how to install it is in the [README](README.md).

## Where a change belongs

| Change | Repository |
|---|---|
| A page of the console, its texts and its behaviour | here |
| The page layout, styles, navigation, icons, roles | [radiusward-console-common](https://github.com/radiusward/radiusward-console-common) |
| The analytics pages | [radiusward-analytics](https://github.com/radiusward/radiusward-analytics) |
| RADIUS, TACACS+ or the management API | [radiusward-server](https://github.com/radiusward/radiusward-server) |

For a bug, open an issue with what you did, what you expected and what happened, your role, the browser and the width of
its window. Leave out passwords, tokens and real user names. Before a larger change, open an issue first, so nobody
works in vain.

**Security problems:** please do not open a public issue. Report them privately, as the
[security policy](SECURITY.md) describes.

## Set up

You need JDK 25; Maven comes with the repository (`./mvnw`). Install the two libraries first:

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)   # macOS; elsewhere, where your JDK 25 is
(cd ../radiusward-console-common && ./mvnw install)
(cd ../radiusward-analytics && ./mvnw install)
./mvnw quarkus:dev                                 # http://localhost:8080, no database needed
```

In development `vera` (viewer), `otto` (operator) and `ada` (admin) log in with their name as the password.

## Tests

```bash
./mvnw verify                    # no Docker, no database
./mvnw -Pcoverage clean verify   # as CI does; the report: target/jacoco-report/index.html
./mvnw -Playout test             # the pages in a headless Chromium at 1024, 1280 and 1440 px
```

The last two need a PostgreSQL database, and without one `verify` skips the tests that use it. Name it with
`CONSOLE_TEST_DB_URL`, `CONSOLE_TEST_DB_USER` and `CONSOLE_TEST_DB_PASSWORD`; each test works in a schema of its own and
drops it.

- A change comes with its tests. A test for a bug fails without the fix.
- CI fails when the tests cover less than `coverage.lines` or `coverage.branches` in `pom.xml`. Raise these when the
  tests cover more, never lower them.
- Run the layout tests after every change to a page. Browsers on Linux draw text wider than those on macOS, so leave
  some room.

## Rules

**Security**

- **Use what Quarkus has** before writing it. The console has code of its own only where Quarkus has nothing to offer.
- **Every endpoint names its lowest role** with `@RolesAllowed`; one without an annotation is refused. Hide a button
  from those who may not press it, and check the role again in the endpoint.
- **Every form carries the CSRF token** (`{#csrf /}`).
- **What changes something is written to the audit log,** in words a colleague understands, one entry for each object.
  Never a password, a secret or a token: not there, not in a log, not in a page.
- **SQL takes values as parameters,** never as text put into the statement.

**Pages**

- **No inline styles and no inline scripts:** the Content-Security-Policy makes the browser ignore them. Styles are
  classes in radiusward-console-common's `console.css`, the script is `src/main/resources/web/app/app.js`.
- **Pages are rendered on the server.** Templates only show; what has to be worked out is worked out in Java.
- **Say what is wrong and what to do,** next to the field or on the page. When something could not be read, say so
  rather than show nothing or a zero.
- **Dangerous actions are confirmed,** with what they will do, and ask for the password when it was not typed lately.
- **Colours come from the variables,** each with a light and a dark value. Look at a change in both.

**Code**

- **Migrations are only added.** A file in `src/main/resources/db/migration` that is on `main` never changes; a new one
  continues the numbers.
- **New dependencies:** discuss them in an issue first.
- **Every Java file** starts with the licence header, as the others do.
- **The README is part of the change** when a page, a setting or a command changes.

## Send it

1. Work on a branch, and keep a pull request to one subject.
2. Run `./mvnw -Pcoverage clean verify`, and the layout tests when a page changed.
3. Write the commit's subject as an instruction ("Show the pool of a session") and say in the body why.
4. Open a pull request against `main`. CI and CodeQL must pass; SonarQube Cloud looks at it too, except when it comes
   from a fork.

**A change across this repository and a library:** give the branches the same name. CI then builds the console with the
library's branch (`scripts/library.sh`). Merge the library's pull request first.

**Dependabot** proposes updates weekly. A new Quarkus version comes in a pull request of its own: merge
radiusward-console-common's first.

By contributing you agree that your contribution is licensed under the [Apache License 2.0](LICENSE).
