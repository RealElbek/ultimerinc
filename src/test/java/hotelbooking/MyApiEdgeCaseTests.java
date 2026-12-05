package hotelbooking;

// My improvement in P07: API edge cases the course's four ApiTests do not cover.
// Each one checks that a bad request gets a clear 400 problem answer instead of a crash (500),
// and that the cursor pagination ("next") really works. Run with the others: mvn -q test
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import hotelbooking.api.HotelApi;
import hotelbooking.notifications.internal.EmailNotificationSender;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.internal.InMemoryReservationStore;
import hotelbooking.rooms.Room;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MyApiEdgeCaseTests {
    static final List<Room> ROOMS = List.of(new Room("R7", "Standard"), new Room("R8", "Deluxe"));
    static final String MAYA_R9 = """
        {"guestName":"Maya","guestEmail":"maya@example.com","room":"R9","checkIn":"2026-11-12","checkOut":"2026-11-14"}""";

    // Same set-up as the course's ApiTests: the API with an in-memory store, no network.
    static MockMvc newApp() {
        BookingService service = new BookingService(ROOMS, new InMemoryReservationStore(), new EmailNotificationSender());
        // From P08 the API also takes the stats and the cache; NoCache keeps these tests about the API only.
        return MockMvcBuilders.standaloneSetup(new HotelApi(ROOMS, work -> work.apply(service),
            new hotelbooking.api.Stats(), new hotelbooking.api.AvailabilityCache(new hotelbooking.api.NoCache()))).build();
    }

    // P08: with the cache switched off, a booking still makes the room disappear from the search.
    @Test
    void searchIsCorrectWithTheCacheSwitchedOff() throws Exception {
        MockMvc app = newApp();
        app.perform(get("/rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14")).andExpect(jsonPath("$.rooms.length()").value(2));
        app.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(MAYA_R9.replace("R9", "R7"))).andExpect(status().isCreated());
        app.perform(get("/rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14")).andExpect(jsonPath("$.rooms.length()").value(1));
    }

    @Test
    void unknownRoomAnswers400UnknownRoom() throws Exception {
        newApp().perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(MAYA_R9))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.title").value("UnknownRoom"));
    }

    @Test
    void bodyThatIsNotJsonAnswers400InvalidRequest() throws Exception {
        newApp().perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content("this is not json"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.title").value("InvalidRequest"));
    }

    @Test
    void missingFieldAnswers400InvalidRequest() throws Exception {
        newApp().perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content("{\"guestName\":\"Maya\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.title").value("InvalidRequest"));
    }

    @Test
    void notARealDateAnswers400InvalidDates() throws Exception {
        newApp().perform(get("/rooms/availability?checkIn=2026-02-30&checkOut=2026-03-02"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.title").value("InvalidDates"));
    }

    @Test
    void limitOutOfRangeAnswers400() throws Exception {
        newApp().perform(get("/rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14&limit=0"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.title").value("InvalidRequest"));
    }

    @Test
    void paginationWithLimit1GivesACursorToTheNextPage() throws Exception {
        MockMvc app = newApp();
        app.perform(get("/rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14&limit=1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.rooms[0].number").value("R7"))
            .andExpect(jsonPath("$.next").value("R7"));
        app.perform(get("/rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14&limit=1&after=R7"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.rooms[0].number").value("R8"))
            .andExpect(jsonPath("$.next").doesNotExist());
    }
}
