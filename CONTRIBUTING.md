# 🤝 Contributing to Aether Connex

Thank you for being here. This page is the short version: what you need installed, the one command
that has to stay green, and the handful of rules the build enforces rather than trusting to review.

More detail stands in this repository: the [modules](README.md#-modules) and
[what each gate catches](README.md#-building-from-source) in the README, the
[release runbook](.github/RELEASING.md), and for a page of the documentation site
[how to write one](build-config/docsite/README.md) and [its style rules](build-config/docsite/STYLE.md).

---

## 🔧 What you need

| | |
|---|---|
| JDK | **25 or newer** — the framework is built against it and the enforcer requires it |
| Maven | **3.9 or newer** |
| A network, once | Only to populate your local repository. After that the build runs offline |

The enforcer stops the build on anything older, with a message that says which rule you tripped.

---

## 🚀 Getting started

```bash
git clone https://github.com/aether-framework/aether-connex.git
cd aether-connex
mvn -B -ntp clean verify
```

That is the gate. A green run ends with a reactor summary of fifteen modules and one verdict, and it
runs everything: the enforcer, Checkstyle over main *and* test sources, every module's tests with
Netty's leak detector at `PARANOID`, the architecture tests, the Jazzer regression replay, and the
JavaDoc goal resolving every `{@link}`.

While you work, run less:

| What you changed | What to run |
|---|---|
| Code in one module | `mvn -B -o -pl aether-connex-core -am test` |
| One test | `mvn -B -o -pl aether-connex-core test -Dtest=CumulationCheckTest` |
| Imports or formatting | `mvn -B -o validate` |
| A doc comment | `mvn -B -o verify` |
| Anything, before you push | `mvn -B -ntp clean verify` |

`-o` holds Maven offline; nothing in the reactor needs the network once your local repository has
the build's plugins.

To fuzz instead of replaying the committed inputs, select one `@FuzzTest` and add `-Pfuzz`, for example
`mvn -B -o -Pfuzz -pl aether-connex-codec -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='BufferFuzzTest#everyBufferReadOfArbitraryBytesReturnsAValueOrRaisesADeclaredViolation' -Djazzer.max_duration=10m`;
an input that finds something lands below `src/test/resources` and belongs in your commit, the working corpus in
`.cifuzz-corpus/` does not.

---

## 📐 The rules the build enforces

These are not style preferences. Each has a test or a plugin that fails the build, and working
around one is never the right fix.

1. **English, everywhere, without exception.** Source, identifiers, comments, JavaDoc, README files,
   test names, commit messages, error messages, log output, generated code, CI configuration.
   Checkstyle flags non-ASCII letters in Java sources as a cheap backstop, but the rule is broader
   than what that catches.
2. **Every length-bearing read takes a maximum as a required parameter.** There is no
   `readString()` without a limit and no convenience overload that adds one. A length field is
   attacker-controlled input driving an allocation, and compression and framing limits live in one
   shared layer rather than per codec — the alternative is three codecs enforcing a limit and a
   fourth that forgot.
3. **No cryptography is written here.** No primitives, no handshakes, no nonce management where an
   audited library already does it. TLS 1.3 through Netty's SSL handler is the default path. What
   this framework decides is *where* in a connection's life encryption begins, never *how* it works.
4. **`aether-connex-api` may depend on `netty-buffer` and nothing else from Netty.** Not the
   transport, not the handlers, not Netty's codecs. The enforcer checks it at `validate` and ArchUnit
   checks it again afterwards. Extending that allowlist is allowed and sometimes correct — it is a
   line in the enforcer configuration, so it appears in a diff rather than happening quietly.
5. **No `module-info.java`. Ever.** The boundaries are Maven modules, the enforcer and ArchUnit. The
   honest consequence is stated in the README: nothing at run time stops a caller importing an
   internal type. That is the trade, it was made deliberately, and the answer to a boundary that
   keeps being crossed is a better test rather than a descriptor.
6. **Two kinds of error, never one type.** `ProtocolDefinitionException` means the developer built
   something wrong and surfaces when the protocol is built. `ProtocolViolationException` means the
   peer misbehaved and is a normal operating condition. Anything that forces a caller to tell them
   apart by reading the message is a defect.
7. **Every `AC####` is declared in `Diagnostics` and read from there**, at the site that reports it.
   A second name for a number is a second place to look it up, and an architecture test refuses one.

---

## 📝 Documentation is part of the change

Two bodies of documentation, one voice. A reader moving from a generated API page to the site
should not notice a change of author.

- **JavaDoc.** Every published type carries a real description, the sections that apply — thread
  safety, performance notes, diagnostics — a compiling example, and complete tags. The JavaDoc build
  runs with doclint and fails on warnings, because it is the only gate that resolves a `{@link}`.
  Types carry `@author` and `@since`; members carry neither. **Test code carries no JavaDoc.**
- **Examples in JavaDoc are written inline** with `{@snippet lang=java :}`. Binding them to compiled
  files was tried once and reverted: Maven resolved `--snippet-path`, IntelliJ did not, and every
  reference showed as unresolved in the one module whose whole purpose is to be read.
- **Do not write license headers by hand.** They are applied through the IDE.

One rule governs both bodies, and it is the one most worth internalizing: **the past is not
evidence.** Do not establish what the code does from commit messages, older revisions or a deleted
document. The current source is the only source of truth. Where behavior is not visible in it,
measure it again or leave it out — a guess written into a specification is worse than a gap, because
the next reader cannot tell it from a fact.

---

## 🌿 Branching

The project follows the Aether family's Git Flow model.

| Branch | What it is |
|---|---|
| `main` | Released code. Protected; only release and hotfix branches merge into it |
| `develop` | The integration branch. **Open your pull request against this one** |
| `feature/<name>` | A new capability |
| `bugfix/<name>` | A fix for something on `develop` |
| `release/<version>` | Stabilizing a release |
| `hotfix/<version>` | An urgent fix on top of a release |

---

## 🔁 How a change gets in

1. **Open an issue first** for anything larger than a fix. It is much cheaper to agree on the shape
   before the code exists.
2. **Fork and branch** from `develop`.
3. **Write the change, and the test that fails without it.** A test that passes both before and
   after a fix protects nothing. This project's habit is to verify that explicitly — revert the fix,
   watch the test fail, put it back. Say in the pull request that you did.
4. **Document it.** Every new published member needs JavaDoc; changed behavior needs the page that
   describes it updated; a break needs its entry in [CHANGELOG.md](CHANGELOG.md) with the migration
   path.
5. **Run the gate.** `mvn -B -ntp clean verify`.
6. **Sign off your commits** — `git commit -s`, certifying the [DCO](DCO).
7. **Open the pull request** against `develop` and fill in the template.

### Commit messages

Write a subject line that says what the change does, in the imperative, as a sentence. The body
explains *why* — the diff already shows what. If a commit fixes an issue, name it.

```
Leave an installed handler's failure alone, and say why in one place

A blanket translation into ProtocolViolationException would claim the peer
misbehaved on bytes this framework never read, and the same handler fails for
reasons that are nobody's misbehavior. …
```

---

## 🤖 AI-assisted contributions

This project is developed with AI assistance and says so. There are rules about it, and they are
about accountability rather than about the tool: see [AI_USAGE.md](AI_USAGE.md). The pull request
template has a disclosure checkbox — checking it tells a reviewer where to look hardest, and is
never held against a change.

---

## 🚫 What a change never does

- **Deletes, skips or weakens a test to make a gate pass.** If a gate fails for a reason that is not
  your change, say so and stop.
- **Changes code to make a comment or a documentation page correct.** Fix the sentence.
- **Adds a dependency without a reason the pull request states.** `net.jqwik` is banned outright and
  the enforcer refuses it at `validate`.
- **Hands application code a `ChannelHandlerContext`.**

---

## 📢 Need help?

- The [documentation site](https://docs.splatgames.de/user/aether/connex) — the getting-started
  path, the concepts, and every `AC####` code the framework can report.
- [Open a question issue](https://github.com/aether-framework/aether-connex/issues/new/choose).
- Security problems go to `security@splatgames.de`, never to a public issue. See
  [SECURITY.md](SECURITY.md).

Everyone taking part is expected to follow the [Code of Conduct](CODE_OF_CONDUCT.md).

🚀 **Happy protocolling!**
