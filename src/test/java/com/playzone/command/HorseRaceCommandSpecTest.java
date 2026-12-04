package com.playzone.command;

import com.playzone.RaceTestSupport;
import com.playzone.model.BetPreview;
import com.playzone.model.Horse;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RaceFrame;
import com.playzone.model.RaceMatch;
import com.playzone.model.RaceType;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** /경마, /경마전적의 명령어 정의, 버튼, 화면이 규칙에 맞게 만들어지는지 확인한다. */
class HorseRaceCommandSpecTest {

    private static final String AVATAR = "https://cdn.discordapp.com/embed/avatars/0.png";
    private static final long USER_ID = 123456789012345678L;

    // ===== 명령어 정의 =====

    @Test
    void 경마_명령어와_전적_명령어가_JDA_검증을_통과한다() {
        SlashCommandData race = assertDoesNotThrow(() ->
                Commands.slash(CommandNames.HORSE_RACE, "AI와 말 한 마리씩 골라 경주합니다.")
                        .setContexts(InteractionContextType.GUILD));
        SlashCommandData record = assertDoesNotThrow(() ->
                Commands.slash(CommandNames.HORSE_RECORD, "내 경마 전적을 확인합니다.")
                        .setContexts(InteractionContextType.GUILD));

        assertEquals("경마", race.getName());
        assertEquals("경마전적", record.getName());
    }

    // ===== 버튼 =====

    @Test
    void 말_선택_버튼은_두_개이고_각각_1번_백마_2번_흑마이다() {
        ActionRow row = HorseRaceEmbedFactory.selectionRow(USER_ID, 999L, 1_000);

        List<Button> buttons = row.getButtons();
        assertEquals(2, buttons.size());
        assertEquals("1번 백마", buttons.get(0).getLabel());
        assertEquals("2번 흑마", buttons.get(1).getLabel());
    }

    @Test
    void 버튼_ID에_사용자_말_만료시각이_담긴다() {
        ActionRow row = HorseRaceEmbedFactory.selectionRow(USER_ID, 999L, 1_000);

        HorseRaceCustomId white = HorseRaceCustomId.parse(row.getButtons().get(0).getCustomId()).orElseThrow();
        HorseRaceCustomId black = HorseRaceCustomId.parse(row.getButtons().get(1).getCustomId()).orElseThrow();

        assertEquals(new HorseRaceCustomId(USER_ID, Horse.WHITE, 999L, 1_000), white);
        assertEquals(new HorseRaceCustomId(USER_ID, Horse.BLACK, 999L, 1_000), black);
    }

    @Test
    void 버튼_ID는_해석하면_원래_값으로_돌아온다() {
        HorseRaceCustomId original = new HorseRaceCustomId(USER_ID, Horse.BLACK, 1_800_000_000_000L, 1_000);

        assertEquals(Optional.of(original), HorseRaceCustomId.parse(original.toId()));
        assertTrue(original.toId().length() <= 100);   // Discord 버튼 ID 최대 길이
    }

    @Test
    void 올바르지_않은_버튼_ID는_해석되지_않는다() {
        assertTrue(HorseRaceCustomId.parse(null).isEmpty());
        assertTrue(HorseRaceCustomId.parse("").isEmpty());
        assertTrue(HorseRaceCustomId.parse("other:1:1:1").isEmpty());
        assertTrue(HorseRaceCustomId.parse("horse-pick:1:1").isEmpty());          // 부분 누락
        assertTrue(HorseRaceCustomId.parse("horse-pick:abc:1:1").isEmpty());      // 숫자가 아님
        assertTrue(HorseRaceCustomId.parse("horse-pick:1:3:1").isEmpty());        // 없는 말 번호
        assertTrue(HorseRaceCustomId.parse("horse-pick:1:1:1:extra").isEmpty());  // 값이 더 많음
    }

    @Test
    void 말_선택_버튼인지_구분한다() {
        assertTrue(HorseRaceCustomId.isHorsePick("horse-pick:1:1:1"));
        assertFalse(HorseRaceCustomId.isHorsePick("other-button"));
        assertFalse(HorseRaceCustomId.isHorsePick(null));
    }

    // ===== 말 선택 화면 =====

    @Test
    void 말_선택_화면에_두_말이_표시된다() {
        MessageEmbed embed = HorseRaceEmbedFactory.selection("민수", new BetPreview(BetPreview.Status.OK, 1_000, 5_000));

        assertEquals("PLAYZONE HORSE RACE", embed.getTitle());
        assertTrue(embed.getDescription().contains("오늘의 경주가 시작됩니다!"));
        assertTrue(embed.getDescription().contains("1번 백마"));
        assertTrue(embed.getDescription().contains("2번 흑마"));
        assertTrue(embed.getDescription().contains("PlayZone은 반대편 말을 선택합니다."));
    }

    // ===== 트랙 그림: 말이 왼쪽에서 오른쪽으로 이동한다 =====

    @Test
    void 출발할_때_말은_출발선_바로_옆에_있다() {
        String line = HorseRaceEmbedFactory.trackLine(Horse.WHITE, 0);

        assertTrue(line.startsWith("🚩🐎"), line);
        assertTrue(line.endsWith("🟫🏁"), line);
    }

    @Test
    void 중간쯤에서는_말이_트랙_가운데에_있고_지나온_자리는_말_색깔이다() {
        String white = HorseRaceEmbedFactory.trackLine(Horse.WHITE, 50);
        String black = HorseRaceEmbedFactory.trackLine(Horse.BLACK, 50);

        // 14칸 중 50%이면 7칸을 지나온 위치
        assertEquals("🚩" + "⬜".repeat(7) + "🐎" + "🟫".repeat(6) + "🏁", white);
        assertEquals("🚩" + "⬛".repeat(7) + "🐎" + "🟫".repeat(6) + "🏁", black);
    }

    @Test
    void 결승선에_도착하면_말이_결승선_바로_앞에_있다() {
        String expected = "🚩" + "⬜".repeat(13) + "🐎" + "🏁";

        assertEquals(expected, HorseRaceEmbedFactory.trackLine(Horse.WHITE, 100));
        assertEquals(expected, HorseRaceEmbedFactory.trackLine(Horse.WHITE, 137.5));   // 넘어가도 표시는 제한
    }

    @Test
    void 범위를_벗어난_진행률도_안전하게_표시된다() {
        assertEquals(HorseRaceEmbedFactory.trackLine(Horse.WHITE, 0),
                HorseRaceEmbedFactory.trackLine(Horse.WHITE, -20));
    }

    @Test
    void 진행률이_늘수록_말의_위치가_오른쪽으로_이동하고_뒤로_가지_않는다() {
        int previousPosition = -1;
        for (int progress = 0; progress <= 100; progress += 5) {
            int position = HorseRaceEmbedFactory.trackLine(Horse.WHITE, progress).indexOf("🐎");

            assertTrue(position >= previousPosition, "progress " + progress);
            previousPosition = position;
        }
        assertTrue(HorseRaceEmbedFactory.trackLine(Horse.WHITE, 100).indexOf("🐎")
                > HorseRaceEmbedFactory.trackLine(Horse.WHITE, 0).indexOf("🐎"));
    }

    @Test
    void 트랙은_모든_진행률에서_같은_길이이다() {
        int length = HorseRaceEmbedFactory.trackLine(Horse.WHITE, 0).codePointCount(
                0, HorseRaceEmbedFactory.trackLine(Horse.WHITE, 0).length());
        for (int progress = 0; progress <= 100; progress += 7) {
            String line = HorseRaceEmbedFactory.trackLine(Horse.BLACK, progress);
            assertEquals(length, line.codePointCount(0, line.length()), "progress " + progress);
        }
    }

    // ===== 경주 진행 화면 =====

    @Test
    void 진행_화면에_두_말의_트랙_진행률_참가자_순위가_표시된다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.BLACK);
        RaceFrame middle = match.frames().get(1);   // 백마 50, 흑마 60 (흑마가 선두)

        MessageEmbed embed = HorseRaceEmbedFactory.raceFrame("민수", match, middle, 1_000);
        String text = embed.getDescription();

        assertTrue(text.contains("1번 백마") && text.contains("2번 흑마"));
        assertTrue(text.contains("1번 백마** · 민수"));         // 사용자가 고른 말
        assertTrue(text.contains("2번 흑마** · PlayZone"));     // 상대(PlayZone)가 고른 말
        assertFalse(text.contains("PlayZone AI"));
        assertTrue(text.contains("`50%`") && text.contains("`60%`"));
        assertTrue(text.contains("1위 2번 흑마 · 2위 1번 백마"));
        assertTrue(text.contains(HorseRaceEmbedFactory.trackLine(Horse.WHITE, 50)));
        assertTrue(text.contains(HorseRaceEmbedFactory.trackLine(Horse.BLACK, 60)));
    }

    @Test
    void 출발_직전에는_동률로_표시되고_실황이_함께_나온다() {
        RaceMatch match = RaceTestSupport.match(Horse.BLACK, Horse.WHITE);

        MessageEmbed embed = HorseRaceEmbedFactory.raceFrame("민수", match, match.frames().get(0), 1_000);

        assertTrue(embed.getDescription().contains("동률"));
        assertTrue(embed.getDescription().contains("출발!"));
    }

    @Test
    void 프레임이_바뀌면_화면의_트랙도_바뀐다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);

        String start = HorseRaceEmbedFactory.raceFrame("민수", match, match.frames().get(0), 1_000).getDescription();
        String middle = HorseRaceEmbedFactory.raceFrame("민수", match, match.frames().get(1), 1_000).getDescription();
        String end = HorseRaceEmbedFactory.raceFrame("민수", match, match.frames().get(2), 1_000).getDescription();

        assertFalse(start.equals(middle));
        assertFalse(middle.equals(end));
        assertTrue(end.contains("1번 백마 결승선 통과!"));
    }

    @Test
    void 진행률이_100을_넘어도_퍼센트는_100으로_표시된다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);

        String text = HorseRaceEmbedFactory.raceFrame("민수", match, match.lastFrame(), 1_000).getDescription();

        assertTrue(text.contains("`100%`"));
        assertFalse(text.contains("104"));
    }

    // ===== 결과 화면 =====

    @Test
    void 사용자가_이기면_승리_화면이_나온다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);

        MessageEmbed embed = HorseRaceEmbedFactory.raceResult("민수", match, new HorseRaceRecord(3, 2, 1), 1_000, null);

        assertEquals("승리!", embed.getTitle());
        assertTrue(embed.getDescription().contains("민수님의 승리입니다!"));
        assertTrue(fieldValue(embed, "최종 순위").contains("1위 1번 백마 · 민수"));
        assertTrue(fieldValue(embed, "최종 순위").contains("2위 2번 흑마 · PlayZone"));
        assertFalse(fieldValue(embed, "최종 순위").contains("PlayZone AI"));
        assertEquals("총 3전 2승 1패 (승률 66.7%)", fieldValue(embed, "내 전적"));
    }

    @Test
    void AI가_이기면_패배_화면이_나온다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.BLACK);

        MessageEmbed embed = HorseRaceEmbedFactory.raceResult("민수", match, new HorseRaceRecord(1, 0, 1), 1_000, null);

        assertEquals("패배...", embed.getTitle());
        assertTrue(embed.getDescription().contains("PlayZone의 승리입니다!"));
        assertFalse(embed.getDescription().contains("PlayZone AI"));
        assertTrue(fieldValue(embed, "최종 순위").contains("1위 2번 흑마 · PlayZone"));
        assertTrue(fieldValue(embed, "최종 순위").contains("2위 1번 백마 · 민수"));
    }

    @Test
    void 전적_기록에_실패해도_결과_화면은_만들어진다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);

        MessageEmbed embed = HorseRaceEmbedFactory.raceResult("민수", match, null, 1_000, null);

        assertEquals("승리!", embed.getTitle());
        assertTrue(embed.getFields().stream().noneMatch(f -> "내 전적".equals(f.getName())));
    }

    // ===== 전적 화면 =====

    @Test
    void 전적_화면에_총_경주_승리_패배_승률이_표시된다() {
        MessageEmbed embed = HorseRaceEmbedFactory.record("민수", AVATAR,
                Map.of(RaceType.VS_PLAYZONE, new HorseRaceRecord(3, 2, 1)));

        assertEquals("3회", fieldValue(embed, "총 경주"));
        assertEquals("2회", fieldValue(embed, "승리"));
        assertEquals("1회", fieldValue(embed, "패배"));
        assertEquals("66.7%", fieldValue(embed, "승률"));
        assertEquals("민수", embed.getAuthor().getName());
        assertEquals(AVATAR, embed.getThumbnail().getUrl());
    }

    @Test
    void 전적이_없으면_안내_문구가_나온다() {
        MessageEmbed embed = HorseRaceEmbedFactory.record("신규", AVATAR, Map.of());

        assertTrue(embed.getDescription().contains("아직 경마 기록이 없습니다"));
        assertTrue(embed.getDescription().contains("/경마"));
        assertTrue(embed.getFields().isEmpty());
    }

    @Test
    void 전적_화면에_경주_유형별_전적이_따로_표시된다() {
        MessageEmbed embed = HorseRaceEmbedFactory.record("민수", AVATAR, Map.of(
                RaceType.VS_PLAYZONE, new HorseRaceRecord(3, 2, 1),
                RaceType.VS_USER, new HorseRaceRecord(2, 1, 1)));

        // 총 전적은 두 유형의 합계
        assertEquals("5회", fieldValue(embed, "총 경주"));
        assertEquals("3회", fieldValue(embed, "승리"));
        assertEquals("2회", fieldValue(embed, "패배"));
        assertEquals("총 3전 2승 1패 (승률 66.7%)", fieldValue(embed, "PlayZone 대결"));
        assertEquals("총 2전 1승 1패 (승률 50.0%)", fieldValue(embed, "유저 대결"));
    }

    @Test
    void 한_유형의_기록만_있으면_다른_유형은_기록_없음으로_표시된다() {
        MessageEmbed embed = HorseRaceEmbedFactory.record("민수", AVATAR,
                Map.of(RaceType.VS_USER, new HorseRaceRecord(1, 1, 0)));

        assertEquals("기록 없음", fieldValue(embed, "PlayZone 대결"));
        assertEquals("총 1전 1승 0패 (승률 100.0%)", fieldValue(embed, "유저 대결"));
    }

    @Test
    void 랭킹_화면에_순위_이름_승패_승률이_표시되고_동점자는_같은_순위이다() {
        MessageEmbed embed = HorseRaceEmbedFactory.ranking("테스트 서버", null, List.of(
                new com.playzone.model.HorseRaceRankEntry(1, 1L, "민수", 4, 3, 1),
                new com.playzone.model.HorseRaceRankEntry(1, 2L, "지민", 4, 3, 1),
                new com.playzone.model.HorseRaceRankEntry(3, 3L, "도윤", 2, 1, 1)));

        assertEquals("경마 랭킹 · 전체", embed.getTitle());
        assertTrue(embed.getDescription().contains("1위 민수 — 3승 1패 (75.0%)"));
        assertTrue(embed.getDescription().contains("1위 지민 — 3승 1패 (75.0%)"));
        assertTrue(embed.getDescription().contains("3위 도윤 — 1승 1패 (50.0%)"));
    }

    @Test
    void 유형별_랭킹은_제목에_유형이_표시된다() {
        assertEquals("경마 랭킹 · PlayZone 대결",
                HorseRaceEmbedFactory.ranking("서버", RaceType.VS_PLAYZONE, List.of()).getTitle());
        assertEquals("경마 랭킹 · 유저 대결",
                HorseRaceEmbedFactory.ranking("서버", RaceType.VS_USER, List.of()).getTitle());
    }

    @Test
    void 랭킹_기록이_없으면_안내_문구가_나온다() {
        MessageEmbed embed = HorseRaceEmbedFactory.ranking("서버", null, List.of());

        assertTrue(embed.getDescription().contains("아직 이 서버에 경마 기록이 없습니다"));
    }

    @Test
    void 랭킹_명령어와_유형_선택지가_JDA_검증을_통과한다() {
        SlashCommandData data = assertDoesNotThrow(() ->
                Commands.slash(CommandNames.HORSE_RANKING, "이 서버의 경마 랭킹을 확인합니다.")
                        .addOptions(new net.dv8tion.jda.api.interactions.commands.build.OptionData(
                                        net.dv8tion.jda.api.interactions.commands.OptionType.STRING,
                                        CommandNames.HORSE_OPTION_TYPE, "랭킹을 볼 경주 유형 (생략하면 전체)", false)
                                .addChoice("전체", CommandNames.HORSE_TYPE_ALL)
                                .addChoice("PlayZone 대결", CommandNames.HORSE_TYPE_PLAYZONE)
                                .addChoice("유저 대결", CommandNames.HORSE_TYPE_USER))
                        .setContexts(InteractionContextType.GUILD));

        assertEquals("경마랭킹", data.getName());
        assertEquals(3, data.getOptions().get(0).getChoices().size());
        assertFalse(data.getOptions().get(0).isRequired());
    }

    // ===== 기타 =====

    @Test
    void 이름의_마크다운_문자는_이스케이프된다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);

        MessageEmbed embed = HorseRaceEmbedFactory.raceFrame("*굵게*", match, match.frames().get(1), 1_000);

        assertTrue(embed.getDescription().contains("\\*굵게\\*"));
    }

    @Test
    void 시간_초과_화면이_만들어진다() {
        MessageEmbed embed = HorseRaceEmbedFactory.expired();

        assertTrue(embed.getDescription().contains("시간이 지났습니다"));
    }

    @Test
    void 경마_화면에도_불필요한_안내_문구가_없고_지갑_관련_문구가_없다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);
        List<MessageEmbed> embeds = List.of(
                HorseRaceEmbedFactory.raceFrame("민수", match, match.frames().get(1), 1_000),
                HorseRaceEmbedFactory.record("민수", AVATAR,
                        Map.of(RaceType.VS_PLAYZONE, new HorseRaceRecord(1, 1, 0))),
                HorseRaceEmbedFactory.expired());

        for (MessageEmbed embed : embeds) {
            String everything = embed.toData().toString();
            assertFalse(everything.contains("가상 재화"), everything);
            assertFalse(everything.contains("PlayZone AI"), everything);
            assertFalse(everything.contains("실제 돈"), everything);
            assertFalse(everything.contains("원 "), "금액 표시가 섞이면 안 됩니다: " + everything);
        }
    }

    @Test
    void 선두가_없는_프레임도_만들_수_있다() {
        RaceFrame tied = new RaceFrame(1, Map.of(Horse.WHITE, 5.0, Horse.BLACK, 5.0), null, List.of(), false);
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);

        assertNull(tied.leader());
        assertTrue(HorseRaceEmbedFactory.raceFrame("민수", match, tied, 1_000).getDescription().contains("동률"));
    }

    private static String fieldValue(MessageEmbed embed, String fieldName) {
        return embed.getFields().stream()
                .filter(field -> fieldName.equals(field.getName()))
                .map(MessageEmbed.Field::getValue)
                .findFirst()
                .orElseThrow(() -> new AssertionError("필드가 없습니다: " + fieldName));
    }
}
