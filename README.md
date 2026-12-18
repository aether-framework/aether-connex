# Aether Connex

<div align="center">

<h1>Aether Connex</h1>

<p><strong>A general-purpose protocol framework on Netty. A connection is in one phase at a time,
and a packet that does not belong there never reaches your code.</strong></p>

<p>
  <a href="https://central.sonatype.com/artifact/de.splatgames.aether.connex/aether-connex-api"><img src="https://img.shields.io/maven-central/v/de.splatgames.aether.connex/aether-connex-api?label=Maven%20Central&color=7A5CFF" alt="Maven Central"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache%202.0-blue.svg" alt="License: Apache 2.0"></a>
  <a href="https://openjdk.org/projects/jdk/25/"><img src="https://img.shields.io/badge/Java-25%2B-orange" alt="Java 25+"></a>
  <a href="https://github.com/aether-framework/aether-connex/actions/workflows/build.yml"><img src="https://github.com/aether-framework/aether-connex/actions/workflows/build.yml/badge.svg" alt="Build"></a>
  <a href="https://software.splatgames.de/docs/aether-connex/"><img src="https://img.shields.io/badge/docs-software.splatgames.de-7A5CFF" alt="Documentation"></a>
</p>

</div>

## Overview

A connection is not a stream of interchangeable messages. It has a life: something arrives, is
authenticated, is configured, and only then does it do the thing it connected for. Most frameworks
leave that shape in your head and give you one flat table of message types.

Aether Connex puts it in the table instead. Packets are registered **per phase and per direction**,
so a packet arriving in a phase where it is not registered is not delivered at all — not delivered
to a listener that then checks, simply not delivered. What happens instead is a policy you choose,
and closing the connection is the default.

Everything else follows from that one decision: where encryption begins is a place in a
connection's life rather than a mode, offloading is opt-in per phase, and every length-bearing read
takes its maximum as a required argument because a length field is attacker-controlled input
driving an allocation.

## 📋 Table of Contents

- [Why Aether Connex](#-why-aether-connex)
- [Quick Start](#-quick-start)
- [Installation](#-installation)
- [Key Concepts](#-key-concepts)
- [Three Ways to Declare a Packet](#-three-ways-to-declare-a-packet)
- [Modules](#-modules)
- [Cookbook](#-cookbook)
- [Testing a Protocol](#-testing-a-protocol)
- [Diagnostics](#-diagnostics)
- [Documentation](#-documentation)
- [Building from Source](#-building-from-source)
- [Project Status](#-project-status)
- [What This Project Will Not Do](#-what-this-project-will-not-do)
- [Contributing](#-contributing)
- [Security](#-security)
- [License](#-license)

## ✨ Why Aether Connex

- **🔀 A phase is a question answered once.** *"Is this message allowed right now?"* is answered by
  the registration table, not by a check at the top of every handler. The first time somebody
  forgets that check, an unauthenticated peer sends a message that only makes sense after
  authentication. Here there is nothing to forget.
- **🧭 Direction is part of the registration.** A packet a client sends and a packet a server sends
  are different packets even when they carry the same fields. A table that does not say which end
  may send what will happily let a client claim it is the server.
- **📏 Every limit is a required argument.** There is no `readString()` without a maximum and no
  convenience overload that supplies one. Netty's 2026 vulnerabilities were, without exception,
  resource bugs in codecs rather than cryptographic ones — missing bounds, unbounded reassembly, an
  allocation limit silently ignored.
- **🔐 No cryptography of our own.** TLS 1.3 through Netty's SSL handler. This framework decides
  *where* in a connection's life encryption begins, never *how* it works. The API requires an
  `X509ExtendedTrustManager` and rejects a plain `X509TrustManager`, because on Java 25 the OpenSSL
  path lost hostname verification for those.
- **🧵 You never receive a `ChannelHandlerContext`.** Using one from the wrong thread is among the
  most common Netty mistakes, and the way to prevent it is to not hand it over.
- **🩺 One catalog, one number.** 75 numbered `AC####` diagnostics, each declared once and read
  from one place, so *"why was my packet dropped"* is answerable from a token in a log line rather
  than by reading prose.
- **✍️ Three ways to declare a packet, one rendering.** By hand, from annotations, or from a schema
  file — and the last two reach the same renderer, so they cannot drift.

## 🚀 Quick Start

### 1. Add the dependency

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>de.splatgames.aether.connex</groupId>
            <artifactId>aether-connex-bom</artifactId>
            <version>0.1.0</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>de.splatgames.aether.connex</groupId>
        <artifactId>aether-connex-core</artifactId>
    </dependency>
</dependencies>
```

### 2. Declare the protocol

This is not a description of a working exchange. It is the working exchange: the block below is the
body of `HelloProtocol.protocol()`, and a test in `aether-connex-examples` compares this file
against that method so the two cannot drift.

One phase, one packet in each direction:

```java
return new PacketRegistry()
        .declarePhase(LOGIN)
        .declareInitialPhase(LOGIN)
        .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                AcceptorBoundHelloPacket.class, AcceptorBoundHelloListener.class,
                AcceptorBoundHelloCodec.HELLO_CODEC)
        .register(LOGIN, PacketDirection.TO_INITIATOR, GREETING_ID,
                InitiatorBoundGreetingPacket.class, InitiatorBoundGreetingListener.class,
                InitiatorBoundGreetingCodec.CODEC)
        .build();
```

### 3. Run both ends

The example itself is run by `HelloOverALocalChannelTest` and `HelloOverAnEmbeddedChannelTest` on
every build:

```java
Protocol protocol = HelloProtocol.protocol();
InetSocketAddress local = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
BlockingQueue<InitiatorBoundGreetingPacket> answer = new ArrayBlockingQueue<>(1);
InitiatorBoundGreetingPacket closed = new InitiatorBoundGreetingPacket("");

try (Connex.Server server = Connex.server(protocol, local, HelloProtocol.MAX_FRAME_LENGTH,
        HelloProtocol.acceptorListeners())) {
    Connection connection = Connex.client(protocol, server.localAddress(), HelloProtocol.MAX_FRAME_LENGTH,
            HelloProtocol.initiatorListeners(answer::offer));
    connection.onClose(ended -> answer.offer(closed));
    try {
        connection.send(new AcceptorBoundHelloPacket(name));
        InitiatorBoundGreetingPacket greeting = answer.poll(10, TimeUnit.SECONDS);
        if (greeting == null) {
            throw new TimeoutException("No greeting arrived within ten seconds.");
        }
        if (greeting == closed) {
            throw new IOException("The connection closed before a greeting arrived.");
        }
        System.out.println(greeting.text());   // Hello, ada! for a name of "ada"
    } finally {
        connection.close();
    }
}
```

Three things in that block are worth naming, because they are the ones people are surprised by.

The wait ends on **one of three** outcomes and never on none of them: the greeting arrives, the
connection closes without one — which is how a peer that refuses the hello answers — or ten seconds
pass. A wait that only handles the first hangs forever against a peer that hung up.

`MAX_FRAME_LENGTH` is not decoration. It is the bound on what one connection will hold for a single
frame, and it is a required argument because a length field is attacker-controlled input driving an
allocation.

You never receive a `ChannelHandlerContext`.

➡️ The long version, with everything explained:
**[Getting started](https://software.splatgames.de/docs/aether-connex/latest/getting-started.html)**.

## 📦 Installation

The BOM keeps every Aether Connex version in one place. Import it, then declare artifacts without a
`<version>`:

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>de.splatgames.aether.connex</groupId>
            <artifactId>aether-connex-bom</artifactId>
            <version>0.1.0</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

<details>
<summary>Gradle (Kotlin / Groovy)</summary>

```kotlin
dependencies {
    implementation(platform("de.splatgames.aether.connex:aether-connex-bom:0.1.0"))
    implementation("de.splatgames.aether.connex:aether-connex-core")
    testImplementation("de.splatgames.aether.connex:aether-connex-testkit")
}
```

```groovy
dependencies {
    implementation platform('de.splatgames.aether.connex:aether-connex-bom:0.1.0')
    implementation 'de.splatgames.aether.connex:aether-connex-core'
    testImplementation 'de.splatgames.aether.connex:aether-connex-testkit'
}
```

</details>

Requires **JDK 25** and, to build from source, **Maven 3.9**. The enforcer stops the build on
anything older, and on a Netty below the version floor the API's trust-manager requirement depends
on.

## 🔑 Key Concepts

| Concept | What it is |
|---|---|
| **Phase** | Where a connection is in its life. A connection is in exactly one at a time |
| **Direction** | Which end may send a packet — `TO_ACCEPTOR` or `TO_INITIATOR`. Part of every registration |
| **Protocol** | The frozen table of phases, transitions and registrations, built once and shared by every connection |
| **Packet** | What travels. It writes itself and dispatches itself to a listener |
| **Codec** | The read half. Written by hand, generated from annotations, or generated from a schema |
| **Listener** | Your code. One method per packet of a phase and direction |
| **Connection** | What you hold: send, change phase, read attributes, register a close listener |
| **Phase attributes** | The policy for an unexpected packet, the security level a phase requires, and whether it offloads |
| **Diagnostic** | One numbered `AC####` code, one explanation, one place it is raised from |

**A phase change is a decision, not a hint.** `Connection.enterPhase` moves a connection; from that
moment its table is a different table. That is why a listener of an *offloaded* phase may not make
that move where it stands — its packets are being handled off the event loop, and a table swapped
under a queue of in-flight packets is a race. Such a listener asks for the change instead, with
`Connection.requestPhase`, and the move happens on the connection's own loop in stream position.

**Offloading is opt-in per phase.** Handlers run on the event loop and must not block; a phase that
declares `ORDERED_OFFLOAD` gets its packets handled on a thread of their own, in order, per
connection. What that costs depends on whether the connection's thread has gone idle and parked
between packets, or its backlog is growing faster than one thread drains it — two regimes orders of
magnitude apart. `OffloadCostDriver` measures both and is the only place the numbers live; re-run it
rather than quoting either into a new context.

**Encryption is a place in a connection's life.** What that costs you to know: bytes a peer
coalesced onto the packet that triggered the handover are refused rather than treated as though they
had arrived inside the encrypted channel, because appending plaintext ahead of a handshake is a
published attack rather than a hypothetical one.

## ✍️ Three Ways to Declare a Packet

| Way | You write | Generated | Use it when |
|---|---|---|---|
| **By hand** | The packet and its `Codec` | Nothing | The read is not a list of fields — a union, a bitset, a legacy layout |
| **From annotations** | The packet as a record, with `@Wire` / `@Element` on its components | The codec, beside the packet | The packet *is* a list of fields, which is most of them |
| **From a schema** | A `.connex` file | The codec, from text nothing compiles | The protocol is described somewhere before it is written in Java |

The last two reach the same renderer. That is not a comparison anybody runs — it is the absence of
a second renderer to disagree with.

## 📦 Modules

Fourteen Maven modules. Eleven are published, with their parent pom; three exist to test and measure the other eleven and
are never deployed.

| Artifact | What it is | You depend on it |
|---|---|---|
| [`aether-connex-bom`](aether-connex-bom) | Bill of materials for every artifact below | **Yes** — imported |
| [`aether-connex-api`](aether-connex-api) | What you call and implement: packets, codecs, registry, connection, diagnostics | **Yes** |
| [`aether-connex-codec`](aether-connex-codec) | Codec combinators for hand-written reads | Optional |
| [`aether-connex-core`](aether-connex-core) | The framing, the dispatch, the phase machine, the pipeline install | **Yes** |
| [`aether-connex-transport-platform`](aether-connex-transport-platform) | `io_uring`, `epoll` and `kqueue`, selected at runtime by what the kernel can actually run | Optional |
| [`aether-connex-crypto`](aether-connex-crypto) | Where TLS begins in a connection's life. Netty's `SslHandler` does the rest | Optional |
| [`aether-connex-compression`](aether-connex-compression) | Compression as a phase-scoped stage, with one shared limit | Optional |
| [`aether-connex-migration`](aether-connex-migration) | The SPI for migrating a packet across protocol versions | Optional |
| [`aether-connex-migration-datafixers`](aether-connex-migration-datafixers) | That SPI, backed by [Aether Datafixers](https://github.com/aether-framework/aether-datafixers) | Optional |
| [`aether-connex-apt`](aether-connex-apt) | The annotation processor and the schema language | **Yes** — `provided` |
| [`aether-connex-testkit`](aether-connex-testkit) | Both ends of a protocol in one thread, or over loopback | **Yes** — `test` scope |
| [`aether-connex-architecture-tests`](aether-connex-architecture-tests) | Boundaries, conventions and catalog rules read out of the source | Never — not published |
| [`aether-connex-examples`](aether-connex-examples) | Compiled, run and pinned examples, including the one in this README | Never — not published |
| [`aether-connex-benchmarks`](aether-connex-benchmarks) | JMH harnesses and the allocation budgets they hold | Never — not published |

## 📖 Cookbook

Every entry points at code that is compiled and run by this repository's own build. None of it is
written out here, because a snippet in a README is a snippet nobody compiles.

| I want to… | Look at | What it shows |
| --- | --- | --- |
| define a protocol by hand | `examples/hello/HelloProtocol` | one phase, two directions, two packets, and where the codecs come from |
| write a packet and its codec by hand | `examples/hello/codec/AcceptorBoundHelloCodec` | the read half written out, and the four properties its test holds it to |
| let a codec be generated from annotations | `apt` module's `PacketProcessor` | `@PacketType` and `@Wire` on a record, and what each refusal means |
| let a codec be generated from a schema file | `examples/roster/roster.connex` | the third declaration path — a schema, the codec generated from it, and a round trip through the compiled result |
| soften a listener interface | `@ListenerAdapter` | an adapter with empty bodies, and the strictness you give up by extending it |
| test a protocol without a socket | `testkit`'s `EmbeddedProtocolTest` | both ends in one thread, no bind, no connect |
| test one over a real socket | `testkit`'s `SocketProtocolTest` | the same conversation, over loopback |
| start TLS | `crypto`'s `TlsCryptoStage` | TLS from the first byte. It deliberately does not start TLS partway through a connection; the reason is on the method |
| find out why a connection is behaving oddly | `ConnexChannel.describe(Connection)` | the phase, what that phase declares, and whether this connection differs from it |

## 🧪 Testing a Protocol

The testkit runs both ends of a real protocol without a network, or over loopback when you want the
socket in the picture. Same conversation, same assertions, two tiers.

| Tier | What it does | What it costs |
|---|---|---|
| `EmbeddedProtocolTest` | Both ends in one thread, no bind, no connect | Nothing to clean up, nothing to flake |
| `SocketProtocolTest` | The same conversation over a loopback socket | A real event loop, a real handshake |

Netty's leak detector runs at `PARANOID` for the whole suite, so a buffer this framework forgot to
release fails the build rather than a later one.

## 🩺 Diagnostics

Every refusal carries a number, and a number means one thing. 75 codes, banded by what they are
about:

| Band | What it covers | Example |
|---|---|---|
| `AC1000`–`AC1999` | Defining and building a protocol | `AC1020` the packet id this framework keeps for itself |
| `AC2000`–`AC2999` | Framing, buffers and codecs | `AC2011` a frame longer than the limit this install was given |
| `AC3000`–`AC3999` | Phases, compression and encryption | `AC3006` plaintext piggy-backed on an encryption handover |
| `AC4000`–`AC4999` | Dispatch | a packet arriving where it is not registered |
| `AC5000`–`AC5999` | The annotation processor and the schema language | `AC5025` a component type the generated codec cannot see |
| `AC6000`+ | Migration | a packet with no path from the version it arrived as |

A mistake this framework can find at compile time and at run time is reported under **one** number
in both places, so a search lands on one explanation. Two of them are shared with the annotation
processor for exactly that reason.

## 📚 Documentation

The full documentation site lives at
**[software.splatgames.de/docs/aether-connex](https://software.splatgames.de/docs/aether-connex/)**.

| Section | What is in it |
|---|---|
| [Getting started](https://software.splatgames.de/docs/aether-connex/latest/getting-started.html) | From an empty pom to two ends exchanging a packet |
| [Concepts](https://software.splatgames.de/docs/aether-connex/latest/concepts.html) | Phases, directions, the event loop, where encryption begins |
| [Guides](https://software.splatgames.de/docs/aether-connex/latest/guides.html) | One task per page, with the whole configuration it needs |
| [Reference](https://software.splatgames.de/docs/aether-connex/latest/reference.html) | Every annotation, schema keyword and `AC####` code |
| [Contributing](https://software.splatgames.de/docs/aether-connex/latest/contributing.html) | The repository, the build, the standards |

Every published type carries JavaDoc with a compiling example, and the JavaDoc build runs with
doclint and fails on warnings — it is the only gate that resolves a `{@link}`.

## 🔨 Building from Source

```bash
git clone https://github.com/aether-framework/aether-connex.git
cd aether-connex
mvn -B -ntp clean verify
```

JDK 25 and Maven 3.9 or newer. `verify` is the whole gate:

| Gate | Phase | Catches |
| --- | --- | --- |
| `maven-enforcer-plugin` | validate | banned dependencies, the Netty version floor, the environment |
| Checkstyle | validate | formatting, unused imports, non-ASCII text — main *and* test sources |
| ArchUnit | test | boundaries expressed in source rather than in coordinates |
| Jazzer regression | test | an input that once crashed a codec, replayed from the committed corpus |
| Javadoc + doclint | verify | broken references, malformed documentation |

Over 2 000 tests run in that gate. CI additionally builds on Linux, Windows and macOS, on the
current JDK and the next one, and proves the build is reproducible by comparing two clean builds.
The fuzzer generates new input nightly rather than on every build, and the benchmarks assert their
allocation budgets nightly for the same reason.

## 🧭 Project Status

**0.1.0 is the first release.** The framework is complete and heavily tested; the shape of the
public API is what `aether-connex-api` describes. A few things are worth knowing before you commit
to it:

- **`0.x` permits a breaking change and does not license one.** Every break needs an answer to
  *"what does the user gain that justifies the rework"*, and *"it reads better"* is not one. Breaks
  are collected into a single minor release and documented with their migration path in
  [CHANGELOG.md](CHANGELOG.md).
- **`core.internal` is a promise plus a test, not a wall.** There is no `module-info.java`, so
  nothing at run time stops a caller importing an internal type. That trade was made deliberately,
  and the answer to a boundary that keeps being crossed is a better test rather than a descriptor.
- **The offload figures are measured, not published.** Two regimes, orders of magnitude apart.
  `OffloadCostDriver` is the only place they live.

## 🚫 What This Project Will Not Do

Stated because the absences are deliberate and each one has cost somebody a search.

- **No cryptographic primitives, handshakes or nonce management.** TLS 1.3 through Netty's SSL
  handler. The API requires an `X509ExtendedTrustManager` and rejects a plain `X509TrustManager`.
- **No `readString()` without a maximum**, and no convenience overload that supplies one.
- **No `module-info.java`.** The boundaries are Maven modules, the enforcer and ArchUnit.
- **No rewriting of a failure raised by a handler this framework installed for you.** A TLS handler
  that refuses a read says so in its own type, and that type reaches you unchanged. This framework
  adds a code of its own only to what it decided itself — bytes it read and identified as packets.
- **No `ChannelHandlerContext` handed to application code.**

## 🤝 Contributing

Contributions are welcome — code, tests, documentation, or a reproducer that turns a vague report
into a fixable one.

Start with **[CONTRIBUTING.md](CONTRIBUTING.md)**: what to install, the one command that has to stay
green, and the rules the build enforces rather than trusting to review. Commits are signed off under
the [DCO](DCO), and AI-assisted work is welcome under [AI_USAGE.md](AI_USAGE.md).

Everyone taking part follows the [Code of Conduct](CODE_OF_CONDUCT.md).

## 🔒 Security

Aether Connex parses input a peer controls. The [security policy](SECURITY.md) says what the
framework guarantees about that, what it deliberately leaves to Netty and to the JDK, and what stays
your responsibility.

Report vulnerabilities **privately** —
[GitHub Security Advisories](https://github.com/aether-framework/aether-connex/security/advisories/new)
or `security@splatgames.de`. Never in a public issue.

## 📄 License

Released under the [Apache License 2.0](LICENSE).

Copyright (c) 2026 [Splatgames.de Software](https://software.splatgames.de) and Contributors.

Minecraft's `net.minecraft.server` networking is the ancestor of this design, not its subject.
