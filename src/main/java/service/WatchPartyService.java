package service;

import model.CreatedParty;
import model.WatchParty;

/** Party lifecycle and membership. */
public interface WatchPartyService {
    /** Creates a party for {@code contentId} with {@code userId} as host and returns it with its invite link. */
    CreatedParty create(String userId, String contentId);

    WatchParty get(String partyId);
}
