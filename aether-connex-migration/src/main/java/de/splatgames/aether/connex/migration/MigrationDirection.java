package de.splatgames.aether.connex.migration;

/**
 * Which way in time a migration runs.
 *
 * <p>A migration always has two versions in mind: the one the packet is written in and the one it
 * has to be readable in. This type says which of the two is the destination, and it is a parameter
 * of every call rather than a property of the migrator, so that a caller asks for a direction
 * instead of assuming the only one a migrator happens to implement.
 *
 * <h2>The two directions are not equally easy</h2>
 *
 * <p>Migration frameworks are usually built to move data forward in time, because that is the case
 * an upgrade needs, and several of them can do nothing else. A migrator that cannot go
 * {@link #BACKWARD} says so through
 * {@link PacketMigrator#supports(MigrationDirection) PacketMigrator.supports} and is refused when
 * asked anyway; it never quietly hands the packet back unchanged, which would be the same bytes an
 * older peer cannot read, presented as a successful migration.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An enum constant is immutable and safe to share between threads and to hold in a static field.
 *
 * {@snippet lang=java :
 * MigrationDirection direction = MigrationDirection.BACKWARD;
 *
 * if (!migrator.supports(direction)) {
 *     // Nothing here can write this packet for the older peer, so do not send it one.
 *     return;
 * }
 * Object forTheOlderPeer = migrator.migrate(packet, direction);
 * }
 *
 * @author Erik Pförtner
 * @see PacketMigrator
 * @since 0.1.0
 */
public enum MigrationDirection {

    /**
     * Towards the newer version: the destination is the newer of the two versions a migration has
     * in mind.
     */
    FORWARD,

    /**
     * Towards the older version: the destination is the older of the two versions a migration has
     * in mind.
     */
    BACKWARD
}
