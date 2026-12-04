package com.playzone.service;

import com.playzone.database.DatabaseManager;
import com.playzone.model.Card;
import com.playzone.model.CardDuelHand;
import com.playzone.model.CardDuelRecord;
import com.playzone.model.CardPvpGame;
import com.playzone.model.RacePlayer;
import com.playzone.repository.CardPvpRepository;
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
 * 카드 대결 유저 대결(두 사용자 1대1)의 규칙을 담당하는 클래스. PlayZone 대결(CardDuelService)과 같은 방식이다.
 *
 * - 수락하는 순간 한 덱에서 각자 2장(서로 다른 4장)을 받고 결과가 정해져 저장된다. 두 사람의 베팅이 같은
 *   트랜잭션에서 차감된다. 한쪽이라도 잔액이 부족하면 게임도 차감도 남지 않는다.
 * - 결과 공개는 참가자 중 한 명이 누르면 된다. (결과는 이미 정해져 있어 누가 눌러도 같다)
 * - 이긴 사람이 두 사람의 베팅 금액을 모두 받고, 무승부는 양쪽 모두 전액 환불한다.
 * - 3분 동안 공개하지 않으면 자동 공개해 정해진 결과대로 정산한다. 봇이 다시 시작되면 공개되지 않은 모든 게임을 정산한다.
 * - 진행 화면을 보여주지 못했거나 정산이 기술적으로 불가능할 때만 취소하고 양쪽 모두 전액 환불한다.
 * - 공개(정산)와 취소는 "DEALT인 게임만" 바꾸는 조건부 UPDATE로 한 번만 처리된다.
 * - 한 사용자는 한 서버에서 진행 중인 유저 대결을 하나만 가진다. (card_pvp_active_players의 기본 키)
 * - 잔액의 모든 변경은 EconomyService의 spend(), credit()만 거친다. 거래 사유는 카드 유저 대결 전용 코드이다.
 */
public class CardPvpService {

    private static final Logger log = LoggerFactory.getLogger(CardPvpService.class);

    /** 최소 베팅 금액(원). PlayZone 카드 대결과 같다. */
    public static final long MIN_BET = CardDuelService.MIN_BET;

    /** 공개하지 않고 이 시간이 지나면 자동으로 공개한다. */
    public static final Duration REVEAL_TIMEOUT = CardDuelService.REVEAL_TIMEOUT;

    /** wallet_transactions.reason: 베팅 금액 차감 (SPEND) */
    public static final String BET_REASON = "CARD_PVP_BET";

    /** wallet_transactions.reason: 승자에게 두 사람의 베팅 금액 지급 (EARN) */
    public static final String WIN_REASON = "CARD_PVP_WIN";

    /** wallet_transactions.reason: 무승부 또는 취소로 전액 환불 (EARN) */
    public static final String REFUND_REASON = "CARD_PVP_REFUND";

    public record StartResult(Status status, CardPvpGame game) {

        public enum Status {
            STARTED,
            AMOUNT_TOO_LOW,
            CHALLENGER_BUSY,
            OPPONENT_BUSY,
            CHALLENGER_INSUFFICIENT_FUNDS,
            OPPONENT_INSUFFICIENT_FUNDS
        }
    }

    /** 공개 결과. REVEALED일 때 양쪽 잔액과 전적이 있다. */
    public record RevealResult(Status status, CardPvpGame game, long challengerBalance, long opponentBalance,
                               CardDuelRecord challengerRecord, CardDuelRecord opponentRecord) {

        public enum Status {
            REVEALED,
            ALREADY_DONE,
            NOT_FOUND,
            NOT_PARTICIPANT
        }

        static RevealResult of(Status status, CardPvpGame game) {
            return new RevealResult(status, game, -1, -1, null, null);
        }
    }

    private final CardPvpRepository repository;
    private final UserRepository userRepository;
    private final EconomyService economyService;
    private final DatabaseManager databaseManager;
    private final Clock clock;
    private final Supplier<CardDeck> deckSupplier;

    public CardPvpService(CardPvpRepository repository, UserRepository userRepository,
                          EconomyService economyService, DatabaseManager databaseManager) {
        this(repository, userRepository, economyService, databaseManager, Clock.systemUTC(), secureDecks());
    }

    public CardPvpService(CardPvpRepository repository, UserRepository userRepository,
                          EconomyService economyService, DatabaseManager databaseManager,
                          Clock clock, Supplier<CardDeck> deckSupplier) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.economyService = economyService;
        this.databaseManager = databaseManager;
        this.clock = clock;
        this.deckSupplier = deckSupplier;
    }

    private static Supplier<CardDeck> secureDecks() {
        SecureRandom random = new SecureRandom();
        return () -> CardDeck.shuffled(random);
    }

    // ===== 시작 =====

    /**
     * 상대가 수락한 뒤 호출한다. 카드 배분, 결과 저장, 참가자 등록, 양쪽 베팅 차감이 하나의 트랜잭션이다.
     */
    public StartResult start(long guildId, String guildName, RacePlayer challenger, RacePlayer opponent,
                             long betAmount) throws SQLException {
        if (challenger.userId() == opponent.userId()) {
            throw new IllegalArgumentException("같은 사용자끼리는 대결할 수 없습니다.");
        }
        if (betAmount < MIN_BET) {
            return new StartResult(StartResult.Status.AMOUNT_TOO_LOW, null);
        }
        resolveStaleGames();

        // 한 덱에서 번갈아 4장을 뽑으므로 같은 카드가 두 번 나올 수 없다.
        CardDeck deck = deckSupplier.get();
        Card c1 = deck.draw();
        Card o1 = deck.draw();
        Card c2 = deck.draw();
        Card o2 = deck.draw();
        CardDuelHand challengerHand = new CardDuelHand(c1, c2);
        CardDuelHand opponentHand = new CardDuelHand(o1, o2);
        CardPvpGame.Outcome outcome = CardPvpGame.Outcome.decide(challengerHand.score(), opponentHand.score());
        long now = clock.millis();

        try {
            return databaseManager.executeInTransaction(connection -> {
                userRepository.ensureGuildAndUser(connection, guildId, guildName,
                        challenger.userId(), challenger.username(), challenger.displayName());
                userRepository.ensureGuildAndUser(connection, guildId, guildName,
                        opponent.userId(), opponent.username(), opponent.displayName());
                long gameId = repository.insertGame(connection, guildId, challenger.userId(), opponent.userId(),
                        challengerHand, opponentHand, outcome, betAmount, now);
                if (!repository.addActivePlayer(connection, guildId, challenger.userId(), gameId)) {
                    throw new Abort(StartResult.Status.CHALLENGER_BUSY);
                }
                if (!repository.addActivePlayer(connection, guildId, opponent.userId(), gameId)) {
                    throw new Abort(StartResult.Status.OPPONENT_BUSY);
                }
                spendOrAbort(connection, guildId, challenger.userId(), betAmount,
                        StartResult.Status.CHALLENGER_INSUFFICIENT_FUNDS);
                spendOrAbort(connection, guildId, opponent.userId(), betAmount,
                        StartResult.Status.OPPONENT_INSUFFICIENT_FUNDS);
                return new StartResult(StartResult.Status.STARTED,
                        repository.findById(connection, gameId).orElseThrow());
            });
        } catch (Abort abort) {
            return new StartResult(abort.status, null);   // 트랜잭션 전체가 취소되었다
        }
    }

    private void spendOrAbort(Connection connection, long guildId, long userId, long amount,
                              StartResult.Status failure) throws SQLException {
        OptionalLong spent = economyService.spend(connection, guildId, userId, amount, BET_REASON);
        if (spent.isEmpty()) {
            throw new Abort(failure);
        }
    }

    // ===== 공개 =====

    /** 참가자 중 한 명이 결과를 공개한다. 한 게임당 한 번만 정산된다. */
    public RevealResult reveal(long guildId, long userId, long gameId) throws SQLException {
        Optional<CardPvpGame> found = find(gameId);
        if (found.isEmpty() || found.get().guildId() != guildId) {
            return RevealResult.of(RevealResult.Status.NOT_FOUND, null);
        }
        if (!found.get().involves(userId)) {
            return RevealResult.of(RevealResult.Status.NOT_PARTICIPANT, null);
        }
        return settle(found.get());
    }

    /** 공개, 정산, 전적, 참가자 해제를 하나의 트랜잭션으로 처리한다. 실패하면 모두 취소되어 DEALT로 남는다. */
    private RevealResult settle(CardPvpGame game) throws SQLException {
        return databaseManager.executeInTransaction(connection -> {
            if (!repository.markFromDealt(connection, game.id(), CardPvpGame.Status.REVEALED, clock.millis())) {
                return RevealResult.of(RevealResult.Status.ALREADY_DONE,
                        repository.findById(connection, game.id()).orElse(game));
            }
            long amount = game.betAmount();
            long guildId = game.guildId();
            switch (game.outcome()) {
                case CHALLENGER_WIN -> economyService.credit(connection, guildId, game.challengerId(),
                        amount * 2, WIN_REASON);
                case OPPONENT_WIN -> economyService.credit(connection, guildId, game.opponentId(),
                        amount * 2, WIN_REASON);
                case DRAW -> {
                    economyService.credit(connection, guildId, game.challengerId(), amount, REFUND_REASON);
                    economyService.credit(connection, guildId, game.opponentId(), amount, REFUND_REASON);
                }
            }
            CardPvpGame.Outcome outcome = game.outcome();
            repository.recordOutcome(connection, guildId, game.challengerId(),
                    outcome == CardPvpGame.Outcome.CHALLENGER_WIN, outcome == CardPvpGame.Outcome.OPPONENT_WIN,
                    outcome == CardPvpGame.Outcome.DRAW);
            repository.recordOutcome(connection, guildId, game.opponentId(),
                    outcome == CardPvpGame.Outcome.OPPONENT_WIN, outcome == CardPvpGame.Outcome.CHALLENGER_WIN,
                    outcome == CardPvpGame.Outcome.DRAW);
            repository.removeActivePlayers(connection, game.id());
            return new RevealResult(RevealResult.Status.REVEALED,
                    repository.findById(connection, game.id()).orElseThrow(),
                    economyService.getBalance(connection, guildId, game.challengerId()),
                    economyService.getBalance(connection, guildId, game.opponentId()),
                    repository.findRecord(connection, guildId, game.challengerId()),
                    repository.findRecord(connection, guildId, game.opponentId()));
        });
    }

    // ===== 취소 =====

    /**
     * 공개 전 게임을 취소하고 양쪽 모두 전액 환불한다. 전적에는 기록되지 않는다.
     *
     * @return 이번 호출로 취소되었으면 true. 이미 공개되었거나 취소된 게임이면 false
     */
    public boolean cancelAndRefund(long gameId) throws SQLException {
        return databaseManager.executeInTransaction(connection -> {
            if (!repository.markFromDealt(connection, gameId, CardPvpGame.Status.VOIDED, clock.millis())) {
                return false;
            }
            CardPvpGame game = repository.findById(connection, gameId).orElseThrow();
            economyService.credit(connection, game.guildId(), game.challengerId(), game.betAmount(), REFUND_REASON);
            economyService.credit(connection, game.guildId(), game.opponentId(), game.betAmount(), REFUND_REASON);
            repository.removeActivePlayers(connection, gameId);
            return true;
        });
    }

    // ===== 방치, 재시작 복구 =====

    /** 방치 시간이 지난 게임이면 공개해 정산한다. 아직이거나 이미 끝났으면 비어 있다. */
    public Optional<RevealResult> revealIfStale(long gameId) throws SQLException {
        Optional<CardPvpGame> game = find(gameId);
        if (game.isEmpty() || !game.get().dealt() || game.get().dealtAtMillis() > staleCutoff()) {
            return Optional.empty();
        }
        RevealResult result = settleOrRefund(game.get());
        return result != null && result.status() == RevealResult.Status.REVEALED
                ? Optional.of(result) : Optional.empty();
    }

    /** 방치된 모든 게임을 정산한다. */
    public int resolveStaleGames() throws SQLException {
        List<Long> ids;
        try (Connection connection = databaseManager.getConnection()) {
            ids = repository.findStaleDealtIds(connection, staleCutoff());
        }
        return finishAll(ids);
    }

    /** 봇 시작 시 호출한다. 공개되지 않은 모든 게임을 정해진 결과대로 정산한다. 한 게임이 실패해도 나머지는 계속한다. */
    public int recoverPendingGames() throws SQLException {
        List<Long> ids;
        try (Connection connection = databaseManager.getConnection()) {
            ids = repository.findAllDealtIds(connection);
        }
        return finishAll(ids);
    }

    private int finishAll(List<Long> ids) {
        int done = 0;
        for (long id : ids) {
            try {
                Optional<CardPvpGame> game = find(id);
                if (game.isPresent() && game.get().dealt() && settleOrRefund(game.get()) != null) {
                    done++;
                }
            } catch (SQLException | RuntimeException e) {
                log.error("카드 유저 대결 {}을 마무리하지 못했습니다. 다음에 다시 처리됩니다: {}", id, e.getMessage());
            }
        }
        return done;
    }

    /** 정산한다. 정산이 기술적으로 불가능하면 취소하고 환불한다. 둘 다 이번 호출로 일어나지 않았으면 null */
    private RevealResult settleOrRefund(CardPvpGame game) throws SQLException {
        try {
            RevealResult result = settle(game);
            return result.status() == RevealResult.Status.REVEALED ? result : null;
        } catch (SQLException e) {
            log.error("카드 유저 대결 {} 정산에 실패해 취소하고 환불합니다: {}", game.id(), e.getMessage());
            return cancelAndRefund(game.id()) ? RevealResult.of(RevealResult.Status.ALREADY_DONE, game) : null;
        }
    }

    // ===== 조회 =====

    public Optional<CardPvpGame> find(long gameId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return repository.findById(connection, gameId);
        }
    }

    /** 카드 유저 대결 전적 (연승은 기록하지 않는다) */
    public CardDuelRecord getRecord(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return repository.findRecord(connection, guildId, userId);
        }
    }

    public long getBalance(long guildId, long userId) throws SQLException {
        return economyService.getBalance(guildId, userId);
    }

    private long staleCutoff() {
        return clock.millis() - REVEAL_TIMEOUT.toMillis();
    }

    private static final class Abort extends RuntimeException {

        private final transient StartResult.Status status;

        Abort(StartResult.Status status) {
            super(null, null, false, false);
            this.status = status;
        }
    }
}
