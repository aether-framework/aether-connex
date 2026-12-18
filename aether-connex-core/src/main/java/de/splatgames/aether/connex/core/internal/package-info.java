/**
 * Implementation internals. Not exported, not API, no compatibility promise.
 *
 * <p>This project publishes no module descriptors, so the boundary is not enforced by the platform and
 * nothing stops a determined caller from importing a type below this package. It is enforced by an
 * architecture test instead, which is a weaker guarantee stated honestly rather than a stronger one
 * implied. Anything here may change in any release, including a patch.
 *
 * <p>A type belongs here by default. It moves outward only when someone can name a caller who needs
 * it, which is the direction that keeps a public API small enough to keep promises about.
 */
package de.splatgames.aether.connex.core.internal;
