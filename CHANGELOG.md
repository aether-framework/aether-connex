# Changelog

All notable changes to Aether Connex are recorded here, most recent first. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

Aether Connex is `0.x`. That permits a breaking change and does not license one: every break needs
an answer to *"what does the user gain that justifies the rework"*, and *"it reads better"* is not
one. Breaks are collected into a single minor release rather than spread across several, and each
is documented below with the migration path it needs.

## Unreleased

## [0.1.3] - 2027-01-01

### Security

- The holding back of packets behind a deferred TLS handover, added in 0.1.2, did not cover a listener that moves the
  connection into the plaintext phase with the declared transition into an `ENCRYPTED` phase and queues the handover in the
  same call. Packets the peer sent behind the switch packet were then handled in the clear, and the handover went ahead when
  they had come in a later read. They are now held back until the handover has run and refused undelivered with `AC3006`. The
  phase that must declare the transition is the one the connection is in when the listener of the switch packet returns; the
  handovers this covers and those that are not covered are listed under *Fixed* and in `SECURITY.md`. The same holds for a
  listener of an offloaded phase that asks for that phase with `requestPhase` or `sendAndRequestPhase`, or has the event
  loop enter the phase and waits: packets behind the switch packet that already waited for the offload thread were handed to
  the listener of the phase being left, and are now taken back and refused with the frames held back. This holds whichever
  thread makes the call while that listener runs, from the moment of the call.
- A deferred TLS handover that no packet binds went ahead in 0.1.2 unless the most recent read that produced a frame had
  produced more than one, although packets the peer sent behind the switch packet had been handled in the clear. That was a
  handover made after the listener of the switch packet had returned without queueing it - from a callback, a task queued
  with `schedule`, another thread or a future listener notified later -, also when that thread first asked for the phase
  with `requestPhase` or `sendAndRequestPhase` or the move it asked for was declined, a handover queued in a plaintext phase
  none of whose declared transitions leads into an `ENCRYPTED` phase, and a handover made by a task that moved the connection
  out of such a phase itself, also out of an offloaded phase. Such a handover now refuses the connection with `AC3006`, whether or not the peer sent anything. A
  handover queued after the listener returned was also accepted when it ran while the connection had paused behind a later
  packet, which had then been handled in the clear; it is refused now.
  `SECURITY.md` lists where a handover is bound to a packet.
- `ConnexChannel.uninstall` behind a TLS handler did not refuse bytes that arrived in the clear when an `OptionalSslHandler`
  was in front of the framing layer at the install and the peer started no TLS. They were passed on behind the TLS handler
  the application added later. The uninstall now refuses the connection with `AC3006` and discards them.
- Packets of an offloaded phase that waited for their listener stayed in memory after their connection had ended, until the
  offload thread reached them. They are now released when the connection ends, and so is everything else of the connection
  that waited for the thread with them: its listener, its channel and the tasks of its packets.
- Empty frames held back in a plaintext phase with a declared transition into an `ENCRYPTED` phase, or behind a move into
  such a phase asked for with `requestPhase` or `sendAndRequestPhase`, did not count against the offload queue limit, so a
  connection could hold any number of them. Each frame held back now counts at least one byte, frames held back and packets
  taken back from the offload thread by such a move are counted in one sum, and a connection that would hold more than the
  limit is refused with `AC4013`.
- Users of 0.1.2 and earlier should upgrade to 0.1.3.

### Fixed

- Whether the frames behind a packet are held back is now decided when the listener of that packet has returned, by the phase
  the connection is in then. A listener that moves the connection into a plaintext phase with a declared transition into an
  encrypted phase and queues the handover before it returns, in one call, now has the frames behind its packet held back, and
  the handover refuses them with `AC3006` and discards them. Before, the phase in which the packet arrived decided: the next
  packet was handled in the phase just entered, and the handover went ahead when that packet had come in a later read.
- When a connection moves out of an offloaded phase into a plaintext phase with a declared transition into an encrypted phase,
  the packets of the phase being left that still wait for the offload thread are no longer handed to their listener ahead of
  a handover queued behind the move. They are taken back, reading stops until the event loop has run what the listener queued,
  and a handover refuses them with `AC3006` like frames held back. Before, they were delivered in the clear, and the handover
  went ahead when they had come in a read of their own. This holds for a move asked for with `requestPhase` or
  `sendAndRequestPhase` by any thread, from the moment of the call, and for one the listener had the event loop make while it
  waited. A frame the event loop reads between such a call and the move, for a phase on the event loop, is held back as well.
- A handover made in the listener of the switch packet is no longer refused with `AC3006` because of packets ahead of the
  switch packet in the same read when the switch packet itself had been held back. That happened when the listener of an
  earlier packet of the read queued a task on the event loop, or another thread queued one meanwhile, so the same bytes from
  the peer were accepted or refused depending on the load of the event loop. Packets behind the switch packet are refused
  undelivered as before, and a handover the listener queues still refuses packets ahead of the switch packet.
- `ConnexChannel.uninstall` behind a TLS handler now also refuses the connection with `AC3006`, and discards the bytes still
  waiting or held back, when an `OptionalSslHandler` was in the pipeline at the install and the peer started no TLS. Before, a
  TLS handler in the pipeline at the install counted as proof that the connection reads through TLS, and those bytes were passed
  on behind the TLS handler the application added later. A connection whose peer did start TLS through the
  `OptionalSslHandler` is uninstalled as before.
- Packets of an offloaded phase that still wait when their connection ends are now released at that moment, unless the phase
  declared `withDeliveryAfterClose(true)`. Before, they were skipped but stayed in memory until the offload thread reached
  them, so a thread inside a long listener call kept up to one offload queue limit of packets for every connection that had
  come and gone meanwhile. Which packets are skipped is unchanged, and so is the order in which those of one connection are
  delivered.
- The tasks of those packets no longer stay in the queue of the offload thread until it reaches them. Each of them kept the
  channel, the listener and the connection's state reachable for every connection that had ended behind a busy thread. A
  connection now has one entry in that queue, and once the connection has ended and nothing of it is left to deliver, that
  entry holds nothing of it.

### Changed

- A TLS handover through `CryptoInstaller` that is queued on the event loop belongs to a packet only if it was queued while
  the listener of that packet ran. A connection that stops reading behind a packet reads again once its listener has
  returned and the tasks it queued with `execute`, `submit` or `lazyExecute` have run, where 0.1.2 waited until the event
  loop had nothing more waiting. Two things that 0.1.2 accepted are refused with `AC3006`: a handover queued with
  `executeAfterEventLoopIteration`, and any handover queued after the listener returned, also one that runs while the
  connection is still paused or has paused behind a later packet. A task that already waited on the event loop when the
  listener was called is refused in the same way. These refusals are part of the security fix above. Queue the handover
  from the listener with `execute`, `submit` or `lazyExecute`, or in a future listener notified before the listener
  returns. A handover in a listener of the future of a write, such as the answer to the switch packet, is refused when that
  write completes after the listener returned, which depends on how fast the peer reads; send the answer and make or queue
  the handover in the same listener instead of waiting for the write.
- A TLS handover through `CryptoInstaller` that is made from a task, in a phase read in the clear, after the connection has
  handled a packet and while it is not paused behind one, now refuses the connection with `AC3006`. An application whose
  listener returns and makes the handover later, or queues it in a phase without a declared transition into an `ENCRYPTED`
  phase, has to queue the handover before the listener returns and declare the transition. In 0.1.2 such a handover went
  ahead when the peer had sent nothing more.
- The callback of `UnexpectedPacketPolicy.custom` counts as a listener on the event loop for a handover. In a plaintext phase
  with a declared transition into an encrypted phase, the connection stops reading behind the packet the callback was called
  for until the event loop has run what the callback queued.
- A `requestPhase` or `sendAndRequestPhase` for a plaintext phase with a declared transition into an encrypted phase, called
  from a thread that is neither the event loop nor the offload thread of the connection, now stops the connection's waiting
  packets from being handed to their listener until the move is made, as a call on the offload thread does.
- Packets of an offloaded phase reach the offload thread through one queue entry per connection. A thread that several
  connections share handles the waiting packets of one connection, up to 8192 in a row, before it turns to the next
  connection. Before, it handled the packets of all its connections in the order they had arrived. The order within a
  connection is unchanged.
- A packet whose listener moves the connection into a plaintext phase with a declared transition into an encrypted phase
  stops the connection from reading until the event loop has run what that listener queued, whether or not it queued
  anything. Further frames of the same read are held back meanwhile and then decoded in the phase entered.
- Packets taken back from the offload thread by such a move, when no handover refuses them, are handed to the offload thread
  again after that pause, in their order, for the listener of the phase they were decoded in, before the frames held back are
  decoded. A frame held back for a phase on the event loop can reach its listener before they reach theirs. When the application
  closes the connection or the connection is refused before that, they are discarded with the frames held back, also in a
  phase that declared `withDeliveryAfterClose(true)`. When the channel had already closed at the moment the listener asked
  for the move, nothing is taken back, and the packets are skipped or, with `withDeliveryAfterClose(true)`, delivered.
- For `ConnexChannel.uninstall`, a connection reads through TLS when a handover put the TLS handler in front of the framing
  layer, or when Netty's `SslHandler`, `SniHandler` or `OptionalSslHandler` was in front of the framing layer at the install
  and the first bytes the framing layer read reached it behind an `SslHandler` or a `SniHandler`. In 0.1.2 the handler at
  the install was enough.

### Added

- A handover made by a task that itself moved the connection into a plaintext phase with a declared transition into an
  encrypted phase, out of a plaintext phase without one, logs a warning with the code `AC3006`, once per protocol and pair of
  phases. The packet such a handover is bound to was handled in the earlier phase, where nothing is held back. A listener that
  enters the phase itself before it returns is not reported.

### Documentation

- `SECURITY.md` has a new *Security model*: what it covers, whom it trusts, the protected entry points, the guarantees
  from 0.1.3 on, what is not guaranteed, what is on the application, and how reports are classified. It replaces the
  former *Security model* and *Out of scope* sections; earlier releases keep the policy of their own `SECURITY.md`.

## [0.1.2] - 2026-12-29

### Security

- [GHSA-qfm4-g3v2-hqjj](https://github.com/aether-framework/aether-connex/security/advisories/GHSA-qfm4-g3v2-hqjj) (medium):
  the fix in 0.1.1 was incomplete. Packets the peer sent behind the packet a deferred TLS handover is bound to could still be
  handled in the clear before the handover refused the connection with `AC3006`, and packets of reads that came before a queued
  handover had run were handled in the plaintext phase. In a plaintext phase whose next phase is declared `ENCRYPTED`, such
  packets are now held back until the handover has run and refused undelivered; the handovers this covers and those that are
  still refused only after the fact are listed under *Fixed* and in `SECURITY.md`. A handover out of a phase without that
  declaration logs a warning. Users of 0.1.1 and earlier should upgrade to 0.1.2 and declare the phase that follows a late TLS
  handover `ENCRYPTED`.
- [GHSA-9v8q-67vc-rhw2](https://github.com/aether-framework/aether-connex/security/advisories/GHSA-9v8q-67vc-rhw2) (high) and
  [GHSA-2mjh-j78x-j9pp](https://github.com/aether-framework/aether-connex/security/advisories/GHSA-2mjh-j78x-j9pp) (high):
  fixed in 0.1.1 by the limit for bytes waiting to be written (`AC4014`) and the byte limit of the offload queue (`AC4013`);
  0.1.2 keeps these fixes unchanged. Users of 0.1.0 should upgrade to 0.1.2 directly.

### Fixed

- A plaintext phase handled on the event loop that has a declared transition into an encrypted phase now stops reading after a
  packet whose listener queued a task on the event loop, and reads again once the event loop has run that task. A handover
  deferred through `channel.eventLoop().execute(...)` from such a listener now runs before Netty reads the socket again in the same
  pass of its read loop. Before, the packets of those further reads were handled in the clear phase first.
- In a plaintext phase that has a declared transition into an encrypted phase, packets the peer sent behind the packet a late
  encryption handover is bound to no longer reach a listener when the handover is made by that packet's listener or queued by it
  before it returns, with `execute`, `submit` or `lazyExecute` on the event loop, with `executeAfterEventLoopIteration`, or in a
  future listener notified on the event loop before it returns. The dispatcher holds them back until the event loop has run what
  the listener queued, and the handover refuses them with `AC3006` and discards them. Before, a handover made after the read
  refused the connection with `AC3006` only after those packets had been delivered, in either dispatch mode. A handover made
  later, from a callback, a `schedule` task, another thread or a future listener notified afterwards, is judged as in 0.1.1: it
  refuses the connection after the fact only when the most recent read that produced a frame produced more than one. If a later
  read with a single frame arrives before such a handover, the handover goes ahead, even though the packets behind the switch
  packet were delivered in the clear.
- The documentation of `ConnexChannel.refusePlaintextPiggyBackedOnAHandover`, `CryptoInstaller`, `SECURITY.md` and the pages on
  late TLS now says which deferrals of a handover are covered, which are refused only after the fact, and that the guarantee needs
  the next phase declared `ENCRYPTED`.
- `ConnexChannel.uninstall` called while Netty's `SslHandler`, `SniHandler` or `OptionalSslHandler` that the application put in
  front of the framing layer after the install, and not by a handover, is in place, and bytes that arrived in the clear are still
  waiting in the frame decoder or held back, now refuses the connection with `AC3006` and discards those bytes. A TLS handler
  added after the uninstall, or one of the application's own, is not recognized and receives them in the clear, as before.
  Before, they were passed on to the handlers behind the framework's own, behind the TLS handler, as though they had come
  through it.

### Changed

- A plaintext phase that has a declared transition into an encrypted phase holds further frames back after a packet whose
  listener queued a task on the event loop, until that task has run, and stops reading from the socket meanwhile. A listener on
  the event loop that queued nothing costs no pause: the next frame is passed on at once. In 0.1.1 the frames of one read of a
  phase on the event loop were always delivered together.
- In such a phase with `DispatchMode.ORDERED_OFFLOAD`, the next packet goes to the offload thread only once the listener of the
  one before it has returned and the event loop has run what it queued. In 0.1.1 all packets of one read were handed to the
  offload thread together. Each packet now waits for a round trip from the offload thread to the event loop and back, so a burst
  of many small packets in such a phase is handled much more slowly than in 0.1.1: on a loopback burst of 1000 frames, 10 to 30
  times as long. Phases that do not lead into an encrypted phase, and phases on the event loop, are not affected.
- In such a phase, a phase change a listener queues with `execute` takes effect before the next frame of the same read is
  decoded, because that frame is held back until the queued task has run. In 0.1.1 the frames of that read were still decoded in
  the old phase.
- `ConnexChannel.uninstall` called while such a phase holds frames back, for example from a task the listener queued to hand the
  channel to another protocol, passes those frames on to the handlers behind the framework's own, in arrival order and with
  their length prefixes, ahead of the bytes the frame decoder gives up. In 0.1.1 such frames had already been delivered to the
  listener of the clear phase. If the dispatcher had turned reading off for such a pause, the uninstall turns it on again; a
  handler that is to keep reading off turns it off after the uninstall, not before it.
- Frames held back in such a phase count against the phase's offload queue limit, plus one frame, in either dispatch mode, and
  so do the further frames of the read that paused. A connection that would hold more is refused with `AC4013`: one whose
  handler turned reading on again during the pause, and also one whose single read from the socket carries more than the limit
  behind a pausing packet. With the default limit of 1 MiB this does not happen to an ordinary read; a phase given a smaller
  limit needs one of at least the largest read it is to accept, also on the event loop, where 0.1.1 ignored the value.
- A listener that queues a task for every packet in such a phase on the event loop now waits for that task after each packet,
  which makes a burst of such packets slower than in 0.1.1.
- When a listener in such a phase throws, the frames held back behind its packet are discarded undelivered.

### Added

- An encryption handover made out of a plaintext phase none of whose declared transitions leads into a phase declared `ENCRYPTED`
  logs a warning with the code `AC3006`, once per protocol and phase. Packets behind the switch packet are only held back when the
  next phase is declared `ENCRYPTED`.

## [0.1.1] - 2026-12-27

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
- `PhaseAttributes.withOffloadQueueLimit(bytes)`: how many bytes of frames one connection may have waiting for the listener of an
  offloaded phase, 1 MiB by default (`PhaseAttributes.DEFAULT_OFFLOAD_QUEUE_LIMIT`). A packet that would take the connection past it is
  refused with `AC4013`, like a packet past the 8,192 packets that may wait. A packet that arrives while nothing waits is always taken.
- `PhaseAttributes.withDeliveryAfterClose(true)` for an offloaded phase whose waiting packets are to be handed to the listener also
  after the connection has ended, as in 0.1.0.
- A limit for the bytes that wait to be written to one connection, because its peer reads more slowly than it is written to or not
  at all. A connection whose waiting bytes exceed the limit is closed at once with the new code `AC4014`, and what waited is discarded.
  The limit is 4 MiB (`ConnexChannel.DEFAULT_MAX_PENDING_WRITE_BYTES`) unless the application names its own with the new overloads
  `ConnexChannel.forProtocol(protocol, reads, maxFrameLength, maxPendingWriteBytes)`, `Connex.server(..., maxPendingWriteBytes,
  listeners)` and `Connex.client(..., maxPendingWriteBytes, listeners)`; it must be at least the frame limit. Before, the bytes for
  such a peer were kept without a bound.
- `Connection.isWritable()` tells whether the peer keeps up with what is sent to it. It answers `false` once more waits than Netty's
  write buffer high water mark or half the limit above, and once the connection has ended, so an application that sends to many
  connections can skip or delay what goes to one that has fallen behind. The default method answers `true`.

### Changed

- **`aether-connex-bom` no longer sets the versions of JUnit, AssertJ, ArchUnit, Jazzer, JMH, HdrHistogram and the
  JetBrains annotations**, and no longer manages the unpublished modules `aether-connex-examples` and
  `aether-connex-benchmarks`. It used to inherit them from its parent, so an import overruled the versions a project
  chose for its own tests. The BOM now has no parent and manages the published modules of Connex and the libraries they
  need at run time: Netty, SLF4J, zstd-jni and Aether Datafixers. *Migration:* a project that took the version of JUnit,
  AssertJ or one of the other tools from the BOM of Connex names it itself, for example by importing `junit-bom`.
- SLF4J 2.0.20 (was 2.0.18).
- A `ProtocolViolationException` that no handler of the application takes is written as one line at `INFO` by the logger
  `de.splatgames.aether.connex.core.internal.ViolationReporter`: the code, the address of the peer, the phase and the message, with the
  stack trace only at `DEBUG`. Before, it reached the tail of the pipeline, and Netty logged a warning that the last handler did not
  handle an exception, followed by the whole stack trace. At most 100 lines per second are written, like the other refusal lines.
  A handler behind the dispatcher still gets every failure (#12).
- The message of `AC4010` reads `is not registered in this phase and direction`, and the one of `AC4013` no longer says that none of the
  waiting packets has been handled (#15).

### Fixed

- The queue of a connection in an offloaded phase is limited in bytes as well as in packets. Before, only the number of packets was
  limited, so one connection could hold 8,192 times the frame limit.
- Packets of an offloaded phase that still wait for the listener when the connection ends are skipped: the listener is not called for
  them. This holds after `close()`, from any thread, after a refusal such as `AC4013`, and when the peer closes. A call already running
  finishes. Before, every waiting packet was handed to the listener after the end, one by one, and kept its memory until then.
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
- Every write that fails closes the connection: a write whose promise fails at once or later, for example with an `IOException` from a
  handler nearer the socket, and an `OutOfMemoryError` while a packet is encoded, on the event loop or from another thread. A failure
  no caller is handed is reported through the pipeline first. A packet that a listener sends on the event loop and that is not
  registered or too long for one frame is still thrown at the caller, as documented. Before, a failed write was ignored unless its
  cause was an `IllegalArgumentException`: the packet was lost, nothing was logged, and the connection stayed open.
- A read that fails while the framing layer takes it in, for example because the buffer that collects a frame cannot be grown, ends the
  connection and is reported through the pipeline. Before, the bytes of that read were lost, the connection stayed open, and the
  following bytes were read as the continuation of the interrupted frame.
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
- A client of `Connex.client` whose protocol has an offloaded phase runs that phase on a pool of one thread, and closing it stops that
  thread without a quiet period. Before, the pool was sized at twice the processors, and the close started every other thread of it for
  about two seconds, which also kept the program from ending. The pool of `Connex.server` is stopped without a quiet period, too (#14).
- A violation that a codec raises without naming the packet, such as `AC2003` from `PacketBuffer` or `AC2007` from `CodecCombinators`,
  now carries the phase, the direction and the id of the packet in `context()` and in its message, with the same code and the original
  violation as the cause (#16).
- A connection that is protected by TLS from its first byte no longer hashes every packet for its whole life:
  `ConnexChannel.prologueDigest` returns an empty array for it, as for any connection without a plaintext part. The JavaDoc says that
  reading the digest closes the record (#25).
- The README states the number of diagnostic codes, 77, and a test compares it with `Diagnostics`; the CHANGELOG of 0.1.0 said 75. The
  JavaDoc of `AC1010` and `AC1011` names the highest id that can be registered, 2097150, and a table of 2097151 slots; the list of codes
  in the JavaDoc of `Diagnostics` names `AC1020` and `AC5023` to `AC5028`; the JavaDoc of `Packet` no longer says that the framing layer
  does not exist yet (#15).
- Decoding a map with `CodecCombinators.map` takes time linear in its size, also when many keys have the same hash code. Before, keys
  that are not strings, numbers or enum constants, such as records, were each compared with every earlier key of the same hash code,
  so a map of a few thousand such keys took seconds. These keys now go into a map that keeps the order of the sender and is built
  without comparing them; two keys are the same key when their codec writes the same bytes for them.
- A few bytes of a frame that wait for the rest of it keep a buffer of their own size. Before, the first bytes of a frame at the end
  of a large read kept the whole read buffer, up to 256 KiB with a frame limit of 1 KiB, for as long as the rest of the frame did not
  come. The frame limit now bounds what such a connection keeps to about twice the limit.
- In a phase on the event loop, no packet reaches a listener after `Connection.close()`. Before, the packets that came in the same read
  as the one whose listener closed were still decoded and handed to the listener, and so were packets read while the close waited for an
  answer to leave.
- An encryption handover made after the read that carried its switch packet, for example through `channel.eventLoop().execute(...)`
  from the listener of an offloaded phase, now refuses the connection with `AC3006` whenever that read produced more than one frame,
  also when the first bytes of the peer's TLS record were still waiting behind them. Before, waiting bytes and a TLS handler in the
  handover slot skipped that check. A handover made during the read no longer counts frames that came ahead of the switch packet in
  the same read, so such a switch packet is not refused.
- A phase with `DispatchMode.ORDERED_OFFLOAD` that is `PLAINTEXT` and has a declared transition into an `ENCRYPTED` phase stops
  reading from the socket while one of its packets is with the listener, and reads again once the event loop has run what that listener
  queued before it returned. A handover queued through `channel.eventLoop().execute(...)` has therefore run before anything the peer
  sent after the switch packet is read, and those bytes go to the handler the handover installed. Before, they were read meanwhile and
  handled as packets of the plaintext phase, and a ClientHello sent right after the switch packet was read as a frame of that phase.
  A listener that does not switch lets the connection read on; one that throws ends it as before.

### Security

- [GHSA-9v8q-67vc-rhw2](https://github.com/aether-framework/aether-connex/security/advisories/GHSA-9v8q-67vc-rhw2) (high): a peer
  that does not read could make the server keep every answer in memory, after which other connections could read misframed data.
  Each connection now has a limit for bytes waiting to be written (`AC4014`), `Connection.isWritable()` tells whether it keeps up,
  and failed writes and failures while bytes are taken in close the connection.
- [GHSA-2mjh-j78x-j9pp](https://github.com/aether-framework/aether-connex/security/advisories/GHSA-2mjh-j78x-j9pp) (high): one
  connection could fill the heap through the queue of an offloaded phase, and the queue outlived the connection. The queue is now
  limited in bytes as well, and packets of a connection that has ended are skipped.
- [GHSA-qfm4-g3v2-hqjj](https://github.com/aether-framework/aether-connex/security/advisories/GHSA-qfm4-g3v2-hqjj) (medium):
  plaintext injected before a deferred TLS handover could be processed instead of refused with `AC3006`. The check now holds
  whatever else is waiting, and reading pauses until a deferred handover has run.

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

[0.1.3]: https://github.com/aether-framework/aether-connex/releases/tag/v0.1.3
[0.1.2]: https://github.com/aether-framework/aether-connex/releases/tag/v0.1.2
[0.1.1]: https://github.com/aether-framework/aether-connex/releases/tag/v0.1.1
[0.1.0]: https://github.com/aether-framework/aether-connex/releases/tag/v0.1.0
