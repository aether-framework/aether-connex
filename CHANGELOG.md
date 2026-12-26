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
- Two codes of the annotation processor: `AC5027` for a packet record or a `@ListenerAdapter` interface that is private, or nested
  inside something private, so the class generated beside it cannot name it, and `AC5028` for a `@ListenerAdapter` interface with a
  method that returns a value. Both are reported at the declaration; before, `javac` failed inside the generated file (#19, #20).
- `Connection.sendAndRequestPhase(packet, phase)` sends the last packet of a phase and moves into the next one as one step of the event loop,
  with no packet of the peer read in between. A listener of an offloaded phase or any other thread uses it to answer a peer that waits for the
  answer and then sends in the next phase. With `send` and `requestPhase` as two calls, the peer's next packet could be read in the old phase and
  refused with `AC4010` (#30).
- `PipelineSlots.CLOSING`, the slot a closing connection discards what its peer still sends in, once its last packet has left (#28).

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
- At the embedded test tier, a packet sent from the listener of an answer, while the other end is still inside the listener that sent
  that answer, now arrives once that listener has returned, as at the local and the socket tier. Before, it was lost without a message
  and its buffer leaked (#17).
- A listener that throws, for example because an assertion inside it does not hold, now fails the test at all three tiers of the
  testkit: `closeTheTier()` throws the first such failure as itself, and `awaitUntil` fails with it as its cause while its condition is
  still false. Before, the test stayed green. A `ProtocolViolationException` stays quiet, because a test provokes it on purpose (#18).
- `@ListenerAdapter` generates an adapter that compiles for an interface nested in another type (`Outer_InnerAdapter implements
  Outer.Inner`, the naming of codecs) and for an interface that inherits abstract methods, which now get empty bodies too (#19).
- `@PacketType` on a private record, or on one nested inside a private type, is refused with `AC5027` at the record. Before, the
  compiler reported `has private access` in the generated codec (#20).
- The annotation processor claims all annotations of `de.splatgames.aether.connex.api.annotation`, so a build with
  `-Xlint:all -Werror` no longer fails on "No processor claimed any of these annotations" (#21).
- The Javadoc of `Wire`, `Element`, `PacketType`, `ListenerAdapter` and their package names the annotation processor, its `AC5xxx`
  codes, and that a packet's `write` and its registration stay handwritten. Before, it said that no processor existed yet (#22).
- A second `javac` run into the same output folders finds the generated codec. Before, the processor skipped a generated file that
  was already on the disk with the same text, so the compiler never saw it and every class using it failed with `cannot find
  symbol`. The file is now written again with the same bytes and its old timestamp; it is skipped only when it is already a source of
  the compilation (#23).
- `aether-connex-apt` declares `aether-connex-api` as an ordinary dependency instead of `provided`, so the processor works with one
  entry under `annotationProcessorPaths`. Before, that setup ended with `NoClassDefFoundError` for `PacketType` (#12).
- The README shows the processor on the processor path, which Java 23 and later need, says that `write` stays handwritten and how a
  test finds a mismatch, and points to the complete TLS and compression programs among the examples (#12).
- A packet whose `write` or codec throws anything other than `IllegalArgumentException`, sent from a thread other than the event loop, now closes
  the connection and is reported through the pipeline. Before, the packet was lost, the connection stayed open, and Netty logged a warning that
  named neither the packet nor the connection (#13).
- A `send`, `enterPhase`, `requestPhase` or `close` made on the event loop no longer overtakes a `send`, phase change or close that another thread
  made before it, as `Connection` documents. Before, a packet sent before a phase change could be encoded in the next phase and close the
  connection, and a close in a listener could discard a packet another thread had sent just before (#27).
- `Connection.close()` shuts down the output once the last packet has left, and discards what the peer still sends until it closes, for at most
  two seconds. Before, the socket was closed with the peer's bytes unread, and the reset that followed could make the peer's system throw away the
  last packets although they had arrived (#28).
- The framing layer releases a read it refuses because it arrived while the read before it was still being delivered. Before, the buffer was never
  released (#31).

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
