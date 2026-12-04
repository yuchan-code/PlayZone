package com.playzone.command;

import com.playzone.util.CommandMentions;
import com.playzone.util.MoneyFormatter;

/**
 * 베팅 게임(경마, 카드 대결, 숫자 맞추기)이 함께 쓰는 안내 문구.
 *
 * 모든 베팅 게임은 베팅이 필수이고(연습 모드 없음), 잔액이 부족하면 재화를 얻는 방법을 안내한다.
 */
public final class BetMessages {

    private BetMessages() {
    }

    /** 재화를 얻는 방법 안내 */
    public static String howToEarn() {
        return CommandMentions.mention(CommandNames.ATTENDANCE) + " 이나 " + CommandMentions.mention(CommandNames.MONEY_CLAIM) + " 으로 재화를 얻을 수 있습니다.";
    }

    /**
     * 베팅 없이 시작하려고 했을 때(예전 무료 버튼, 옵션 없는 명령어)의 안내.
     *
     * @param command 다시 실행할 명령어 이름 (예: "경마")
     */
    public static String betRequired(String command, String betOption, long minBet) {
        return "이제 모든 게임은 베팅이 필요합니다. (연습 모드 없음)\n"
                + CommandMentions.mention(command) + " `" + betOption + ":금액` 으로 다시 시작해 주세요. (최소 "
                + MoneyFormatter.format(minBet) + ")";
    }

    /** 최소 금액 미만 */
    public static String amountTooLow(long minBet, long amount) {
        return "최소 베팅 금액은 " + MoneyFormatter.format(minBet) + "입니다. (입력한 금액: "
                + MoneyFormatter.format(amount) + ")";
    }

    /**
     * 잔액 부족. 잔액이 최소 베팅 금액보다 적으면 재화를 얻는 방법도 함께 안내한다.
     *
     * @param required 필요한 금액 (보관 금액이 베팅 금액과 다른 게임은 보관 금액)
     */
    public static String insufficientFunds(long balance, long required, long minBet) {
        String text = "잔액이 부족합니다. (현재 잔액: " + MoneyFormatter.format(balance)
                + ", 필요한 금액: " + MoneyFormatter.format(required) + ")";
        if (balance < minBet) {
            text += "\n" + howToEarn();
        }
        return text;
    }

    /** 베팅이 필수라는 규칙 한 줄 (안내 화면용) */
    public static String requiredRule(long minBet) {
        return "베팅은 필수입니다. 최소 " + MoneyFormatter.format(minBet) + "부터 베팅할 수 있습니다.";
    }
}
