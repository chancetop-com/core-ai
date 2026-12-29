package ai.core.server.yearreview;

import ai.core.api.server.yearreview.GetYearReviewLetterResponse;
import ai.core.api.server.yearreview.GetYearReviewRequest;
import ai.core.api.server.yearreview.YearReviewView;
import ai.core.server.domain.User;
import ai.core.server.rbac.PermissionsBypass;
import ai.core.server.user.UserStore;
import ai.core.server.web.auth.AuthContext;
import ai.core.server.yearreview.YearReviewLetterService.CurrentLetter;
import core.framework.internal.json.JSONClassValidator;
import core.framework.web.WebContext;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class YearReviewWebServiceImplTest {
    private final YearReviewWebServiceImpl service = new YearReviewWebServiceImpl();
    private final User user = new User();

    @BeforeEach
    void setUp() {
        user.id = "li.wei@example.com";
        service.clock = Clock.fixed(Instant.parse("2026-12-29T06:00:00Z"), ZoneOffset.UTC);
        service.webContext = mock(WebContext.class);
        service.userStore = mock(UserStore.class);
        service.statsService = mock(YearReviewStatsService.class);
        service.letterService = mock(YearReviewLetterService.class);
        when(service.webContext.get(AuthContext.USER_ID_KEY)).thenReturn(user.id);
        when(service.userStore.get(user.id)).thenReturn(Optional.of(user));
    }

    @Test
    void showsTheSignedInPersonTheirOwnYear() {
        var stats = YearReviewFixtures.stats(YearReviewFixtures.activity(LocalDate.of(2026, 5, 4), 3, 1, LocalTime.of(23, 5)), new YearReviewStats.Creations(4, 1, 2));
        when(service.statsService.collect(eq(user), any())).thenReturn(stats);
        when(service.letterService.letter(user.id, stats)).thenReturn(new CurrentLetter(YearReviewFixtures.letter(), true));

        var view = service.get(2026, request("Asia/Shanghai"));

        assertEquals(2026, view.year);
        assertEquals("Asia/Shanghai", view.timeZone);
        assertEquals(LocalDate.of(2026, 12, 30), view.through);
        assertEquals(3, view.days.size());
        assertEquals(3L, view.messages);
        assertEquals(3, view.longestStreak);
        assertEquals("23:05", view.latestNight.time);
        assertNull(view.busiestDay, "all days were equally busy");
        assertNull(view.recordsSince);
        assertEquals("Menu writer", view.favouriteAgent.name);
        assertFalse(view.favouriteAgent.personalAssistant);
        assertEquals(4L, view.images);
        assertEquals(1L, view.videos);
        assertEquals(2L, view.agentsBuilt);
        assertTrue(view.letterPending);
        assertEquals(YearReviewFixtures.letter().en.wish, view.letter.en.wish);
        assertEquals(YearReviewBlessings.pick(user.id, stats).characters(), view.blessing.characters);
    }

    @Test
    void anEmptyYearHasNoMomentsToShow() {
        var stats = YearReviewFixtures.stats(YearReviewFixtures.activity(LocalDate.of(2026, 5, 4), 0, 1, LocalTime.NOON), YearReviewFixtures.NOTHING_MADE);
        when(service.statsService.collect(eq(user), any())).thenReturn(stats);
        when(service.letterService.letter(user.id, stats)).thenReturn(new CurrentLetter(YearReviewFixtures.letter(), false));

        var view = service.get(2026, request(null));

        assertNull(view.busiestDay);
        assertNull(view.latestNight);
        assertTrue(view.days.isEmpty());
    }

    @Test
    void thereIsNoReviewOfAYearThatHasBarelyBegun() {
        for (int year : new int[]{2019, 2027, Integer.MAX_VALUE}) {
            assertEquals("YEAR_REVIEW_NOT_OPEN", assertThrows(NotFoundException.class, () -> service.get(year, request(null))).errorCode());
        }
        verifyNoInteractions(service.statsService);
    }

    @Test
    void programsHaveNoYearInReview() {
        user.userType = "api";

        assertThrows(NotFoundException.class, () -> service.get(2026, request(null)));
        assertThrows(NotFoundException.class, () -> service.letter(2026));
    }

    @Test
    void waitingForTheLetterCountsNothingAgain() {
        when(service.letterService.progress(user.id, 2026)).thenReturn(new CurrentLetter(null, true));

        var response = service.letter(2026);

        assertTrue(response.pending);
        assertNull(response.letter);
        verifyNoInteractions(service.statsService);
    }

    @Test
    void isOpenToEveryRole() {
        assertTrue(YearReviewWebServiceImpl.class.isAnnotationPresent(PermissionsBypass.class));
    }

    @Test
    void theViewsAreValidJSONBeans() {
        assertDoesNotThrow(() -> new JSONClassValidator(YearReviewView.class).validate());
        assertDoesNotThrow(() -> new JSONClassValidator(GetYearReviewLetterResponse.class).validate());
    }

    private GetYearReviewRequest request(String timeZone) {
        var request = new GetYearReviewRequest();
        request.timeZone = timeZone;
        return request;
    }
}
