/**
 * Aether Datafixers, wired into the migration SPI.
 *
 * <p>One dialect among possible others, in its own artifact so that nothing in the framework depends
 * on it. Its tree-shaped model is what the SPI was designed around, so the adapter here is thin.
 *
 * <h2>It migrates forward only</h2>
 *
 * <p>Aether Datafixers rejects a migration whose target version precedes its source. The adapter
 * reports that through the SPI rather than working around it, which means an outbound migration
 * towards an older peer is refused here rather than silently producing something wrong.
 */
package de.splatgames.aether.connex.migration.datafixers;
