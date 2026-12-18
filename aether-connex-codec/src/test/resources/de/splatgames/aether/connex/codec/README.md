# The committed fuzz corpus

`BufferFuzzTestInputs/` holds one directory per `@FuzzTest` method of `BufferFuzzTest`, named after
the method exactly. Every file in one of those directories is an input, replayed against that method
by `mvn verify` on every build. That replay is what keeps a fixed defect fixed: the input that found
it stays in the repository and fails the build again if the fix is ever undone.

This file sits beside `BufferFuzzTestInputs/` rather than inside it. A file placed directly in
`BufferFuzzTestInputs/` is not ignored for not being in a method directory -- it is seeded into
*every* method of the class, so prose left there is fuzz input.

## Why the method directories are committed empty

Jazzer writes a crash it finds into `BufferFuzzTestInputs/<method>/` and creates the missing segments
of that path as it goes -- but only if `src/test/resources` already exists. When it does not, Jazzer
writes the crash into the module's working directory instead and notes the location in a JUnit report
entry, which is not somewhere a workflow step or a person looks. So the tree exists here while it
still holds no crash, and the `.gitkeep` in each method directory is what makes git carry an
otherwise empty directory. Each is replayed as an empty input, which the fuzz targets already
receive anyway.

## Adding a crash

The nightly fuzz workflow publishes whatever it wrote here as an artifact. Committing that file into
the matching method directory is the whole of the process: the next build replays it, fails until the
defect is fixed, and passes afterwards without the file being removed.

Two things to know before doing it. A file removed from here stays in `target/test-classes` until
`mvn clean`, so a green build after deleting an input proves nothing. And an input's bytes are safe
here even when they are not well-formed UTF-8 -- which a real crash reproducer usually is not --
because `RepositoryConventionTest` reads every file under a module's `src` by substituting for
bytes it cannot decode rather than refusing them, so a committed reproducer is never the reason that
check fails.

The `.gitkeep` files in the method directories are not a marker Jazzer skips; they are ordinary fuzz
input like anything else committed here, replayed as their own (currently empty) content. Anything
ever written into one becomes an input the fuzz target receives.
