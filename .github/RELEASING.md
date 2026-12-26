# Release runbook

The steps that turn a green `develop` into artifacts on Maven Central. Written down because a
release is rare enough that nobody remembers it and consequential enough that guessing is expensive.

A release is made by a tag. [`release.yml`](workflows/release.yml) verifies, builds, signs and uploads;
the one step it never takes is the last one: the deployment waits in the Central Portal until a
maintainer publishes it by hand.

---

## Before you start

The workflow reads four secrets, all of them set for the organization:

| Secret | What it is |
|---|---|
| `CENTRAL_USERNAME`, `CENTRAL_TOKEN` | The two halves of the Central Portal user token |
| `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE` | The release signing key, whose public half is in [KEYS](../KEYS) |

The signing key belongs to the release pipeline rather than to a person, and its private half never
enters this repository. The upload runs in the GitHub environment `maven-central`.

---

## 1. Decide what is in it

- Every change that ships is on `develop` and its pull request is merged.
- `CHANGELOG.md` has an entry for every break, each with the migration step it needs. A break with
  no migration path is not ready to release.
- The README's Project Status says what a reader should know before committing to the version.

## 2. Cut the release branch

```bash
git switch develop
git pull
git switch -c release/0.1.0
```

## 3. Set the version

```bash
mvn -B -ntp versions:set -DnewVersion=0.1.0 -DprocessAllModules=true -DgenerateBackupPoms=false
```

`-DprocessAllModules=true` is what reaches `aether-connex-bom`: the BOM has no parent, so that a project
importing it does not get the test libraries of this build, and without the switch it keeps the old
version. The architecture tests fail the gate below when the two differ.

Then, by hand:

- Move the `## Unreleased` entries in `CHANGELOG.md` under `## [0.1.0] - YYYY-MM-DD`, dated the day
  you publish, and leave `## Unreleased` empty above it.
- Update the version in the README's installation blocks.

## 4. Run the gate

```bash
mvn -B -ntp clean verify
mvn -B -ntp -Prelease -Dmaven.test.skip=true -Dgpg.skip -DskipUpload clean deploy
```

The second command builds the bundle as the workflow does, without signing or uploading it, and
leaves it below `target/central-publishing`. `-Dmaven.test.skip=true` is part of a release build: it is
what keeps the test-jar of `aether-connex-api` out of the bundle, and without it the build stops.

Commit, push the release branch, wait for `build` to be green on every system, and run the `Release`
workflow on that branch by hand with `dry_run` left on. It does everything a release does except
publish.

## 5. Merge, tag, publish

```bash
git switch main && git merge --no-ff release/0.1.0
git tag -s v0.1.0 -m "Aether Connex 0.1.0"
git push origin main v0.1.0
```

`release/*` and `hotfix/*` are the only branches that merge into `main`.

The tag starts the workflow. When it is done, open
[central.sonatype.com](https://central.sonatype.com/publishing/deployments), check that the
deployment holds these twelve artifacts and that each carries its `.asc`, and publish it. That cannot
be taken back.

`aether-connex` (the parent pom), `aether-connex-bom`, `aether-connex-api`, `aether-connex-codec`,
`aether-connex-core`, `aether-connex-transport-platform`, `aether-connex-crypto`,
`aether-connex-compression`, `aether-connex-migration`, `aether-connex-migration-datafixers`,
`aether-connex-apt`, `aether-connex-testkit`

The workflow compares the bundle with the same list before it uploads anything, so a new module is
added in both places. The architecture tests, the examples and the benchmarks are never published:
each sets `skipPublishing`.

## 6. Verify what was published

```bash
gpg --import KEYS
gpg --verify aether-connex-api-0.1.0.jar.asc aether-connex-api-0.1.0.jar
```

Rebuild the tag and compare hashes with what Central serves — the build is reproducible and CI
proves it on every run, so a mismatch means something between the tag and the upload changed the
bytes.

## 7. Merge back and open the next cycle

```bash
git switch develop && git merge --no-ff main
mvn -B -ntp versions:set -DnewVersion=0.2.0-SNAPSHOT -DprocessAllModules=true -DgenerateBackupPoms=false
git commit -s -am "Open 0.2.0."
git push origin develop
```

Then update the documentation site's `latest` alias.

---

## If something goes wrong

| Situation | What to do |
|---|---|
| The gate fails on the release branch | Fix it on the release branch; it merges back to `develop` |
| The bundle is rejected by the Portal | Read the validation report. It is usually a missing signature or missing JavaDoc for a module |
| You published the wrong thing | A released version cannot be removed from Central. Publish the fix as the next patch version and say so in the changelog |
| The signing key has to be rotated | Replace the fingerprint in [SECURITY.md](../SECURITY.md) and the README in the same commit |
