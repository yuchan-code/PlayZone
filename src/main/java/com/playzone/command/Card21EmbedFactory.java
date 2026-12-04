package com.playzone.command;

import com.playzone.util.CommandMentions;
import com.playzone.model.BetPreview;
import com.playzone.model.Card;
import com.playzone.model.Card21BetResult;
import com.playzone.model.Card21Hand;
import com.playzone.model.Card21Outcome;
import com.playzone.model.Card21Record;
import com.playzone.service.Card21Game;
import com.playzone.service.Card21Service;
import com.playzone.util.MoneyFormatter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 21점 카드게임의 화면(안내, 진행, 결과)과 버튼을 만드는 클래스.
 *
 * 카드는 "[ A ♠️ ]"처럼 숫자와 문양 이모지로 표시한다.
 * 중요: 플레이어 차례에는 딜러의 두 번째 카드와 딜러 점수가 화면에 들어갈 수 없다.
 */
public final class Card21EmbedFactory {

    static final String TITLE = "21점 카드게임";
    private static final String HIDDEN_CARD = "[ ? ]";
    private static final String PLAYZONE_NAME = "PlayZone";

    private static final Color INTRO_COLOR = new Color(0x5865F2);
    private static final Color PROGRESS_COLOR = new Color(0x3498DB);
    private static final Color WIN_COLOR = new Color(0x57F287);
    private static final Color LOSE_COLOR = new Color(0xED4245);
    private static final Color DRAW_COLOR = new Color(0x95A5A6);

    private Card21EmbedFactory() {
    }

    // ===== 게임 안내 =====

    /**
     * /카드21 안내 화면(베팅 게임). 베팅 금액, 현재 잔액, 베팅 후 예상 잔액과 정산 규칙을 보여준다.
     * 이 화면에서는 아직 차감되지 않는다. [게임 시작하기]를 누르면 차감된다.
     */
    public static MessageEmbed intro(BetPreview bet) {
        return baseIntro()
                .addField("게임 유형", "베팅 게임", false)
                .addField("베팅 금액", MoneyFormatter.format(bet.amount()), true)
                .addField("현재 잔액", MoneyFormatter.format(bet.balance()), true)
                .addField("베팅 후 예상 잔액", MoneyFormatter.format(bet.balanceAfter()), true)
                .addField("베팅 규칙",
                        "• 게임을 시작하면 베팅 금액이 먼저 차감됩니다.\n"
                                + "• 승리: 원금을 포함해 " + MoneyFormatter.format(bet.amount() * 2) + " 지급\n"
                                + "• 패배: 베팅 금액을 돌려받지 못합니다.\n"
                                + "• 무승부: 베팅 금액 전액 환불\n"
                                + "• " + BetMessages.requiredRule(Card21Service.MIN_BET),
                        false)
                .build();
    }

    private static EmbedBuilder baseIntro() {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("딜러와 카드 점수를 겨루는 게임입니다. 21점에 가까운 쪽이 이깁니다.")
                .addField("카드 점수 안내",
                        "A: 1점 또는 11점 (유리한 쪽으로 자동 계산)\nJ · Q · K: 10점\n2~10: 카드 숫자 그대로",
                        false)
                .addField("게임 규칙",
                        "• 플레이어와 딜러가 카드를 두 장씩 받습니다. 딜러의 한 장은 숨겨집니다.\n"
                                + "• **카드 더 받기** 또는 **여기서 멈추기**를 선택합니다.\n"
                                + "• 21점을 넘으면 즉시 패배하고, 21점이 되면 자동으로 멈춥니다.\n"
                                + "• 딜러는 16점 이하면 카드를 더 받고, 17점 이상이면 멈춥니다.\n"
                                + "• 처음 두 장으로 만든 21점(21점 완성)이 가장 강합니다.\n"
                                + "• 점수가 같으면 무승부입니다.",
                        false)
                .setColor(INTRO_COLOR)
                .setFooter(PLAYZONE_NAME);
    }

    /** 게임 시작 버튼. betAmount는 이 게임의 베팅 금액이다. */
    public static ActionRow startRow(long userId, long expiresAtMillis, long betAmount) {
        return ActionRow.of(Button.success(
                        Card21CustomId.startId(userId, expiresAtMillis, betAmount), "게임 시작하기"));
    }

    /** 시작 시간이 지났을 때 안내 화면을 대체하는 화면 */
    public static MessageEmbed expired() {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("게임을 시작하는 시간이 지났습니다.\n"
                        + CommandMentions.mention(CommandNames.CARD21) + " 로 다시 시작해 주세요.")
                .setColor(INTRO_COLOR)
                .setFooter(PLAYZONE_NAME)
                .build();
    }

    // ===== 게임 화면 =====

    /** 진행 중인 게임 화면 (딜러의 두 번째 카드는 숨김) */
    public static MessageEmbed game(String userName, Card21Game.View game) {
        return game(userName, game, null, null);
    }

    /**
     * 게임 화면. 진행 중이면 딜러의 두 번째 카드를 숨기고, 끝났으면 결과와 이유, 베팅 정산, 전적을 보여준다.
     *
     * @param record 이번 결과가 반영된 전적. 없으면(저장 실패) null
     * @param bet    베팅 정산 결과. 모르면 null
     */
    public static MessageEmbed game(String userName, Card21Game.View game, Card21Record record,
                                    Card21BetResult bet) {
        return game.finished() ? result(userName, game, record, bet) : inProgress(userName, game);
    }

    private static MessageEmbed inProgress(String userName, Card21Game.View game) {
        Card dealerUp = game.dealer().cards().get(0);
        String text = playerSection(userName, game.player()) + "\n\n"
                + "**딜러** · 보이는 카드 " + new Card21Hand(List.of(dealerUp)).score() + "점\n"
                + face(dealerUp) + "  " + HIDDEN_CARD + "\n\n"
                + "**카드 더 받기** 또는 **여기서 멈추기**를 선택하세요.";
        String footer = PLAYZONE_NAME
                + (game.betAmount() > 0 ? " · 베팅 " + MoneyFormatter.format(game.betAmount()) : "")
                + " · " + Card21Service.TURN_TIMEOUT.toMinutes() + "분 동안 응답이 없으면 자동으로 멈춥니다.";
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription(text)
                .setColor(PROGRESS_COLOR)
                .setFooter(footer)
                .build();
    }

    private static MessageEmbed result(String userName, Card21Game.View game, Card21Record record,
                                       Card21BetResult bet) {
        Card21Outcome outcome = game.ending().outcome();
        StringBuilder text = new StringBuilder()
                .append(playerSection(userName, game.player())).append("\n\n")
                .append("**딜러** · ").append(scoreText(game.dealer())).append("\n")
                .append(cardsLine(game.dealer())).append("\n\n")
                .append(outcomeLine(outcome)).append("\n")
                .append(game.ending().reason()).append("\n")
                .append(game.player().score()).append("점 vs ").append(game.dealer().score()).append("점");
        if (game.timedOut()) {
            text.append("\n\n응답이 없어 자동으로 멈추기 처리했습니다.");
        }

        EmbedBuilder builder = new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription(text.toString())
                .setColor(switch (outcome) {
                    case PLAYER_WIN -> WIN_COLOR;
                    case DEALER_WIN -> LOSE_COLOR;
                    case DRAW -> DRAW_COLOR;
                });
        addBetFields(builder, bet, record == null);
        builder.setFooter(record == null
                ? PLAYZONE_NAME + " · 일시적인 오류로 전적을 저장하지 못했습니다."
                : PLAYZONE_NAME + " · " + recordText(record));
        return builder.build();
    }

    /** 베팅 게임이면 베팅 금액, 정산 결과, 지급(손실) 금액, 현재 잔액을 보여준다. */
    private static void addBetFields(EmbedBuilder builder, Card21BetResult bet, boolean settleFailed) {
        if (bet == null || !bet.hasBet()) {
            return;
        }
        builder.addField("베팅 금액", MoneyFormatter.format(bet.amount()), true);
        if (settleFailed) {
            builder.addField("정산 결과", "오류로 취소", true)
                    .addField("환불 금액", "베팅 금액 " + MoneyFormatter.format(bet.amount()) + " 전액 환불", false);
        } else {
            switch (bet.status()) {
                case WON -> builder.addField("정산 결과", "승리", true)
                        .addField("지급 금액",
                                "+" + MoneyFormatter.format(bet.payout())
                                        + " (원금 " + MoneyFormatter.format(bet.amount())
                                        + " + 순이익 " + MoneyFormatter.format(bet.netProfit()) + ")",
                                false);
                case LOST -> builder.addField("정산 결과", "패배", true)
                        .addField("손실 금액", "-" + MoneyFormatter.format(bet.amount()), false);
                case REFUNDED -> builder.addField("정산 결과", "무승부", true)
                        .addField("환불 금액",
                                "베팅 금액 " + MoneyFormatter.format(bet.payout()) + " 전액 환불", false);
                default -> {
                    // HELD는 정산 전이므로 표시하지 않는다.
                }
            }
        }
        if (bet.balanceAfter() >= 0) {
            builder.addField("현재 잔액", MoneyFormatter.format(bet.balanceAfter()), true);
        }
    }

    /** 진행 버튼. 게임이 끝났으면 비활성화해서 다시 누를 수 없게 한다. */
    public static ActionRow buttons(Card21Game.View game) {
        Button hit = Button.primary(Card21CustomId.hitId(game.gameId(), game.userId()), "카드 더 받기");
        Button stand = Button.secondary(Card21CustomId.standId(game.gameId(), game.userId()), "여기서 멈추기");
        if (game.finished()) {
            hit = hit.asDisabled();
            stand = stand.asDisabled();
        }
        return ActionRow.of(hit, stand);
    }

    /** "3승 2패 1무 · 승률 50.0%" */
    static String recordText(Card21Record record) {
        return record.wins() + "승 " + record.losses() + "패 " + record.draws() + "무 · 승률 "
                + String.format(Locale.ROOT, "%.1f", record.winRatePercent()) + "%";
    }

    private static String playerSection(String userName, Card21Hand hand) {
        return "**" + MarkdownSanitizer.escape(userName) + "** · " + scoreText(hand) + "\n"
                + cardsLine(hand);
    }

    private static String scoreText(Card21Hand hand) {
        if (hand.isNatural()) {
            return "21점 완성!";
        }
        if (hand.isBust()) {
            return hand.score() + "점 (초과)";
        }
        return hand.score() + "점";
    }

    private static String cardsLine(Card21Hand hand) {
        List<String> faces = new ArrayList<>();
        for (Card card : hand.cards()) {
            faces.add(face(card));
        }
        return String.join("  ", faces);
    }

    private static String outcomeLine(Card21Outcome outcome) {
        return switch (outcome) {
            case PLAYER_WIN -> "**승리!**";
            case DEALER_WIN -> "**패배**";
            case DRAW -> "**무승부**";
        };
    }

    private static String face(Card card) {
        return "[ " + card.display() + " ]";
    }
}
