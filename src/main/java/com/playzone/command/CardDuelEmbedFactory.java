package com.playzone.command;

import com.playzone.util.CommandMentions;
import com.playzone.model.BetPreview;
import com.playzone.model.Card;
import com.playzone.model.CardDuelBetResult;
import com.playzone.model.CardDuelGame;
import com.playzone.model.CardDuelHand;
import com.playzone.model.CardDuelOutcome;
import com.playzone.model.CardDuelRecord;
import com.playzone.model.CardSuit;
import com.playzone.service.CardDuelService;
import com.playzone.util.MoneyFormatter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;

import java.awt.Color;
import java.util.Locale;

/**
 * 카드 대결의 화면(안내, 진행, 결과, 전적)과 버튼을 만드는 클래스.
 *
 * 카드는 외부 이미지 없이 숫자 글자와 문양 이모지(♠️ ♥️ ♦️ ♣️)로 표시한다.
 * 하트와 다이아몬드는 빨간색, 스페이드와 클로버는 검은색 이모지로 보여서 문양이 쉽게 구분된다.
 *
 * 중요: 결과 확인 전의 진행 화면은 첫 번째 카드만 사용한다. 두 번째 카드나 점수는 이 화면에 들어갈 수 없다.
 */
public final class CardDuelEmbedFactory {

    private static final String TITLE = "카드 대결 · CARD DUEL";
    private static final String HIDDEN_CARD = "?";
    private static final String PLAYZONE_NAME = "PlayZone";

    private static final Color INTRO_COLOR = new Color(0x5865F2);
    private static final Color PROGRESS_COLOR = new Color(0x3498DB);
    private static final Color WIN_COLOR = new Color(0x57F287);
    private static final Color LOSE_COLOR = new Color(0xED4245);
    private static final Color DRAW_COLOR = new Color(0x95A5A6);

    private CardDuelEmbedFactory() {
    }

    // ===== 게임 안내 =====

    /**
     * /카드대결 안내 화면(베팅 게임). 베팅 금액, 현재 잔액, 베팅 후 예상 잔액과 정산 규칙을 함께 보여준다.
     * 이 화면을 보여줄 때는 아직 재화가 차감되지 않는다. [게임 시작하기]를 누르면 차감된다.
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
                                + "• " + BetMessages.requiredRule(CardDuelService.MIN_BET),
                        false)
                .build();
    }

    private static EmbedBuilder baseIntro() {
        String suits = CardSuit.SPADE.emoji() + " " + CardSuit.HEART.emoji() + " "
                + CardSuit.DIAMOND.emoji() + " " + CardSuit.CLUB.emoji();
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("트럼프 카드 두 장을 뽑아 PlayZone과 승부를 겨루는 게임입니다.")
                .addField("카드 점수 안내",
                        "J(잭): 11점\nQ(퀸): 12점\nK(킹): 13점\nA(에이스): 14점\n2~10: 카드 숫자 그대로",
                        false)
                .addField("게임 규칙",
                        "• 사용자와 PlayZone이 각각 두 장의 카드를 받습니다.\n"
                                + "• 처음에는 각자 첫 번째 카드만 공개됩니다.\n"
                                + "• 결과 확인하기 버튼을 누르면 두 번째 카드가 공개됩니다.\n"
                                + "• 두 장의 카드 점수를 합산하여 높은 쪽이 승리합니다.\n"
                                + "• 같은 점수라면 무승부입니다.\n"
                                + "• 문양(" + suits + ")은 점수에 영향을 주지 않습니다.",
                        false)
                .setColor(INTRO_COLOR)
                .setFooter(PLAYZONE_NAME);
    }

    /** 게임 시작 버튼. betAmount는 이 게임의 베팅 금액이다. */
    public static ActionRow startRow(long userId, long expiresAtMillis, long betAmount) {
        return ActionRow.of(Button.success(
                        CardDuelCustomId.startId(userId, expiresAtMillis, betAmount), "게임 시작하기"));
    }

    /** 시작 시간이 지났을 때 안내 화면을 대체하는 화면 */
    public static MessageEmbed expired() {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("게임을 시작하는 시간이 지났습니다.\n"
                        + CommandMentions.mention(CommandNames.CARD_DUEL) + " 로 다시 시작해 주세요.")
                .setColor(INTRO_COLOR)
                .setFooter(PLAYZONE_NAME)
                .build();
    }

    // ===== 진행 화면 (두 번째 카드는 숨김) =====

    /**
     * 카드 공개 전의 진행 화면. 각자 첫 번째 카드만 보이고 두 번째 카드는 ❔로 가려진다.
     * 두 번째 카드, 점수, 결과는 이 화면에 포함되지 않는다. 베팅 게임이면 푸터에 베팅 금액만 표시한다.
     */
    public static MessageEmbed inProgress(String userName, CardDuelGame game) {
        String text = "**사용자 · " + safe(userName) + "**\n"
                + "• " + face(game.userHand().first()) + "\n"
                + "• " + HIDDEN_CARD + "\n\n"
                + "**" + PLAYZONE_NAME + "**\n"
                + "• " + face(game.playzoneHand().first()) + "\n"
                + "• " + HIDDEN_CARD + "\n\n"
                + "결과 · 버튼을 눌러 확인";
        return new EmbedBuilder()
                .setTitle("카드 대결 진행 중")
                .setDescription(text)
                .setColor(PROGRESS_COLOR)
                .setFooter(game.hasBet()
                        ? PLAYZONE_NAME + " · 베팅 " + MoneyFormatter.format(game.betAmount())
                        : PLAYZONE_NAME)
                .build();
    }

    /** 결과 확인 버튼 */
    public static ActionRow revealRow(long gameId, long userId) {
        return ActionRow.of(Button.primary(CardDuelCustomId.revealId(gameId, userId), "결과 확인하기"));
    }

    // ===== 결과 화면 =====

    /**
     * 결과 화면. 두 사람의 카드 두 장과 점수, 승패, 베팅 정산, 전적을 보여준다.
     * 결과가 공개된 게임에만 사용해야 한다.
     *
     * @param bet    베팅 정산 결과. 예전 무료 게임이면 {@link CardDuelBetResult#none()}. 잔액을 모르면 음수로 두면 그 줄을 생략한다.
     * @param record 이번 결과가 반영된 전적. 없으면 null
     */
    public static MessageEmbed result(String userName, CardDuelGame game, CardDuelBetResult bet,
                                      CardDuelRecord record) {
        CardDuelOutcome outcome = game.outcome();
        int userScore = game.userHand().score();
        int playzoneScore = game.playzoneHand().score();

        String text = "**사용자 · " + safe(userName) + "**\n"
                + handLine(game.userHand()) + "\n\n"
                + "**" + PLAYZONE_NAME + "**\n"
                + handLine(game.playzoneHand()) + "\n\n"
                + winnerLine(outcome) + "\n"
                + userScore + "점 vs " + playzoneScore + "점";

        EmbedBuilder builder = new EmbedBuilder()
                .setTitle(switch (outcome) {
                    case USER_WIN -> "카드 대결 결과 · 승리!";
                    case PLAYZONE_WIN -> "카드 대결 결과 · 패배";
                    case DRAW -> "카드 대결 결과 · 무승부";
                })
                .setDescription(text)
                .setColor(switch (outcome) {
                    case USER_WIN -> WIN_COLOR;
                    case PLAYZONE_WIN -> LOSE_COLOR;
                    case DRAW -> DRAW_COLOR;
                })
                .setFooter(PLAYZONE_NAME);

        addBetFields(builder, bet);
        if (record != null) {
            builder.addField("내 전적", recordLine(record), false);
        }
        return builder.build();
    }

    private static String handLine(CardDuelHand hand) {
        return face(hand.first()) + " + " + face(hand.second()) + "\n"
                + hand.first().points() + " + " + hand.second().points() + " = " + hand.score() + "점";
    }

    private static String winnerLine(CardDuelOutcome outcome) {
        return switch (outcome) {
            case USER_WIN -> "사용자 승리!";
            case PLAYZONE_WIN -> PLAYZONE_NAME + " 승리!";
            case DRAW -> "무승부!";
        };
    }

    /** 베팅 금액, 결과, 지급(손실) 금액, 최종 잔액을 보여준다. 예전 무료 게임이면 아무 것도 더하지 않는다. */
    private static void addBetFields(EmbedBuilder builder, CardDuelBetResult bet) {
        if (bet == null || bet.amount() <= 0) {
            return;
        }
        builder.addField("베팅 금액", MoneyFormatter.format(bet.amount()), true);
        switch (bet.status()) {
            case WON -> {
                builder.addField("정산 결과", "승리", true)
                        .addField("지급 금액",
                                "+" + MoneyFormatter.format(bet.payout())
                                        + " (원금 " + MoneyFormatter.format(bet.amount())
                                        + " + 순이익 " + MoneyFormatter.format(bet.netProfit()) + ")",
                                false);
            }
            case LOST -> {
                builder.addField("정산 결과", "패배", true)
                        .addField("손실 금액", "-" + MoneyFormatter.format(bet.amount()), false);
            }
            case REFUNDED -> {
                builder.addField("정산 결과", "무승부", true)
                        .addField("환불 금액",
                                "베팅 금액 " + MoneyFormatter.format(bet.payout()) + " 전액 환불", false);
            }
            default -> {
                // NONE 또는 아직 정산 전(HELD)인 상태는 정산 결과를 표시하지 않는다.
            }
        }
        if (bet.balanceAfter() >= 0) {
            builder.addField("현재 잔액", MoneyFormatter.format(bet.balanceAfter()), true);
        }
    }

    // ===== 전적 화면 =====

    /** /카드전적 화면 */
    public static MessageEmbed record(String nickname, String avatarUrl, CardDuelRecord record) {
        return record(nickname, avatarUrl, record, CardDuelRecord.empty());
    }

    /**
     * /카드전적 화면. PlayZone 대결 전적(기존)과 유저 대결 전적을 따로 보여준다.
     * 유저 대결 기록이 없으면 기존 화면과 같다.
     */
    public static MessageEmbed record(String nickname, String avatarUrl, CardDuelRecord record,
                                      CardDuelRecord pvpRecord) {
        MessageEmbed base = playzoneRecord(nickname, avatarUrl, record);
        if (pvpRecord == null || pvpRecord.totalGames() == 0) {
            return base;
        }
        return new EmbedBuilder(base)
                .addField("유저 대결", "총 " + pvpRecord.totalGames() + "전 " + pvpRecord.wins() + "승 "
                        + pvpRecord.losses() + "패 " + pvpRecord.draws() + "무 (승률 "
                        + formatRate(pvpRecord.winRatePercent()) + ")", false)
                .build();
    }

    private static MessageEmbed playzoneRecord(String nickname, String avatarUrl, CardDuelRecord record) {
        EmbedBuilder builder = new EmbedBuilder()
                .setAuthor(nickname, null, avatarUrl)
                .setTitle("카드 대결 전적")
                .setThumbnail(avatarUrl)
                .setColor(INTRO_COLOR)
                .setFooter(PLAYZONE_NAME);

        if (record.totalGames() == 0) {
            builder.setDescription("아직 카드 대결 기록이 없습니다.\n"
                    + CommandMentions.mention(CommandNames.CARD_DUEL) + " 로 첫 게임을 시작해 보세요!");
            return builder.build();
        }
        return builder
                .addField("총 게임", record.totalGames() + "회", true)
                .addField("승리", record.wins() + "회", true)
                .addField("패배", record.losses() + "회", true)
                .addField("무승부", record.draws() + "회", true)
                .addField("승률", formatRate(record.winRatePercent()), true)
                .addBlankField(true)
                .addField("현재 연승", record.currentWinStreak() + "연승", true)
                .addField("최대 연승", record.maxWinStreak() + "연승", true)
                .build();
    }

    private static String recordLine(CardDuelRecord record) {
        return "총 " + record.totalGames() + "전 " + record.wins() + "승 " + record.losses() + "패 "
                + record.draws() + "무 (승률 " + formatRate(record.winRatePercent()) + ")\n"
                + "현재 " + record.currentWinStreak() + "연승 · 최대 " + record.maxWinStreak() + "연승";
    }

    // ===== 공통 =====

    /** 카드 한 장을 화면에 표시한다. 예: **Q** ♥️ (숫자는 굵게, 문양은 이모지) */
    static String face(Card card) {
        return "**" + card.rank().label() + "** " + card.suit().emoji();
    }

    private static String formatRate(double percent) {
        return String.format(Locale.KOREA, "%.1f%%", percent);
    }

    private static String safe(String text) {
        return MarkdownSanitizer.escape(text);
    }
}
