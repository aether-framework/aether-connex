package de.splatgames.aether.connex.apt.idl;

import java.util.Set;

/**
 * The names Java itself has already claimed, held on a type this package does not publish.
 *
 * <p>{@link Grammar} is an interface, so every field declared on it is {@code public static final}
 * whether or not the declaration spells the modifier. This set is a rule rather than data a caller
 * re-implements, and it does not belong on the model's published surface; a package-private holder
 * is the only place an interface can put it.
 *
 * <p>What is deliberately not here is any spelling of a local the generated {@code decode} method
 * keeps for itself. Those names belong to
 * {@link de.splatgames.aether.connex.apt.render.CodecRenderer}, which is the class that writes them,
 * and this package asks it rather than keeping a copy: a copy is free to drift, and the two
 * declaration paths would then disagree about which component names a packet may carry.
 *
 * <p>The only reader of this class is {@link Grammar#isUsableTypeName(String)}.
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
final class ReservedNames {

    /**
     * The identifiers Java reserves only at a type declaration: each compiles as a field, a local or
     * a package segment, and none compiles as the name of a class, an interface or a record.
     */
    static final Set<String> RESTRICTED_TYPE_NAMES =
            Set.of("var", "yield", "record", "sealed", "permits");

    /**
     * Never instantiated: this class is one published set and nothing else.
     */
    private ReservedNames() {
    }
}
