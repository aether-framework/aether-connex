# Security Policy

Aether Connex reads bytes from peers it cannot trust. The [security model](#security-model) below
says what it guarantees for them, what stays with the application, and how we judge reports.

This file covers what is particular to Aether Connex. How Splatgames.de Software handles
vulnerabilities in all of its products is described, bindingly, by the
[security policy](https://software.splatgames.de/security/policy/) on our site
([Deutsch](https://software.splatgames.de/de/security/policy/)); where this file and the page
differ, the page applies. Published notices are listed under
[Security notices](https://software.splatgames.de/security/), each on its own page at
`https://software.splatgames.de/security/ghsa-<id>/`, and the contact is also given in
machine-readable form in [security.txt](https://software.splatgames.de/.well-known/security.txt).

---

## Supported Versions

| Version | Support status   | End of support |
|---------|------------------|----------------|
| 0.1.x   | ✅ Active support | -              |

You do not need to upgrade before you report: security holes are fixed in older versions too, as
long as their line has not reached its end of life. Bug fixes and all other support are for the
supported line only. A line at its end of life gets no support at all, but a CVE record still names
it as affected.

---

## Security model

This section is the security policy against which we judge every report. It says which inputs are
untrusted, through which entry points they reach Aether Connex, and what Aether Connex guarantees for
them. A report that shows a guarantee failing through a protected entry point is a vulnerability.
Behavior that this section places with the application, or names under *Not guaranteed*, is
documented behavior. It is not a vulnerability.

**How we judge a report.** We judge a report against the security model in the `SECURITY.md` of the
release that the report concerns; for this release, that is this section. Where that section is
silent, we judge by what users may reasonably expect of a network library of this kind: the implicit
security policy in the CVE Program's definition of a vulnerability.

**Releases before 0.1.3.** Their `SECURITY.md` has a shorter security model, without the numbered
guarantees below. A report against such a release is judged by that file. Where it is silent, the report
is judged by *Scope*, *Trust boundaries*, *Protected entry points*, *Not guaranteed*, *What is on the
application* and *How we classify reports* of this section and by the implicit policy, and it is fixed
in the supported releases. Where this section would deny such a release what the implicit policy gave
it, the implicit policy decides. The guarantees G1 to G11 apply from 0.1.3 on. A guarantee applies to an
earlier release as far as the implicit policy already gave it, and our advisories then name that release
as affected. This section never takes back what the `SECURITY.md` of an earlier release promised.
Earlier releases are described by the advisories that fixed them. The entry points below are numbered
for this section only; the numbered lists in our advisories are their own.

### Scope

The model covers the artifacts with the groupId `de.splatgames.aether.connex` that we publish to Maven
Central:

| Artifact | What it is | Untrusted input reaches it |
|---|---|---|
| `aether-connex` | Parent POM | no |
| `aether-connex-bom` | Version alignment | no |
| `aether-connex-api` | Public types, `PacketBuffer` | yes: the bytes of a packet |
| `aether-connex-codec` | Codecs and combinators | yes: the bytes of a packet |
| `aether-connex-core` | Framing, dispatch, connection, `Connex` facade | yes: every byte from the socket |
| `aether-connex-transport-platform` | epoll, io_uring and kqueue drivers | yes: through `aether-connex-core` |
| `aether-connex-crypto` | TLS stage, handover, `TranscriptBinding` | yes: the bytes around the handover |
| `aether-connex-compression` | Zstandard stage | yes: compressed frames |
| `aether-connex-migration` | Migration SPI, `PacketTree` | yes: packets from older peers |
| `aether-connex-migration-datafixers` | Aether Datafixers dialect | yes: packets from older peers |
| `aether-connex-apt` | Annotation processor and schema compiler | no at build time; the codecs it generates read untrusted bytes at run time |
| `aether-connex-testkit` | Test helpers | no. Covered for supply chain only (integrity, signatures). It is for tests and must not handle untrusted input in production. |

Covered versions follow [Supported Versions](#supported-versions): the 0.1.x line. Use all modules
at one version, through the BOM. A mix of versions is not supported.

Not covered:
- `aether-connex-examples`, `aether-connex-benchmarks` and `aether-connex-architecture-tests`. We do
  not publish them.
- The documentation samples. A mistake in a sample is a documentation bug.
- Netty, the JDK, OpenSSL, Zstandard (`zstd-jni`) and Aether Datafixers. They are dependencies with
  their own security processes. See *How we classify reports* for how a vulnerability in one of
  them is handled.

### Trust boundaries

**Trusted**, with everything it controls:
- **The application.** Its protocol definition (phases, directions, packets, `PhaseAttributes`),
  every limit it passes, its listeners, codecs and migrators, its implementations of `CryptoStage`
  and `CryptoHandover`, its `TrustManager`, `SslContext` and private keys, its own Netty handlers and
  bootstrap, and every thread it starts.
- **The application's build.** The annotated sources and schema files that `aether-connex-apt`
  compiles, and the dependency versions the build resolves.
- **The operator.** System properties such as `aether.connex.transport`, the JVM and the host.

**Untrusted**, with what it controls:
- **The remote peer**, server or client, before and after any login. It controls every byte it
  sends: lengths, packet ids, counts, nesting, compressed payloads, the order and timing of its
  packets, how they are split into reads, when it reads, and when it closes or resets.
- **An attacker on the network path.** In a phase that is not encrypted it can read, inject, drop
  and change bytes. After a TLS handshake in which this end authenticated the other, it can only
  drop or delay them. A TLS acceptor that does not ask for a client certificate has not
  authenticated the initiator.

A peer that has logged in is still untrusted. Its packets pass through the same entry points. Which
peer may do what after a login is a decision of the application.

### Protected entry points

Untrusted bytes reach Aether Connex only through a connection. The protected entry points are:

1. **The read side of a connection.** A channel set up by `Connex.server(...)`, `Connex.client(...)`,
   or `ConnexChannel.forProtocol(...)` with `install(Channel, ListenerFactory)`, on every transport
   (NIO, epoll, io_uring, kqueue, local). It covers framing, packet dispatch,
   `UnexpectedPacketPolicy`, both dispatch modes and phase changes (`enterPhase`, `requestPhase`,
   `sendAndRequestPhase`).
2. **The decoding of a packet.** `PacketBuffer` reads, the codecs of `aether-connex-codec`
   (`Codecs`, including `Codecs.string`, `byteArray` and `enumConstant`, `CodecCombinators`, and
   codecs composed from them), and codecs generated by `aether-connex-apt`.
3. **The write side of a connection.** `Connection.send`, `sendAndRequestPhase` and `isWritable`,
   where a peer that does not read is the attacker.
4. **The encryption handover.** `CryptoInstaller.handOverBeforeEntering` and
   `handOverBeforeInstalling`; `ConnexChannel.refusePlaintextPiggyBackedOnAHandover(Channel)`, the
   check a handover makes, called on the event loop by an application that puts its own TLS handler
   at `PipelineSlots.ENCRYPTION_HANDOVER` without `CryptoInstaller`, as the documentation of that
   method shows; `TlsCryptoStage.forInitiator` and `forAcceptor`; the encryption gate of a phase
   declared `ENCRYPTED`; and `ConnexChannel.uninstall`.
5. **Compression.** `CompressionStage.decompress`.
6. **Migration.** `PacketMigrator.migrate`, `PacketTree` and its `read*` methods on a packet a peer
   sent, including `DatafixersMigrator`.
7. **Diagnostics.** The log lines and flight-recorder events that Aether Connex writes because of a
   peer's misbehavior.

Not protected entry points: types in `de.splatgames.aether.connex.core.internal`, package-private
methods, `aether-connex-testkit`, and the annotation processor at build time. `TranscriptBinding` and
`ConnexChannel.prologueDigest(Connection)` are helpers that carry no guarantee of this policy (see
*Not guaranteed*).

### Guarantees

Each guarantee holds on the protected entry points above, from 0.1.3 on. Breaking one through them is
a vulnerability.

**G1. Every length or count a peer declares is checked before memory is reserved for it.**
- `PacketBuffer.readString(maxBytes)` and `readByteArray(maxLength)` refuse a declared length above
  the maximum with `AC2003`. The maximum is a required argument greater than zero and has no
  default. A peer cannot declare more than 2,097,151, so a larger maximum bounds nothing more.
- `list` and `map` of `aether-connex-codec`, and generated codecs, refuse a declared count above
  their maximum with `AC2007`. A structure is sized by the smaller of the count and the bytes that
  are actually present. The ceiling of a composed codec is `CodecCombinators.MAX_COMPOSED_ELEMENTS`
  (65,536 elements).
- The frame decoder refuses a declared frame length above `maxFrameLength` with `AC2011`, before it
  waits for the frame. `maxFrameLength` is required (1 to 2,097,151) and has no default.

**G2. Nesting a peer controls does not exhaust the stack.**
- Decoding through the codecs of `aether-connex-codec` stops at `CodecCombinators.MAX_DECODE_DEPTH`
  (64) nested levels with `AC2012`. Generated codecs do not nest.
- A `PacketTree` stops at `PacketTree.MAX_TREE_DEPTH` (64) levels with `AC6000`.

**G3. A packet that is not registered is never decoded or delivered.** A packet id that the current
phase does not register for that direction does not reach a listener. The phase's
`UnexpectedPacketPolicy` decides what happens. The default closes the connection with `AC4010`.

**G4. The frame bytes one connection holds for the peer are bounded by limits.** The limits count the
bytes of frames as they arrived on the wire. What decoded packets take on the heap is bounded by the
codec maximums of G1, not by these limits (see *Not guaranteed*).
- A frame that has not fully arrived: at most `maxFrameLength` plus its length prefix waits in the
  frame decoder. The buffer that holds it is compacted once it is more than twice the waiting bytes
  plus 64 bytes.
- Packets waiting for a listener of a phase declared `DispatchMode.ORDERED_OFFLOAD`: at most 8,192
  packets, and at most the offload queue limit in frame bytes plus one frame. Packets of several
  offloaded phases count together, against the limit of the phase the new packet arrived in. The
  default limit is 1 MiB (`PhaseAttributes.DEFAULT_OFFLOAD_QUEUE_LIMIT`). A phase sets its own limit
  with `withOffloadQueueLimit(int)`. More closes the connection with `AC4013`.
- Frames held back for an encryption handover (G7), in either dispatch mode, and packets that a move
  into a phase that holds back took back from the offload thread: together at most the offload queue
  limit of the phase in frame bytes plus one frame. Packets are not checked again when they are taken
  back, so where an earlier offloaded phase with a larger limit admitted them, the sum is bounded by
  that larger limit plus one frame. A held frame counts as its length, and a frame of length zero as one
  byte. This holds also for frames held back behind a move that `requestPhase` or `sendAndRequestPhase`
  asked for and that is not made yet; they count against the limit of the phase the connection is still
  in. More closes the connection with `AC4013`. This budget is separate from the one for packets that
  still wait for the offload thread, so an offloaded phase that holds frames back can hold about twice
  its limit plus two frames.
- Bytes waiting to be written to a peer that does not read: a write through `Connection.send` that
  leaves more than `maxPendingWriteBytes` waiting closes the connection at once with `AC4014`, so at
  most the limit plus the packet just written waits. The default is 4 MiB
  (`ConnexChannel.DEFAULT_MAX_PENDING_WRITE_BYTES`), and a value of the application's own is at least
  the frame length. The bytes are counted as Netty counts them, including its overhead per message, so
  the connection can close below the limit. Writes of the TLS handler and of the application's own
  handlers do not trigger the check, but what they leave waiting counts at the next send.
  `Connection.isWritable()` answers `false` while Netty reports the channel unwritable and once more
  than half the limit is waiting.
- A compressed packet: see G9.

**G5. What a connection held for an offloaded listener does not outlive it.**
- When a connection ends, packets still waiting for an offloaded listener are released at once and
  are not delivered, unless their phase declared `withDeliveryAfterClose(true)`. Nothing that waits
  in the queue of the offload thread then leads to the ended connection, its listener or its
  packets: what stays there is at most one empty entry per ended connection, until the thread
  reaches it. A packet that its phase keeps for delivery after the end keeps its place in the queue,
  with what it needs, until the thread has delivered it. A listener call that is already running
  finishes.
- Every frame buffer the framing layer hands on is released once it has been dispatched, refused or
  discarded.

**G6. A failure ends the connection; it does not desynchronize it.**
- A failure while the frame decoder takes in a read closes the connection, and nothing behind it is
  delivered.
- A write that fails closes the connection. The exception: a packet sent on the event loop that the
  phase does not register, that is too long for one frame, or that its codec refuses to write, is thrown
  at the caller before anything reaches the wire, and the connection stays open.

**G7. Plaintext that follows the switch packet does not reach a listener before an encryption
handover.**

Some protocols start in plaintext and switch to TLS later. G7 applies to every handover on a connection
that reads in the clear, made through `CryptoInstaller` or with the check of entry point 4. Such a
handover is bound to one packet, the *switch packet*: the packet in whose listener call the handover was
made or queued, by whatever thread. The callback of `UnexpectedPacketPolicy.custom` counts as the
listener of the packet it was called for. Each such handover either meets the conditions below and goes
ahead, or is refused with `AC3006`.

*Phases that hold back.* A phase holds back when it is declared `SecurityLevel.PLAINTEXT` and has a
declared transition into a phase declared `SecurityLevel.ENCRYPTED`. The phase that counts is the one
the connection is in when the listener of a packet returns: the phase the packet arrived in, or a
phase the listener entered or asked for before it returned. In such a phase the connection stops
reading behind a packet and holds back every further frame, also those already read:
- in a phase on the event loop, once the listener has returned, if the listener or another thread
  queued a task on the event loop meanwhile, or if the listener moved the connection into such a
  phase;
- in an offloaded phase, from the moment the packet is handed to the offload thread.

Reading resumes, and the frames held back are passed on in order, once the listener has returned and
the event loop has run what was queued before it returned with `execute`, `submit` or `lazyExecute`,
and the future listeners notified on the event loop before it returned. Nothing queued after the
listener returned is waited for.

From the moment `requestPhase` or `sendAndRequestPhase` is called for a phase that holds back, by any
thread, packets that still wait for the offload thread are no longer handed to their listener, and
frames that the event loop reads are held back, until the move is made and the event loop has run
what was queued behind it. The packets taken back are judged like the frames held back. Such a call
binds a handover queued behind the move only when it was made while a listener of the same
connection was running, and the move is then made. A call made while no listener runs, and a move
that is declined, hold back the same way but bind no handover to a packet.

*A handover that goes ahead.* No packet the peer sent after the switch packet reaches a listener
before the handover has run, when the handover is one of these:
- Made by the listener of the switch packet on the event loop: during the read, or when the switch
  packet itself was held back and is passed on later. This holds in any plaintext phase.
- Queued by the listener of the switch packet before it returns, with `execute`, `submit` or
  `lazyExecute` on the event loop, or in a future listener notified on the event loop before the
  listener returns, when the phase that counts holds back. A listener of an offloaded phase cannot make
  the handover itself; it queues it this way, and it asks for a phase with `requestPhase` or
  `sendAndRequestPhase`. A task that the listener of an offloaded phase set with `schedule`, and that
  runs while that listener is still running, counts as queued before the listener returned. A handover
  that another thread or a timer queues during that listener call counts as queued by it (see the end of
  G7).
- Made before the connection has handled any packet.

Frames the peer sent behind the switch packet and that are held back make the handover refuse the
connection with `AC3006`; they are discarded undelivered. Bytes that do not yet form a frame go to
the TLS handler that the handover installed, or are refused with `AC3006` if that handler is not
Netty's `SslHandler` or an `SslClientHelloHandler`. A queued handover also refuses packets that the
peer sent ahead of the switch packet in the same read; only a handover made by the listener itself
accepts them.

*A handover that is refused.* Once the connection has handed a packet to a listener or to its
`UnexpectedPacketPolicy`, every other handover on it is refused with `AC3006`, whether or not the
peer sent anything behind the switch packet, and what waits is discarded:
- a handover made after the listener returned: from a callback, from a task queued with `schedule` that
  runs after the listener returned, from a task queued with `executeAfterEventLoopIteration`, from
  another thread or a timer (also after that thread asked for the phase with `requestPhase` or
  `sendAndRequestPhase` while no listener ran, or after a move it asked for was declined), unless it
  was made or queued while the listener of a packet of the connection was running (see the end of G7),
  or from a future listener notified later, such as a listener of the future of a write that
  completes after the listener returned. This holds also when it runs while the connection has paused
  behind a later packet;
- a handover made by a task that already waited on the event loop when the listener was called, or,
  in an offloaded phase, before the offload thread entered the listener of the packet the connection
  paused behind;
- a handover queued out of a plaintext phase that does not hold back, and one made by a task after
  the task moved the connection into a phase that holds back itself, out of a phase that does not or
  out of an offloaded phase. A task that makes such a move out of an offloaded phase while a packet
  of the connection is still with the offload thread binds a handover to that packet.

Which packet a handover belongs to is told by the order of the event loop's queue and by which listener
is running, not by what the application meant. A handover that another thread or a timer makes or
queues, or a move another thread asks for, while the listener of some packet runs is bound to that
packet. The peer can time its packets so that this is one of its later packets. For a handover bound
this way, G7 protects only the packet it is bound to, not the one the application meant. Such handovers
are not supported (see *What is on the application*).

**G8. `uninstall` does not pass plaintext on as if it came through TLS.** `ConnexChannel.uninstall`
refuses the connection with `AC3006` and discards the waiting bytes when both of these hold:
- Netty's `SslHandler`, `SniHandler` or `OptionalSslHandler` is in front of the framing layer, and
  the connection does not read through TLS;
- bytes that arrived in the clear are still waiting or held back.

A connection reads through TLS if a handover through `CryptoInstaller`, or with the check of entry
point 4, put the handler there, or if one of those handlers was in front of the framing layer at the
install and the first bytes reached the framing layer behind an `SslHandler` or `SniHandler`.

**G9. A compressed frame cannot expand past its limit.** `CompressionStage.decompress` refuses a
declared uncompressed length above `maxUncompressedLength` with `AC3000` before it decompresses. The
limit is required (from the threshold to `CompressionStage.LARGEST_UNCOMPRESSED_LENGTH`, 2,088,988
bytes with the pinned `zstd-jni`). A payload that decompresses to any other length is refused.

**G10. The TLS stage is configured strictly.** `TlsCryptoStage` uses TLS 1.3 only. `forInitiator`
refuses a trust manager that is not an `X509ExtendedTrustManager`, and sets endpoint identification
to `HTTPS` itself. `TlsCryptoStage` encrypts from the first byte. It offers no handover at a later
point in a connection, so every STARTTLS-style handover (G7) uses a `CryptoStage` of the
application's own, and its TLS handler is the application's configuration. A phase declared
`ENCRYPTED` cannot be entered on a channel without a TLS handler in front of the framing layer: that
move is refused with `AC3004`. The gate checks that the handler is there, not that its handshake has
completed.

**G11. A peer cannot fill the log through what Aether Connex writes.** This covers the lines that
Aether Connex writes itself; lines that Netty writes are under *Not guaranteed*.
- Refusals of a peer's protocol violations: at most 8 log lines per connection, and at most 100 per
  second per process.
- Refused connections: one line each, at most 100 per second per process, a budget separate from the
  one above.
- Reports of a blocked event loop: at most 20 per second per process.

### Not guaranteed, by design

- **No limit on connections or rate.** Aether Connex is a library. It does not limit the number of
  connections and does not count correct packets. Per connection, the bytes it holds are bounded
  (G4). The total is the number of connections times that bound, and the application controls the
  number. Volume from many connections, or a high rate of correct packets, is a brute-force attack
  (CNA rule 4.1.5).
- **No time limits, also in `Connex.server`.** Aether Connex does not close a silent or slow peer, and
  sets no login timeout and no idle timeout. This is a documented design decision and a documented
  default (CNA rule 4.1.3.4): a library cannot know the timing of the protocol it carries. What a slow
  or silent peer holds per connection is bounded by G4. The documentation page *Detect a silent peer*
  shows how to set time limits.
- **Documented defaults that are not secure on their own.** A phase is `SecurityLevel.PLAINTEXT` by
  default, and `Connex.server` has no limit on connections and no time limits. These defaults are
  deliberate and documented (CNA rule 4.1.3.4). With the default level, G7 still holds: a handover
  that the listener queues is refused, not passed. *What is on the application* says what to change.
- **No cryptography of our own.** TLS is Netty's `SslHandler` on the JDK or OpenSSL. We decide where
  encryption begins, not how it works. A flaw in the TLS implementation belongs to that project.
- **A late handover does not work.** A handover outside the ways G7 lets go ahead, and not bound as the
  end of G7 says, is refused with `AC3006`. An application that hands over late has its honest peers
  refused. That fails closed: it is documented behavior, not a vulnerability.
- **TLS outside `CryptoInstaller` and its check is not checked.** This covers a TLS handler that the
  application puts in front without `CryptoInstaller` and without the check of entry point 4, one
  added after `uninstall`, a TLS handler other than Netty's three, and a TLS handler that was taken
  out and replaced. Bytes that arrived in the clear reach such a handler unchecked.
- **Packets that wait when a connection ends.** In an offloaded phase that did not declare
  `withDeliveryAfterClose(true)`, a packet that still waits for its listener when the connection
  ends is skipped. This includes a packet that the peer sent right before it closed. A protocol that
  needs its last packet handled has the peer wait for an answer before it closes.
- **Values are not judged.** A packet that reaches a listener has the right form and arrived in the
  right phase. Aether Connex does not judge what its values mean.
- **Decoded size and CPU are proportional, not bounded beyond the limits.** A decoded packet can take
  several times its frame bytes on the heap (about 20 bytes per element of a composed codec). Frames
  held back cost heap for each frame, also an empty one, and their number is bounded through the byte
  limit of G4 (each counts at least one byte), not by a count of its own. Decoding and decompressing
  cost time in proportion to the bytes within the limits the application set. Growth in proportion to
  bounded input is not a vulnerability; a library codec that reserves memory past its declared maximum
  is one (G1).
- **Compression does not hide secrets.** A compressed packet that mixes a secret with text an
  attacker chose can reveal the secret through its length (CRIME, BREACH). Compressing is the
  application's choice.
- **Log lines that Aether Connex does not write.** Failures other than protocol violations, such as
  a connection reset by the peer, reach Netty's end of the pipeline, and Netty logs them, one entry
  with a stack trace per connection. The volume grows with the rate of connections (CNA rule 4.1.5).
- **`TranscriptBinding` and `ConnexChannel.prologueDigest` are no security guarantee.** They help an
  application tie what was exchanged before encryption to the TLS session, but this policy promises
  nothing for them. As their documentation says, they do not defeat a relay that terminates TLS
  separately with each end.
- **Failures of handlers we install are not rewritten.** A TLS handler's own exception type reaches
  the application unchanged. A wrong error family would be worse than a foreign type.
- **`close()` and a throwing listener are not barriers.** In a phase on the event loop, packets of a
  read in progress can still reach a listener after `close()` was called from another thread, after the
  peer reset the connection, or after `onClose` ran. A listener that throws does not stop the delivery
  of packets queued behind it. To refuse a peer, call `connection.close()` from the listener. Packets
  delivered this way are not a vulnerability; a defect in `close()` itself is a bug, fixed in a regular
  release.
- **`core.internal` is not enforced at run time.** There is no `module-info.java`. The rule is a
  promise and an ArchUnit test, and the README says so.

### What is on the application

- **Choose small limits.** `maxFrameLength`, `maxBytes`, `maxElements`, `maxEntries` and
  `maxUncompressedLength` are required. A limit set to the ceiling bounds nothing in practice. Set
  `withOffloadQueueLimit` and `maxPendingWriteBytes` if the defaults do not fit.
- **Limit connections and time.** Limit connections in total and per address, set a time limit for
  the login and for silence, and count correct packets where the protocol needs it.
- **Bound your own code.** A codec written by hand must pass a maximum to every `PacketBuffer` read
  and should be built from `aether-connex-codec`. Your own recursion, your own parsers, and your
  copies of decoded data are yours. Copying a decoded map into a `HashMap` with keys that collide
  costs what `HashMap` costs.
- **Do not block the event loop.** Listeners of `DispatchMode.EVENT_LOOP` run on it. Declare slow
  phases `ORDERED_OFFLOAD`. Give the slow calls in a listener a time limit of their own.
- **Phases before login.** Register only what a peer may send before it is authenticated. Keep
  `withDeliveryAfterClose(true)` to phases that a peer reaches after the login: such a phase keeps
  what waits for its listener, and the connection with it, in memory after the connection has ended,
  until the offload thread has handed it over.
- **STARTTLS-style protocols.** Make the handover through `CryptoInstaller`, or put your TLS handler
  at `PipelineSlots.ENCRYPTION_HANDOVER` and call `ConnexChannel.refusePlaintextPiggyBackedOnAHandover`
  on the event loop as its documentation shows. Declare the phase that follows the handover
  `ENCRYPTED`, and declare the transition into it. Do not start TLS with `uninstall` or with a TLS
  handler that you add in any other way.
- **Make the handover from the listener of the switch packet.** A handover must be made by the listener
  of the switch packet or queued by it before it returns (`execute`, `submit`, `lazyExecute`, or a
  future listener notified before it returns). Handovers made by other threads are not supported. Aether
  Connex refuses them, except one queued at the moment the listener of any packet of the connection is
  running, which it cannot tell apart from that listener's own handover and binds to that packet. The
  peer can time its packets so that a handover made by another thread, or by a timer, lands while the
  listener of one of its later packets is running, so for such a handover the refusal does not protect
  you. In an offloaded phase, a listener that needs an asynchronous result waits for it and queues the
  handover before it returns. Send the answer to the switch packet and make or queue the handover in the
  same listener; do not wait in a listener of the write's future, which is refused when the write
  completes after the listener returned.
- **Your TLS configuration.** Use a trust manager from a `TrustManagerFactory`. A trust manager you
  write yourself must check the host name, and what it trusts is your configuration. A TLS handler
  you build yourself (for example with `startTls=true`, or behind SNI) and the `CryptoStage` of a
  STARTTLS handover are your configuration.
- **Compression.** Begin compressing after the login, and do not compress a secret together with text
  a peer chose.
- **Your log.** If a peer may reset many connections, add a handler of your own at the end of the
  pipeline that handles `IOException`.
- **Keep Netty current.** The BOM pins Netty 4.2.22.Final. Do not resolve a Netty below
  4.2.17.Final: Aether Connex logs a warning at the first install if it finds one, but it does not
  refuse to run.

### How we classify reports

We follow the CVE Program's CNA rules (section 4.1) and the OpenSSF guide. A report is a vulnerability
if untrusted input breaks a guarantee above through a protected entry point. A bypass of a documented
limit or guarantee is a vulnerability, also when the attacker needs a certain timing or split of reads,
except where this section says otherwise (the end of G7).

| Vulnerability (in scope) | Not a vulnerability (bug, hardening or documented behavior) |
|---|---|
| A peer makes a bounded read, a library codec or a generated codec reserve memory past its maximum, or read a length without a bound (G1). | A maximum the application set too high. A codec written by hand that reads without a bound. |
| Nesting from a peer causes a `StackOverflowError` in a library codec or in `PacketTree` (G2). | Recursion in the application's own code. |
| A packet reaches a listener in a phase or direction that does not register it (G3). | A peer disconnected for an unregistered packet: that is the default policy. |
| One connection holds more frame bytes than G4 allows, or something of an ended connection stays reachable past G5. This includes a missing bound on any buffer a peer fills: CNA rule 4.1.5 allows a missing common defense to be a vulnerability (CWE-770). | Many connections, or a high rate of correct packets: brute-force volume attacks (CNA rule 4.1.5). Limiting them is the application's job. |
| — | A slow or silent peer, and the absence of a login or idle timeout, also in `Connex.server`: a documented design decision and default (CNA rule 4.1.3.4). What such a peer holds is bounded by G4. |
| A packet sent after the switch packet reaches a listener before a handover that G7 lets go ahead, or a handover that G7 refuses goes ahead. `uninstall` passes plaintext on in the case G8 refuses. | TLS started outside `CryptoInstaller` and its check, as listed under *Not guaranteed*. A late handover that is refused, also one in a listener of a write's future. A handover made by another thread or a timer and bound to the packet whose listener was running, also when the peer chose that timing (G7, *What is on the application*). |
| A frame decompresses past `maxUncompressedLength` (G9). | The CPU time of decompressing within the limits. A compression side channel in the application's protocol. |
| `TlsCryptoStage` accepts a plain `X509TrustManager` or a protocol other than TLS 1.3, or turns off endpoint identification. An `ENCRYPTED` phase is entered without a TLS handler (G10). | A trust manager, `CryptoStage` or TLS handler the application built itself. What `TranscriptBinding` and `prologueDigest` do not defeat (*Not guaranteed*). |
| A peer makes Aether Connex write more log lines than G11 allows. | Failures other than protocol violations that reach Netty's end of the pipeline, where Netty logs them, such as a stack trace for each reset connection. |
| The BOM of a supported release pins a Netty with a known vulnerability that reaches a protected entry point: we release with a fixed pin and reference the Netty CVE. | A vulnerability in Netty, the JDK, OpenSSL, `zstd-jni` or Aether Datafixers: tell that project. Updating a dependency is not a separate vulnerability of Aether Connex (CNA rule 4.1.11). A Netty below the floor that the application resolves: Aether Connex only warns about it. |
| A default value of Aether Connex makes one of the above exploitable (CNA rule 4.1.3). | A non-default setting that the application chose and the documentation explains, such as `withDeliveryAfterClose(true)` before a login (CNA rule 4.1.3.5). |
| A peer can make Aether Connex refuse or drop the connections or packets of other parties. | A failure that fails closed for the peer that caused it: an honest peer refused because of its own traffic or timing, or a packet of an honest peer lost on its own connection, such as a waiting packet skipped when the connection ends. It is a bug and goes into the next regular release. |
| — | A listener of the application that blocks the event loop. Offloading is the answer. |
| — | Modules of different versions used together: not supported (see *Scope*). |
| — | Application code that imports `core.internal`. Mistakes in documentation samples. Defects in `aether-connex-testkit` other than its integrity. Hardening suggestions (OpenSSF, step 2). |

If you are not sure, report privately. We decide, and we explain the decision.

---

## Supply chain

### Artifact integrity

Release artifacts published to Maven Central are **GPG signed** in the release pipeline. Every
published file is accompanied by its `.asc` signature.

```bash
gpg --verify aether-connex-api-0.1.0.jar.asc aether-connex-api-0.1.0.jar
```

An unsigned or unverifiable artifact claiming to be an official release **must not be trusted**.

### Signing keys

Aether Connex is signed with the same key as every other Aether project.

| | |
|---|---|
| Owner | `Splatgames.de Software CI Release Signing <release@splatgames.de>` |
| Fingerprint | `C6BE 25BF 2A46 39A6 7A49  1EBD 37B5 9B93 DC75 6EE8` |
| Key ID | `37B59B93DC756EE8` |
| Type | RSA 4096, created 2026-01-11, no expiry |

```bash
gpg --import KEYS        # or: gpg --keyserver keyserver.ubuntu.com --recv-keys 37B59B93DC756EE8
gpg --fingerprint 37B59B93DC756EE8
gpg --verify aether-connex-api-0.1.0.jar.asc aether-connex-api-0.1.0.jar
```

**Check the fingerprint against a source that is not this repository.** A file in a repository and
the signatures it validates can be replaced by the same person in the same push, so verifying one
against the other proves only that the two agree. `keyserver.ubuntu.com` is one of the keyservers
Maven Central validates a release against, and the same fingerprint is published by every other
Aether project.

Releases are signed by a key that belongs to the release pipeline rather than to a person. The
address on it is a role, not a mailbox a human reads; vulnerability reports go to
`security@splatgames.de`. Private key material is never committed to this repository.

### Reproducible builds

The build is reproducible: two clean builds of the same sources produce byte-identical jars, and CI
fails the run if they do not. You can rebuild a release from its tag and compare hashes with what
Maven Central serves.

### Automated scanning

- **Dependency Review** — flags a dependency change in a pull request: a transitive dependency with
  a known vulnerability, and a license that does not fit the project.
- **Dependabot** — Maven and GitHub Actions updates.
- **Jazzer** — the committed corpus replays on every build; new input is generated nightly.

### Netty version

The build refuses a Netty below 4.2.17.Final, and the BOM pins 4.2.22.Final. At run time Aether
Connex only warns when it finds a lower version (see *What is on the application*).

---

## Reporting a Vulnerability

Report privately, in one of two ways. Do **not** open a public issue: it shows the hole to everyone
before a fix exists.

- **GitHub Security Advisories** — the normal way. **Report a vulnerability** in the Security tab of
  this repository opens a private advisory:
  https://github.com/aether-framework/aether-connex/security/advisories/new
- **Email** — `security@splatgames.de`, for any product of Splatgames.de Software. To keep it
  confidential, encrypt it (see [Encrypted reports](#encrypted-reports)).

Include the version, which transport and which optional modules were in play, a minimal reproducer
if you have one — a frame as bytes is ideal — and what you believe the impact is.

Reports in English or German are welcome.

### Encrypted reports

A private advisory on GitHub stays the simplest way. If you write by mail, encrypt your report to
the security key:

| | |
|---|---|
| Owner | `Splatgames.de Software Security <security@splatgames.de>` |
| Fingerprint | `434C 19CE 0F88 D389 4802  9384 5A84 3365 F071 7052` |
| Download | https://software.splatgames.de/security/keys/splatgames-security.asc, or from [keys.openpgp.org](https://keys.openpgp.org/search?q=434C19CE0F88D389480293845A843365F0717052) |

Before you trust a downloaded key, compare its fingerprint with the one on the
[security policy](https://software.splatgames.de/security/policy/) page. The release signing key
above only signs releases and is not meant for encrypting reports.

### Response times

We confirm your report and release a fix within these times, by severity.

| Severity                 | Acknowledgment | Fix timeline |
|--------------------------|----------------|--------------|
| Critical (CVSS 9.0-10.0) | 24 hours       | 72 hours     |
| High (CVSS 7.0-8.9)      | 48 hours       | 14 days      |
| Medium (CVSS 4.0-6.9)    | 48 hours       | 30 days      |
| Low (CVSS 0.1-3.9)       | 72 hours       | Next release |

### Disclosure process

1. You report privately.
2. We confirm within the time above, check the issue and agree on a fix timeline with you.
3. A release closes the hole.
4. We publish an advisory on GitHub. It also appears under
   [Security notices](https://software.splatgames.de/security/), with its CVE ID once one is
   assigned, and names you as the finder if you want to be named.

We follow coordinated disclosure and do not publish before a fix is available, unless the issue is
already public. Our advisory texts may be freely reused.

---

## Security Audits

Audits are welcome.

- Write to `security@splatgames.de` before you start.
- Follow responsible disclosure.
- Researchers are credited with their permission.

---

Thank you for helping keep **Aether Connex** secure.
