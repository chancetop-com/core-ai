package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewLetter.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What a written letter must keep to before anybody sees it. The rules can be checked without judging style, and each
 * one is worded so that it can be handed back to the model for a second try.
 *
 * @author Xander
 */
public final class YearReviewLetterRules {
    private static final int QUOTED_CHARACTERS = 6;
    private static final int QUOTED_WORDS = 3;
    private static final Pattern DIGIT = Pattern.compile("\\p{Nd}");
    // not 第二天, 二次开发, 三天两头 or 千篇一律, which count nothing
    private static final Pattern CHINESE_QUANTITY = Pattern.compile("(?<!第)(?!二次[元开]|三天两头)[两二三四五六七八九十百千万]+[多几余]?(?:个|次|天|日|夜|条|场|张|段|小时|轮|遍|周|年)"
        // a small number of these is a way of speaking: 两件事, 两种语言
        + "|[十百千万][多几余]?(?:份|封|版|幅|行|件|句|页|种|篇(?!一律))");
    private static final Pattern ENGLISH_QUANTITY = Pattern.compile("\\b(?:two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|(?:thir|four|fif|six|seven|eigh|nine)teen|twenty|thirty|"
        + "forty|fifty|sixty|seventy|eighty|ninety|dozens?|hundreds?|thousands?|millions?|billions?)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern NOT_PLAIN_TEXT = Pattern.compile("[*_#`<>{}\\[\\]|\\\\@\\p{Cntrl}]|https?:|www\\.|\\p{So}");
    private static final Pattern LUNAR_NEW_YEAR = Pattern.compile("春节|农历|除夕|生肖|属相|红包|拜年|[鼠牛虎兔龙蛇马羊猴鸡狗猪]年|lunar|spring festival|chinese new year|zodiac",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern RELATIVE_YEAR = Pattern.compile("今年|明年|去年|\\b(?:this|next|last) year\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");

    /** Empty when the letter may be shown. */
    public static List<String> violations(YearReviewLetter letter, int year, List<String> titles) {
        var violations = new ArrayList<String>();
        check(violations, "zh.sentence", part(letter.zh, true), new Limits(true, 8, 48));
        check(violations, "zh.wish", part(letter.zh, false), new Limits(true, 6, 44));
        check(violations, "en.sentence", part(letter.en, true), new Limits(false, 20, 170));
        check(violations, "en.wish", part(letter.en, false), new Limits(false, 15, 170));
        if (!violations.isEmpty()) return violations;
        for (var text : List.of(letter.zh.sentence, letter.zh.wish, letter.en.sentence, letter.en.wish)) {
            checkContent(violations, text, year, titles);
        }
        // only a wish: a menu for the Spring Festival is a year's work like any other
        if (LUNAR_NEW_YEAR.matcher(letter.zh.wish + ' ' + letter.en.wish).find()) violations.add("the wish is for 1 January, not the lunar new year");
        return violations.stream().distinct().toList();
    }

    private static String part(Text text, boolean sentence) {
        if (text == null) return null;
        return sentence ? text.sentence : text.wish;
    }

    private static void check(List<String> violations, String name, String text, Limits limits) {
        if (text == null || text.isBlank()) {
            violations.add(name + " is missing");
        } else if (text.length() < limits.min() || text.length() > limits.max()) {
            violations.add(name + " must have " + limits.min() + " to " + limits.max() + " characters");
        } else if (HAN.matcher(text).find() != limits.chinese()) {
            violations.add(name + " must be written in " + (limits.chinese() ? "Chinese" : "English"));
        }
    }

    private static void checkContent(List<String> violations, String text, int year, List<String> titles) {
        var withoutYears = text.replace(String.valueOf(year), "").replace(String.valueOf(year + 1), "");
        if (DIGIT.matcher(withoutYears).find() || CHINESE_QUANTITY.matcher(text).find() || ENGLISH_QUANTITY.matcher(text).find()) {
            violations.add("no quantities, neither digits nor number words");
        }
        if (NOT_PLAIN_TEXT.matcher(text).find()) violations.add("plain text only: no markup, links, emoji or line breaks");
        if (RELATIVE_YEAR.matcher(text).find()) violations.add("it is also read after 1 January: name the year instead of this year, next year, 今年 or 明年");
        if (titles.stream().anyMatch(title -> repeats(text, title))) violations.add("never repeat a topic word for word");
    }

    /** A single word is nobody's topic, however long it is. */
    private static boolean repeats(String text, String title) {
        boolean recognisable = HAN.matcher(title).results().count() >= QUOTED_CHARACTERS || title.split(" ").length >= QUOTED_WORDS;
        return recognisable && text.toLowerCase(Locale.ROOT).contains(title.toLowerCase(Locale.ROOT));
    }

    private YearReviewLetterRules() {
    }

    private record Limits(boolean chinese, int min, int max) {
    }
}
