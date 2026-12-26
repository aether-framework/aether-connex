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

### Changed

- A `ProtocolViolationException` that no handler of the application takes is written as one line at `INFO` by the logger
  `de.splatgames.aether.connex.core.internal.ViolationReporter`: the code, the address of the peer, the phase and the message, with the
  stack trace only at `DEBUG`. Before, it reached the tail of the pipeline, and Netty logged a warning that the last handler did not
  handle an exception, followed by the whole stack trace. A handler behind the dispatcher still gets every failure (#12).
- The message of `AC4010` reads `is not registered in this phase and direction`, and the one of `AC4013` no longer says that none of the
  waiting packets has been handled (#15).

### Fixed

- A client of `Connex.client` whose protocol has an offloaded phase runs that phase on a pool of one thread, and closing it stops that
  thread without a quiet period. Before, the pool was sized at twice the processors, and the close started every other thread of it for
  about two seconds, which also kept the program from ending. The pool of `Connex.server` is stopped without a quiet period, too (#14).
- A violation that a codec raises without naming the packet, such as `AC2003` from `PacketBuffer` or `AC2007` from `CodecCombinators`,
  now carries the phase, the direction and the id of the packet in `context()` and in its message, with the same code and the original
  violation as the cause (#16).
- A connection that is protected by TLS from its first byte no longer hashes every packet for its whole life:
  `ConnexChannel.prologueDigest` returns an empty array for it, as for any connection without a plaintext part. The JavaDoc says that
  reading the digest closes the record (#25).
- The README states the number of diagnostic codes, 74, and a test compares it with `Diagnostics`; the CHANGELOG of 0.1.0 said 75. The
  JavaDoc of `AC1010` and `AC1011` names the highest id that can be registered, 2097150, and a table of 2097151 slots; the list of codes
  in the JavaDoc of `Diagnostics` names `AC1020` and `AC5023` to `AC5028`; the JavaDoc of `Packet` no longer says that the framing layer
  does not exist yet (#15).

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
- 74 numbered `AC####` diagnostics, each declared once in `Diagnostics` and reported from exactly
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
