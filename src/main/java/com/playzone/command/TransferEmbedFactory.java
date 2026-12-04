package com.playzone.command;

import com.playzone.util.CommandMentions;
import com.playzone.service.PendingTransfers;
import com.playzone.service.TransferPolicy;
import com.playzone.service.TransferService;
import com.playzone.util.MoneyFormatter;
import com.playzone.util.TimeFormatter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;

import java.awt.Color;
import java.util.Optional;

/**
 * 송금(/송금) 화면(확인, 결과, 취소, 만료)과 버튼, 안내 문구를 만드는 클래스.
 *
 * 버튼 ID: transfer-confirm:대기번호, transfer-cancel:대기번호
 * (누가 누를 수 있는지는 버튼이 아니라 서버의 대기 상태로 확인한다)
 */
public final class TransferEmbedFactory {

    private static final String TITLE = "송금";
    private static final String CONFIRM_PREFIX = "transfer-confirm:";
    private static final String CANCEL_PREFIX = "transfer-cancel:";
    private static final Color INFO_COLOR = new Color(0x5865F2);
    private static final Color DONE_COLOR = new Color(0x57F287);
    private static final Color END_COLOR = new Color(0x95A5A6);

    private TransferEmbedFactory() {
    }

    // ===== 확인 화면 =====

    /** 확인 화면: 받는 사람, 송금액, 수수료, 총 차감액, 보낸 뒤 잔액, 오늘 남은 송금 횟수 */
    public static MessageEmbed confirm(String recipientName, TransferService.Check check, TransferPolicy policy) {
        return new EmbedBuilder()
                .setTitle(TITLE + " 확인")
                .setDescription("아래 내용으로 송금할까요? " + PendingTransfers.CONFIRM_TIMEOUT.toSeconds()
                        + "초 안에 **송금 확인**을 눌러 주세요.")
                .addField("받는 사람", safe(recipientName), true)
                .addField("송금액", MoneyFormatter.format(check.amount()), true)
                .addField("수수료 (" + policy.feePercent() + "%, 소멸)", MoneyFormatter.format(check.fee()), true)
                .addField("총 차감액", MoneyFormatter.format(check.total()), true)
                .addField("보낸 뒤 잔액", MoneyFormatter.format(check.balanceAfterTransfer()), true)
                .addField("오늘 남은 송금", check.remainingToday() + "회", true)
                .setColor(INFO_COLOR)
                .setFooter("수수료는 보내는 사람이 부담하고 누구에게도 지급되지 않습니다 · PlayZone")
                .build();
    }

    public static ActionRow confirmRow(long pendingId) {
        return ActionRow.of(
                Button.success(CONFIRM_PREFIX + pendingId, "송금 확인"),
                Button.secondary(CANCEL_PREFIX + pendingId, "취소"));
    }

    // ===== 결과 화면 =====

    /** 결과 화면: 받는 사람, 송금액, 수수료, 총 차감액, 보낸 뒤 잔액, 오늘 남은 횟수 */
    public static MessageEmbed result(String recipientName, TransferService.Check done) {
        return new EmbedBuilder()
                .setTitle("송금 완료")
                .setDescription("**" + safe(recipientName) + "**님에게 " + MoneyFormatter.format(done.amount())
                        + "을 보냈습니다.")
                .addField("받는 사람", safe(recipientName), true)
                .addField("송금액", MoneyFormatter.format(done.amount()), true)
                .addField("수수료", MoneyFormatter.format(done.fee()), true)
                .addField("총 차감액", MoneyFormatter.format(done.total()), true)
                .addField("보낸 뒤 잔액", MoneyFormatter.format(done.balance()), true)
                .addField("오늘 남은 송금", done.remainingToday() + "회", true)
                .setColor(DONE_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /** 송금하지 못했을 때(확인 시점의 재검사 실패, 오류) 확인 화면을 대체하는 화면 */
    public static MessageEmbed failed(String reason) {
        return closed("송금하지 못했습니다.\n" + reason + "\n재화는 이동하지 않았습니다.");
    }

    public static MessageEmbed canceled() {
        return closed("송금을 취소했습니다. 재화는 이동하지 않았습니다.");
    }

    public static MessageEmbed expired() {
        return closed("확인 시간이 지나 송금이 취소되었습니다. 재화는 이동하지 않았습니다.\n" + CommandMentions.mention(CommandNames.TRANSFER) + " 로 다시 시도해 주세요.");
    }

    private static MessageEmbed closed(String text) {
        return new EmbedBuilder().setTitle(TITLE).setDescription(text).setColor(END_COLOR).setFooter("PlayZone").build();
    }

    // ===== 안내 문구 =====

    /** 송금할 수 없는 이유 */
    public static String reason(TransferService.Check check, TransferPolicy policy) {
        return switch (check.status()) {
            case OK -> "";
            case SELF -> "자기 자신에게는 송금할 수 없습니다.";
            case BOT -> "봇에게는 송금할 수 없습니다.";
            case AMOUNT_TOO_LOW -> "최소 송금액은 " + MoneyFormatter.format(policy.minAmount()) + "입니다. (입력한 금액: "
                    + MoneyFormatter.format(check.amount()) + ")";
            case NOT_ELIGIBLE -> "송금하려면 이 서버에서 " + policy.requiredAttendanceDays() + "일 이상 출석해야 합니다. "
                    + "(현재 " + check.attendanceDays() + "일 / 필요 " + policy.requiredAttendanceDays() + "일)\n" + CommandMentions.mention(CommandNames.ATTENDANCE) + " 로 출석해 주세요.";
            case INSUFFICIENT_FUNDS -> "잔액이 부족합니다. (현재 잔액: " + MoneyFormatter.format(check.balance())
                    + ", 필요한 금액: " + MoneyFormatter.format(check.total()) + " = 송금액 "
                    + MoneyFormatter.format(check.amount()) + " + 수수료 " + MoneyFormatter.format(check.fee()) + ")";
            case DAILY_LIMIT -> "오늘은 더 송금할 수 없습니다. (하루 " + policy.dailyLimit()
                    + "회, 한국 시간 자정에 초기화)";
            case RECIPIENT_LIMIT -> "같은 사람에게는 하루 " + policy.perRecipientDailyLimit() + "회까지 송금할 수 있습니다.";
            case TOO_SOON -> "송금 간격은 " + TimeFormatter.formatDuration(policy.minInterval().toMillis())
                    + " 이상이어야 합니다. " + TimeFormatter.formatDuration(check.waitMillis()) + " 뒤에 다시 시도해 주세요.";
        };
    }

    // ===== 버튼 ID =====

    public static boolean isTransferButton(String id) {
        return id != null && (id.startsWith(CONFIRM_PREFIX) || id.startsWith(CANCEL_PREFIX));
    }

    public static boolean isConfirm(String id) {
        return id != null && id.startsWith(CONFIRM_PREFIX);
    }

    public static Optional<Long> parsePendingId(String id) {
        if (!isTransferButton(id)) {
            return Optional.empty();
        }
        String rest = id.startsWith(CONFIRM_PREFIX) ? id.substring(CONFIRM_PREFIX.length())
                : id.substring(CANCEL_PREFIX.length());
        try {
            return Optional.of(Long.parseLong(rest));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static String safe(String text) {
        return MarkdownSanitizer.escape(text);
    }
}
