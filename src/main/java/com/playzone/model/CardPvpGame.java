package com.playzone.model;

/**
 * 카드 대결 유저 대결 한 판 (card_pvp_games 한 행).
 *
 * 카드와 결과는 수락하는 순간 정해져 저장된다. 공개 전에는 각자 첫 번째 카드만 화면에 보여준다.
 */
public record CardPvpGame(long id, long guildId, long challengerId, long opponentId,
                          CardDuelHand challengerHand, CardDuelHand opponentHand, Outcome outcome,
                          long betAmount, Status status, long dealtAtMillis) {

    public enum Outcome {
        CHALLENGER_WIN,
        OPPONENT_WIN,
        DRAW;

        /** 점수 합이 높은 쪽이 이기고, 같으면 무승부 */
        public static Outcome decide(int challengerScore, int opponentScore) {
            if (challengerScore > opponentScore) {
                return CHALLENGER_WIN;
            }
            return challengerScore < opponentScore ? OPPONENT_WIN : DRAW;
        }
    }

    public enum Status {
        DEALT,
        REVEALED,
        VOIDED
    }

    public boolean involves(long userId) {
        return challengerId == userId || opponentId == userId;
    }

    public boolean dealt() {
        return status == Status.DEALT;
    }
}
