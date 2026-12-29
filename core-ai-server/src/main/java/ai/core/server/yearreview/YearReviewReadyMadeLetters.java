package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewLetter.Text;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Letters that need no model: shown while the personal one is written, and kept when it cannot be. Every sentence is true
 * for everybody it can be picked for, and the same person always gets the same one.
 *
 * @author Xander
 */
public final class YearReviewReadyMadeLetters {
    private static final Map<YearReviewTrait, List<Phrase>> SENTENCES = sentences();
    private static final Map<YearReviewTrait, List<Phrase>> WISHES = wishes();
    private static final List<Phrase> WISHES_FOR_ANYONE = List.of(
        new Phrase("愿 {next} 年，难题少一点，恍然大悟多一点。", "May {next} bring fewer puzzles and more moments when it all clicks."),
        new Phrase("愿 {next} 年，想做的事都有时间做，做完还有时间歇。", "May {next} give you time for what you want to do, and time to rest once it is done."),
        new Phrase("愿 {next} 年，你的好想法都能顺顺当当落地。", "May your good ideas find an easy way into the world in {next}."),
        new Phrase("愿 {next} 年，忙有忙的收获，闲有闲的自在。", "May your busy days in {next} pay off and your quiet ones stay quiet."),
        new Phrase("愿 {next} 年，每个清晨都有一点值得期待的事。", "May every morning in {next} hold something worth looking forward to."),
        new Phrase("愿 {next} 年，你关心的人和事，都好好的。", "May the people and things you care about do well in {next}."));

    public static YearReviewLetter pick(String userId, YearReviewStats stats, String language) {
        int year = stats.period().year();
        var trait = YearReviewTrait.of(stats);
        int seed = (userId + ":" + year).hashCode();
        var sentence = choose(SENTENCES.get(trait), seed);
        var wishes = new ArrayList<>(WISHES.get(trait));
        if (trait != YearReviewTrait.EMPTY) wishes.addAll(WISHES_FOR_ANYONE);
        var wish = choose(wishes, Integer.rotateRight(seed, 16));

        var letter = new YearReviewLetter();
        letter.language = language;
        letter.zh = Text.of(sentence.zh(year), wish.zh(year));
        letter.en = Text.of(sentence.en(year), wish.en(year));
        return letter;
    }

    private static Phrase choose(List<Phrase> phrases, int seed) {
        return phrases.get(Math.floorMod(seed, phrases.size()));
    }

    private static Map<YearReviewTrait, List<Phrase>> sentences() {
        var sentences = new EnumMap<YearReviewTrait, List<Phrase>>(YearReviewTrait.class);
        sentences.put(YearReviewTrait.EMPTY, List.of(
            new Phrase("这一圈空着，下一圈从新年的第一天画起。", "This ring is empty; the next one begins with the first day of {next}.")));
        sentences.put(YearReviewTrait.HANDS_ON, List.of(
            new Phrase("你没说几句话，却动手做出了自己的东西。", "You said little, but you made something of your own.")));
        sentences.put(YearReviewTrait.FIRST_STEPS, List.of(
            new Phrase("你刚开了个头，故事才翻到第一页。", "You have made a start, and the story is still on its first page."),
            new Phrase("路你已经认得了，下次来就是老朋友了。", "You know the way now, so next time you will come as an old friend.")));
        sentences.put(YearReviewTrait.MAKER, List.of(
            new Phrase("你一次次把脑子里的画面，变成看得见的东西。", "Again and again you turned a picture in your head into one you could show."),
            new Phrase("别人多半要一段文字，你常常要的是一幅画面。", "Where others asked for words, you often asked for something to look at.")));
        sentences.put(YearReviewTrait.BUILDER, List.of(
            new Phrase("你没有只用现成的助手，还动手做了自己的。", "You did not settle for a ready-made assistant; you built your own."),
            new Phrase("你不光会问，还会造，有些助手就出自你手。", "You did more than ask: some of the assistants here are your own work.")));
        sentences.put(YearReviewTrait.NIGHT, List.of(
            new Phrase("夜深的时候，你常常还有话要问。", "Late in the evening, you often still had something to ask."),
            new Phrase("天黑以后，你的对话框还常常亮着。", "Long after dark, your chat window was often still lit.")));
        sentences.put(YearReviewTrait.EARLY, List.of(
            new Phrase("一天刚开始，你常常已经问出了第一个问题。", "The day had often barely begun when you asked your first question."),
            new Phrase("清晨的对话框里，常常能看到你。", "Early in the morning, you were often the one already typing.")));
        sentences.put(YearReviewTrait.WEEKEND, List.of(
            new Phrase("周末的对话框里，也常有你的身影。", "You were often here at weekends too."),
            new Phrase("有些念头等不到周一，你常常周末就来把它问明白。", "Some ideas would not wait for Monday, so you often brought them in at the weekend.")));
        sentences.put(YearReviewTrait.STREAK, List.of(
            new Phrase("有一阵子你天天都来，一天也没落下。", "For a while you came back every single day, without missing one.")));
        sentences.put(YearReviewTrait.EXPLORER, List.of(
            new Phrase("你没有只认一个助手，好几个都找来聊过。", "You did not stick to one assistant; you talked to quite a few.")));
        sentences.put(YearReviewTrait.REGULAR, List.of(
            new Phrase("每次回来，你都带着新的问题。", "Every time you came back, you had something new to ask."),
            new Phrase("日历一页页翻过去，你总会再回来。", "The months went by, and you kept coming back.")));
        sentences.put(YearReviewTrait.OCCASIONAL, List.of(
            new Phrase("你每次来，都带着一件想弄明白的事。", "Whenever you came, you had something you wanted to figure out.")));
        return sentences;
    }

    private static Map<YearReviewTrait, List<Phrase>> wishes() {
        var wishes = new EnumMap<YearReviewTrait, List<Phrase>>(YearReviewTrait.class);
        wishes.put(YearReviewTrait.EMPTY, List.of(
            new Phrase("愿 {next} 年你带来的问题，都碰上让你眼前一亮的答案。", "May the questions you bring in {next} get answers that make you smile.")));
        wishes.put(YearReviewTrait.HANDS_ON, List.of(
            new Phrase("愿 {next} 年你动手做的，都成了你想要的样子。", "May whatever you make in {next} turn out the way you pictured it.")));
        wishes.put(YearReviewTrait.FIRST_STEPS, List.of(
            new Phrase("愿 {next} 年你想到就问，问了就有着落。", "May {next} be the year you ask whatever crosses your mind, and get somewhere with it.")));
        wishes.put(YearReviewTrait.MAKER, List.of(
            new Phrase("愿 {next} 年脑海里的画面，都能照你想的样子出来。", "May the pictures in your head come out the way you meant them in {next}.")));
        wishes.put(YearReviewTrait.BUILDER, List.of(
            new Phrase("愿 {next} 年你做的助手，个个省心。", "May everything you build in {next} simply work.")));
        wishes.put(YearReviewTrait.NIGHT, List.of(
            new Phrase("愿 {next} 年灵感来得早些，夜晚留给你自己。", "In {next}, may good ideas come earlier in the day and leave the evenings to you.")));
        wishes.put(YearReviewTrait.EARLY, List.of(
            new Phrase("愿 {next} 年的早晨，都从一个好答案开始。", "May your mornings in {next} start with a good answer.")));
        wishes.put(YearReviewTrait.WEEKEND, List.of(
            new Phrase("愿 {next} 年的周末，既有闲工夫，也有好点子。", "May your weekends in {next} have room for both rest and good ideas.")));
        wishes.put(YearReviewTrait.STREAK, List.of(
            new Phrase("愿 {next} 年你惦记的事，都能早早有个好结果。", "May the things you keep coming back to in {next} all have a happy ending.")));
        wishes.put(YearReviewTrait.EXPLORER, List.of(
            new Phrase("愿 {next} 年总有新的东西，值得你去试一试。", "May {next} keep handing you something new to try.")));
        wishes.put(YearReviewTrait.REGULAR, List.of(
            new Phrase("愿 {next} 年你问出去的问题，都有满意的回音。", "May every question you send out in {next} come back with a good answer.")));
        wishes.put(YearReviewTrait.OCCASIONAL, List.of(
            new Phrase("愿 {next} 年你想弄明白的事，都比想象中简单。", "May the things you want to figure out in {next} turn out simpler than they look.")));
        return wishes;
    }

    private YearReviewReadyMadeLetters() {
    }

    private record Phrase(String zhTemplate, String enTemplate) {
        String zh(int year) {
            return zhTemplate.replace("{next}", String.valueOf(year + 1));
        }

        String en(int year) {
            return enTemplate.replace("{next}", String.valueOf(year + 1));
        }
    }
}
