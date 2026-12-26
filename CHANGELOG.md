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

### Fixed

- A client of `Connex.client` whose protocol has an offloaded phase runs that phase on a pool of one thread, and closing it stops that
  thread without a quiet period. Before, the pool was sized at twice the processors, and the close started every other thread of it for
  about two seconds, which also kept the program from ending. The pool of `Connex.server` is stopped without a quiet period, too (#14).
- A violation that a codec raises without naming the packet, such as `AC2003` from `PacketBuffer` or `AC2007` from `CodecCombinators`,
  now carries the phase, the direction and the id of the packet in `context()` and in its message, with the same code and the original
  violation as the cause (#16).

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
