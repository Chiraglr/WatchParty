package store;

import model.PartySnapshot;
import model.PartyStatus;
import model.WatchParty;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryPartyStoreTest {
    private final InMemoryPartyStore store = new InMemoryPartyStore();

    @Test
    void createIndexesPartyByInviteCode() {
        assertThat(store.create(snapshot("p1", "code"))).isTrue();

        assertThat(store.find("p1")).isPresent();
        assertThat(store.partyIdForInviteCode("code")).contains("p1");
    }

    @Test
    void createRejectsTakenInviteCodeAndLeavesNoPartyBehind() {
        store.create(snapshot("p1", "code"));

        assertThat(store.create(snapshot("p2", "code"))).isFalse();
        assertThat(store.find("p2")).isEmpty();
        assertThat(store.partyIdForInviteCode("code")).contains("p1");
    }

    private static PartySnapshot snapshot(String partyId, String inviteCode) {
        WatchParty party = new WatchParty(partyId, inviteCode, "movie-1", "alice", Instant.EPOCH, PartyStatus.ONGOING);
        return new PartySnapshot(party, List.of());
    }
}
