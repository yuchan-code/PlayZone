package com.playzone.command;

import com.playzone.util.CommandMentions;
import com.playzone.model.NumberGuessGame;
import com.playzone.model.NumberGuessPreview;
import com.playzone.model.NumberGuessRecord;
import com.playzone.service.NumberGuessRules;
import com.playzone.service.NumberGuessService;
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
 * 숫자 맞추기 화면(안내, 진행, 결과, 전적)과 버튼을 만드는 클래스.
 *
 * 진행 중인 게임의 화면과 버튼에는 정답을 절대 넣지 않는다. 정답은 결과 화면에서만 보여준다.
 * 힌트(높다/낮다)도 보여주지 않는다. 맞음/틀림만 표시한다.
 */
public final class NumberGuessEmbedFactory {

    public static final String TITLE = "숫자 맞추기";
    private static final String PLAYZONE_NAME = "PlayZone";
    private static final Color INFO_COLOR = new Color(0x5865F2);
    private static final Color WIN_COLOR = new Color(0x57F287);
    private static final Color LOSE_COLOR = new Color(0xED4245);

    /** 한 줄에 놓는 숫자 버튼 수 */
    private static final int BUTTONS_PER_ROW = 5;

    private NumberGuessEmbedFactory() {
    }

    // ===== 안내 =====

    /** 안내 화면: 규칙, 배당표, 보관 금액, 현재 잔액, 시작 후 예상 잔액. 아직 아무 것도 차감하지 않는다. */
    public static MessageEmbed intro(NumberGuessPreview preview) {
        long bet = preview.amount();
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("PlayZone이 " + NumberGuessRules.MIN_NUMBER + "~" + NumberGuessRules.MAX_NUMBER
                        + " 중 숫자 하나를 정했습니다. " + NumberGuessRules.MAX_ATTEMPTS + "번 안에 맞혀 보세요!")
                .addField("게임 규칙",
                        "• 숫자를 고를 때마다 **맞음/틀림**만 알려줍니다. (힌트 없음)\n"
                                + "• 이미 고른 숫자는 다시 고를 수 없습니다.\n"
                                + "• 빨리 맞힐수록 더 많이 받습니다.\n"
                                + "• " + NumberGuessService.IDLE_TIMEOUT.toMinutes()
                                + "분 동안 고르지 않으면 남은 기회를 무작위로 자동 진행합니다.\n"
                                + "• " + BetMessages.requiredRule(NumberGuessRules.MIN_BET),
                        false)
                .addField("배당표 (베팅 " + MoneyFormatter.format(bet) + " 기준)", payoutTable(bet), false)
                .addField("베팅 금액", MoneyFormatter.format(bet), true)
                .addField("보관 금액 (3배)", MoneyFormatter.format(preview.heldAmount()), true)
                .addField("현재 잔액", MoneyFormatter.format(preview.balance()), true)
                .addField("시작 후 예상 잔액", MoneyFormatter.format(preview.balanceAfterStart()), true)
                .addField("안내", "게임을 시작하면 보관 금액 " + MoneyFormatter.format(preview.heldAmount())
                        + "이 먼저 차감되고, 결과에 따라 지급액을 돌려받습니다.", false)
                .setColor(INFO_COLOR)
                .setFooter(PLAYZONE_NAME)
                .build();
    }

    static String payoutTable(long bet) {
        StringBuilder text = new StringBuilder();
        for (int attempt = 1; attempt <= NumberGuessRules.MAX_ATTEMPTS; attempt++) {
            text.append(attempt).append("번째 성공 · 순손익 ")
                    .append(signed(bet * NumberGuessRules.netMultiplier(attempt)))
                    .append(" (지급 ").append(MoneyFormatter.format(NumberGuessRules.payoutForSuccess(bet, attempt)))
                    .append(")\n");
        }
        text.append("모두 실패 · 순손익 ").append(signed(bet * NumberGuessRules.FAIL_NET_MULTIPLIER))
                .append(" (지급 ").append(MoneyFormatter.format(NumberGuessRules.payoutForFailure(bet))).append(")");
        return text.toString();
    }

    public static ActionRow startRow(long userId, long expiresAtMillis, long betAmount) {
        return ActionRow.of(Button.success(
                        NumberGuessCustomId.startId(userId, expiresAtMillis, betAmount), "게임 시작하기"));
    }

    /** 시작 시간이 지났을 때 안내 화면을 대체하는 화면 */
    public static MessageEmbed expired() {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("게임을 시작하는 시간이 지났습니다.\n" + CommandMentions.mention(CommandNames.NUMBER_GUESS) + " `" + CommandNames.NUMBER_GUESS_OPTION_BET + ":금액` 으로 다시 시작해 주세요.")
                .setColor(INFO_COLOR)
                .setFooter(PLAYZONE_NAME)
                .build();
    }

    // ===== 진행 (정답 없음) =====

    /** 진행 화면: 시도 기록, 남은 기회, 맞힐 경우 예상 순손익. 정답은 보여주지 않는다. */
    public static MessageEmbed inProgress(String userName, NumberGuessGame game) {
        int next = game.attemptsUsed() + 1;
        int remaining = NumberGuessRules.MAX_ATTEMPTS - game.attemptsUsed();
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription(safe(userName) + "님, " + NumberGuessRules.MIN_NUMBER + "~"
                        + NumberGuessRules.MAX_NUMBER + " 중 숫자를 골라 주세요!")
                .addField("시도 기록", attemptLines(game, false), false)
                .addField("남은 기회", remaining + "번", true)
                .addField("이번에 맞히면", "순손익 " + signed(game.betAmount() * NumberGuessRules.netMultiplier(next)), true)
                .addField("베팅 금액", MoneyFormatter.format(game.betAmount())
                        + " (보관 " + MoneyFormatter.format(game.heldAmount()) + ")", true)
                .setColor(INFO_COLOR)
                .setFooter(NumberGuessService.IDLE_TIMEOUT.toMinutes()
                        + "분 동안 고르지 않으면 남은 기회를 자동으로 진행합니다 · " + PLAYZONE_NAME)
                .build();
    }

    /** 숫자 버튼 2줄(5개씩). 이미 고른 숫자는 비활성화한다. 버튼에는 정답 정보가 없다. */
    public static List<ActionRow> numberRows(NumberGuessGame game) {
        List<ActionRow> rows = new ArrayList<>();
        List<Button> row = new ArrayList<>();
        for (int n = NumberGuessRules.MIN_NUMBER; n <= NumberGuessRules.MAX_NUMBER; n++) {
            Button button = Button.secondary(NumberGuessCustomId.pickId(game.id(), game.userId(), n),
                    String.valueOf(n));
            row.add(game.alreadyGuessed(n) ? button.asDisabled() : button);
            if (row.size() == BUTTONS_PER_ROW) {
                rows.add(ActionRow.of(row));
                row = new ArrayList<>();
            }
        }
        if (!row.isEmpty()) {
            rows.add(ActionRow.of(row));
        }
        return rows;
    }

    // ===== 결과 =====

    /**
     * 결과 화면: 정답, 시도 기록, 베팅 금액, 보관 금액, 결과, 지급액, 순손익, 최종 잔액.
     *
     * @param balanceAfter 최종 잔액. 모르면 음수 (그 줄을 생략한다)
     * @param record       이번 결과가 반영된 전적. 없으면 null
     */
    public static MessageEmbed result(String userName, NumberGuessGame game, long balanceAfter,
                                      NumberGuessRecord record) {
        boolean success = game.status() == NumberGuessGame.Status.SUCCESS;
        EmbedBuilder builder = new EmbedBuilder()
                .setTitle(success ? "정답! " + game.solvedAttempt() + "번째에 맞혔습니다" : "실패...")
                .setDescription(safe(userName) + "님의 숫자 맞추기 결과입니다.")
                .addField("정답", "**" + game.answer() + "**", true)
                .addField("결과", success ? game.solvedAttempt() + "번째 성공" : NumberGuessRules.MAX_ATTEMPTS + "번 모두 실패", true)
                .addField("시도 기록", attemptLines(game, true), false)
                .addField("베팅 금액", MoneyFormatter.format(game.betAmount()), true)
                .addField("보관 금액", MoneyFormatter.format(game.heldAmount()), true)
                .addField("지급액", MoneyFormatter.format(game.payout()), true)
                .addField("순손익", signed(game.netProfit()), true)
                .setColor(success ? WIN_COLOR : LOSE_COLOR)
                .setFooter(PLAYZONE_NAME);
        if (balanceAfter >= 0) {
            builder.addField("최종 잔액", MoneyFormatter.format(balanceAfter), true);
        }
        if (record != null) {
            builder.addField("내 전적", "총 " + record.totalGames() + "판 " + record.successes() + "성공 "
                    + record.failures() + "실패 (승률 " + rate(record.winRatePercent()) + ")", false);
        }
        return builder.build();
    }

    /** 취소되어 환불된 게임 화면 */
    public static MessageEmbed voided(NumberGuessGame game) {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("게임이 취소되어 보관 금액 " + MoneyFormatter.format(game.heldAmount())
                        + "이 전액 환불되었습니다.")
                .setColor(INFO_COLOR)
                .setFooter(PLAYZONE_NAME)
                .build();
    }

    /** "1번째 7 ❌" 형식의 시도 기록. 진행 중 화면에서는 정답과 관계된 정보를 더하지 않는다. */
    private static String attemptLines(NumberGuessGame game, boolean finished) {
        if (game.guesses().isEmpty()) {
            return "아직 고른 숫자가 없습니다.";
        }
        StringBuilder text = new StringBuilder();
        List<Integer> guesses = game.guesses();
        for (int i = 0; i < guesses.size(); i++) {
            boolean correct = finished && game.status() == NumberGuessGame.Status.SUCCESS
                    && i + 1 == game.solvedAttempt();
            text.append(i + 1).append("번째 ").append(guesses.get(i)).append(correct ? " 맞음" : " 틀림").append('\n');
        }
        return text.toString().trim();
    }

    // ===== 전적 =====

    /** /숫자전적 화면 */
    public static MessageEmbed record(String nickname, String avatarUrl, NumberGuessRecord record) {
        EmbedBuilder builder = new EmbedBuilder()
                .setAuthor(nickname, null, avatarUrl)
                .setTitle(safe(nickname) + "님의 숫자 맞추기 전적")
                .setThumbnail(avatarUrl)
                .setColor(INFO_COLOR)
                .setFooter("승률 = 성공 ÷ 총 게임 · " + PLAYZONE_NAME);
        if (record.totalGames() == 0) {
            return builder.setDescription("아직 숫자 맞추기 기록이 없습니다.\n" + CommandMentions.mention(CommandNames.NUMBER_GUESS) + " `" + CommandNames.NUMBER_GUESS_OPTION_BET + ":금액` 으로 시작해 보세요!").build();
        }
        StringBuilder byAttempt = new StringBuilder();
        for (int i = 0; i < record.successByAttempt().size(); i++) {
            byAttempt.append(i + 1).append("번째: ").append(record.successByAttempt().get(i)).append("회\n");
        }
        return builder
                .addField("총 게임", record.totalGames() + "판", true)
                .addField("성공 / 실패", record.successes() + "성공 " + record.failures() + "실패", true)
                .addField("승률", rate(record.winRatePercent()), true)
                .addField("시도별 성공", byAttempt.toString().trim(), false)
                .addField("누적 순손익", signed(record.netProfit()), true)
                .addField("연속 성공", "현재 " + record.currentStreak() + "연속 · 최대 " + record.maxStreak() + "연속", true)
                .build();
    }

    // ===== 공통 =====

    static String signed(long amount) {
        if (amount > 0) {
            return "+" + MoneyFormatter.format(amount);
        }
        if (amount < 0) {
            return "-" + MoneyFormatter.format(-amount);
        }
        return MoneyFormatter.format(0);
    }

    private static String rate(double percent) {
        return String.format(Locale.ROOT, "%.1f%%", percent);
    }

    private static String safe(String text) {
        return MarkdownSanitizer.escape(text);
    }
}
