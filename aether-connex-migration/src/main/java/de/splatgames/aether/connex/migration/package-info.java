/**
 * Migrating packets between schema versions.
 *
 * <p>This module defines {@link de.splatgames.aether.connex.migration.PacketMigrator} and ships no
 * implementation of it. A dialect lives in its own artifact, so a project that never migrates anything
 * never sees one.
 *
 * <h2>Direction is a parameter, not an assumption</h2>
 *
 * <p>Migration frameworks tend to be built for moving data forward in time, and some can only do that.
 * A {@link de.splatgames.aether.connex.migration.MigrationDirection} is therefore a parameter of every
 * migration, and the migrator is asked whether it supports one before it is asked to perform it, which
 * lets an implementation refuse honestly instead of getting the reverse direction quietly wrong.
 *
 * <h2>The tree form carries the wire form with the value</h2>
 *
 * <p>{@link de.splatgames.aether.connex.migration.PacketTree} is the neutral shape a migrator
 * rewrites. It is not a map of decoded values: three wire forms produce a Java {@code int} and three
 * more produce a {@code long}, and the bytes never say which, so every leaf carries the form it was
 * read in and is written back in exactly that form. The two shapes whose length comes off the wire
 * carry the maximum that bounds them for the same reason - a migration that had to invent one would
 * be an unbounded read a layer up from the buffer that forbids it.
 *
 * <h2>The hot path never sees this</h2>
 *
 * <p>Migration works on a generic tree form, which costs allocations. That is acceptable only because
 * a packet whose versions already agree is decoded straight into its target type and never enters the
 * tree. The separation is structural rather than a matter of care.
 */
package de.splatgames.aether.connex.migration;
