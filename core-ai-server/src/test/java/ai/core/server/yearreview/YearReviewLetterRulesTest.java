package ai.core.server.yearreview;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class YearReviewLetterRulesTest {
    private static List<String> violationsOfChinese(String sentence) {
        var letter = YearReviewFixtures.letter();
        letter.zh.sentence = sentence;
        return YearReviewLetterRules.violations(letter, 2026, List.of("季度经营分析报告", "菜单", "hi"));
    }

    private static List<String> violationsOfEnglish(String wish) {
        var letter = YearReviewFixtures.letter();
        letter.en.wish = wish;
        return YearReviewLetterRules.violations(letter, 2026, List.of("Quarterly results per store", "testing", "hi"));
    }

    @Test
    void acceptsAGoodLetter() {
        assertEquals(List.of(), YearReviewLetterRules.violations(YearReviewFixtures.letter(), 2026, List.of("hi")));
    }

    @Test
    void acceptsChineseThatOnlySoundsLikeCounting() {
        for (var sentence : List.of(
            "十月是你来得最勤的时候，菜单一版接一版地改。",
            "一年到头，你总在同一个问题上多问一句。",
            "2026 年你常常和报表打交道，2027 年还会继续。",
            "你十分耐心，把话问到点子上。",
            "夜里没想通的事，你第二天又接着聊。",
            "你总在琢磨二次开发该怎么接。",
            "你总爱把两件事放在一起问个明白。",
            "你总把春节菜单改了又改，想让它更好看。")) {
            assertEquals(List.of(), violationsOfChinese(sentence));
        }
    }

    @Test
    void rejectsQuantitiesInChinese() {
        for (var sentence : List.of(
            "你在 148 个夜晚里打开过对话框。",
            "你在三百多个夜里打开过对话框。",
            "你问了几千次，又改了十几遍才满意。",
            "你写了几十份周报，每一份都要改到顺口。",
            "你在２０２５年就开始问问题了，一直问到现在。")) {
            assertEquals(List.of("no quantities, neither digits nor number words"), violationsOfChinese(sentence));
        }
    }

    @Test
    void rejectsQuantitiesInEnglish() {
        for (var wish : List.of("May your next hundred questions go well.", "May all 12 months be kind to you.", "May fifteen new ideas find you.")) {
            assertEquals(List.of("no quantities, neither digits nor number words"), violationsOfEnglish(wish));
        }
    }

    @Test
    void rejectsAnythingButPlainText() {
        for (var wish : List.of("May **bold** ideas find you soon.", "Read more at https://example.com in 2027.", "May 2027 sparkle for you ✨ always.",
            "May 2027 be kind.\nAnd quiet.", "Write to me@example.com in 2027.")) {
            assertEquals(List.of("plain text only: no markup, links, emoji or line breaks"), violationsOfEnglish(wish));
        }
    }

    @Test
    void rejectsTheLunarNewYear() {
        var letter = YearReviewFixtures.letter();
        letter.zh.wish = "祝你羊年大吉，万事顺意。";
        assertEquals(List.of("the wish is for 1 January, not the lunar new year"), YearReviewLetterRules.violations(letter, 2026, List.of()));
        assertEquals(List.of("the wish is for 1 January, not the lunar new year"), violationsOfEnglish("Have a lovely Spring Festival in 2027."));
    }

    @Test
    void rejectsYearsThatMeanAnotherOneAfterNewYear() {
        for (var sentence : List.of("你今年常在夜里提问，问得很细。", "你想好了明年要做的事，先来问一问。")) assertEquals(1, violationsOfChinese(sentence).size(), sentence);
        for (var wish : List.of("May next year be kind to you.", "May this year end well for you.")) assertEquals(1, violationsOfEnglish(wish).size(), wish);
    }

    @Test
    void rejectsAQuotedTopic() {
        assertEquals(List.of("never repeat a topic word for word"), violationsOfChinese("你总在写季度经营分析报告，一版比一版顺。"));
        assertEquals(List.of("never repeat a topic word for word"), violationsOfEnglish("May the quarterly results per store write themselves."));
    }

    @Test
    void aSingleWordIsNoTopic() {
        assertEquals(List.of(), violationsOfEnglish("May testing an idea come before trusting it."));
        assertEquals(List.of(), violationsOfChinese("你总把菜单改了又改，直到读着顺口。"));
    }

    @Test
    void rejectsMissingAndMisplacedText() {
        var letter = YearReviewFixtures.letter();
        letter.zh.wish = letter.en.wish;
        letter.en.sentence = "  ";
        assertEquals(List.of("zh.wish must have 6 to 44 characters", "en.sentence is missing"), YearReviewLetterRules.violations(letter, 2026, List.of()));

        assertEquals(List.of("zh.sentence must be written in Chinese"), violationsOfChinese("You kept coming back."));
        assertEquals(List.of("zh.sentence is missing", "zh.wish is missing", "en.sentence is missing", "en.wish is missing"),
            YearReviewLetterRules.violations(new YearReviewLetter(), 2026, List.of()));
    }
}
