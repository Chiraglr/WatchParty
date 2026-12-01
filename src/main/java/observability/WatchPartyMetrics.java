package observability;

/** Counter hooks for the watch party services. Production: exported to the metrics pipeline. */
public interface WatchPartyMetrics {
    void recordPartyCreated();

    /** A join request that succeeded (including a same-device re-join). */
    void recordJoinAccepted();

    /** A join request rejected by a business rule (device limit, ended party, unknown invite). */
    void recordJoinRejected();

    /** A new device entered a party. */
    void recordParticipantAdded();

    /** A device left a party. */
    void recordParticipantRemoved();

    void recordHeartbeat();

    /** A heartbeat whose drift exceeded the threshold, so the device was told to seek. */
    void recordDriftCorrection();

    void recordMessageSent();
}
