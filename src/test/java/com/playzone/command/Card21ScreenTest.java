package com.playzone.command;

import com.playzone.model.BetPreview;
import com.playzone.model.BetStatus;
import com.playzone.model.Card21BetResult;
import com.playzone.model.Card21Record;
import com.playzone.model.RacePlayer;
import com.playzone.service.Card21Game;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.api.Test;

import static com.playzone.Card21TestSupport.deck;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 21점 카드게임 화면과 버튼 구성을 검증한다. */
class Card21ScreenTest {

    private static final long USER_ID = 42L;
    private static final RacePlayer PLAYER = new RacePlayer(USER_ID, "player", "플레이어");

    private static Card21Game game(String... codes) {
        return new Card21Game(7, 10L, "서버", PLAYER, deck(codes), 0);
    }

    private static String allText(MessageEmbed embed) {
        StringBuilder text = new StringBuilder(embed.getTitle()).append(embed.getDescription());
        embed.getFields().forEach(f -> text.append(f.getName()).append(f.getValue()));
        if (embed.getFooter() != null) {
            text.append(embed.getFooter().getText());
        }
        return text.toString();
    }

    // ===== 안내 화면 =====

    @Test
    void 안내_화면은_규칙과_게임_시작_버튼을_보여주고_카드는_보여주지_않는다() {
        MessageEmbed embed = Card21EmbedFactory.intro(new BetPreview(BetPreview.Status.OK, 1_000, 5_000));
        String text = allText(embed);

        assertEquals("21점 카드게임", embed.getTitle());
        assertTrue(text.contains("A: 1점 또는 11점"));
        assertTrue(text.contains("16점 이하면"));
        assertTrue(text.contains("베팅은 필수입니다"));
        assertTrue(text.contains("최소 1,000원"));
        assertFalse(text.contains("무료"));
        assertFalse(text.contains("[ "), "안내 화면에는 카드가 없어야 한다");

        Button start = Card21EmbedFactory.startRow(USER_ID, 999L, 1_000).getButtons().get(0);
        assertEquals("게임 시작하기", start.getLabel());
        Card21CustomId.Start parsed = Card21CustomId.parseStart(start.getCustomId()).orElseThrow();
        assertEquals(USER_ID, parsed.userId());
        assertEquals(999L, parsed.expiresAtMillis());
        assertEquals(1_000, parsed.betAmount());
        // 예전에 게시된 무료 버튼은 금액 0으로 해석되어 리스너가 시작하지 않고 안내만 한다.
        assertEquals(0, Card21CustomId.parseStart(Card21CustomId.startId(USER_ID, 999L, 0)).orElseThrow().betAmount());
        assertTrue(Card21CustomId.parse(start.getCustomId()).isEmpty());
    }

    @Test
    void 베팅_안내_화면은_금액과_예상_잔액과_정산_규칙을_보여준다() {
        String text = allText(Card21EmbedFactory.intro(
                new BetPreview(BetPreview.Status.OK, 3_000, 10_000)));

        assertTrue(text.contains("베팅 게임"));
        assertTrue(text.contains("3,000원"));
        assertTrue(text.contains("7,000원"));
        assertTrue(text.contains("6,000원 지급"));
        assertEquals(3_000, Card21CustomId.parseStart(
                        Card21EmbedFactory.startRow(USER_ID, 1L, 3_000).getButtons().get(0).getCustomId())
                .orElseThrow().betAmount());
    }

    // ===== 게임 화면 =====

    @Test
    void 진행_화면은_딜러의_두_번째_카드를_숨긴다() {
        // 플레이어 10♠ 5♦, 딜러 9♥ (숨김: K♣)
        Card21Game.View view = game("10S", "9H", "5D", "KC").view();
        MessageEmbed embed = Card21EmbedFactory.game("플레이어", view);
        String text = allText(embed);

        assertEquals("21점 카드게임", embed.getTitle());
        assertTrue(text.contains("10 ♠️") && text.contains("5 ♦️"));
        assertTrue(text.contains("15점"));
        assertTrue(text.contains("9 ♥️"));
        assertTrue(text.contains("[ ? ]"));   // 숨긴 카드 자리
        assertFalse(text.contains("K ♣️"), "숨긴 카드가 보이면 안 된다");
        assertFalse(text.contains("19점"), "딜러 점수가 보이면 안 된다");
    }

    @Test
    void 버튼_이름과_주인_정보가_들어_있고_진행_중에는_누를_수_있다() {
        Card21Game.View view = game("10S", "9H", "5D", "KC").view();
        ActionRow row = Card21EmbedFactory.buttons(view);

        Button hit = row.getButtons().get(0);
        Button stand = row.getButtons().get(1);
        assertEquals("카드 더 받기", hit.getLabel());
        assertEquals("여기서 멈추기", stand.getLabel());
        assertFalse(hit.isDisabled());
        assertFalse(stand.isDisabled());

        Card21CustomId.Parsed parsed = Card21CustomId.parse(hit.getCustomId()).orElseThrow();
        assertEquals(Card21CustomId.Move.HIT, parsed.move());
        assertEquals(7, parsed.gameId());
        assertEquals(USER_ID, parsed.userId());
        assertEquals(Card21CustomId.Move.STAND,
                Card21CustomId.parse(stand.getCustomId()).orElseThrow().move());
    }

    @Test
    void 결과_화면은_딜러_카드를_공개하고_승패와_이유와_전적을_보여주며_버튼을_비활성화한다() {
        Card21Game game = game("10S", "9H", "9D", "KC");   // 19 vs 19
        game.stand();
        Card21Game.View view = game.view();

        String text = allText(Card21EmbedFactory.game("플레이어", view, new Card21Record(4, 2, 1, 1), null));
        assertTrue(text.contains("K ♣️"));
        assertTrue(text.contains("무승부"));
        assertTrue(text.contains("점수가 같습니다."));
        assertTrue(text.contains("2승 1패 1무"));

        Card21EmbedFactory.buttons(view).getButtons().forEach(b -> assertTrue(b.isDisabled()));
    }

    @Test
    void 처음_두_장으로_21점이면_21점_완성으로_표시한다() {
        Card21Game.View view = game("AS", "9H", "KD", "8C").view();
        String text = allText(Card21EmbedFactory.game("플레이어", view, Card21Record.empty(), null));

        assertTrue(text.contains("21점 완성"));
        assertTrue(text.contains("승리"));
    }

    @Test
    void 베팅_게임은_진행_중에_베팅_금액을_보여주고_결과에_지급_금액과_잔액을_보여준다() {
        Card21Game game = new Card21Game(7, 10L, "서버", PLAYER, deck("10S", "10H", "8D", "7C"),
                0, 1, 2_000);
        assertTrue(allText(Card21EmbedFactory.game("플레이어", game.view())).contains("베팅 2,000원"));

        game.stand();   // 18 vs 17 승리
        Card21Game.View view = game.view();
        String won = allText(Card21EmbedFactory.game("플레이어", view, new Card21Record(1, 1, 0, 0),
                new Card21BetResult(2_000, BetStatus.WON, 4_000, 12_000)));
        assertTrue(won.contains("+4,000원"));
        assertTrue(won.contains("12,000원"));

        String lost = allText(Card21EmbedFactory.game("플레이어", view, new Card21Record(1, 0, 1, 0),
                new Card21BetResult(2_000, BetStatus.LOST, 0, 8_000)));
        assertTrue(lost.contains("-2,000원"));
    }

    @Test
    void 다른_기능의_버튼이나_잘못된_형식은_해석하지_않는다() {
        assertFalse(Card21CustomId.isCard21Button("card-start:1:2:0"));
        assertTrue(Card21CustomId.parse("c21-hit:abc:1").isEmpty());
        assertTrue(Card21CustomId.parse("c21-stand:1").isEmpty());
        assertTrue(Card21CustomId.parse(null).isEmpty());
        assertTrue(Card21CustomId.parseStart("c21-start:1:2").isEmpty());
        assertTrue(Card21CustomId.parseStart("c21-start:1:2:-5").isEmpty());
    }
}
