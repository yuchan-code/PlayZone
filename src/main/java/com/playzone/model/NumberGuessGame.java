package com.playzone.model;

import java.util.List;

/**
 * 숫자 맞추기 한 판 (DB의 number_guess_games 한 행).
 *
 * 주의: answer는 서버 안에서만 쓴다. 진행 중인 게임의 화면, 버튼 ID, 메시지에 절대 넣지 않는다.
 *
 * @param betAmount     베팅 금액 B
 * @param heldAmount    시작할 때 보관(차감)한 금액 3B
 * @param answer        정답 (1~10)
 * @param guesses       지금까지 고른 숫자 (고른 순서대로)
 * @param solvedAttempt 맞힌 시도 번호(1~5). 맞히지 못했으면 0
 * @param payout        정산 때 지급한 금액 (진행 중이면 0)
 */
public record NumberGuessGame(long id, long guildId, long userId, long betAmount, long heldAmount,
                              int answer, List<Integer> guesses, Status status, int solvedAttempt,
                              long payout, long startedAtMillis, long lastActionAtMillis) {

    /** 게임 상태 */
    public enum Status {
        ACTIVE,
        SUCCESS,
        FAILED,
        VOIDED
    }

    public NumberGuessGame {
        guesses = List.copyOf(guesses);
    }

    public boolean active() {
        return status == Status.ACTIVE;
    }

    public int attemptsUsed() {
        return guesses.size();
    }

    /** 이미 고른 숫자인지 */
    public boolean alreadyGuessed(int number) {
        return guesses.contains(number);
    }

    /** 정산된 순손익 (지급액 - 보관 금액). 진행 중이거나 취소된 게임은 의미가 없다. */
    public long netProfit() {
        return payout - heldAmount;
    }

    /** DB에 저장하는 형식 ("7,3") */
    public static String joinGuesses(List<Integer> guesses) {
        StringBuilder text = new StringBuilder();
        for (int number : guesses) {
            if (!text.isEmpty()) {
                text.append(',');
            }
            text.append(number);
        }
        return text.toString();
    }

    /** DB에 저장된 형식을 숫자 목록으로 바꾼다. */
    public static List<Integer> parseGuesses(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String[] parts = text.split(",");
        Integer[] numbers = new Integer[parts.length];
        for (int i = 0; i < parts.length; i++) {
            numbers[i] = Integer.parseInt(parts[i].trim());
        }
        return List.of(numbers);
    }
}
