package com.playzone.service;

import com.playzone.database.DatabaseManager;
import com.playzone.model.BetPreview;
import com.playzone.model.Card;
import com.playzone.model.CardDuelBetResult;
import com.playzone.model.CardDuelGame;
import com.playzone.model.CardDuelHand;
import com.playzone.model.CardDuelOutcome;
import com.playzone.model.CardDuelRecord;
import com.playzone.model.RacePlayer;
import com.playzone.repository.CardDuelRepository;
import com.playzone.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Supplier;

/**
 * 카드 대결(CARD DUEL)의 규칙을 담당하는 클래스.
 *
 * 규칙
 * - 사용자와 PlayZone이 한 덱(52장)에서 서로 다른 카드 두 장씩, 모두 4장을 받는다.
 * - 카드와 결과(승, 패, 무)는 카드를 나눠주는 순간에 정해지고 저장된다. 결과 확인은 공개만 한다.
 * - 두 장의 점수 합이 높은 쪽이 이기고, 같으면 무승부이다.
 *
 * 베팅 (필수, 연습 모드 없음)
 * - 최소 1,000원, 최대 보유 잔액. 게임을 시작할 때 베팅 금액이 먼저 차감된다.
 * - 새 게임은 반드시 베팅해야 한다. 최소 금액 미만(0 포함)은 서비스에서 거부한다.
 * - 예전에 저장된 무료 게임(bet_amount 0)은 그대로 조회, 복구, 전적에 남는다. (재화 이동 없음)
 * - 이기면 베팅액의 2배(원금 포함)를 지급하고, 지면 돌려받지 못하며, 비기면 전액 환불한다.
 *
 * 안전장치
 * - 게임 기록 생성과 베팅 금액 차감은 하나의 트랜잭션이다. 잔액이 부족하면 게임도 만들어지지 않는다.
 * - 결과 공개는 "DEALT인 게임만 REVEALED로 바꾸는" 조건부 UPDATE 한 번으로만 통과한다.
 *   같은 트랜잭션에서 베팅 정산과 전적 기록이 처리되므로 버튼을 여러 번 눌러도 중복 지급이 없고,
 *   중간에 실패하면 모두 취소되어 게임이 DEALT로 남는다.
 * - 베팅 정산은 "HELD인 베팅만" 한 번 바꾸는 조건부 UPDATE로 이중 보호한다.
 * - 한 사용자는 한 서버에서 결과를 확인하지 않은 게임을 하나만 가질 수 있다. (DB 부분 유니크 인덱스)
 * - 결과를 확인하지 않고 방치한 게임은 REVEAL_TIMEOUT 뒤에 자동으로 공개해 이미 정해진 결과대로 정산한다.
 *   (불리한 게임을 버리거나 결과를 보고 취소하는 것을 막기 위해서이다.)
 * - 봇을 다시 시작하면 결과가 공개되지 않은 모든 게임을 정산한다.
 * - 화면을 보여주지 못한 경우나 정산이 기술적으로 불가능한 경우에는 게임을 취소하고 베팅을 전액 환불한다.
 *   (취소된 게임은 전적에 기록되지 않는다.)
 * - 잔액의 모든 변경은 기존 EconomyService의 spend(), credit()만 거치고, wallets를 직접 바꾸지 않는다.
 */
public class CardDuelService {

    private static final Logger log = LoggerFactory.getLogger(CardDuelService.class);

    /** 최소 베팅 금액(원) */
    public static final long MIN_BET = 1_000;

    /** 카드를 받은 뒤 이 시간이 지나도록 결과를 확인하지 않으면 자동으로 공개 처리한다. */
    public static final Duration REVEAL_TIMEOUT = Duration.ofMinutes(3);

    /** wallet_transactions.reason: 베팅 금액 차감 (SPEND) */
    public static final String BET_REASON = "CARD_DUEL_BET";

    /** wallet_transactions.reason: 승리로 베팅액의 2배 지급 (EARN) */
    public static final String WIN_REASON = "CARD_DUEL_BET_WIN";

    /** wallet_transactions.reason: 무승부 또는 취소로 베팅 금액 전액 환불 (EARN) */
    public static final String REFUND_REASON = "CARD_DUEL_BET_REFUND";

    /** 게임 시작 결과. balance는 STARTED이면 차감 직후의 잔액, INSUFFICIENT_FUNDS이면 현재 잔액, 그 외에는 -1 */
    public record StartResult(Status status, CardDuelGame game, long balance) {

        public enum Status {

            /** 새 게임이 만들어졌고 베팅 금액이 차감되었다 */
            STARTED,

            /** 이미 결과를 확인하지 않은 게임이 있다. game은 그 게임이다. 아무 것도 차감하지 않았다. */
            ALREADY_ACTIVE,

            /** 베팅 금액이 최소 금액(1,000원) 미만이다(0 포함). 아무 것도 바뀌지 않았다. */
            AMOUNT_TOO_LOW,

            /** 잔액이 부족하다. 아무 것도 바뀌지 않았다. */
            INSUFFICIENT_FUNDS
        }
    }

    /** 결과 확인 결과. REVEALED일 때만 bet과 record가 있다. */
    public record RevealResult(Status status, CardDuelGame game, CardDuelBetResult bet,
                               CardDuelRecord record) {

        public enum Status {

            /** 이번 호출로 결과가 공개되었고 베팅 정산과 전적 기록이 처리되었다 */
            REVEALED,

            /** 이미 공개된 게임이다 (중복 클릭). 아무 것도 바뀌지 않았다. */
            ALREADY_REVEALED,

            /** 게임이 없다 (다른 서버의 게임이거나 존재하지 않는 번호) */
            NOT_FOUND,

            /** 게임을 시작한 사용자가 아니다 */
            NOT_OWNER
        }
    }

    private final CardDuelRepository gameRepository;
    private final UserRepository userRepository;
    private final EconomyService economyService;
    private final DatabaseManager databaseManager;
    private final Clock clock;
    private final Supplier<CardDeck> deckSupplier;

    public CardDuelService(CardDuelRepository gameRepository, UserRepository userRepository,
                           EconomyService economyService, DatabaseManager databaseManager) {
        this(gameRepository, userRepository, economyService, databaseManager,
                Clock.systemUTC(), secureShuffledDecks());
    }

    /** 테스트에서 시간과 덱을 조절할 수 있도록 Clock과 덱 공급자를 받는다. */
    public CardDuelService(CardDuelRepository gameRepository, UserRepository userRepository,
                           EconomyService economyService, DatabaseManager databaseManager,
                           Clock clock, Supplier<CardDeck> deckSupplier) {
        this.gameRepository = gameRepository;
        this.userRepository = userRepository;
        this.economyService = economyService;
        this.databaseManager = databaseManager;
        this.clock = clock;
        this.deckSupplier = deckSupplier;
    }

    /** 매 게임마다 52장을 새로 만들어 예측하기 어려운 난수로 섞는 기본 덱 공급자 */
    private static Supplier<CardDeck> secureShuffledDecks() {
        SecureRandom random = new SecureRandom();
        return () -> CardDeck.shuffled(random);
    }

    // ===== 베팅 전 확인 =====

    /** 베팅 금액이 유효한지 미리 확인한다. 재화를 차감하지 않는다. */
    public BetPreview previewBet(long guildId, long userId, long amount) throws SQLException {
        long balance = economyService.getBalance(guildId, userId);
        if (amount < MIN_BET) {
            return new BetPreview(BetPreview.Status.AMOUNT_TOO_LOW, amount, balance);
        }
        if (amount > balance) {
            return new BetPreview(BetPreview.Status.INSUFFICIENT_FUNDS, amount, balance);
        }
        return new BetPreview(BetPreview.Status.OK, amount, balance);
    }

    // ===== 게임 시작 =====

    /**
     * 새 게임을 시작한다. 덱을 새로 섞어 서로 다른 4장을 나눠주고, 결과까지 계산해서 저장한다.
     * 베팅 금액은 같은 트랜잭션에서 차감한다. 실패하면 게임도 차감도 남지 않는다.
     *
     * @param betAmount 베팅 금액(원). 최소 금액 미만(0, 음수 포함)은 거부된다.
     */
    public StartResult startGame(long guildId, String guildName, RacePlayer player, long betAmount)
            throws SQLException {
        if (betAmount < MIN_BET) {
            return new StartResult(StartResult.Status.AMOUNT_TOO_LOW, null, -1);
        }

        // 오래 방치된 이전 게임이 있으면 먼저 정산해서 새 게임을 막지 않게 한다.
        resolveStaleGames(guildId, player.userId());

        // 한 덱에서 한 장씩 번갈아 4장을 뽑으므로 같은 카드가 두 번 나올 수 없다.
        CardDeck deck = deckSupplier.get();
        Card userFirst = deck.draw();
        Card playzoneFirst = deck.draw();
        Card userSecond = deck.draw();
        Card playzoneSecond = deck.draw();
        CardDuelHand userHand = new CardDuelHand(userFirst, userSecond);
        CardDuelHand playzoneHand = new CardDuelHand(playzoneFirst, playzoneSecond);
        CardDuelOutcome outcome = CardDuelOutcome.decide(userHand.score(), playzoneHand.score());

        long now = clock.millis();
        try {
            return databaseManager.executeInTransaction(connection -> {
                userRepository.ensureGuildAndUser(connection, guildId, guildName,
                        player.userId(), player.username(), player.displayName());

                OptionalLong gameId = gameRepository.insertDealt(connection, guildId, player.userId(),
                        userHand, playzoneHand, outcome, now, betAmount);
                if (gameId.isEmpty()) {
                    // 이미 진행 중인 게임이 있다. (시작 버튼 연타 등) 아무 것도 차감하지 않는다.
                    return new StartResult(StartResult.Status.ALREADY_ACTIVE,
                            gameRepository.findActive(connection, guildId, player.userId()).orElseThrow(),
                            -1);
                }

                OptionalLong spent = economyService.spend(
                        connection, guildId, player.userId(), betAmount, BET_REASON);
                if (spent.isEmpty()) {
                    throw new Abort();   // 잔액 부족: 방금 만든 게임 기록까지 모두 취소한다.
                }
                return new StartResult(StartResult.Status.STARTED,
                        gameRepository.findById(connection, gameId.getAsLong()).orElseThrow(),
                        spent.getAsLong());
            });
        } catch (Abort abort) {
            // 트랜잭션이 전부 취소된 상태이다.
            return new StartResult(StartResult.Status.INSUFFICIENT_FUNDS, null,
                    economyService.getBalance(guildId, player.userId()));
        }
    }

    // ===== 결과 확인 =====

    /**
     * 결과를 공개한다. 게임을 시작한 사용자만 할 수 있고, 한 게임당 한 번만 처리된다.
     * 카드를 다시 뽑지 않고 저장된 카드와 결과를 그대로 공개한다.
     */
    public RevealResult reveal(long guildId, long userId, long gameId) throws SQLException {
        Optional<CardDuelGame> found;
        try (Connection connection = databaseManager.getConnection()) {
            found = gameRepository.findById(connection, gameId);
        }
        // 다른 서버의 게임은 보이지 않는 것처럼 취급한다.
        if (found.isEmpty() || found.get().guildId() != guildId) {
            return new RevealResult(RevealResult.Status.NOT_FOUND, null, null, null);
        }
        CardDuelGame game = found.get();
        if (game.userId() != userId) {
            return new RevealResult(RevealResult.Status.NOT_OWNER, null, null, null);
        }
        if (game.revealed()) {
            return new RevealResult(RevealResult.Status.ALREADY_REVEALED, game, null, null);
        }
        return settle(game);
    }

    /**
     * 결과 공개, 베팅 정산, 전적 기록을 하나의 트랜잭션으로 처리한다.
     * 어느 하나라도 실패하면 모두 취소되어 게임은 DEALT로 남고, 다시 시도할 수 있다.
     */
    private RevealResult settle(CardDuelGame game) throws SQLException {
        return databaseManager.executeInTransaction(connection -> {
            long now = clock.millis();

            // 가장 먼저 "DEALT인 게임만" 공개 상태로 바꾼다. 이미 공개되었으면 여기서 끝나므로
            // 동시에 여러 요청이 와도 아래의 정산과 전적 기록은 한 번만 실행된다.
            if (!gameRepository.markRevealed(connection, game.id(), game.userId(), now)) {
                return new RevealResult(RevealResult.Status.ALREADY_REVEALED,
                        gameRepository.findById(connection, game.id()).orElse(game), null, null);
            }

            CardDuelBetResult bet = settleBet(connection, game);
            CardDuelRecord record = gameRepository.recordOutcome(
                    connection, game.guildId(), game.userId(), game.outcome());

            CardDuelGame revealed = gameRepository.findById(connection, game.id()).orElseThrow();
            return new RevealResult(RevealResult.Status.REVEALED, revealed, bet, record);
        });
    }

    /**
     * 베팅이 있는 게임이면 결과대로 정산한다. 이기면 2배 지급, 지면 지급 없음, 비기면 전액 환불.
     * 예전에 저장된 무료 게임(베팅 없음)은 아무 것도 하지 않는다. (재화 이동 없음)
     */
    private CardDuelBetResult settleBet(Connection connection, CardDuelGame game) throws SQLException {
        if (!game.hasBet()) {
            return CardDuelBetResult.none();
        }
        long amount = game.betAmount();
        CardDuelGame.BetStatus status = switch (game.outcome()) {
            case USER_WIN -> CardDuelGame.BetStatus.WON;
            case PLAYZONE_WIN -> CardDuelGame.BetStatus.LOST;
            case DRAW -> CardDuelGame.BetStatus.REFUNDED;
        };
        long payout = switch (status) {
            case WON -> amount * 2;
            case REFUNDED -> amount;
            default -> 0;
        };

        // "진행 중(HELD)인 베팅만" 정산 상태로 바꾼다. 이미 정산된 베팅이면 전체 트랜잭션을 취소한다.
        if (!gameRepository.markBetSettled(connection, game.id(), status, payout)) {
            throw new SQLException("이미 정산되었거나 진행 중이 아닌 베팅입니다: 게임 " + game.id());
        }

        long balanceAfter;
        if (payout > 0) {
            balanceAfter = economyService.credit(connection, game.guildId(), game.userId(), payout,
                    status == CardDuelGame.BetStatus.WON ? WIN_REASON : REFUND_REASON);
        } else {
            balanceAfter = economyService.getBalance(connection, game.guildId(), game.userId());
        }
        return new CardDuelBetResult(amount, status, payout, balanceAfter);
    }

    // ===== 취소와 환불 =====

    /**
     * 진행 중인 게임을 취소하고 베팅 금액을 전액 환불한다. 전적에는 기록되지 않는다.
     * 화면을 사용자에게 보여주지 못했거나 정산이 기술적으로 불가능할 때 사용한다.
     * 한 트랜잭션이라서 취소와 환불이 함께 처리되거나 함께 취소된다.
     *
     * @return 이번 호출로 취소되었으면 true. 이미 공개되었거나 취소된 게임이면 false (아무 것도 바뀌지 않음)
     */
    public boolean cancelAndRefund(long gameId) throws SQLException {
        return databaseManager.executeInTransaction(connection -> {
            // 가장 먼저 "DEALT인 게임만" 취소 상태로 바꾼다. 이미 공개되었거나 취소되었으면 여기서 끝난다.
            if (!gameRepository.markVoided(connection, gameId, clock.millis())) {
                return false;
            }
            CardDuelGame game = gameRepository.findById(connection, gameId).orElseThrow();
            if (game.hasBet() && gameRepository.markBetSettled(
                    connection, gameId, CardDuelGame.BetStatus.REFUNDED, game.betAmount())) {
                economyService.credit(connection, game.guildId(), game.userId(),
                        game.betAmount(), REFUND_REASON);
            }
            return true;
        });
    }

    // ===== 방치된 게임, 봇 재시작 복구 =====

    /**
     * 해당 사용자가 오래 방치한(REVEAL_TIMEOUT 이상) 게임을 결과 확인을 누른 것과 똑같이 정산한다.
     */
    private void resolveStaleGames(long guildId, long userId) throws SQLException {
        List<Long> staleIds;
        try (Connection connection = databaseManager.getConnection()) {
            staleIds = gameRepository.findStaleDealtIds(
                    connection, guildId, userId, staleCutoffMillis());
        }
        for (long gameId : staleIds) {
            settleIfStillDealt(gameId);
        }
    }

    /**
     * 오래 방치된(REVEAL_TIMEOUT 이상) 모든 게임을 정산한다.
     *
     * @return 처리한 게임 수
     */
    public int resolveStaleGames() throws SQLException {
        List<Long> staleIds;
        try (Connection connection = databaseManager.getConnection()) {
            staleIds = gameRepository.findStaleDealtIds(connection, staleCutoffMillis());
        }
        int resolved = 0;
        for (long gameId : staleIds) {
            if (settleIfStillDealt(gameId)) {
                resolved++;
            }
        }
        return resolved;
    }

    /**
     * 봇 시작 시 호출한다. 결과가 공개되지 않은 모든 게임을 이미 정해진 결과대로 정산한다.
     * 봇이 다시 시작되면 메모리의 자동 공개 예약이 사라지므로, 남아 있는 게임은 모두 여기서 마무리한다.
     * 한 게임에서 오류가 나도 나머지 게임은 계속 처리한다.
     *
     * @return 정산 또는 환불로 마무리한 게임 수
     */
    public int recoverPendingGames() throws SQLException {
        List<Long> pendingIds;
        try (Connection connection = databaseManager.getConnection()) {
            pendingIds = gameRepository.findAllDealtIds(connection);
        }
        int recovered = 0;
        for (long gameId : pendingIds) {
            try {
                if (settleIfStillDealt(gameId)) {
                    recovered++;
                }
            } catch (SQLException e) {
                log.error("카드 대결 {}을 복구하지 못했습니다. 다음 게임 시작 때 다시 처리됩니다: {}",
                        gameId, e.getMessage());
            }
        }
        return recovered;
    }

    /**
     * 아직 공개되지 않은 게임이면 정산한다. 정산이 기술적으로 불가능하면 취소하고 전액 환불한다.
     *
     * @return 이 호출로 마무리했으면 true
     */
    private boolean settleIfStillDealt(long gameId) throws SQLException {
        Optional<CardDuelGame> game;
        try (Connection connection = databaseManager.getConnection()) {
            game = gameRepository.findById(connection, gameId);
        }
        if (game.isEmpty() || game.get().revealed()) {
            return false;
        }
        try {
            return settle(game.get()).status() == RevealResult.Status.REVEALED;
        } catch (SQLException e) {
            log.error("카드 대결 {} 정산에 실패해 취소하고 환불합니다: {}", gameId, e.getMessage());
            return cancelAndRefund(gameId);
        }
    }

    private long staleCutoffMillis() {
        return clock.millis() - REVEAL_TIMEOUT.toMillis();
    }

    // ===== 전적 =====

    /** 이 서버에서 해당 사용자의 카드 대결 전적. 기록이 없으면 모두 0이다. */
    public CardDuelRecord getRecord(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return gameRepository.findRecord(connection, guildId, userId);
        }
    }

    /** 트랜잭션 전체를 취소하기 위해 던지는 내부 신호. 스택 정보가 필요 없어서 만들지 않는다. */
    private static final class Abort extends RuntimeException {

        Abort() {
            super(null, null, false, false);
        }
    }
}
