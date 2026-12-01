package exception;

public class PartyEndedException extends WatchPartyException {
    public PartyEndedException(String partyId) {
        super("Party has ended: " + partyId);
    }
}
