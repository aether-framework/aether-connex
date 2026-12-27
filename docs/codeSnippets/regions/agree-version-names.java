public static final int OLDEST = 1;
public static final int NEWEST = 2;
public static final int MAX_FRAME_LENGTH = 1024;

public static final PhaseId HELLO = PhaseId.of("hello");
public static final PhaseId LOGIN = PhaseId.of("login");
public static final PhaseId REPORTING_1 = PhaseId.of("reporting-1");
public static final PhaseId REPORTING_2 = PhaseId.of("reporting-2");

/** What both ends agreed on, kept for the phases after the first. */
public static final ConnectionAttributes.Key<Integer> VERSION =
        ConnectionAttributes.Key.of("version", Integer.class);

public static PhaseId reportingPhase(int version) {
    return version == 1 ? REPORTING_1 : REPORTING_2;
}
