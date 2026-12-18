package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

// A JFR event type is a promise to a recording tool. A recording names the event, the tool waits for
// it, and nothing ever fires it - so the absence reads as "this did not happen" rather than as "this
// was never wired". An event nobody emits is worse than no event, because it cannot be told apart
// from a quiet one.
//
// This module is the one place that sees every module's main classes at once, so "nothing emits it"
// can be a claim about the reactor rather than about one module. The two tests below are each
// other's control: the second finds the events that do have an emitter through the same scan the
// first requires to find none without, so a first test passing because the scan saw no events at all
// would fail the second.
//
// What this reads is a constructor call in a class file. A javadoc reference naming an event is text
// and not an emission, and no rule here sees one.
class RecordedEventTest {

    private static final String EVENT_PACKAGE = "de.splatgames.aether.connex.core.internal.jfr";

    private static final String JFR_EVENT = "jdk.jfr.Event";

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("de.splatgames.aether.connex");

    @Test
    void everyEventThisModuleDeclaresIsConstructedSomewhereOutsideItsOwnPackage() {
        assertThat(declaredEvents(false))
                .as("an event type nothing constructs is a name in a recording that never appears, "
                        + "and a reader of that recording cannot tell it apart from an event that "
                        + "was simply not reached; whichever code would fire it belongs in the same "
                        + "change as the event, or the event does not belong here yet")
                .isEmpty();
    }

    @Test
    void theEventsThisModuleDeclaresAreFoundByTheSameScan() {
        assertThat(declaredEvents(true))
                .as("this is the previous test's control: it walks the same package through the same "
                        + "import and requires the events to be there, so a scan that saw nothing at "
                        + "all fails here rather than passing there")
                .isNotEmpty();
    }

    private static Set<String> declaredEvents(final boolean withAnEmitter) {
        final Set<String> matching = new TreeSet<>();
        for (final JavaClass declared : PRODUCTION) {
            if (!declared.getPackageName().equals(EVENT_PACKAGE) || !isAnEvent(declared)) {
                continue;
            }
            if (hasAnEmitterOutsideItsPackage(declared) == withAnEmitter) {
                matching.add(declared.getName());
            }
        }
        return matching;
    }

    private static boolean isAnEvent(final JavaClass candidate) {
        return candidate.getAllRawSuperclasses().stream()
                .anyMatch(superclass -> superclass.getName().equals(JFR_EVENT));
    }

    private static boolean hasAnEmitterOutsideItsPackage(final JavaClass event) {
        for (final JavaAccess<?> access : event.getAccessesToSelf()) {
            if (!access.getOriginOwner().getPackageName().equals(EVENT_PACKAGE)) {
                return true;
            }
        }
        return false;
    }
}
