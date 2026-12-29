package ai.core.server.yearreview;

import ai.core.api.server.yearreview.GetYearReviewLetterResponse;
import ai.core.api.server.yearreview.GetYearReviewRequest;
import ai.core.api.server.yearreview.YearReviewLetterView;
import ai.core.api.server.yearreview.YearReviewLetterView.YearReviewLetterTextView;
import ai.core.api.server.yearreview.YearReviewView;
import ai.core.api.server.yearreview.YearReviewView.YearReviewBlessingView;
import ai.core.api.server.yearreview.YearReviewView.YearReviewDayView;
import ai.core.api.server.yearreview.YearReviewView.YearReviewFavouriteAgentView;
import ai.core.api.server.yearreview.YearReviewView.YearReviewNightView;
import ai.core.api.server.yearreview.YearReviewWebService;
import ai.core.server.domain.User;
import ai.core.server.rbac.PermissionsBypass;
import ai.core.server.user.UserStore;
import ai.core.server.web.auth.AuthContext;
import ai.core.server.yearreview.YearReviewActivity.Day;
import ai.core.server.yearreview.YearReviewBlessings.Blessing;
import ai.core.server.yearreview.YearReviewStats.FavouriteAgent;
import core.framework.inject.Inject;
import core.framework.log.IOWarning;
import core.framework.web.WebContext;
import core.framework.web.exception.NotFoundException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Everybody who can sign in has a review, whatever their role allows them to see elsewhere, so only authentication is
 * required. The person is always the signed-in one.
 *
 * @author Xander
 */
@PermissionsBypass
public class YearReviewWebServiceImpl implements YearReviewWebService {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final String USER_TYPE_API = "api";

    private static YearReviewView toView(YearReviewStats stats) {
        var activity = stats.activity();
        var view = new YearReviewView();
        view.year = stats.period().year();
        view.timeZone = stats.period().zone().getId();
        view.through = stats.period().through();
        view.days = activity.days().stream().map(YearReviewWebServiceImpl::toDayView).toList();
        view.messages = activity.messages();
        view.conversations = stats.conversations().total();
        view.longestStreak = activity.longestStreak();
        view.busiestDay = toDayView(activity.busiestDay());
        view.latestNight = toNightView(activity.latestNight());
        view.favouriteAgent = toFavouriteAgentView(stats.conversations().favourite());
        view.recordsSince = stats.recordsSince();
        view.images = stats.creations().images();
        view.videos = stats.creations().videos();
        view.agentsBuilt = stats.creations().agents();
        return view;
    }

    private static YearReviewDayView toDayView(Day day) {
        if (day == null) return null;
        var view = new YearReviewDayView();
        view.date = day.date();
        view.messages = day.messages();
        return view;
    }

    private static YearReviewNightView toNightView(LocalDateTime latestNight) {
        if (latestNight == null) return null;
        var view = new YearReviewNightView();
        view.date = latestNight.toLocalDate();
        view.time = TIME.format(latestNight);
        return view;
    }

    private static YearReviewFavouriteAgentView toFavouriteAgentView(FavouriteAgent agent) {
        if (agent == null) return null;
        var view = new YearReviewFavouriteAgentView();
        view.name = agent.name();
        view.personalAssistant = agent.personalAssistant();
        return view;
    }

    private static YearReviewBlessingView toBlessingView(Blessing blessing) {
        var view = new YearReviewBlessingView();
        view.characters = blessing.characters();
        view.meaning = blessing.meaning();
        return view;
    }

    private static YearReviewLetterView toLetterView(YearReviewLetter letter) {
        if (letter == null) return null;
        var view = new YearReviewLetterView();
        view.language = letter.language;
        view.zh = toTextView(letter.zh);
        view.en = toTextView(letter.en);
        return view;
    }

    private static YearReviewLetterTextView toTextView(YearReviewLetter.Text text) {
        var view = new YearReviewLetterTextView();
        view.sentence = text.sentence;
        view.wish = text.wish;
        return view;
    }

    Clock clock = Clock.systemUTC();

    @Inject
    WebContext webContext;
    @Inject
    UserStore userStore;
    @Inject
    YearReviewStatsService statsService;
    @Inject
    YearReviewLetterService letterService;

    // a very active year has thousands of quarter-hours with messages, which is no reason for a warning
    @IOWarning(operation = "db", maxReads = 40_000)
    @Override
    public YearReviewView get(Integer year, GetYearReviewRequest request) {
        var user = person();
        var period = YearReviewPeriod.of(year, request.timeZone, clock.instant())
            .orElseThrow(() -> new NotFoundException("there is no review of this year yet", "YEAR_REVIEW_NOT_OPEN"));
        var stats = statsService.collect(user, period);
        var current = letterService.letter(user.id, stats);
        var view = toView(stats);
        view.letter = toLetterView(current.letter());
        view.letterPending = current.pending();
        view.blessing = toBlessingView(YearReviewBlessings.pick(user.id, stats));
        return view;
    }

    @Override
    public GetYearReviewLetterResponse letter(Integer year) {
        var current = letterService.progress(person().id, year);
        var response = new GetYearReviewLetterResponse();
        response.pending = current.pending();
        response.letter = toLetterView(current.letter());
        return response;
    }

    private User person() {
        return userStore.get(AuthContext.userId(webContext))
            .filter(user -> !USER_TYPE_API.equals(user.userType))
            .orElseThrow(() -> new NotFoundException("a year review belongs to a person"));
    }
}
