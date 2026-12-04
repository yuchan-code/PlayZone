package com.playzone.command;

import com.playzone.model.BetPreview;
import com.playzone.model.Card;
import com.playzone.model.CardDuelBetResult;
import com.playzone.model.CardDuelGame;
import com.playzone.model.CardDuelHand;
import com.playzone.model.CardDuelOutcome;
import com.playzone.model.CardDuelRecord;
import com.playzone.model.CardRank;
import com.playzone.model.CardSuit;
import com.playzone.service.CardDeck;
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
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 카드 대결의 안내, 진행, 결과, 전적 화면과 버튼 ID를 검증한다. */
class CardDuelScreenTest {

    private static final long GUILD_ID = 111111111111111111L;
    private static final long USER_ID = 123456789012345678L;
    private static final String AVATAR = "https://cdn.discordapp.com/embed/avatars/0.png";

    private static final Card Q_HEART = new Card(CardRank.QUEEN, CardSuit.HEART);
    private static final Card FOUR_SPADE = new Card(CardRank.FOUR, CardSuit.SPADE);
    private static final Card EIGHT_CLUB = new Card(CardRank.EIGHT, CardSuit.CLUB);
    private static final Card K_DIAMOND = new Card(CardRank.KING, CardSuit.DIAMOND);
    private static final Card FIVE_CLUB = new Card(CardRank.FIVE, CardSuit.CLUB);

    // ===== 안내 화면 =====

    @Test
    void 안내_화면에_제목_설명_점수_안내_게임_규칙이_표시된다() {
        MessageEmbed embed = CardDuelEmbedFactory.intro(new BetPreview(BetPreview.Status.OK, 1_000, 5_000));

        assertEquals("카드 대결 · CARD DUEL", embed.getTitle());
        assertEquals("트럼프 카드 두 장을 뽑아 PlayZone과 승부를 겨루는 게임입니다.", embed.getDescription());

        String scores = fieldValue(embed, "카드 점수 안내");
        assertTrue(scores.contains("J(잭): 11점"));
        assertTrue(scores.contains("Q(퀸): 12점"));
        assertTrue(scores.contains("K(킹): 13점"));
        assertTrue(scores.contains("A(에이스): 14점"));
        assertTrue(scores.contains("2~10: 카드 숫자 그대로"));

        String rules = fieldValue(embed, "게임 규칙");
        assertTrue(rules.contains("사용자와 PlayZone이 각각 두 장의 카드를 받습니다."));
        assertTrue(rules.contains("처음에는 각자 첫 번째 카드만 공개됩니다."));
        assertTrue(rules.contains("결과 확인하기 버튼을 누르면 두 번째 카드가 공개됩니다."));
        assertTrue(rules.contains("두 장의 카드 점수를 합산하여 높은 쪽이 승리합니다."));
        assertTrue(rules.contains("같은 점수라면 무승부입니다."));
        assertTrue(rules.contains("점수에 영향을 주지 않습니다"));   // 문양
    }

    @Test
    void 안내_화면에는_베팅이_필수이고_최소_금액이_안내되며_무료_문구가_없다() {
        MessageEmbed embed = CardDuelEmbedFactory.intro(new BetPreview(BetPreview.Status.OK, 1_000, 5_000));
        String everything = embed.toData().toString();

        assertTrue(fieldValue(embed, "베팅 규칙").contains("베팅은 필수입니다"));
        assertTrue(fieldValue(embed, "베팅 규칙").contains("최소 1,000원"));
        assertFalse(everything.contains("무료"));
        assertFalse(everything.contains("보상 없음"));
        assertTrue(embed.getFields().stream().noneMatch(f -> "보상".equals(f.getName())));
    }

    @Test
    void 베팅_안내_화면에_유형_금액_현재_잔액_예상_잔액_정산_규칙이_표시된다() {
        MessageEmbed embed = CardDuelEmbedFactory.intro(new BetPreview(BetPreview.Status.OK, 10_000, 50_000));

        assertEquals("카드 대결 · CARD DUEL", embed.getTitle());
        assertEquals("베팅 게임", fieldValue(embed, "게임 유형"));
        assertEquals("10,000원", fieldValue(embed, "베팅 금액"));
        assertEquals("50,000원", fieldValue(embed, "현재 잔액"));
        assertEquals("40,000원", fieldValue(embed, "베팅 후 예상 잔액"));
        String rules = fieldValue(embed, "베팅 규칙");
        assertTrue(rules.contains("게임을 시작하면 베팅 금액이 먼저 차감됩니다."));
        assertTrue(rules.contains("승리: 원금을 포함해 20,000원 지급"));
        assertTrue(rules.contains("패배: 베팅 금액을 돌려받지 못합니다."));
        assertTrue(rules.contains("무승부: 베팅 금액 전액 환불"));
        // 점수 안내와 게임 규칙은 그대로 있다.
        assertTrue(embed.getFields().stream().anyMatch(f -> "카드 점수 안내".equals(f.getName())));
        assertTrue(embed.getFields().stream().anyMatch(f -> "게임 규칙".equals(f.getName())));
    }

    @Test
    void 잔액을_전부_베팅하면_예상_잔액은_0원이다() {
        MessageEmbed embed = CardDuelEmbedFactory.intro(new BetPreview(BetPreview.Status.OK, 5_000, 5_000));

        assertEquals("0원", fieldValue(embed, "베팅 후 예상 잔액"));
    }

    @Test
    void 시작_버튼은_하나이고_게임_시작하기_라벨이며_사용자와_만료_시각이_담긴다() {
        ActionRow row = CardDuelEmbedFactory.startRow(USER_ID, 999L, 1_000);

        assertEquals(1, row.getButtons().size());
        assertEquals("게임 시작하기", row.getButtons().get(0).getLabel());
        assertEquals(Optional.of(new CardDuelCustomId.Start(USER_ID, 999L, 1_000)),
                CardDuelCustomId.parseStart(row.getButtons().get(0).getCustomId()));
        assertTrue(CardDuelCustomId.parseStart(row.getButtons().get(0).getCustomId()).orElseThrow().hasBet());
    }

    @Test
    void 베팅_시작_버튼에는_베팅_금액이_담긴다() {
        ActionRow row = CardDuelEmbedFactory.startRow(USER_ID, 999L, 7_000);

        CardDuelCustomId.Start start = CardDuelCustomId.parseStart(row.getButtons().get(0).getCustomId()).orElseThrow();
        assertEquals(new CardDuelCustomId.Start(USER_ID, 999L, 7_000), start);
        assertEquals(7_000, start.betAmount());
    }

    @Test
    void 안내_화면에는_카드_배분_결과가_없다() {
        String everything = CardDuelEmbedFactory.intro(new BetPreview(BetPreview.Status.OK, 1_000, 5_000))
                .toData().toString();

        assertFalse(everything.contains("• ?"));   // 숨긴 카드 자리가 없다
        assertFalse(everything.contains("승리!"));
    }

    // ===== 진행 화면: 첫 번째 카드만 공개 =====

    @Test
    void 진행_화면에는_각자_첫_번째_카드만_보이고_두_번째는_가려진다() {
        CardDuelGame game = game(Q_HEART, FOUR_SPADE, EIGHT_CLUB, K_DIAMOND, CardDuelOutcome.PLAYZONE_WIN);

        MessageEmbed embed = CardDuelEmbedFactory.inProgress("민수", game);
        String text = embed.getDescription();

        assertEquals("카드 대결 진행 중", embed.getTitle());
        assertTrue(text.contains("**사용자 · 민수**"));
        assertTrue(text.contains("**PlayZone**"));
        assertTrue(text.contains("**Q** ♥️"));            // 사용자의 첫 번째 카드
        assertTrue(text.contains("**8** ♣️"));            // PlayZone의 첫 번째 카드
        assertEquals(2, text.split("• \\?", -1).length - 1);  // 두 번째 카드 자리는 "• ?" 두 개
        assertTrue(text.contains("결과 · 버튼을 눌러 확인"));
        assertFalse(text.contains("**4** ♠️"));           // 숨겨진 카드: 사용자 두 번째
        assertFalse(text.contains("**K** ♦️"));           // 숨겨진 카드: PlayZone 두 번째
    }

    @Test
    void 베팅_게임_진행_화면은_베팅_금액만_더_보이고_카드_결과는_여전히_가려진다() {
        CardDuelGame bet = betGame(Q_HEART, FOUR_SPADE, EIGHT_CLUB, K_DIAMOND,
                CardDuelOutcome.PLAYZONE_WIN, 10_000, CardDuelGame.BetStatus.HELD);
        CardDuelGame free = game(Q_HEART, FOUR_SPADE, EIGHT_CLUB, K_DIAMOND, CardDuelOutcome.PLAYZONE_WIN);

        MessageEmbed betEmbed = CardDuelEmbedFactory.inProgress("민수", bet);
        MessageEmbed freeEmbed = CardDuelEmbedFactory.inProgress("민수", free);

        assertTrue(betEmbed.getFooter().getText().contains("베팅 10,000원"));
        assertFalse(freeEmbed.getFooter().getText().contains("베팅"));
        assertEquals(freeEmbed.getDescription(), betEmbed.getDescription());   // 카드 영역은 동일
        String everything = betEmbed.toData().toString() + betEmbed.getDescription();
        assertFalse(everything.contains("**4** ♠️"));
        assertFalse(everything.contains("**K** ♦️"));
        assertFalse(everything.contains("지급"));
        assertFalse(everything.contains("손실"));
    }

    @Test
    void 진행_화면은_수백_판의_무작위_게임에서도_두_번째_카드와_점수와_결과를_노출하지_않는다() {
        Random random = new Random(2026);
        for (int i = 0; i < 500; i++) {
            CardDeck deck = CardDeck.shuffled(random);
            Card userFirst = deck.draw();
            Card playzoneFirst = deck.draw();
            Card userSecond = deck.draw();
            Card playzoneSecond = deck.draw();
            CardDuelHand userHand = new CardDuelHand(userFirst, userSecond);
            CardDuelHand playzoneHand = new CardDuelHand(playzoneFirst, playzoneSecond);
            CardDuelOutcome outcome = CardDuelOutcome.decide(userHand.score(), playzoneHand.score());
            long bet = i % 2 == 0 ? 0 : 5_000;   // 무료 게임과 베팅 게임을 모두 검사한다.
            CardDuelGame game = new CardDuelGame(i + 1, GUILD_ID, USER_ID, userHand, playzoneHand,
                    outcome, CardDuelGame.Status.DEALT, CardDuelGame.RewardStatus.NONE, 0, 0, 0,
                    bet, bet > 0 ? CardDuelGame.BetStatus.HELD : CardDuelGame.BetStatus.NONE, 0, false);

            MessageEmbed embed = CardDuelEmbedFactory.inProgress("민수", game);
            // JSON 전체와 설명, 제목을 모두 검사 대상으로 한다. (이모지가 JSON에서 어떻게 표현되든 설명 문자열로 확인된다)
            String embedText = embed.toData().toString() + "\n" + embed.getTitle() + "\n"
                    + embed.getDescription();
            ActionRow row = CardDuelEmbedFactory.revealRow(game.id(), USER_ID);
            String buttons = row.getButtons().get(0).getCustomId() + row.getButtons().get(0).getLabel();

            for (Card hidden : List.of(userSecond, playzoneSecond)) {
                assertFalse(embedText.contains(CardDuelEmbedFactory.face(hidden)), "게임 " + i + " 카드 노출");
                assertFalse(embedText.contains(hidden.display()), "게임 " + i);
                assertFalse(buttons.contains(hidden.code()), "게임 " + i + " 버튼에 카드 코드");
            }
            assertFalse(embedText.contains("점"), "게임 " + i + " 점수 노출");
            assertFalse(embedText.contains("승리"), "게임 " + i + " 결과 노출");
            assertFalse(embedText.contains("패배"), "게임 " + i + " 결과 노출");
            assertFalse(embedText.contains("무승부"), "게임 " + i + " 결과 노출");
            assertFalse(embedText.contains("지급"), "게임 " + i + " 정산 노출");
            assertTrue(embedText.contains(CardDuelEmbedFactory.face(userFirst)), "게임 " + i);
            assertTrue(embedText.contains(CardDuelEmbedFactory.face(playzoneFirst)), "게임 " + i);
        }
    }

    @Test
    void 결과_확인_버튼에는_게임_번호와_사용자만_담기고_카드_값은_없다() {
        ActionRow row = CardDuelEmbedFactory.revealRow(77, USER_ID);

        assertEquals(1, row.getButtons().size());
        assertEquals("결과 확인하기", row.getButtons().get(0).getLabel());
        assertEquals("card-reveal:77:" + USER_ID, row.getButtons().get(0).getCustomId());
        assertEquals(Optional.of(new CardDuelCustomId.Reveal(77, USER_ID)),
                CardDuelCustomId.parseReveal(row.getButtons().get(0).getCustomId()));
    }

    // ===== 결과 화면 =====

    @Test
    void PlayZone이_이기는_결과_화면이_두_사람의_카드와_점수를_모두_보여준다() {
        // 예시 화면: 사용자 Q♥ + 4♠ = 16, PlayZone 8♣ + K♦ = 21
        CardDuelGame game = game(Q_HEART, FOUR_SPADE, EIGHT_CLUB, K_DIAMOND, CardDuelOutcome.PLAYZONE_WIN);

        MessageEmbed embed = CardDuelEmbedFactory.result("민수", game, CardDuelBetResult.none(), null);
        String text = embed.getDescription();

        assertEquals("카드 대결 결과 · 패배", embed.getTitle());
        assertTrue(text.contains("**Q** ♥️ + **4** ♠️\n12 + 4 = 16점"));
        assertTrue(text.contains("**8** ♣️ + **K** ♦️\n8 + 13 = 21점"));
        assertTrue(text.contains("PlayZone 승리!"));
        assertTrue(text.contains("16점 vs 21점"));
    }

    @Test
    void 사용자가_이기는_결과_화면과_무승부_결과_화면은_제목_색_문구가_다르다() {
        CardDuelGame win = game(K_DIAMOND, EIGHT_CLUB, Q_HEART, FOUR_SPADE, CardDuelOutcome.USER_WIN);
        CardDuelGame lose = game(Q_HEART, FOUR_SPADE, EIGHT_CLUB, K_DIAMOND, CardDuelOutcome.PLAYZONE_WIN);
        CardDuelGame draw = game(K_DIAMOND, FOUR_SPADE, Q_HEART, FIVE_CLUB, CardDuelOutcome.DRAW);   // 13+4 = 12+5 = 17

        MessageEmbed winEmbed = CardDuelEmbedFactory.result("민수", win, CardDuelBetResult.none(), null);
        MessageEmbed loseEmbed = CardDuelEmbedFactory.result("민수", lose, CardDuelBetResult.none(), null);
        MessageEmbed drawEmbed = CardDuelEmbedFactory.result("민수", draw, CardDuelBetResult.none(), null);

        assertEquals("카드 대결 결과 · 승리!", winEmbed.getTitle());
        assertEquals("카드 대결 결과 · 패배", loseEmbed.getTitle());
        assertEquals("카드 대결 결과 · 무승부", drawEmbed.getTitle());
        assertTrue(winEmbed.getDescription().contains("사용자 승리!"));
        assertTrue(drawEmbed.getDescription().contains("무승부!"));
        assertTrue(drawEmbed.getDescription().contains("17점 vs 17점"));
        assertNotEquals(winEmbed.getColor(), loseEmbed.getColor());
        assertNotEquals(winEmbed.getColor(), drawEmbed.getColor());
        assertNotEquals(loseEmbed.getColor(), drawEmbed.getColor());
    }

    @Test
    void 무료_게임은_이겨도_정산_칸이_없고_보상이_표시되지_않는다() {
        CardDuelGame win = game(K_DIAMOND, EIGHT_CLUB, Q_HEART, FOUR_SPADE, CardDuelOutcome.USER_WIN);

        MessageEmbed embed = CardDuelEmbedFactory.result("민수", win, CardDuelBetResult.none(), null);

        assertTrue(embed.getFields().isEmpty());
        assertFalse(embed.toData().toString().contains("보상"));
        assertFalse(embed.toData().toString().contains("10,000원"));
    }

    @Test
    void 베팅_승리_결과_화면에_베팅액_결과_지급액_잔액이_표시된다() {
        CardDuelGame game = betGame(K_DIAMOND, EIGHT_CLUB, Q_HEART, FOUR_SPADE,
                CardDuelOutcome.USER_WIN, 10_000, CardDuelGame.BetStatus.WON);
        CardDuelBetResult bet = new CardDuelBetResult(10_000, CardDuelGame.BetStatus.WON, 20_000, 60_000);

        MessageEmbed embed = CardDuelEmbedFactory.result("민수", game, bet, new CardDuelRecord(3, 2, 1, 0, 2, 2));

        assertEquals("카드 대결 결과 · 승리!", embed.getTitle());
        assertEquals("10,000원", fieldValue(embed, "베팅 금액"));
        assertEquals("승리", fieldValue(embed, "정산 결과"));
        assertEquals("+20,000원 (원금 10,000원 + 순이익 10,000원)", fieldValue(embed, "지급 금액"));
        assertEquals("60,000원", fieldValue(embed, "현재 잔액"));
        assertEquals("총 3전 2승 1패 0무 (승률 66.7%)\n현재 2연승 · 최대 2연승", fieldValue(embed, "내 전적"));
    }

    @Test
    void 베팅_패배_결과_화면에_손실_금액과_잔액이_표시된다() {
        CardDuelGame game = betGame(Q_HEART, FOUR_SPADE, EIGHT_CLUB, K_DIAMOND,
                CardDuelOutcome.PLAYZONE_WIN, 10_000, CardDuelGame.BetStatus.LOST);
        CardDuelBetResult bet = new CardDuelBetResult(10_000, CardDuelGame.BetStatus.LOST, 0, 40_000);

        MessageEmbed embed = CardDuelEmbedFactory.result("민수", game, bet, null);

        assertEquals("10,000원", fieldValue(embed, "베팅 금액"));
        assertEquals("패배", fieldValue(embed, "정산 결과"));
        assertEquals("-10,000원", fieldValue(embed, "손실 금액"));
        assertEquals("40,000원", fieldValue(embed, "현재 잔액"));
        assertTrue(embed.getFields().stream().noneMatch(f -> "지급 금액".equals(f.getName())));
    }

    @Test
    void 베팅_무승부_결과_화면에_전액_환불이_표시된다() {
        CardDuelGame game = betGame(K_DIAMOND, FOUR_SPADE, Q_HEART, FIVE_CLUB,
                CardDuelOutcome.DRAW, 10_000, CardDuelGame.BetStatus.REFUNDED);
        CardDuelBetResult bet = new CardDuelBetResult(10_000, CardDuelGame.BetStatus.REFUNDED, 10_000, 50_000);

        MessageEmbed embed = CardDuelEmbedFactory.result("민수", game, bet, null);

        assertEquals("무승부", fieldValue(embed, "정산 결과"));
        assertEquals("베팅 금액 10,000원 전액 환불", fieldValue(embed, "환불 금액"));
        assertEquals("50,000원", fieldValue(embed, "현재 잔액"));
    }

    @Test
    void 이미_공개된_게임을_다시_보여줄_때는_저장된_정산을_보여주고_잔액은_생략한다() {
        CardDuelGame game = new CardDuelGame(1, GUILD_ID, USER_ID,
                new CardDuelHand(K_DIAMOND, EIGHT_CLUB), new CardDuelHand(Q_HEART, FOUR_SPADE),
                CardDuelOutcome.USER_WIN, CardDuelGame.Status.REVEALED, CardDuelGame.RewardStatus.NONE,
                0, 0, 0, 10_000, CardDuelGame.BetStatus.WON, 20_000, false);

        MessageEmbed embed = CardDuelEmbedFactory.result("민수", game, CardDuelBetResult.fromGame(game), null);

        assertEquals("+20,000원 (원금 10,000원 + 순이익 10,000원)", fieldValue(embed, "지급 금액"));
        assertTrue(embed.getFields().stream().noneMatch(f -> "현재 잔액".equals(f.getName())));
    }

    @Test
    void 이름의_마크다운_문자는_이스케이프된다() {
        CardDuelGame game = game(Q_HEART, FOUR_SPADE, EIGHT_CLUB, K_DIAMOND, CardDuelOutcome.PLAYZONE_WIN);

        assertTrue(CardDuelEmbedFactory.inProgress("*굵게*", game).getDescription().contains("\\*굵게\\*"));
        assertTrue(CardDuelEmbedFactory.result("*굵게*", game, CardDuelBetResult.none(), null)
                .getDescription().contains("\\*굵게\\*"));
    }

    // ===== 카드 표시 =====

    @Test
    void 카드는_숫자와_문양_이모지로_표시된다() {
        assertEquals("**Q** ♥️", CardDuelEmbedFactory.face(Q_HEART));
        assertEquals("**4** ♠️", CardDuelEmbedFactory.face(FOUR_SPADE));
        assertEquals("**8** ♣️", CardDuelEmbedFactory.face(EIGHT_CLUB));
        assertEquals("**K** ♦️", CardDuelEmbedFactory.face(K_DIAMOND));
        assertEquals("**10** ♥️", CardDuelEmbedFactory.face(new Card(CardRank.TEN, CardSuit.HEART)));
        assertEquals("**A** ♠️", CardDuelEmbedFactory.face(new Card(CardRank.ACE, CardSuit.SPADE)));
    }

    // ===== 전적 화면 =====

    @Test
    void 전적_화면에_총_게임_승_패_무_승률_연승이_표시된다() {
        MessageEmbed embed = CardDuelEmbedFactory.record("민수", AVATAR, new CardDuelRecord(8, 6, 1, 1, 3, 3));

        assertEquals("카드 대결 전적", embed.getTitle());
        assertEquals("8회", fieldValue(embed, "총 게임"));
        assertEquals("6회", fieldValue(embed, "승리"));
        assertEquals("1회", fieldValue(embed, "패배"));
        assertEquals("1회", fieldValue(embed, "무승부"));
        assertEquals("75.0%", fieldValue(embed, "승률"));
        assertEquals("3연승", fieldValue(embed, "현재 연승"));
        assertEquals("3연승", fieldValue(embed, "최대 연승"));
        assertEquals("민수", embed.getAuthor().getName());
        assertEquals(AVATAR, embed.getThumbnail().getUrl());
    }

    @Test
    void 전적이_없으면_안내_문구가_나온다() {
        MessageEmbed embed = CardDuelEmbedFactory.record("신규", AVATAR, CardDuelRecord.empty());

        assertTrue(embed.getDescription().contains("아직 카드 대결 기록이 없습니다"));
        assertTrue(embed.getDescription().contains("/카드대결"));
        assertTrue(embed.getFields().isEmpty());
    }

    // ===== 버튼 ID =====

    @Test
    void 버튼_ID는_해석하면_원래_값으로_돌아온다() {
        assertEquals(Optional.of(new CardDuelCustomId.Start(USER_ID, 1_800_000_000_000L, 25_000)),
                CardDuelCustomId.parseStart(CardDuelCustomId.startId(USER_ID, 1_800_000_000_000L, 25_000)));
        assertEquals(Optional.of(new CardDuelCustomId.Reveal(Long.MAX_VALUE, Long.MAX_VALUE)),
                CardDuelCustomId.parseReveal(CardDuelCustomId.revealId(Long.MAX_VALUE, Long.MAX_VALUE)));
        assertTrue(CardDuelCustomId.revealId(Long.MAX_VALUE, Long.MAX_VALUE).length() <= 100);
        assertTrue(CardDuelCustomId.startId(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE).length() <= 100);
    }

    @Test
    void 예전_무료_게임_시작_버튼은_금액_0으로_해석되어_시작할_수_없는_버튼으로_구분된다() {
        CardDuelCustomId.Start old = CardDuelCustomId.parseStart("card-start:123:999").orElseThrow();
        CardDuelCustomId.Start zero = CardDuelCustomId.parseStart("card-start:123:999:0").orElseThrow();

        assertEquals(0, old.betAmount());
        assertFalse(old.hasBet());    // 리스너는 이 버튼으로 게임을 시작하지 않고 안내만 한다
        assertFalse(zero.hasBet());
    }

    @Test
    void 올바르지_않은_버튼_ID는_해석되지_않는다() {
        assertTrue(CardDuelCustomId.parseStart(null).isEmpty());
        assertTrue(CardDuelCustomId.parseStart("card-start:1").isEmpty());
        assertTrue(CardDuelCustomId.parseStart("card-start:a:b").isEmpty());
        assertTrue(CardDuelCustomId.parseStart("card-start:1:2:3:4").isEmpty());
        assertTrue(CardDuelCustomId.parseStart("card-start:1:2:-500").isEmpty());   // 음수 금액
        assertTrue(CardDuelCustomId.parseStart("card-start:1:2:abc").isEmpty());
        assertTrue(CardDuelCustomId.parseReveal("card-reveal:1").isEmpty());
        assertTrue(CardDuelCustomId.parseReveal("card-reveal:x:2").isEmpty());
        assertTrue(CardDuelCustomId.parseReveal("card-start:1:2").isEmpty());   // 시작 버튼 형식
    }

    @Test
    void 카드_대결_버튼인지_구분한다() {
        assertTrue(CardDuelCustomId.isCardDuelButton("card-start:1:2:0"));
        assertTrue(CardDuelCustomId.isCardDuelButton("card-reveal:1:2"));
        assertFalse(CardDuelCustomId.isCardDuelButton("horse-pick:1:1:1:0"));
        assertFalse(CardDuelCustomId.isCardDuelButton(null));
    }

    // ===== 명령어 정의, 기타 =====

    @Test
    void 카드대결_명령어의_베팅_옵션과_카드전적_명령어가_JDA_검증을_통과한다() {
        SlashCommandData duel = assertDoesNotThrow(() ->
                Commands.slash(CommandNames.CARD_DUEL, "트럼프 카드 두 장으로 PlayZone과 승부를 겨룹니다.")
                        .addOptions(new OptionData(OptionType.INTEGER, CommandNames.CARD_OPTION_BET,
                                "베팅할 금액 (1,000원 이상)", true)
                                .setMinValue(1_000))
                        .setContexts(InteractionContextType.GUILD));
        SlashCommandData record = assertDoesNotThrow(() ->
                Commands.slash(CommandNames.CARD_RECORD, "내 카드 대결 전적을 확인합니다.")
                        .setContexts(InteractionContextType.GUILD));

        assertEquals("카드대결", duel.getName());
        assertEquals("카드전적", record.getName());
        assertEquals(1, duel.getOptions().size());
        assertEquals("베팅", duel.getOptions().get(0).getName());
        assertEquals(OptionType.INTEGER, duel.getOptions().get(0).getType());
        assertTrue(duel.getOptions().get(0).isRequired());   // 베팅 필수 (무료 게임 없음)
    }

    @Test
    void 카드_대결_화면에도_불필요한_안내_문구가_없다() {
        CardDuelGame game = betGame(K_DIAMOND, EIGHT_CLUB, Q_HEART, FOUR_SPADE,
                CardDuelOutcome.USER_WIN, 10_000, CardDuelGame.BetStatus.WON);
        List<MessageEmbed> embeds = List.of(
                CardDuelEmbedFactory.intro(new BetPreview(BetPreview.Status.OK, 10_000, 50_000)),
                CardDuelEmbedFactory.expired(),
                CardDuelEmbedFactory.inProgress("민수", game),
                CardDuelEmbedFactory.result("민수", game,
                        new CardDuelBetResult(10_000, CardDuelGame.BetStatus.WON, 20_000, 60_000),
                        new CardDuelRecord(1, 1, 0, 0, 1, 1)),
                CardDuelEmbedFactory.record("민수", AVATAR, new CardDuelRecord(1, 1, 0, 0, 1, 1)));

        for (MessageEmbed embed : embeds) {
            String everything = embed.toData().toString();
            assertFalse(everything.contains("가상 재화"), everything);
            assertFalse(everything.contains("실제 돈"), everything);
            assertFalse(everything.contains("PlayZone AI"), everything);
        }
    }

    // ===== 도우미 =====

    private static CardDuelGame game(Card userFirst, Card userSecond, Card playzoneFirst,
                                     Card playzoneSecond, CardDuelOutcome outcome) {
        return new CardDuelGame(1, GUILD_ID, USER_ID,
                new CardDuelHand(userFirst, userSecond), new CardDuelHand(playzoneFirst, playzoneSecond),
                outcome, CardDuelGame.Status.DEALT, CardDuelGame.RewardStatus.NONE, 0, 0, 0);
    }

    private static CardDuelGame betGame(Card userFirst, Card userSecond, Card playzoneFirst,
                                        Card playzoneSecond, CardDuelOutcome outcome, long bet,
                                        CardDuelGame.BetStatus betStatus) {
        return new CardDuelGame(1, GUILD_ID, USER_ID,
                new CardDuelHand(userFirst, userSecond), new CardDuelHand(playzoneFirst, playzoneSecond),
                outcome, CardDuelGame.Status.DEALT, CardDuelGame.RewardStatus.NONE, 0, 0, 0,
                bet, betStatus, 0, false);
    }

    private static String fieldValue(MessageEmbed embed, String fieldName) {
        return embed.getFields().stream()
                .filter(field -> fieldName.equals(field.getName()))
                .map(MessageEmbed.Field::getValue)
                .findFirst()
                .orElseThrow(() -> new AssertionError("필드가 없습니다: " + fieldName));
    }
}
