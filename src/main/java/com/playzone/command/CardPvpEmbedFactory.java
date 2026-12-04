package com.playzone.command;

import com.playzone.model.CardDuelHand;
import com.playzone.model.CardDuelRecord;
import com.playzone.model.CardPvpGame;
import com.playzone.service.CardPvpService;
import com.playzone.service.DuelInviteRegistry;
import com.playzone.util.MoneyFormatter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;

import java.awt.Color;
import java.util.Locale;

/**
 * 카드 대결 유저 대결 화면(초대, 진행, 결과)을 만드는 클래스.
 * 진행 화면에는 각자 첫 번째 카드만 보이고, 두 번째 카드와 점수, 결과는 넣지 않는다.
 */
public final class CardPvpEmbedFactory {

    private static final String TITLE = "카드 대결 · 유저 대결";
    private static final String HIDDEN_CARD = "?";
    private static final Color INFO_COLOR = new Color(0x5865F2);
    private static final Color PROGRESS_COLOR = new Color(0xF1C40F);
    private static final Color WIN_COLOR = new Color(0x57F287);
    private static final Color DRAW_COLOR = new Color(0x95A5A6);

    private CardPvpEmbedFactory() {
    }

    public static MessageEmbed invite(String challenger, String opponent, long amount) {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("**" + safe(challenger) + "**님이 **" + safe(opponent) + "**님에게 카드 대결을 신청했습니다!\n"
                        + safe(opponent) + "님만 수락하거나 거절할 수 있습니다.")
                .addField("베팅 금액 (각자)", MoneyFormatter.format(amount), true)
                .addField("승자 지급액", MoneyFormatter.format(amount * 2), true)
                .addField("규칙", "• 수락하면 두 사람의 베팅 금액이 동시에 차감되고 카드가 배분됩니다.\n"
                        + "• 한 덱에서 각자 두 장씩 받고, 점수 합이 높은 쪽이 이깁니다.\n"
                        + "• 이긴 사람이 두 사람의 베팅 금액을 모두 받고, 무승부는 양쪽 모두 전액 환불됩니다.\n"
                        + "• 거절하거나 " + DuelInviteRegistry.INVITE_TIMEOUT.toSeconds()
                        + "초 안에 수락하지 않으면 재화는 이동하지 않습니다.", false)
                .setColor(INFO_COLOR)
                .setFooter("PlayZone · 유저 대결")
                .build();
    }

    /** 진행 화면: 각자 첫 번째 카드만 공개한다. */
    public static MessageEmbed inProgress(String challenger, String opponent, CardPvpGame game) {
        String text = "**" + safe(challenger) + "**\n• " + CardDuelEmbedFactory.face(game.challengerHand().first())
                + "\n• " + HIDDEN_CARD + "\n\n"
                + "**" + safe(opponent) + "**\n• " + CardDuelEmbedFactory.face(game.opponentHand().first())
                + "\n• " + HIDDEN_CARD + "\n\n"
                + "두 사람 중 누구든 결과 확인하기를 누르면 공개됩니다.\n"
                + "(" + CardPvpService.REVEAL_TIMEOUT.toMinutes() + "분이 지나면 자동으로 공개됩니다)";
        return new EmbedBuilder()
                .setTitle(TITLE + " 진행 중")
                .setDescription(text)
                .setColor(PROGRESS_COLOR)
                .setFooter("PlayZone · 유저 대결 · 베팅 " + MoneyFormatter.format(game.betAmount()))
                .build();
    }

    public static ActionRow revealRow(long gameId) {
        return ActionRow.of(Button.primary(DuelCustomId.cardRevealId(gameId), "결과 확인하기"));
    }

    /**
     * 결과 화면: 두 사람의 카드와 점수, 승자, 베팅 금액, 승자 지급액, 패자 손실액, 양쪽 최종 잔액, 전적.
     *
     * @param challengerBalance 도전자 최종 잔액. 모르면 음수 (잔액 줄을 생략한다)
     */
    public static MessageEmbed result(String challenger, String opponent, CardPvpGame game,
                                      long challengerBalance, long opponentBalance,
                                      CardDuelRecord challengerRecord, CardDuelRecord opponentRecord) {
        long amount = game.betAmount();
        String text = "**" + safe(challenger) + "**\n" + hand(game.challengerHand()) + "\n\n"
                + "**" + safe(opponent) + "**\n" + hand(game.opponentHand()) + "\n\n"
                + game.challengerHand().score() + "점 vs " + game.opponentHand().score() + "점";
        EmbedBuilder builder = new EmbedBuilder()
                .setDescription(text)
                .addField("베팅 금액 (각자)", MoneyFormatter.format(amount), true)
                .setFooter("PlayZone · 유저 대결");
        switch (game.outcome()) {
            case CHALLENGER_WIN, OPPONENT_WIN -> {
                boolean challengerWon = game.outcome() == CardPvpGame.Outcome.CHALLENGER_WIN;
                String winner = challengerWon ? challenger : opponent;
                String loser = challengerWon ? opponent : challenger;
                builder.setTitle(safe(winner) + "님 승리!")
                        .setColor(WIN_COLOR)
                        .addField("승자 지급액", safe(winner) + " +" + MoneyFormatter.format(amount * 2), true)
                        .addField("패자 손실액", safe(loser) + " -" + MoneyFormatter.format(amount), true);
            }
            case DRAW -> builder.setTitle("무승부!")
                    .setColor(DRAW_COLOR)
                    .addField("환불", "두 사람 모두 " + MoneyFormatter.format(amount) + " 전액 환불", false);
        }
        if (challengerBalance >= 0 && opponentBalance >= 0) {
            builder.addField("최종 잔액", safe(challenger) + " " + MoneyFormatter.format(challengerBalance) + "\n"
                    + safe(opponent) + " " + MoneyFormatter.format(opponentBalance), false);
        }
        if (challengerRecord != null && opponentRecord != null) {
            builder.addField("유저 대결 전적", safe(challenger) + " " + recordLine(challengerRecord) + "\n"
                    + safe(opponent) + " " + recordLine(opponentRecord), false);
        }
        return builder.build();
    }

    /** 취소되어 양쪽 모두 환불된 화면 */
    public static MessageEmbed voided(long amount) {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("대결이 취소되어 두 사람 모두 베팅 금액 " + MoneyFormatter.format(amount)
                        + "을 전액 환불받았습니다.")
                .setColor(DRAW_COLOR)
                .setFooter("PlayZone · 유저 대결")
                .build();
    }

    private static String hand(CardDuelHand hand) {
        return CardDuelEmbedFactory.face(hand.first()) + " + " + CardDuelEmbedFactory.face(hand.second()) + "\n"
                + hand.first().points() + " + " + hand.second().points() + " = " + hand.score() + "점";
    }

    private static String recordLine(CardDuelRecord record) {
        return record.totalGames() + "전 " + record.wins() + "승 " + record.losses() + "패 " + record.draws()
                + "무 (" + String.format(Locale.KOREA, "%.1f%%", record.winRatePercent()) + ")";
    }

    private static String safe(String text) {
        return MarkdownSanitizer.escape(text);
    }
}
