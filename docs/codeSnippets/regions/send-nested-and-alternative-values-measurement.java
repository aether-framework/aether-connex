public sealed interface Measurement permits Temperature, Wind, Outage {

    enum Kind { TEMPERATURE, WIND, OUTAGE }

    Kind kind();
}
