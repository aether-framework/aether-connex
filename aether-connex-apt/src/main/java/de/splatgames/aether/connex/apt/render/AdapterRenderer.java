package de.splatgames.aether.connex.apt.render;

import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Writes the adapter class generated beside a listener interface.
 *
 * <p>Separate from {@link CodecRenderer} because the two share nothing but a file header. A codec
 * renders reads whose spelling depends on an encoding; an adapter renders empty bodies, and the only
 * decision it makes is what to call the file.
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public final class AdapterRenderer {

    /**
     * What an adapter's name is: the interface's own, with this appended.
     *
     * <p>Published because the processor and its tests both need it, and because a user reads it in
     * a compiler message before they read the generated file.
     */
    public static final String SUFFIX = "Adapter";

    /**
     * The line terminator the generated adapter is written with, fixed for the reason
     * {@link CodecRenderer} fixes its own: a generated file is compared byte for byte against what
     * is already in the source output.
     */
    private static final String NEW_LINE = "\n";

    /**
     * Never instantiated: rendering is a function of its arguments and this class holds nothing.
     */
    private AdapterRenderer() {
    }

    /**
     * Renders the adapter for one top-level listener interface.
     *
     * <p>The adapter is named {@code simpleName + }{@link #SUFFIX} and implements the interface by
     * its simple name, which is right only for an interface that is not nested in another type.
     * {@link #render(String, String, String, List)} names both explicitly and is what the processor
     * uses.
     *
     * @param packageName the package the interface is in, or the empty string for the default one
     * @param simpleName  the interface's own simple name
     * @param methods     the methods the adapter implements, already rendered as signatures
     * @return the source of the adapter class
     * @throws NullPointerException if any argument is {@code null}
     */
    public static @NotNull String render(final @NotNull String packageName,
                                         final @NotNull String simpleName,
                                         final @NotNull List<String> methods) {
        return render(packageName, simpleName + SUFFIX, simpleName, methods);
    }

    /**
     * Renders the adapter for one listener interface, nested or not.
     *
     * <p>The interface is named as a file in its package names it, because an interface
     * nested in {@code Outer} is not in scope by its simple name in a file of its own. The adapter's
     * own name is chosen by the caller, so codecs and adapters can share one way of flattening a
     * nested name.
     *
     * @param packageName     the package the interface is in, or the empty string for the default one
     * @param adapterName     the simple name of the adapter class to declare
     * @param implementedName the interface as a file in its package names it: its simple name, or
     *                        {@code Outer.Inner} for an interface nested in {@code Outer}
     * @param methods         every method the adapter implements, already rendered as signatures
     * @return the source of the adapter class
     * @throws NullPointerException if any argument is {@code null}
     * @since 0.1.1
     */
    public static @NotNull String render(final @NotNull String packageName,
                                         final @NotNull String adapterName,
                                         final @NotNull String implementedName,
                                         final @NotNull List<String> methods) {
        final String simpleName = implementedName.substring(implementedName.lastIndexOf('.') + 1);
        final StringBuilder out = new StringBuilder();
        out.append("// Generated from ").append(implementedName).append(" by ")
                .append("de.splatgames.aether.connex.apt.PacketProcessor.").append(NEW_LINE)
                .append("// Edit that interface and recompile; what is written here is replaced.")
                .append(NEW_LINE).append(NEW_LINE);
        if (!packageName.isEmpty()) {
            out.append("package ").append(packageName).append(';').append(NEW_LINE).append(NEW_LINE);
        }
        // The consequence is repeated on the generated class rather than left on the annotation. A
        // reader who lands here has followed a compiler message or a stack trace and is not
        // necessarily the person who asked for the adapter.
        out.append("/**").append(NEW_LINE)
                .append(" * Implements ").append(simpleName).append(" with an empty body for every ")
                .append("abstract method it declares or inherits.").append(NEW_LINE)
                .append(" *").append(NEW_LINE)
                .append(" * <p>A packet added to this phase later compiles against this class and does ")
                .append("not compile").append(NEW_LINE)
                .append(" * against ").append(simpleName).append(". A subclass therefore stops ")
                .append("handling a packet it was never").append(NEW_LINE)
                .append(" * written for, silently, because a listener that does nothing looks like one ")
                .append("that decided to.").append(NEW_LINE)
                .append(" */").append(NEW_LINE);
        out.append("public class ").append(adapterName)
                .append(" implements ").append(implementedName).append(" {").append(NEW_LINE);
        for (final String method : methods) {
            out.append(NEW_LINE)
                    .append("    @Override").append(NEW_LINE)
                    .append("    public void ").append(method).append(" {").append(NEW_LINE)
                    .append("        // Empty on purpose: override this to handle the packet.")
                    .append(NEW_LINE)
                    .append("    }").append(NEW_LINE);
        }
        out.append("}").append(NEW_LINE);
        return out.toString();
    }
}
