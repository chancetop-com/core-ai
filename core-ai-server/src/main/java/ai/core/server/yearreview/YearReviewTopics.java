package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewStatsStore.ConversationTitle;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a person's own conversations were about, read from their titles (the first words of a chat, or the name the person
 * gave it). A title about a private matter is not used at all, and anything that looks like an address, a link, a path, a
 * number or a key is cut out of the others.
 *
 * @author Xander
 */
public record YearReviewTopics(List<String> conversationIds, List<String> titles, String language) {
    private static final int MAX_LENGTH = 40;
    // \w stays ASCII: a Chinese title has no spaces and must not be taken for one long key
    private static final Pattern PRIVATE_PARTS = Pattern.compile("""
        [\\w.+-]+@[\\w.-]*|@\\S+\
        |(?:[A-Za-z][\\w+.-]*://|www\\.)\\S+\
        |(?:[A-Za-z]:|~|/Users|/home)[\\\\/]\\S+\
        |(?:[\\\\/][\\w.-]+){2,}\
        |(?<![\\w-])(?=[\\w-]*\\d)[\\w-]{12,}\
        |\\+?\\d[\\d\\s().-]{2,}\\d\
        |[\\w-]{24,}""");
    // Health, money, family and changes of job are nobody's business. Some of these are work, which is a small loss.
    private static final Pattern PRIVATE_MATTERS = Pattern.compile("体检|病历|病情|病假|就医|看病|住院|手术|怀孕|产检|抑郁|焦虑症|心理咨询|离职|辞职|裁员|解雇|开除|跳槽|求职|简历|面试"
        + "|工资|薪资|薪酬|涨薪|奖金|贷款|房贷|负债|欠款|借钱|离婚|分手|出轨|仲裁|起诉"
        + "|\\b(?:medical|diagnos\\w+|therap\\w+|pregnan\\w+|depress\\w+|sick leave|surgery|resign\\w*|laid off|layoffs?|fired|job interview|resume|cv|cover letter"
        + "|salar\\w+|payroll|pay rise|raise my pay|bonus|mortgage|loan|debts?|divorc\\w+|break ?up|lawsuit)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern MARKUP = Pattern.compile("[\\p{Cntrl}<>{}\\[\\]`|\\\\]+");
    private static final Pattern LETTERS = Pattern.compile("\\p{L}.*\\p{L}");
    private static final Pattern CHINESE = Pattern.compile("\\p{IsHan}.*\\p{IsHan}");
    private static final double CHINESE_SHARE = 0.3;
    // what a button of the web page sends, not what somebody thought of
    private static final Set<String> PRESETS = Set.of("help", "i want to report issue of core-ai!");

    public static YearReviewTopics of(List<ConversationTitle> conversations) {
        var titles = conversations.stream().map(conversation -> redact(conversation.title())).filter(title -> !title.isEmpty()).distinct().toList();
        return new YearReviewTopics(conversations.stream().map(ConversationTitle::conversationId).toList(), titles, detectLanguage(titles));
    }

    /** Empty when nothing readable is left. */
    static String redact(String text) {
        var plain = Normalizer.normalize(text, Normalizer.Form.NFKC).strip();
        // an attachment note, a submitted form or markup
        if (plain.isEmpty() || "[{<".indexOf(plain.charAt(0)) >= 0 || PRIVATE_MATTERS.matcher(plain).find()) return "";
        var cleaned = PRIVATE_PARTS.matcher(plain).replaceAll(" ");
        cleaned = MARKUP.matcher(cleaned).replaceAll(" ").replaceAll("\\s+", " ").strip();
        if (!LETTERS.matcher(cleaned).find() || PRESETS.contains(cleaned.toLowerCase(Locale.ROOT))) return "";
        return cleaned.length() <= MAX_LENGTH ? cleaned : cleaned.substring(0, MAX_LENGTH).strip();
    }

    private static String detectLanguage(List<String> titles) {
        if (titles.isEmpty()) return null;
        var chinese = titles.stream().filter(title -> CHINESE.matcher(title).find()).count();
        return chinese >= titles.size() * CHINESE_SHARE ? "zh" : "en";
    }
}
