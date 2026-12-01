package service;

import exception.ContentNotFoundException;
import exception.PartyNotFoundException;
import model.Content;
import model.CreatedParty;
import model.PartyStatus;
import model.WatchParty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import store.InMemoryContentCatalog;
import store.InMemoryPartyStore;
import testutil.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WatchPartyServiceTest {
    private static final String MOVIE = "movie-1";

    private MutableClock clock;
    private WatchPartyService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        InMemoryContentCatalog catalog = new InMemoryContentCatalog();
        catalog.add(Content.vod(MOVIE, "A Movie", 7_200_000));
        service = new DefaultWatchPartyService(catalog, new InMemoryPartyStore(), WatchPartyConfig.defaults(), clock);
    }

    @Test
    void createMakesCreatorHostOfOngoingPartyWithInviteLink() {
        CreatedParty created = service.create("alice", MOVIE);

        WatchParty party = created.party();
        assertThat(party.hostUserId()).isEqualTo("alice");
        assertThat(party.contentId()).isEqualTo(MOVIE);
        assertThat(party.status()).isEqualTo(PartyStatus.ONGOING);
        assertThat(party.createdAt()).isEqualTo(clock.instant());
        assertThat(created.inviteLink())
                .isEqualTo(WatchPartyConfig.defaults().linkBaseUrl() + "/join/" + party.inviteCode());
    }

    @Test
    void inviteCodeDoesNotExposePartyId() {
        WatchParty party = service.create("alice", MOVIE).party();

        assertThat(party.inviteCode()).isNotBlank().isNotEqualTo(party.partyId());
        assertThat(party.partyId()).doesNotContain(party.inviteCode());
    }

    @Test
    void eachPartyGetsDistinctIdAndInviteCode() {
        WatchParty a = service.create("alice", MOVIE).party();
        WatchParty b = service.create("alice", MOVIE).party();

        assertThat(a.partyId()).isNotEqualTo(b.partyId());
        assertThat(a.inviteCode()).isNotEqualTo(b.inviteCode());
    }

    @Test
    void getReturnsCreatedParty() {
        WatchParty party = service.create("alice", MOVIE).party();

        assertThat(service.get(party.partyId())).isEqualTo(party);
    }

    @Test
    void createRejectsUnknownContent() {
        assertThatThrownBy(() -> service.create("alice", "no-such-content"))
                .isInstanceOf(ContentNotFoundException.class);
    }

    @Test
    void getRejectsUnknownParty() {
        assertThatThrownBy(() -> service.get("no-such-party"))
                .isInstanceOf(PartyNotFoundException.class);
    }

    @Test
    void createRejectsBlankArguments() {
        assertThatThrownBy(() -> service.create(null, MOVIE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(" ", MOVIE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create("alice", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.get(null)).isInstanceOf(IllegalArgumentException.class);
    }
}
