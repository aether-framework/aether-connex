# 🤖 AI Usage Guidelines

Aether Connex permits the use of AI tools in contributions — under conditions. Transparency, quality
and human accountability are **non-negotiable**. This document defines the rules that all
contributors and maintainers follow when using AI-assisted tooling.

This project is itself developed with AI assistance, and says so. These rules apply to the
maintainers exactly as they apply to everyone else.

---

## 📋 Purpose & Scope

### Why this policy exists

AI coding assistants are part of modern development workflows. **We welcome their responsible and
transparent use** to accelerate work while keeping the standards this project is built on:
transparency, quality, security and legal compliance.

### Who it applies to

- ✅ All **contributors**, external and internal
- ✅ All **maintainers** reviewing, merging or creating contributions
- ✅ **Automated AI agents** that submit pull requests directly

### What it covers

Source code and tests, documentation and JavaDoc, commit messages and pull request descriptions,
issue comments, code reviews, and configuration or CI changes.

---

## ⚖️ General principles

1. **AI is a tool, humans are accountable.** AI does not author contributions — humans do. The person
   who submits AI-assisted work bears full responsibility for it.
2. **Same quality bar, no exceptions.** AI output meets the same standards as human-written code:
   conventions, tests, documentation, review.
3. **Transparency is mandatory.** Disclosure of significant AI assistance is required, not optional.
4. **Quality and security over speed.** This framework parses input a peer controls. Speed is never
   a reason to relax that.
5. **When in doubt, write it yourself.** If you are unsure whether AI output is correct, secure or
   license-compatible, do not submit it.

---

## ✅ Permitted uses

| Use case | Status | Conditions |
|---|---|---|
| Code generation (features, fixes) | ✅ Allowed | Must be fully understood, tested and reviewed by the contributor |
| Test generation (JUnit 5 / AssertJ) | ✅ Allowed | Assertions and edge cases must be manually verified |
| Documentation and JavaDoc | ✅ Allowed | Must be factually accurate — AI hallucinates API details |
| Boilerplate and scaffolding | ✅ Allowed | Still requires review for project conventions |
| Commit message drafting | ✅ Allowed | Must accurately describe the actual changes |
| Pull request descriptions | ✅ Allowed | Must reflect the real changes, not AI assumptions |
| Refactoring suggestions | ✅ Allowed | All existing tests must pass; behavior must be preserved |
| Issue triage and response drafting | ✅ Allowed | Must be reviewed before posting |

All permitted uses require [disclosure](#-disclosure-requirements).

---

## 🚫 Restricted & prohibited uses

### 🏷️ Good first issues — learning first

Issues labeled **`good first issue`** are **strongly encouraged** to be completed primarily without
significant AI assistance. They exist to help new contributors learn the codebase through hands-on
experience, and they are intentionally kept simple. Solving one yourself is how you learn this
project's structure and conventions — and it keeps the opportunity fair for the next person who
wants to make their first contribution that way.

If you are experienced enough to use AI effectively, you are welcome to pick a harder issue instead.

### ⚠️ Restricted — maintainer approval first

- **Anything that reads bytes off the wire.** Codecs, the framing layer, the buffer reads and the
  limits they enforce. This is where a mistake becomes a remote resource bug.
- **Anything on the encryption path.** Where a handover happens, what is refused around it, and what
  reaches the handler that protects the channel. `CumulationCheck` and `EncryptionGate` in
  particular: the behavior they defend is a published attack class, not a hypothetical.
- **The public API of `aether-connex-api`.** AI may suggest API shapes, but public API decisions are
  made deliberately by maintainers. `0.x` permits a break and does not license one.
- **The diagnostics catalog.** A number is published the moment it ships. Adding, renumbering or
  reusing one is a decision, not a refactor.
- **CI and build configuration.** Workflows, Maven profiles, enforcer rules and Checkstyle
  configuration are gates; changing a gate is reviewed as a gate change.

### 🚫 Prohibited

- **AI as sole reviewer.** Every pull request is reviewed and approved by at least one human
  maintainer. AI review may supplement, never replace.
- **Submitting unreviewed AI output.** You must be able to explain every line you submit.
- **Undisclosed significant AI usage.**
- **AI-generated vulnerability reports.** Automated scanning to generate public reports is
  prohibited; follow the private process in [SECURITY.md](SECURITY.md).
- **Using AI to work around a gate.** Deleting, skipping or weakening a test, silencing Checkstyle,
  or loosening an enforcer rule to make a build pass is prohibited whoever — or whatever — proposed
  it.
- **AI for license or legal decisions.**

---

## 📢 Disclosure requirements

Disclosure is **mandatory** whenever AI tools were used to **generate or substantially modify** a
contribution.

**Rule of thumb:** if the AI produced a block of code, a paragraph of text or a test case that you
then submitted — even if you edited it afterwards — disclose it.

**Exempt:** IDE autocomplete, spell-checking and grammar corrections.

### In commits

```
Refuse plaintext coalesced onto an encryption handover

The bytes were read in the clear and delivering them afterwards would let the
peer choose which packets travel unprotected. …

Co-Authored-By: Claude <noreply@anthropic.com>
Signed-off-by: Your Name <your.email@example.com>
```

Common trailers:

```
Co-Authored-By: GitHub Copilot <noreply@github.com>
Co-Authored-By: Claude <noreply@anthropic.com>
Co-Authored-By: ChatGPT <noreply@openai.com>
```

For automated AI agents, the commit author field already serves as disclosure.

### In pull requests

1. Check the **AI disclosure** box in the [pull request template](.github/PULL_REQUEST_TEMPLATE.md).
2. State **which parts** were AI-assisted and **which tool** was used.

### In issues and discussions

> *This response was drafted with AI assistance.*

---

## 🔍 Quality standards

AI-generated code must:

- ✅ Pass the gate — `mvn -B -ntp clean verify`
- ✅ Include the test that fails without the change
- ✅ Follow the project's conventions, which Checkstyle and the architecture tests enforce
- ✅ Carry JavaDoc on every published member, and **none** on test code
- ✅ Use JetBrains annotations (`@NotNull`, `@Nullable`) where the surrounding code does
- ✅ Take a maximum as a required parameter on every length-bearing read
- ✅ Not introduce a dependency the pull request does not justify

AI-generated documentation must be **factually accurate**. AI tools frequently invent method
signatures, module names and behavior. Every claim about what the code does has to be checkable
against the current source — and **the past is not evidence**: not a commit message, not an older
revision, not a deleted document.

---

## 🔎 Review process

AI-assisted pull requests follow the same process as every other, with extra attention on:

- **Test quality.** AI-generated tests may look comprehensive while testing only the happy path, or
  assert something that is true whether or not the fix is present. Revert the change and check the
  test fails.
- **Hallucinated APIs.** Verify every referenced type and method exists.
- **Limits.** A read without a bound, or a bound that is not the one the annotation states.
- **Buffer ownership.** Who releases what. The leak detector runs at `PARANOID` for a reason.
- **Thread confinement.** What runs on the event loop, and what must not.
- **Diagnostics.** A code invented, reused or reported from a second place.

At least **one human maintainer** reviews and approves every pull request. Reviewers may ask a
contributor to explain AI-generated code, and the contributor must be able to do so.

---

## ⚖️ Intellectual property & licensing

All contributions must be compatible with the project's [Apache License 2.0](LICENSE).

By submitting AI-assisted code and signing off under the [DCO](DCO), you certify that you have the
right to submit the work under that license, and that the AI-generated content does not, to the best
of your knowledge, infringe third-party copyright or include code from incompatibly licensed
sources.

Avoid AI tools configured to reproduce code from repositories under incompatible licenses. When in
doubt about provenance, rewrite by hand. The human contributor is the author; the tool is
acknowledged with `Co-Authored-By`.

---

## 🔒 Accountability

The **human contributor** who submits AI-assisted work is fully responsible for it — bugs, security
issues, test failures and convention violations alike. For agent pull requests where no human is the
author, the maintainer who requested or merged the work assumes responsibility.

*"The AI generated it"* is not a mitigating factor.

Violations — particularly undisclosed AI usage or submitting unreviewed output — are handled
constructively and case by case. Repeated or intentional violations may be escalated through the
[Code of Conduct](CODE_OF_CONDUCT.md) enforcement process.

---

## 📝 Updates to this policy

This is a living document. Significant changes are proposed by pull request and discussed before
merging. Contributors are encouraged to suggest improvements by opening an issue or a discussion.

**Last updated:** September 2026

---

Thank you for helping keep **Aether Connex** transparent, secure and high-quality. 🚀
