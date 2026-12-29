package ai.core.server.yearreview;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static java.util.Map.entry;

/**
 * The four characters at the top of the New Year slip. They suit the year somebody had, and the same person always gets
 * the same ones.
 *
 * @author Xander
 */
public final class YearReviewBlessings {
    private static final Map<String, String> MEANINGS = Map.ofEntries(
        entry("万事胜意", "May everything turn out better than you hoped"),
        entry("平安喜乐", "Peace and joy"),
        entry("岁岁安澜", "Calm waters, year after year"),
        entry("岁岁常欢", "Joy in every year to come"),
        entry("长乐未央", "Joy without end"),
        entry("诸事顺遂", "May everything go smoothly"),
        entry("所愿皆成", "May all you wish for come true"),
        entry("称心如意", "May things go just the way you like them"),
        entry("心想事成", "May what you imagine come to be"),
        entry("得心应手", "May everything come easily to your hand"),
        entry("水到渠成", "May it all fall into place"),
        entry("万象更新", "Everything begins anew"),
        entry("开门见喜", "Good news right from the start"),
        entry("一帆风顺", "A fair wind all the way"),
        entry("渐入佳境", "Better and better the further you go"),
        entry("柳暗花明", "Just when the road seems to end, it opens onto flowers"),
        entry("功不唐捐", "No effort is ever wasted"),
        entry("繁花似锦", "Flowers in full bloom, as rich as brocade"),
        entry("清风明月", "A light breeze and a bright moon"),
        entry("旭日东升", "Bright as the rising sun"),
        entry("从容自在", "Unhurried and at ease"),
        entry("春和景明", "Mild spring air and bright days"));
    private static final Map<YearReviewTrait, List<String>> CHARACTERS = characters();

    public static Blessing pick(String userId, YearReviewStats stats) {
        var choices = CHARACTERS.get(YearReviewTrait.of(stats));
        int seed = ("blessing:" + userId + ":" + stats.period().year()).hashCode();
        var characters = choices.get(Math.floorMod(seed, choices.size()));
        return new Blessing(characters, MEANINGS.get(characters));
    }

    private static Map<YearReviewTrait, List<String>> characters() {
        var characters = new EnumMap<YearReviewTrait, List<String>>(YearReviewTrait.class);
        characters.put(YearReviewTrait.EMPTY, List.of("平安喜乐", "万象更新", "开门见喜", "岁岁常欢"));
        characters.put(YearReviewTrait.HANDS_ON, List.of("心想事成", "得心应手", "称心如意", "万事胜意"));
        characters.put(YearReviewTrait.FIRST_STEPS, List.of("渐入佳境", "开门见喜", "一帆风顺", "万象更新"));
        characters.put(YearReviewTrait.MAKER, List.of("繁花似锦", "心想事成", "称心如意", "万事胜意"));
        characters.put(YearReviewTrait.BUILDER, List.of("水到渠成", "得心应手", "心想事成", "称心如意"));
        characters.put(YearReviewTrait.NIGHT, List.of("长乐未央", "清风明月", "平安喜乐", "岁岁安澜"));
        characters.put(YearReviewTrait.EARLY, List.of("旭日东升", "万事胜意", "一帆风顺", "诸事顺遂"));
        characters.put(YearReviewTrait.WEEKEND, List.of("从容自在", "春和景明", "平安喜乐", "长乐未央"));
        characters.put(YearReviewTrait.STREAK, List.of("功不唐捐", "柳暗花明", "水到渠成", "所愿皆成"));
        characters.put(YearReviewTrait.EXPLORER, List.of("柳暗花明", "万象更新", "渐入佳境", "万事胜意"));
        characters.put(YearReviewTrait.REGULAR, List.of("岁岁安澜", "春和景明", "万事胜意", "长乐未央"));
        characters.put(YearReviewTrait.OCCASIONAL, List.of("万事胜意", "称心如意", "诸事顺遂", "渐入佳境"));
        return characters;
    }

    private YearReviewBlessings() {
    }

    /**
     * @param meaning in English, for those who do not read Chinese
     */
    public record Blessing(String characters, String meaning) {
    }
}
