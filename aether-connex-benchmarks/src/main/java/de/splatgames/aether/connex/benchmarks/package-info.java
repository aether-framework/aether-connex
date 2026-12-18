/**
 * The harnesses that measure this framework, and the machine the figures recorded in them were read
 * on.
 *
 * <p>Two kinds of file live here, and they differ in what they can be gated on rather than in what
 * they measure. A benchmark frames the thing it measures as one repeatable operation, hands it to
 * JMH and compares the result against a budget written down beside it, so it fails by throwing:
 * {@link de.splatgames.aether.connex.benchmarks.CodecBenchmark},
 * {@link de.splatgames.aether.connex.benchmarks.DispatchBenchmark} and
 * {@link de.splatgames.aether.connex.benchmarks.NettyBaselineBenchmark} are those. A driver measures
 * something no single operation can stand for - a round trip over a real socket, the cost of handing
 * a packet to another thread - and reports rather than gates, because a figure that depends on how
 * busy the machine was is a figure a gate would fail on the weather.
 *
 * <p>Nothing in this package runs during {@code mvn verify}. The module is compiled on every build,
 * so that a harness which has stopped compiling against the code it measures is noticed the day it
 * happens, and every file here is entered through its own {@code main} and documents the command
 * that runs it.
 *
 * <h2>The reference machine</h2>
 *
 * <p>Every figure this package records was read on a <b>13th Gen Intel Core i5-13600K under Temurin
 * 25.0.3</b>, on an otherwise idle machine, with no JVM flags beyond the ones the harness sets for
 * itself. That sentence is what makes a number here citeable: an allocation figure is object-layout
 * arithmetic and moves with the layout, a latency figure moves with the machine, and either one
 * quoted without the machine it came from is a number a reader cannot reproduce and cannot argue
 * with.
 *
 * <p>A harness that records a figure taken somewhere else says so beside that figure. A harness that
 * says nothing was read here.
 */
package de.splatgames.aether.connex.benchmarks;
