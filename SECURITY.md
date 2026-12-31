# Security Policy

Aether Connex parses input a peer controls. Every byte a codec reads arrived over a socket from
somebody who may be hostile, and the first thing that happens to a frame is that a length field
somebody else chose decides how much memory this process allocates. That is the whole shape of the
threat, and this policy says what the framework does about it, what it deliberately leaves to Netty
and to the JDK, and what stays yours.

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

### What the framework does on your behalf

**Every length-bearing read is bounded, and the bound is a required argument.** There is no
`readString()` without a maximum and no convenience overload that supplies one. A read that would
exceed its maximum raises a `ProtocolViolationException` carrying a numbered code, before the
allocation happens rather than after it.

Netty's 2026 vulnerabilities were, without exception, resource bugs in codecs rather than
cryptographic ones — missing bounds, unbounded reassembly, an allocation limit silently ignored, an
infinite loop on malformed input. That is the real threat distribution for this kind of code, and
it is why the limit is a parameter you cannot forget rather than a setting you can miss.

**One shared limit, not one per codec.** Compression and framing limits live in a single layer. The
alternative is three codecs enforcing a limit and a fourth that forgot.

**A packet that does not belong is never delivered.** Packets are registered per phase and per
direction. A packet arriving in a phase where it is not registered does not reach application code
at all — not delivered to a listener that then checks, simply not delivered. What happens instead is
a policy you choose, and closing the connection is the default. An unauthenticated peer cannot send
a message that only makes sense after authentication, because there is no handler-level check to
forget.

**Plaintext coalesced onto an encryption handover is refused.** A late handover binds its switch
point to a packet. A peer that sends that packet and keeps sending puts the rest on the wire before
anything is protecting the channel. A handover made through `CryptoInstaller` in a phase that is
read in the clear is therefore accepted only where it is bound to a packet, and then no packet the
peer sent behind that packet reaches a listener: those bytes go to the handler the handover
installed, or the handover refuses them with `AC3006`, discards them undelivered and latches the
framing layer into its refused state. A handover is bound to a packet in three cases:

- **It is made while the packet is handled on the event loop:** in the listener of the packet, in a
  phase on the event loop, or in the callback of `UnexpectedPacketPolicy.custom` for it. What the
  peer sent behind the packet has then not been passed on. This holds in every plaintext phase.
- **It is queued on the event loop before that listener or callback returns, in a plaintext phase
  with a declared transition into a phase declared `ENCRYPTED`:** with `execute`, `submit` or
  `lazyExecute`, or in a future listener notified on the event loop before the listener returns.
  In such a phase the connection stops reading behind a packet until the event loop has run what
  was queued while the listener of that packet ran, in either dispatch mode, and what arrived
  meanwhile is held back. The order of the event loop's queue decides what belongs to that
  listener call: the pause ends with a task that is queued the moment the listener returns, so
  everything queued later runs behind it; and a task that already waited when the listener was
  called, or when an offloaded listener was entered, is not counted either. The phase that must declare the transition is the one the
  connection is in when the listener returns: the phase the packet arrived in, or a phase the
  listener entered or asked for before it returned. A listener of an offloaded phase cannot enter a
  phase itself; it asks for it with `requestPhase` or `sendAndRequestPhase`. From the moment of such
  a call for a phase with the declaration, whichever thread makes it, packets that still wait for
  the offload thread are no longer handed to their listener and frames the event loop reads are
  held back, until the move is made and the event loop has run what was queued behind it. The
  packets taken back are judged like the frames held back. Such a call binds a handover queued
  behind the move only when it is made while a listener of the connection is running and the move
  is made; a call made while no listener runs, and a move that is declined, hold back the same way
  but bind no handover to a packet. A task that the listener of an offloaded phase set with
  `schedule` and that runs while that listener is still running counts as queued before the
  listener returned.
- **It is made before the connection has handled any packet.**

Every other handover in a phase read in the clear is refused with `AC3006`, whether or not the peer
sent anything behind the switch packet. That is a handover made after the listener returned without
having queued it: from a callback, from a task queued with `schedule` or with
`executeAfterEventLoopIteration`, from another thread - also after it asked for the phase with
`requestPhase` or `sendAndRequestPhase` while no listener ran -, or from a future listener notified
later.
Such a handover is refused also when it runs while the connection has paused behind a later
packet. It is also a handover that is queued, not made in the listener,
in a plaintext phase none of whose declared transitions leads into a phase declared `ENCRYPTED`,
and one that a task makes after it moved the connection out of such a phase itself, also out of an
offloaded phase. Nothing is held
back for such a handover, so what the peer sent before it was handled as packets of the plaintext
phase; the connection is closed and does not go on into TLS behind them. The framework also logs a
warning with the code `AC3006` the first time a handover is made out of a phase without the
declaration, once per protocol and phase, and for the task once per protocol and pair of phases.
In an offloaded phase, wait for an asynchronous result inside the listener and queue the handover
before returning.

A handover must be made by the listener of the switch packet or queued by it before it returns
(`execute`, `submit`, `lazyExecute`, or a future listener notified before it returns). Handovers
made by other threads are not supported. Connex refuses them, except one queued at the moment
another packet's listener is running, which Connex cannot tell apart from that listener's own
handover and binds to that packet. The peer can time its packets so that a handover made by
another thread, or by a timer, lands while the listener of one of its later packets is running, so
for such a handover the refusal does not protect the application. Make the handover in the listener
of the switch packet, or in a task that listener queues before it returns.

A queued handover also refuses packets the peer bundled ahead of the switch packet in the same
read, as in 0.1.1; only a handover made in the listener of the switch packet itself accepts them,
whether that listener runs during the read or, because the packet was held back behind an earlier
one, after it.

Leaving the framework with `uninstall` is no way to start TLS: an uninstall that finds Netty's
`SslHandler`, `SniHandler` or `OptionalSslHandler` in front of the framing layer while bytes are
still waiting or held back refuses the connection with `AC3006` rather than pass those bytes on
behind it, unless the connection reads through TLS. It reads through TLS if a handover put the
handler there, or if one of those three handlers was in front of the framing layer at the install
and the first bytes the framing layer read reached it behind an `SslHandler` or a `SniHandler`.
With an `OptionalSslHandler` at the install, that is a peer that started TLS; a peer that did not
is read in the clear, and the uninstall refuses. TLS that the application starts without
`CryptoInstaller` is not covered by any of this; see *What is on you*.

This is
the family of attacks in which a third party appends its own commands ahead of the switch and has
them treated as though they had arrived inside the protected channel — the 2021 *NO STARTTLS*
family, and CVE-2011-0411 before it.

**The trust manager is checked, not assumed.** The API requires an `X509ExtendedTrustManager` and
rejects a plain `X509TrustManager`. On Java 25 the OpenSSL path lost hostname verification for the
latter (GHSA-p85m-gvr3-788c), which is also why the enforcer sets a Netty version floor rather than
accepting whatever a consumer's build resolves.

**A fuzzer replays what once broke.** An input that crashed a codec is committed to a corpus and
replayed on every build, so a crash found once stays found. New input is generated nightly.

### What this framework deliberately does not do

**It writes no cryptography.** No primitives, no handshakes, no nonce management. TLS 1.3 through
Netty's `SslHandler` is the path, and what this framework decides is *where* in a connection's life
encryption begins — never *how* it works. A vulnerability in the TLS implementation is Netty's or
the JDK's, and the version floor exists so that a fix in either reaches you.

**It does not rewrite a failure raised by a handler it installed for you.** A TLS handler that
refuses a read says so in its own type, and that type reaches you unchanged. Turning it into a
violation of ours would assert something about bytes this framework never read, and the same handler
fails for reasons that are nobody's misbehavior — an expired certificate on your own side among
them. A wrong error family is worse than a foreign type.

### What is on you

- **The maximums you choose.** The framework makes you state a bound; it cannot know which one is
  right for your protocol. A maximum set to the ceiling is a bound in name only.
- **Not blocking the event loop.** Handlers run on it. A listener that blocks stops every connection
  that loop serves, which is a denial of service you built. Offloading is opt-in per phase and is a
  decision rather than a default, because of what the handover costs.
- **The `TrustManager` and the `SslContext` you supply.** The framework requires the stronger type;
  what that type actually trusts is your configuration.
- **`core.internal` is a promise plus a test, not a wall.** There is no `module-info.java`, so
  nothing at run time stops your code — or a dependency's — importing an internal type. That trade
  was made deliberately and is stated in the README.
- **Starting TLS through `CryptoInstaller`.** The handover checks are made by the handover of
  `CryptoInstaller`, and by nothing else. A TLS handler the application puts into the pipeline
  itself is not a handover the framework is told of, so it cannot bind it to a packet: bytes that
  arrived in the clear before that handler can reach the listeners, or the handlers behind the
  framework's own, as though they had come through it. That holds for a TLS handler put in front
  of the framing layer without `CryptoInstaller`, for one added after `ConnexChannel.uninstall`,
  for a TLS handler of a type other than Netty's `SslHandler`, `SniHandler` or `OptionalSslHandler`
  in front of the framing layer at an `uninstall`, and for a connection that read through TLS at
  first and whose TLS handler was taken out and replaced later.
- **Making the handover from the listener of the switch packet.** A handover must be made by the
  listener of the switch packet or queued by it before it returns (`execute`, `submit`,
  `lazyExecute`, or a future listener notified before it returns). Handovers made by other threads
  are not supported. Connex refuses them, except one queued at the moment another packet's listener
  is running, which Connex cannot tell apart from that listener's own handover and binds to that
  packet. The peer can time its packets so that a handover made by another thread, or by a timer,
  lands while the listener of one of its later packets is running, so for such a handover the
  refusal does not protect you. Make the handover in the listener of the switch packet, or in a
  task that listener queues before it returns. In an offloaded phase, a listener that needs an
  asynchronous result waits for it and queues the handover before it returns.
- **Delivery after close, and listeners that never return.** A phase declared with
  `PhaseAttributes.withDeliveryAfterClose(true)` keeps the packets that wait for its listener, and
  the connection with them, in memory after the connection has ended, until the offload thread has
  handed them over. One connection keeps at most its offload queue limit this way; nothing bounds
  the sum over the connections that come and go while the thread is busy. Do not declare it for a
  phase that peers reach before they are authenticated. A listener of an offloaded phase that never
  returns keeps its thread, and what waits for that thread, for good.
- **Your own codecs.** A hand-written codec that reads without a bound is outside every guarantee
  above. `aether-connex-codec` gives you combinators that carry theirs.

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

## Out of scope

These are documented behavior rather than vulnerabilities:

- **A maximum you set too high.** The framework requires a bound and enforces the one you gave it.
- **A hand-written codec of yours that reads without a bound.**
- **A listener of yours that blocks the event loop.** Handlers run on it; that is documented, and
  offloading is the answer.
- **Application code importing a `core.internal` type.** There is no `module-info.java`; the README
  says so.
- **A peer being disconnected for sending a packet its phase does not register.** That is the
  default policy doing its job.
- **Plaintext handled around a TLS handler you installed without `CryptoInstaller`.** The framework
  binds a handover to a packet only where it makes the handover. The cases are listed under *What
  is on you*.
- **A handover made by a thread other than the one the listener of the switch packet runs on.** It
  is not supported; see *What is on you*.
- **A vulnerability in Netty, the JDK's TLS stack, or a `TrustManager` you supplied.** Report those
  to their own projects; if a version floor here would have prevented it, that part *is* ours.

A way to make a bounded read allocate past its maximum, to have a packet delivered in a phase that
does not register it, to have a packet the peer sent behind the packet a handover through
`CryptoInstaller` is bound to delivered to a listener or treated as decrypted, to have such a
handover accepted where the section above says it is refused, or to leak a buffer per frame **is**
in scope.

---

## Security Audits

Audits are welcome.

- Write to `security@splatgames.de` before you start.
- Follow responsible disclosure.
- Researchers are credited with their permission.

---

Thank you for helping keep **Aether Connex** secure.
