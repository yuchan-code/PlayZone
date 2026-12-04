package com.playzone.service;

import com.playzone.database.DatabaseManager;
import com.playzone.model.NumberGuessGame;
import com.playzone.model.NumberGuessPreview;
import com.playzone.model.NumberGuessRecord;
import com.playzone.model.RacePlayer;
import com.playzone.repository.NumberGuessRepository;
import com.playzone.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.random.RandomGenerator;

/**
 * 숫자 맞추기의 규칙을 담당하는 클래스. 배당표와 한도는 {@link NumberGuessRules}에 있다.
 *
 * 규칙
 * - PlayZone이 1~10 중 정답 하나를 정하고(SecureRandom), 사용자는 최대 5번 숫자를 고른다.
 * - 고를 때마다 맞음/틀림만 알려준다. 높다/낮다 같은 힌트는 없다. 이미 고른 숫자는 다시 고를 수 없다.
 * - 베팅은 필수이다. 시작할 때 베팅 금액의 3배를 보관(차감)하고 정산 때 배당표의 지급액을 돌려준다.
 *
 * 안전장치
 * - 게임 기록 생성과 보관 금액 차감은 하나의 트랜잭션이다. 잔액이 부족하면 게임도 남지 않는다.
 * - 한 사용자는 한 서버에서 진행 중인 게임을 하나만 가진다. (DB 부분 유니크 인덱스)
 * - 시도 기록은 "내가 읽은 시도 기록 그대로인 ACTIVE 게임"만 바꾸는 조건부 UPDATE라서
 *   같은 버튼을 연타하거나 동시에 눌러도 시도는 한 번만 소모된다.
 * - 정산(상태 변경, 지급, 전적)은 시도 기록과 같은 트랜잭션에서 "ACTIVE인 게임만" 한 번 바뀐다.
 *   지급이 실패하면 시도 기록까지 모두 취소되므로 다시 시도할 수 있다.
 * - 3분 동안 고르지 않으면 남은 기회를 남은 숫자 중 무작위로 골라 끝까지 진행하고 정산한다.
 *   (정답은 이미 정해져 있으므로 결과는 공정하다. 방치해서 환불받는 것을 막는다.)
 * - 봇이 다시 시작되면 끝나지 않은 모든 게임을 같은 방식으로 정산한다.
 * - 진행 화면을 보여주지 못했거나 정산이 기술적으로 불가능할 때만 취소하고 보관 금액을 전액 환불한다.
 * - 잔액의 모든 변경은 EconomyService의 spend(), credit()만 거친다.
 */
public class NumberGuessService {

    private static final Logger log = LoggerFactory.getLogger(NumberGuessService.class);

    /** 이 시간 동안 숫자를 고르지 않으면 남은 기회를 자동으로 진행한다. */
    public static final Duration IDLE_TIMEOUT = Duration.ofMinutes(3);

    /** wallet_transactions.reason: 보관 금액(3B) 차감 (SPEND) */
    public static final String BET_REASON = "NUMBER_GUESS_BET";

    /** wallet_transactions.reason: 정산 지급 (EARN) */
    public static final String PAYOUT_REASON = "NUMBER_GUESS_PAYOUT";

    /** wallet_transactions.reason: 취소로 보관 금액 전액 환불 (EARN) */
    public static final String REFUND_REASON = "NUMBER_GUESS_REFUND";

    /** 게임 시작 결과. balance는 STARTED이면 차감 직후 잔액, INSUFFICIENT_FUNDS이면 현재 잔액 */
    public record StartResult(Status status, NumberGuessGame game, long balance) {

        public enum Status {
            STARTED,
            ALREADY_ACTIVE,
            AMOUNT_TOO_LOW,
            AMOUNT_TOO_HIGH,
            INSUFFICIENT_FUNDS
        }
    }

    /** 정산 결과 */
    public record Settlement(long betAmount, long heldAmount, long payout, long balanceAfter) {

        public long netProfit() {
            return payout - heldAmount;
        }
    }

    /** 숫자 선택 결과. FINISHED이면 settlement와 record가 있다. */
    public record GuessResult(Status status, NumberGuessGame game, Settlement settlement,
                              NumberGuessRecord record) {

        public enum Status {

            /** 틀렸고 기회가 남았다 */
            CONTINUE,

            /** 이번 선택으로 게임이 끝나 정산되었다 (성공 또는 5번 실패) */
            FINISHED,

            /** 이미 고른 숫자이거나 다른 요청이 먼저 처리되었다. 아무 것도 바뀌지 않았다. */
            IGNORED,

            /** 이미 끝난 게임이다 */
            ALREADY_FINISHED,

            /** 게임이 없다 (다른 서버의 게임이거나 없는 번호) */
            NOT_FOUND,

            /** 게임을 시작한 사용자가 아니다 */
            NOT_OWNER,

            /** 1~10이 아닌 숫자 */
            INVALID_NUMBER
        }

        static GuessResult of(Status status, NumberGuessGame game) {
            return new GuessResult(status, game, null, null);
        }
    }

    private final NumberGuessRepository repository;
    private final UserRepository userRepository;
    private final EconomyService economyService;
    private final DatabaseManager databaseManager;
    private final Clock clock;
    private final RandomGenerator random;

    public NumberGuessService(NumberGuessRepository repository, UserRepository userRepository,
                              EconomyService economyService, DatabaseManager databaseManager) {
        this(repository, userRepository, economyService, databaseManager, Clock.systemUTC(),
                new SecureRandom());
    }

    /** 테스트에서 시간과 난수를 조절할 수 있도록 Clock과 난수를 받는다. */
    public NumberGuessService(NumberGuessRepository repository, UserRepository userRepository,
                              EconomyService economyService, DatabaseManager databaseManager,
                              Clock clock, RandomGenerator random) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.economyService = economyService;
        this.databaseManager = databaseManager;
        this.clock = clock;
        this.random = random;
    }

    // ===== 시작 전 확인 =====

    /** 금액과 잔액을 미리 확인한다. 재화를 차감하지 않는다. */
    public NumberGuessPreview previewBet(long guildId, long userId, long amount) throws SQLException {
        long balance = economyService.getBalance(guildId, userId);
        return new NumberGuessPreview(checkAmount(amount, balance), amount,
                amount > 0 ? NumberGuessRules.heldAmount(amount) : 0, balance,
                NumberGuessRules.maxBet(balance));
    }

    private static NumberGuessPreview.Status checkAmount(long amount, long balance) {
        if (amount < NumberGuessRules.MIN_BET) {
            return NumberGuessPreview.Status.AMOUNT_TOO_LOW;
        }
        if (amount > NumberGuessRules.ABSOLUTE_MAX_BET) {
            return NumberGuessPreview.Status.AMOUNT_TOO_HIGH;
        }
        if (amount > NumberGuessRules.maxBet(balance)) {
            return NumberGuessPreview.Status.INSUFFICIENT_FUNDS;
        }
        return NumberGuessPreview.Status.OK;
    }

    // ===== 시작 =====

    /**
     * 새 게임을 시작한다. 정답 생성, 게임 기록 생성, 보관 금액(3B) 차감을 하나의 트랜잭션으로 처리한다.
     * 실패하면 아무 것도 남지 않는다.
     */
    public StartResult start(long guildId, String guildName, RacePlayer player, long betAmount)
            throws SQLException {
        if (betAmount < NumberGuessRules.MIN_BET) {
            return new StartResult(StartResult.Status.AMOUNT_TOO_LOW, null, -1);
        }
        if (betAmount > NumberGuessRules.ABSOLUTE_MAX_BET) {
            return new StartResult(StartResult.Status.AMOUNT_TOO_HIGH, null, -1);
        }
        // 오래 방치된 이전 게임이 있으면 먼저 끝까지 진행해 정산한다. (새 게임을 영원히 막지 않게)
        resolveIdleGames(guildId, player.userId());

        long held = NumberGuessRules.heldAmount(betAmount);
        int answer = NumberGuessRules.MIN_NUMBER
                + random.nextInt(NumberGuessRules.MAX_NUMBER - NumberGuessRules.MIN_NUMBER + 1);
        long now = clock.millis();
        try {
            return databaseManager.executeInTransaction(connection -> {
                userRepository.ensureGuildAndUser(connection, guildId, guildName,
                        player.userId(), player.username(), player.displayName());
                OptionalLong gameId = repository.insertActive(connection, guildId, player.userId(),
                        betAmount, held, answer, now);
                if (gameId.isEmpty()) {
                    return new StartResult(StartResult.Status.ALREADY_ACTIVE,
                            repository.findActive(connection, guildId, player.userId()).orElseThrow(), -1);
                }
                OptionalLong spent = economyService.spend(connection, guildId, player.userId(), held,
                        BET_REASON);
                if (spent.isEmpty()) {
                    throw new Abort();   // 잔액 부족: 방금 만든 게임 기록까지 모두 취소한다.
                }
                return new StartResult(StartResult.Status.STARTED,
                        repository.findById(connection, gameId.getAsLong()).orElseThrow(),
                        spent.getAsLong());
            });
        } catch (Abort abort) {
            return new StartResult(StartResult.Status.INSUFFICIENT_FUNDS, null,
                    economyService.getBalance(guildId, player.userId()));
        }
    }

    // ===== 숫자 선택 =====

    /** 숫자를 하나 고른다. 게임을 시작한 사용자만 할 수 있다. */
    public GuessResult guess(long guildId, long userId, long gameId, int number) throws SQLException {
        Optional<NumberGuessGame> found = findGame(gameId);
        if (found.isEmpty() || found.get().guildId() != guildId) {
            return GuessResult.of(GuessResult.Status.NOT_FOUND, null);
        }
        NumberGuessGame game = found.get();
        if (game.userId() != userId) {
            return GuessResult.of(GuessResult.Status.NOT_OWNER, null);
        }
        if (number < NumberGuessRules.MIN_NUMBER || number > NumberGuessRules.MAX_NUMBER) {
            return GuessResult.of(GuessResult.Status.INVALID_NUMBER, game);
        }
        return apply(game, number);
    }

    /**
     * 읽어 둔 게임 상태에 숫자 하나를 반영한다. 시도 기록과 (끝났다면) 정산은 하나의 트랜잭션이다.
     * 가장 먼저 조건부 UPDATE로 시도를 기록하므로, 같은 상태에서 온 두 번째 요청은 IGNORED가 된다.
     */
    private GuessResult apply(NumberGuessGame game, int number) throws SQLException {
        if (!game.active()) {
            return GuessResult.of(GuessResult.Status.ALREADY_FINISHED, game);
        }
        if (game.alreadyGuessed(number)) {
            return GuessResult.of(GuessResult.Status.IGNORED, game);
        }
        List<Integer> newGuesses = new ArrayList<>(game.guesses());
        newGuesses.add(number);
        long now = clock.millis();

        return databaseManager.executeInTransaction(connection -> {
            if (!repository.recordGuess(connection, game.id(), game.guesses(), newGuesses, now)) {
                // 다른 요청이 먼저 시도를 기록했거나 게임이 이미 끝났다.
                NumberGuessGame current = repository.findById(connection, game.id()).orElse(game);
                return GuessResult.of(current.active()
                        ? GuessResult.Status.IGNORED : GuessResult.Status.ALREADY_FINISHED, current);
            }
            int attempt = newGuesses.size();
            boolean correct = number == game.answer();
            if (!correct && attempt < NumberGuessRules.MAX_ATTEMPTS) {
                return GuessResult.of(GuessResult.Status.CONTINUE,
                        repository.findById(connection, game.id()).orElseThrow());
            }
            return finish(connection, game, correct ? attempt : 0, now);
        });
    }

    /**
     * 정산한다. 상태 변경 → 지급 → 전적 순서이고 모두 같은 트랜잭션이다.
     *
     * @param solvedAttempt 맞힌 시도 번호. 실패면 0
     */
    private GuessResult finish(Connection connection, NumberGuessGame game, int solvedAttempt, long now)
            throws SQLException {
        boolean success = solvedAttempt > 0;
        long payout = success
                ? NumberGuessRules.payoutForSuccess(game.betAmount(), solvedAttempt)
                : NumberGuessRules.payoutForFailure(game.betAmount());
        NumberGuessGame.Status status = success ? NumberGuessGame.Status.SUCCESS : NumberGuessGame.Status.FAILED;

        if (!repository.markFinished(connection, game.id(), status, solvedAttempt, payout, now)) {
            // 시도 기록이 방금 성공했으므로 여기에 올 수 없다. 안전을 위해 전체를 취소한다.
            throw new SQLException("이미 정산된 숫자 맞추기입니다: 게임 " + game.id());
        }
        long balanceAfter = payout > 0
                ? economyService.credit(connection, game.guildId(), game.userId(), payout, PAYOUT_REASON)
                : economyService.getBalance(connection, game.guildId(), game.userId());

        NumberGuessGame finished = repository.findById(connection, game.id()).orElseThrow();
        if (!repository.recordOutcome(connection, finished)) {
            throw new SQLException("이미 전적에 반영된 숫자 맞추기입니다: 게임 " + game.id());
        }
        return new GuessResult(GuessResult.Status.FINISHED, finished,
                new Settlement(game.betAmount(), game.heldAmount(), payout, balanceAfter),
                repository.findRecord(connection, game.guildId(), game.userId()));
    }

    // ===== 방치, 복구 =====

    /**
     * 마지막 선택 뒤 IDLE_TIMEOUT이 지난 게임이면 남은 기회를 무작위로 끝까지 진행해 정산한다.
     *
     * @return 이 호출로 끝났으면 정산 결과. 아직 방치 시간이 아니거나 이미 끝났으면 비어 있다.
     */
    public Optional<GuessResult> finishIfIdle(long gameId) throws SQLException {
        Optional<NumberGuessGame> game = findGame(gameId);
        if (game.isEmpty() || !game.get().active()
                || game.get().lastActionAtMillis() > idleCutoffMillis()) {
            return Optional.empty();
        }
        return autoFinish(gameId);
    }

    /**
     * 남은 기회를 남은 숫자 중 무작위로 골라 끝까지 진행하고 정산한다.
     *
     * @return 이 호출로 끝났으면 정산 결과. 이미 끝난 게임이면 비어 있다.
     */
    Optional<GuessResult> autoFinish(long gameId) throws SQLException {
        for (int step = 0; step <= NumberGuessRules.MAX_ATTEMPTS; step++) {
            Optional<NumberGuessGame> found = findGame(gameId);
            if (found.isEmpty() || !found.get().active()) {
                return Optional.empty();
            }
            NumberGuessGame game = found.get();
            GuessResult result = apply(game, randomRemainingNumber(game));
            if (result.status() == GuessResult.Status.FINISHED) {
                return Optional.of(result);
            }
            if (result.status() == GuessResult.Status.ALREADY_FINISHED) {
                return Optional.empty();   // 사용자가 동시에 눌러서 먼저 끝났다.
            }
        }
        return Optional.empty();
    }

    private int randomRemainingNumber(NumberGuessGame game) {
        List<Integer> remaining = new ArrayList<>();
        for (int n = NumberGuessRules.MIN_NUMBER; n <= NumberGuessRules.MAX_NUMBER; n++) {
            if (!game.alreadyGuessed(n)) {
                remaining.add(n);
            }
        }
        return remaining.get(random.nextInt(remaining.size()));
    }

    /** 해당 사용자의 방치된 게임을 마무리한다. (새 게임 시작 전) */
    private void resolveIdleGames(long guildId, long userId) throws SQLException {
        List<Long> ids;
        try (Connection connection = databaseManager.getConnection()) {
            ids = repository.findIdleIds(connection, guildId, userId, idleCutoffMillis());
        }
        for (long gameId : ids) {
            finishOrRefund(gameId);
        }
    }

    /**
     * 방치된 모든 게임을 마무리한다.
     *
     * @return 마무리한 게임 수
     */
    public int resolveIdleGames() throws SQLException {
        List<Long> ids;
        try (Connection connection = databaseManager.getConnection()) {
            ids = repository.findIdleIds(connection, idleCutoffMillis());
        }
        return finishAll(ids);
    }

    /**
     * 봇 시작 시 호출한다. 끝나지 않은 모든 게임을 남은 기회 자동 진행으로 정산한다.
     * 한 게임에서 오류가 나도 나머지는 계속 처리한다.
     *
     * @return 정산 또는 환불로 마무리한 게임 수
     */
    public int recoverPendingGames() throws SQLException {
        List<Long> ids;
        try (Connection connection = databaseManager.getConnection()) {
            ids = repository.findAllActiveIds(connection);
        }
        return finishAll(ids);
    }

    private int finishAll(List<Long> ids) {
        int done = 0;
        for (long gameId : ids) {
            try {
                if (finishOrRefund(gameId)) {
                    done++;
                }
            } catch (SQLException | RuntimeException e) {
                log.error("숫자 맞추기 {}을 마무리하지 못했습니다. 다음에 다시 처리됩니다: {}",
                        gameId, e.getMessage());
            }
        }
        return done;
    }

    /** 남은 기회를 진행해 정산한다. 정산이 기술적으로 불가능하면 취소하고 전액 환불한다. */
    private boolean finishOrRefund(long gameId) throws SQLException {
        try {
            return autoFinish(gameId).isPresent();
        } catch (SQLException e) {
            log.error("숫자 맞추기 {} 정산에 실패해 취소하고 환불합니다: {}", gameId, e.getMessage());
            return cancelAndRefund(gameId);
        }
    }

    // ===== 취소와 환불 =====

    /**
     * 진행 중인 게임을 취소하고 보관 금액을 전액 환불한다. 전적에는 기록되지 않는다.
     * 진행 화면을 보여주지 못했거나 정산이 기술적으로 불가능할 때만 사용한다.
     *
     * @return 이번 호출로 취소되었으면 true. 이미 끝났거나 취소된 게임이면 false
     */
    public boolean cancelAndRefund(long gameId) throws SQLException {
        return databaseManager.executeInTransaction(connection -> {
            if (!repository.markVoided(connection, gameId, clock.millis())) {
                return false;
            }
            NumberGuessGame game = repository.findById(connection, gameId).orElseThrow();
            economyService.credit(connection, game.guildId(), game.userId(), game.heldAmount(),
                    REFUND_REASON);
            return true;
        });
    }

    // ===== 조회 =====

    public Optional<NumberGuessGame> findGame(long gameId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return repository.findById(connection, gameId);
        }
    }

    /** 이 서버에서 해당 사용자의 숫자 맞추기 전적. 기록이 없으면 모두 0이다. */
    public NumberGuessRecord getRecord(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return repository.findRecord(connection, guildId, userId);
        }
    }

    public long getBalance(long guildId, long userId) throws SQLException {
        return economyService.getBalance(guildId, userId);
    }

    private long idleCutoffMillis() {
        return clock.millis() - IDLE_TIMEOUT.toMillis();
    }

    /** 트랜잭션 전체를 취소하기 위해 던지는 내부 신호 */
    private static final class Abort extends RuntimeException {

        Abort() {
            super(null, null, false, false);
        }
    }
}
