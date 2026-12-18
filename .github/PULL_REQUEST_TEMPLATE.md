## Summary

<!-- What does this change do, and why? The diff shows what; this box is for why. -->

## Type of change

- [ ] Bug fix
- [ ] New feature
- [ ] Breaking change (an entry in `CHANGELOG.md` with its migration path is required)
- [ ] Documentation
- [ ] Build, CI or tooling
- [ ] Refactoring (no behavior change)

## Related issues

<!-- Closes #123 -->

## Verification

- [ ] `mvn -B -ntp clean verify` is green locally
- [ ] There is a test that **fails without this change** — and I checked by reverting the change and
      watching it fail
- [ ] Every new published member carries JavaDoc; no test code gained any
- [ ] A behavior change is reflected in the documentation that describes it

## Project rules

- [ ] Every length-bearing read I added or touched takes its maximum as a **required** parameter
- [ ] No cryptography is implemented here
- [ ] `aether-connex-api` still depends on `netty-buffer` and nothing else from Netty
- [ ] No `module-info.java` was added
- [ ] Any `AC####` code I used is declared in `Diagnostics` and read from exactly one place
- [ ] No application-facing API hands out a `ChannelHandlerContext`
- [ ] No test was deleted, skipped or weakened to make a gate pass
- [ ] Any new dependency is justified in the summary above

## AI disclosure

- [ ] This change contains AI-generated or AI-assisted content

<!-- If checked: which parts, and which tool? See AI_USAGE.md. This is never held against a change;
     it tells the reviewer where to look hardest. -->

## Sign-off

- [ ] My commits are signed off (`git commit -s`), certifying the [DCO](../DCO)
