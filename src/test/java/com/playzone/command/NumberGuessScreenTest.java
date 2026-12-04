package com.playzone.command;

import com.playzone.model.NumberGuessGame;
import com.playzone.model.NumberGuessPreview;
import com.playzone.model.NumberGuessRecord;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 숫자 맞추기 화면, 버튼 ID와 베팅 공통 안내 문구를 검증한다. */
class NumberGuessScreenTest {

    private static final long USER_ID = 123456789012345678L;

    private static String fieldValue(MessageEmbed embed, String name) {
        return embed.getFields().stream().filter(f -> name.equals(f.getName())).findFirst()
                .orElseThrow(() -> new AssertionError("필드 없음: " + name)).getValue();
    }

    private static NumberGuessGame game(int answer, List<Integer> guesses, NumberGuessGame.Status status,
                                        int solved, long payout) {
        return new NumberGuessGame(7, 1, USER_ID, 1_000, 3_000, answer, guesses, status, solved, payout, 0, 0);
    }

    @Test
    void 안내_화면에_규칙_배당표_보관_금액_잔액_예상_잔액이_표시된다() {
        MessageEmbed embed = NumberGuessEmbedFactory.intro(
                new NumberGuessPreview(NumberGuessPreview.Status.OK, 1_000, 3_000, 10_000, 3_333));

        String table = fieldValue(embed, "배당표 (베팅 1,000원 기준)");
        assertTrue(table.contains("1번째 성공 · 순손익 +4,000원 (지급 7,000원)"));
        assertTrue(table.contains("5번째 성공 · 순손익 0원 (지급 3,000원)"));
        assertTrue(table.contains("모두 실패 · 순손익 -3,000원 (지급 0원)"));
        assertEquals("3,000원", fieldValue(embed, "보관 금액 (3배)"));
        assertEquals("10,000원", fieldValue(embed, "현재 잔액"));
        assertEquals("7,000원", fieldValue(embed, "시작 후 예상 잔액"));
        assertTrue(fieldValue(embed, "게임 규칙").contains("힌트 없음"));
        assertTrue(fieldValue(embed, "게임 규칙").contains("베팅은 필수입니다"));
        assertFalse(embed.toData().toString().contains("무료"));
    }

    @Test
    void 진행_화면에는_시도_기록_남은_기회_예상_순손익이_있고_정답은_없다() {
        NumberGuessGame game = game(9, List.of(7, 2), NumberGuessGame.Status.ACTIVE, 0, 0);

        MessageEmbed embed = NumberGuessEmbedFactory.inProgress("민수", game);

        assertEquals("1번째 7 틀림\n2번째 2 틀림", fieldValue(embed, "시도 기록"));
        assertEquals("3번", fieldValue(embed, "남은 기회"));
        assertEquals("순손익 +2,000원", fieldValue(embed, "이번에 맞히면"));
        assertTrue(embed.getFields().stream().noneMatch(f -> "정답".equals(f.getName())));
    }

    @Test
    void 숫자_버튼은_5개씩_2줄이고_고른_숫자만_비활성화된다() {
        List<ActionRow> rows = NumberGuessEmbedFactory.numberRows(
                game(9, List.of(7, 2), NumberGuessGame.Status.ACTIVE, 0, 0));

        assertEquals(2, rows.size());
        assertEquals(5, rows.get(0).getButtons().size());
        assertEquals(5, rows.get(1).getButtons().size());
        assertTrue(rows.get(0).getButtons().get(1).isDisabled());    // 2
        assertTrue(rows.get(1).getButtons().get(1).isDisabled());    // 7
        assertFalse(rows.get(1).getButtons().get(3).isDisabled());   // 9 (정답이지만 다른 버튼과 같다)
        assertEquals(Optional.of(new NumberGuessCustomId.Pick(7, USER_ID, 9)),
                NumberGuessCustomId.parsePick(rows.get(1).getButtons().get(3).getCustomId()));
    }

    @Test
    void 결과_화면에_정답_시도_기록_금액과_순손익이_표시된다() {
        NumberGuessGame success = game(9, List.of(7, 9), NumberGuessGame.Status.SUCCESS, 2, 6_000);
        MessageEmbed embed = NumberGuessEmbedFactory.result("민수", success, 13_000,
                new NumberGuessRecord(1, 1, 0, List.of(0L, 1L, 0L, 0L, 0L), 3_000, 1, 1));

        assertEquals("**9**", fieldValue(embed, "정답"));
        assertEquals("2번째 성공", fieldValue(embed, "결과"));
        assertEquals("1번째 7 틀림\n2번째 9 맞음", fieldValue(embed, "시도 기록"));
        assertEquals("6,000원", fieldValue(embed, "지급액"));
        assertEquals("+3,000원", fieldValue(embed, "순손익"));
        assertEquals("13,000원", fieldValue(embed, "최종 잔액"));

        NumberGuessGame failed = game(9, List.of(1, 2, 3, 4, 5), NumberGuessGame.Status.FAILED, 0, 0);
        MessageEmbed lost = NumberGuessEmbedFactory.result("민수", failed, -1, null);
        assertEquals("5번 모두 실패", fieldValue(lost, "결과"));
        assertEquals("-3,000원", fieldValue(lost, "순손익"));
        assertTrue(lost.getFields().stream().noneMatch(f -> "최종 잔액".equals(f.getName())));
    }

    @Test
    void 전적_화면에_시도별_성공과_누적_순손익과_연속_성공이_표시된다() {
        MessageEmbed embed = NumberGuessEmbedFactory.record("민수", null,
                new NumberGuessRecord(4, 3, 1, List.of(1L, 0L, 2L, 0L, 0L), -1_000, 2, 3));

        assertEquals("75.0%", fieldValue(embed, "승률"));
        assertTrue(fieldValue(embed, "시도별 성공").contains("3번째: 2회"));
        assertEquals("-1,000원", fieldValue(embed, "누적 순손익"));
        assertEquals("현재 2연속 · 최대 3연속", fieldValue(embed, "연속 성공"));
        assertTrue(NumberGuessEmbedFactory.record("민수", null, NumberGuessRecord.empty())
                .getDescription().contains("기록이 없습니다"));
    }

    @Test
    void 버튼_ID는_해석하면_원래_값으로_돌아오고_100자_이내이다() {
        String start = NumberGuessCustomId.startId(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);
        String pick = NumberGuessCustomId.pickId(Long.MAX_VALUE, Long.MAX_VALUE, 10);

        assertTrue(start.length() <= 100 && pick.length() <= 100);
        assertEquals(Optional.of(new NumberGuessCustomId.Start(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE)),
                NumberGuessCustomId.parseStart(start));
        assertTrue(NumberGuessCustomId.parseStart("ng-start:1:2:-5").isEmpty());
        assertTrue(NumberGuessCustomId.parsePick("ng-pick:1:2").isEmpty());
        assertFalse(NumberGuessCustomId.isNumberGuessButton("card-start:1:2:0"));
    }

    @Test
    void 잔액이_부족하고_최소_금액보다_적으면_재화를_얻는_방법을_안내한다() {
        String low = BetMessages.insufficientFunds(500, 1_000, 1_000);
        String enough = BetMessages.insufficientFunds(5_000, 10_000, 1_000);

        assertTrue(low.contains("잔액이 부족합니다"));
        assertTrue(low.contains("/출석") && low.contains("/돈줘"));
        assertTrue(enough.contains("잔액이 부족합니다"));
        assertFalse(enough.contains("/출석"));
        assertTrue(BetMessages.betRequired("경마", "베팅", 1_000).contains("/경마 `베팅:금액`"));
    }
}
