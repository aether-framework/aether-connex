package de.splatgames.aether.connex.examples.docs.packets;

/** What a sensor has to say: one of three kinds. */
// @start region="send-nested-and-alternative-values-measurement"
public sealed interface Measurement permits Temperature, Wind, Outage {

    enum Kind { TEMPERATURE, WIND, OUTAGE }

    Kind kind();
}
// @end
