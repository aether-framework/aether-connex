# Changelog

All notable changes to Aether Connex are recorded here, most recent first. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

Aether Connex is `0.x`. That permits a breaking change and does not license one: every break needs
an answer to *"what does the user gain that justifies the rework"*, and *"it reads better"* is not
one. Breaks are collected into a single minor release rather than spread across several, and each
is documented below with the migration path it needs.

## [0.1.1] - Unreleased

### Added

- The diagnostic codes `AC9000` to `AC9999` are reserved for applications. Connex never declares a code in this band.
- `Transports.describe()` ends with a line `dropped: <error>` for every transport driver that is declared on the class path
  but could not be loaded or created. Before, such a driver was left out without a word.
- A Maven profile `fuzz` for contributors: `mvn -Pfuzz` runs a selected `@FuzzTest` as a fuzzer instead of replaying its
  committed inputs, with coverage from the classes of Connex and Netty.

### Changed

- **`aether-connex-bom` no longer sets the versions of JUnit, AssertJ, ArchUnit, Jazzer, JMH, HdrHistogram and the
  JetBrains annotations**, and no longer manages the unpublished modules `aether-connex-examples` and
  `aether-connex-benchmarks`. It used to inherit them from its parent, so an import overruled the versions a project
  chose for its own tests. The BOM now has no parent and manages the published modules of Connex and the libraries they
  need at run time: Netty, SLF4J, zstd-jni and Aether Datafixers. *Migration:* a project that took the version of JUnit,
  AssertJ or one of the other tools from the BOM of Connex names it itself, for example by importing `junit-bom`.
- SLF4J 2.0.20 (was 2.0.18).

### Fixed

- The class documentation of `Connex` said that a refused connection is not logged at all without an SLF4J provider.
  Netty then logs it through `java.util.logging` to standard error; only the lines of Connex itself need a provider.
- The class documentation of `Connex` said that both calls run on Java's own non-blocking transport. They run on the
  transport `Transports.select()` chooses, which is epoll, kqueue or io_uring where `aether-connex-transport-platform`
  and its native library are on the class path.

## [0.1.0] - 2026-12-18

**The first release.** The entries under *Changed* describe changes made while the API was being
settled, so nobody has to migrate through them. From here onward, every entry carries the migration
step for the break it describes.

### Added

- The framework, in eleven published artifacts and their parent pom: the API and the codec combinators, the core framing
  and dispatch, the native transports, the crypto and compression stages, the migration SPI and its
  Aether Datafixers binding, the annotation processor with its schema language, the testkit, and a
  BOM that versions them together.
- Runtime transport selection. `TransportDriver` is discovered through `ServiceLoader`, and
  `Transports.select()` answers with the highest-preference transport that can actually run on the
  machine: io_uring, then epoll or kqueue, then the portable one that is always there. One artifact
  deploys to a kernel that has io_uring and to one that does not.
- Three ways to declare a packet — by hand, from annotations, or from a `.connex` schema file — of
  which the last two reach one renderer.
- 75 numbered `AC####` diagnostics, each declared once in `Diagnostics` and reported from exactly
  one place.

### Changed

- **`PacketRegistry.declarePhase` takes one attribute value instead of one overload per
  combination of attributes.** A phase used to name its policy and its security level through
  three separate overloads, each a parameter apart from the one-argument form that named neither:

  | Removed | Replacement |
  | --- | --- |
  | `declarePhase(PhaseId, UnexpectedPacketPolicy)` | `declarePhase(phase, PhaseAttributes.defaults().withPolicy(policy))` |
  | `declarePhase(PhaseId, SecurityLevel)` | `declarePhase(phase, PhaseAttributes.defaults().withSecurityLevel(level))` |
  | `declarePhase(PhaseId, UnexpectedPacketPolicy, SecurityLevel)` | `declarePhase(phase, PhaseAttributes.defaults().withPolicy(policy).withSecurityLevel(level))` |

  `declarePhase(PhaseId)` is unchanged and still declares a phase with every attribute at its
  default. `PhaseAttributes` also carries a third attribute, `DispatchMode`, which none of the
  removed overloads had a parameter for at all.

  Why: three optional attributes as parameters cost eight overloads to name every combination, and
  a fourth attribute would have doubled that to sixteen. `PhaseAttributes` lets a phase name any
  combination of its attributes through one value, so a later attribute costs one method on that
  type and no new overload on `PacketRegistry`.

[0.1.0]: https://github.com/aether-framework/aether-connex/releases/tag/v0.1.0
