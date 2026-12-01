package exception;

public class PartyNotFoundException extends WatchPartyException {
    public PartyNotFoundException(String partyId) {
        super("Party not found: " + partyId);
    }
}
