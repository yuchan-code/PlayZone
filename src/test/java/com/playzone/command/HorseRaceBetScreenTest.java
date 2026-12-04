package com.playzone.command;

import com.playzone.RaceTestSupport;
import com.playzone.model.BetPreview;
import com.playzone.model.BetSettlement;
import com.playzone.model.BetStatus;
import com.playzone.model.Horse;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RaceMatch;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 경마 베팅의 버튼 ID, 선택 화면, 진행 화면, 결과 화면을 검증한다. */
class HorseRaceBetScreenTest {

    private static final long USER_ID = 123456789012345678L;

    // ===== 버튼 ID =====

    @Test
    void 버튼_ID에_베팅_금액이_담기고_다시_해석된다() {
        HorseRaceCustomId original = new HorseRaceCustomId(USER_ID, Horse.BLACK, 1_800_000_000_000L, 10_000);

        HorseRaceCustomId parsed = HorseRaceCustomId.parse(original.toId()).orElseThrow();

        assertEquals(original, parsed);
        assertEquals(10_000, parsed.betAmount());
        assertTrue(parsed.hasBet());
    }

    @Test
    void 예전_형식의_무료_버튼은_금액_0으로_해석되어_시작할_수_없는_버튼으로_구분된다() {
        HorseRaceCustomId parsed = HorseRaceCustomId.parse("horse-pick:123:1:999").orElseThrow();

        assertEquals(0, parsed.betAmount());
        assertFalse(parsed.hasBet());
    }

    @Test
    void 예전에_게시된_금액_0_버튼도_무료_버튼으로_구분된다() {
        HorseRaceCustomId parsed = HorseRaceCustomId.parse("horse-pick:123:2:999:0").orElseThrow();

        assertFalse(parsed.hasBet());   // 리스너는 이 버튼으로 경주를 시작하지 않고 안내만 한다
    }

    @Test
    void 잘못된_베팅_금액이_든_버튼은_해석되지_않는다() {
        assertTrue(HorseRaceCustomId.parse("horse-pick:1:1:1:-500").isEmpty());   // 음수
        assertTrue(HorseRaceCustomId.parse("horse-pick:1:1:1:abc").isEmpty());    // 숫자가 아님
        assertTrue(HorseRaceCustomId.parse("horse-pick:1:1:1:5:6").isEmpty());    // 값이 더 많음
    }

    @Test
    void 가장_큰_금액이어도_버튼_ID가_100자_이내이다() {
        HorseRaceCustomId extreme = new HorseRaceCustomId(
                Long.MAX_VALUE, Horse.BLACK, Long.MAX_VALUE, Long.MAX_VALUE);

        assertTrue(extreme.toId().length() <= 100, extreme.toId());
        assertEquals(Optional.of(extreme), HorseRaceCustomId.parse(extreme.toId()));
    }

    @Test
    void 베팅_선택_버튼은_두_버튼_모두_같은_금액을_담는다() {
        ActionRow row = HorseRaceEmbedFactory.selectionRow(USER_ID, 999L, 7_000);

        assertEquals(2, row.getButtons().size());
        assertEquals("1번 백마", row.getButtons().get(0).getLabel());
        assertEquals("2번 흑마", row.getButtons().get(1).getLabel());
        for (var button : row.getButtons()) {
            HorseRaceCustomId id = HorseRaceCustomId.parse(button.getCustomId()).orElseThrow();
            assertEquals(7_000, id.betAmount());
            assertEquals(USER_ID, id.userId());
        }
    }


    // ===== 명령어 정의 =====

    @Test
    void 경마_명령어의_베팅_옵션이_JDA_검증을_통과한다() {
        SlashCommandData data = assertDoesNotThrow(() ->
                Commands.slash(CommandNames.HORSE_RACE, "PlayZone과 말 한 마리씩 골라 경주합니다.")
                        .addOptions(new OptionData(OptionType.INTEGER, CommandNames.HORSE_OPTION_BET,
                                "베팅할 금액 (1,000원 이상)", true)
                                .setMinValue(1_000))
                        .setContexts(InteractionContextType.GUILD));

        assertEquals("경마", data.getName());
        assertEquals("베팅", data.getOptions().get(0).getName());
        assertEquals(OptionType.INTEGER, data.getOptions().get(0).getType());
        assertTrue(data.getOptions().get(0).isRequired());   // 베팅 필수 (무료 경주 없음)
    }

    // ===== 베팅 선택 화면 =====

    @Test
    void 베팅_선택_화면에_유형_금액_현재_잔액_예상_잔액이_표시된다() {
        BetPreview preview = new BetPreview(BetPreview.Status.OK, 10_000, 50_000);

        MessageEmbed embed = HorseRaceEmbedFactory.selection("민수", preview);

        assertEquals("PLAYZONE HORSE RACE", embed.getTitle());
        assertTrue(embed.getDescription().contains("1번 백마"));
        assertTrue(embed.getDescription().contains("2번 흑마"));
        assertEquals("PlayZone 대결 · 베팅", fieldValue(embed, "경주 유형"));
        assertEquals("10,000원", fieldValue(embed, "베팅 금액"));
        assertEquals("50,000원", fieldValue(embed, "현재 잔액"));
        assertEquals("40,000원", fieldValue(embed, "베팅 후 예상 잔액"));
        assertTrue(fieldValue(embed, "규칙").contains("20,000원"));   // 이기면 원금 포함 2배
    }

    @Test
    void 잔액을_전부_베팅하면_예상_잔액은_0원이다() {
        BetPreview preview = new BetPreview(BetPreview.Status.OK, 5_000, 5_000);

        assertEquals("0원", fieldValue(HorseRaceEmbedFactory.selection("민수", preview), "베팅 후 예상 잔액"));
    }

    @Test
    void 선택_화면에는_베팅이_필수이고_최소_금액이_안내되며_무료_문구가_없다() {
        MessageEmbed embed = HorseRaceEmbedFactory.selection("민수",
                new BetPreview(BetPreview.Status.OK, 1_000, 5_000));
        String everything = embed.toData().toString();

        assertTrue(fieldValue(embed, "규칙").contains("베팅은 필수입니다"));
        assertTrue(fieldValue(embed, "규칙").contains("최소 1,000원"));
        assertFalse(everything.contains("무료"));
        assertFalse(everything.contains("보상 없음"));
    }

    // ===== 진행 화면 =====

    @Test
    void 베팅_경주_진행_화면에_베팅_금액이_표시된다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);

        MessageEmbed small = HorseRaceEmbedFactory.raceFrame("민수", match, match.frames().get(1), 1_000);
        MessageEmbed bet = HorseRaceEmbedFactory.raceFrame("민수", match, match.frames().get(1), 10_000);

        assertTrue(bet.getFooter().getText().contains("베팅 10,000원"));
        // 트랙 그림은 베팅 금액과 상관없이 같다.
        assertEquals(small.getDescription(), bet.getDescription());
    }

    // ===== 결과 화면 =====

    @Test
    void 승리_화면에_선택한_말_우승한_말_결과_베팅_금액_획득_금액_최종_잔액이_표시된다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);
        BetSettlement settlement = new BetSettlement(1, BetStatus.WON, 10_000, 20_000, 60_000);

        MessageEmbed embed = HorseRaceEmbedFactory.raceResult("민수", match,
                new HorseRaceRecord(3, 2, 1), 10_000, settlement);

        assertEquals("승리!", embed.getTitle());
        assertEquals("PlayZone 대결 · 베팅", fieldValue(embed, "경주 유형"));
        assertEquals("1번 백마", fieldValue(embed, "선택한 말"));
        assertEquals("1번 백마", fieldValue(embed, "우승한 말"));
        assertEquals("승리", fieldValue(embed, "경주 결과"));
        assertEquals("10,000원", fieldValue(embed, "베팅 금액"));
        assertEquals("+20,000원 (원금 10,000원 + 순이익 10,000원)", fieldValue(embed, "획득 금액"));
        assertEquals("60,000원", fieldValue(embed, "최종 잔액"));
        assertEquals("총 3전 2승 1패 (승률 66.7%)", fieldValue(embed, "내 전적"));
    }

    @Test
    void 패배_화면에_손실_금액과_최종_잔액이_표시된다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.BLACK);
        BetSettlement settlement = new BetSettlement(1, BetStatus.LOST, 10_000, 0, 40_000);

        MessageEmbed embed = HorseRaceEmbedFactory.raceResult("민수", match,
                new HorseRaceRecord(1, 0, 1), 10_000, settlement);

        assertEquals("패배...", embed.getTitle());
        assertEquals("1번 백마", fieldValue(embed, "선택한 말"));
        assertEquals("2번 흑마", fieldValue(embed, "우승한 말"));
        assertEquals("패배", fieldValue(embed, "경주 결과"));
        assertEquals("-10,000원", fieldValue(embed, "손실 금액"));
        assertEquals("40,000원", fieldValue(embed, "최종 잔액"));
        assertTrue(embed.getFields().stream().noneMatch(f -> f.getName().contains("획득")));
    }

    @Test
    void 환불된_경우_환불_안내가_표시된다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);
        BetSettlement settlement = new BetSettlement(1, BetStatus.REFUNDED, 10_000, 10_000, 50_000);

        MessageEmbed embed = HorseRaceEmbedFactory.raceResult("민수", match, null, 10_000, settlement);

        assertTrue(fieldValue(embed, "환불").contains("10,000원"));
        assertEquals("50,000원", fieldValue(embed, "최종 잔액"));
    }

    @Test
    void 정산에_실패하면_오류_안내가_표시되고_금액은_환불될_예정이라고_알려준다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);

        MessageEmbed embed = HorseRaceEmbedFactory.raceResult("민수", match, null, 10_000, null);

        assertTrue(fieldValue(embed, "정산 오류").contains("환불"));
        assertEquals("10,000원", fieldValue(embed, "베팅 금액"));
        assertTrue(embed.getFields().stream().noneMatch(f -> "최종 잔액".equals(f.getName())));
    }

    @Test
    void 베팅_화면에도_불필요한_안내_문구가_없다() {
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);
        BetSettlement settlement = new BetSettlement(1, BetStatus.WON, 10_000, 20_000, 60_000);
        List<MessageEmbed> embeds = List.of(
                HorseRaceEmbedFactory.selection("민수", new BetPreview(BetPreview.Status.OK, 10_000, 50_000)),
                HorseRaceEmbedFactory.raceFrame("민수", match, match.frames().get(1), 10_000),
                HorseRaceEmbedFactory.raceResult("민수", match, null, 10_000, settlement));

        for (MessageEmbed embed : embeds) {
            String everything = embed.toData().toString();
            assertFalse(everything.contains("가상 재화"), everything);
            assertFalse(everything.contains("실제 돈"), everything);
            assertFalse(everything.contains("PlayZone AI"), everything);
        }
    }

    private static String fieldValue(MessageEmbed embed, String fieldName) {
        return embed.getFields().stream()
                .filter(field -> fieldName.equals(field.getName()))
                .map(MessageEmbed.Field::getValue)
                .findFirst()
                .orElseThrow(() -> new AssertionError("필드가 없습니다: " + fieldName));
    }
}
