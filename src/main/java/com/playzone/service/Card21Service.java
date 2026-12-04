package com.playzone.service;

import com.playzone.database.DatabaseManager;
import com.playzone.model.BetPreview;
import com.playzone.model.BetStatus;
import com.playzone.model.Card21BetResult;
import com.playzone.model.Card21Record;
import com.playzone.model.RacePlayer;
import com.playzone.repository.Card21Repository;
import com.playzone.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 21점 카드게임(/카드21)을 관리하는 클래스.
 *
 * 베팅 (필수, 연습 모드 없음)
 * - 최소 1,000원, 최대 보유 잔액. 게임을 시작할 때 베팅 금액이 먼저 차감된다.
 * - 새 게임은 반드시 베팅해야 한다. 최소 금액 미만(0 포함)은 서비스에서 거부한다.
 * - 이기면 베팅액의 2배(원금 포함)를 지급하고, 지면 돌려받지 못하며, 비기면 전액 환불한다.
 *
 * 안전장치
 * - 베팅 기록(HELD) 생성과 차감은 하나의 트랜잭션이다. 잔액이 부족하면 게임도 시작되지 않는다.
 * - 게임이 끝나는 단 한 번의 호출에서만 베팅 정산과 전적 기록을 하나의 트랜잭션으로 처리한다.
 *   베팅은 "HELD인 베팅만" 바꾸는 조건부 UPDATE로 이중 보호한다.
 * - 진행 중인 게임은 메모리에만 있다. 봇이 다시 시작되면 게임은 사라지고 남은 베팅(HELD)은 전액 환불한다.
 * - 정산에 실패하거나 화면을 보여주지 못한 게임은 베팅을 전액 환불한다. (전적에 기록하지 않음)
 * - 응답하지 않고 TURN_TIMEOUT이 지난 게임은 멈추기를 누른 것과 똑같이 처리한다.
 * - 잔액의 모든 변경은 EconomyService의 spend(), credit()만 거친다.
 */
public class Card21Service {

    private static final Logger log = LoggerFactory.getLogger(Card21Service.class);

    /** 최소 베팅 금액(원) */
    public static final long MIN_BET = 1_000;

    /** 응답이 없을 때 자동으로 멈추기 처리하기까지의 시간 */
    public static final Duration TURN_TIMEOUT = Duration.ofMinutes(2);

    /** wallet_transactions.reason: 베팅 금액 차감 (SPEND) */
    public static final String BET_REASON = "CARD21_BET";

    /** wallet_transactions.reason: 승리로 베팅액의 2배 지급 (EARN) */
    public static final String WIN_REASON = "CARD21_BET_WIN";

    /** wallet_transactions.reason: 무승부, 취소, 오류로 베팅 금액 전액 환불 (EARN) */
    public static final String REFUND_REASON = "CARD21_BET_REFUND";

    /**
     * 시작 결과.
     *
     * @param record  처음 두 장으로 바로 끝났을 때 기록 직후의 전적. 그 외에는 null
     * @param bet     처음 두 장으로 바로 끝났을 때의 베팅 정산 결과. 그 외에는 null
     * @param balance INSUFFICIENT_FUNDS이면 현재 잔액, 그 외에는 -1
     */
    public record StartResult(Status status, Card21Game.View game, Card21Record record,
                              Card21BetResult bet, long balance) {

        public enum Status {

            /** 새 게임을 시작했다 (베팅이 있으면 금액이 차감되었다) */
            STARTED,

            /** 이미 진행 중인 게임이 있다. 아무 것도 차감하지 않았다. */
            ALREADY_ACTIVE,

            /** 베팅 금액이 최소 금액 미만이다. 아무 것도 바뀌지 않았다. */
            AMOUNT_TOO_LOW,

            /** 잔액이 부족하다. 아무 것도 바뀌지 않았다. */
            INSUFFICIENT_FUNDS
        }
    }

    /**
     * 버튼 처리 결과.
     *
     * @param record 이번 호출로 게임이 끝나 전적이 기록되었으면 기록 직후의 전적. 그 외에는 null
     * @param bet    이번 호출로 게임이 끝났으면 베팅 정산 결과. 그 외에는 null
     */
    public record ActionResult(Status status, Card21Game.View game, Card21Record record,
                               Card21BetResult bet) {

        public enum Status {

            /** 카드를 받았고 아직 진행 중이다 */
            CONTINUE,

            /** 이번 호출로 게임이 끝났다 */
            FINISHED,

            /** 진행 중인 게임이 없다 (이미 끝났거나, 시간이 지났거나, 봇이 다시 시작됨) */
            NOT_FOUND,

            /** 게임을 시작한 사용자가 아니다 */
            NOT_OWNER
        }
    }

    /** 게임을 마무리한 결과. 정산에 실패했으면 record가 null이다. */
    private record Settlement(Card21Record record, Card21BetResult bet) {
    }

    private final Card21Repository repository;
    private final UserRepository userRepository;
    private final EconomyService economyService;
    private final DatabaseManager databaseManager;
    private final Clock clock;
    private final Supplier<CardDeck> deckSupplier;

    private final AtomicLong nextId = new AtomicLong(1);
    private final Map<Long, Card21Game> games = new ConcurrentHashMap<>();
    private final Map<String, Long> activeByUser = new ConcurrentHashMap<>();

    public Card21Service(Card21Repository repository, UserRepository userRepository,
                         EconomyService economyService, DatabaseManager databaseManager) {
        this(repository, userRepository, economyService, databaseManager,
                Clock.systemUTC(), secureShuffledDecks());
    }

    /** 테스트에서 시간과 덱을 조절할 수 있도록 Clock과 덱 공급자를 받는다. */
    public Card21Service(Card21Repository repository, UserRepository userRepository,
                         EconomyService economyService, DatabaseManager databaseManager,
                         Clock clock, Supplier<CardDeck> deckSupplier) {
        this.repository = repository;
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
     * 새 게임을 시작한다. 베팅 금액을 먼저 차감한다. (실패하면 게임도 차감도 남지 않는다)
     * 시간이 지난 이전 게임은 먼저 멈추기 처리하고, 게임 없이 남은 베팅은 환불한다.
     * 시작은 드물게 일어나므로 전체를 synchronized로 묶어 같은 사용자의 게임이 두 개 생기지 않게 한다.
     *
     * @param betAmount 베팅 금액(원). 최소 금액 미만(0, 음수 포함)은 거부된다.
     */
    public synchronized StartResult start(long guildId, String guildName, RacePlayer player,
                                          long betAmount) throws SQLException {
        if (betAmount < MIN_BET) {
            return new StartResult(StartResult.Status.AMOUNT_TOO_LOW, null, null, null, -1);
        }
        String key = key(guildId, player.userId());
        Long activeId = activeByUser.get(key);
        Card21Game active = activeId == null ? null : games.get(activeId);
        if (active != null) {
            if (!isExpired(active)) {
                return new StartResult(StartResult.Status.ALREADY_ACTIVE, active.view(), null, null, -1);
            }
            timeOut(active.id());
        }
        if (activeId != null) {
            activeByUser.remove(key, activeId);
        }
        // 진행 중인 게임이 없는데 남아 있는 베팅은 비정상 상태이므로 환불한다.
        refundOrphanedBet(guildId, player.userId());

        OptionalLong placed = placeBet(guildId, guildName, player, betAmount);
        if (placed.isEmpty()) {
            return new StartResult(StartResult.Status.INSUFFICIENT_FUNDS, null, null, null,
                    economyService.getBalance(guildId, player.userId()));
        }
        long betId = placed.getAsLong();

        Card21Game game = new Card21Game(nextId.getAndIncrement(), guildId, guildName, player,
                deckSupplier.get(), clock.millis(), betId, betAmount);
        Card21Game.View view = game.view();
        if (view.finished()) {
            // 처음 두 장으로 21점이 되어 바로 끝난 게임. 진행 목록에 넣지 않고 바로 정산한다.
            Settlement settlement = settle(game, view);
            return new StartResult(StartResult.Status.STARTED, view, settlement.record(),
                    settlement.bet(), -1);
        }
        games.put(game.id(), game);
        activeByUser.put(key, game.id());
        return new StartResult(StartResult.Status.STARTED, view, null, null, -1);
    }

    /** 베팅 기록 생성과 차감을 하나의 트랜잭션으로 처리한다. 잔액이 부족하면 모두 취소하고 비어 있다. */
    private OptionalLong placeBet(long guildId, String guildName, RacePlayer player, long amount)
            throws SQLException {
        try {
            return databaseManager.executeInTransaction(connection -> {
                userRepository.ensureGuildAndUser(connection, guildId, guildName,
                        player.userId(), player.username(), player.displayName());
                OptionalLong betId = repository.insertHeldBet(connection, guildId, player.userId(), amount);
                if (betId.isEmpty()) {
                    throw new SQLException("이미 진행 중인 21점 카드게임 베팅이 있습니다.");
                }
                if (economyService.spend(connection, guildId, player.userId(), amount, BET_REASON).isEmpty()) {
                    throw new Abort();   // 잔액 부족: 방금 만든 베팅 기록까지 모두 취소한다.
                }
                return betId;
            });
        } catch (Abort abort) {
            return OptionalLong.empty();
        }
    }

    // ===== 버튼 =====

    /** [카드 더 받기] */
    public ActionResult hit(long guildId, long userId, long gameId) {
        return act(guildId, userId, gameId, Card21Game::hit);
    }

    /** [여기서 멈추기] */
    public ActionResult stand(long guildId, long userId, long gameId) {
        return act(guildId, userId, gameId, Card21Game::stand);
    }

    /**
     * 응답이 없는 게임을 멈추기 처리한다. 이미 끝난 게임이면 아무 것도 하지 않는다.
     *
     * @return 이번 호출로 끝났으면 FINISHED, 그 외에는 NOT_FOUND
     */
    public ActionResult timeOut(long gameId) {
        Card21Game game = games.get(gameId);
        if (game == null) {
            return notFound();
        }
        return apply(game, Card21Game::timeOut);
    }

    // ===== 취소와 환불 =====

    /** 화면을 보여주지 못한 게임을 전적에 남기지 않고 버린다. 베팅은 전액 환불한다. */
    public void discard(long gameId) {
        Card21Game game = games.remove(gameId);
        if (game == null) {
            return;
        }
        activeByUser.remove(key(game.guildId(), game.userId()), gameId);
        if (game.betId() > 0) {
            refundQuietly(game.betId(), game.guildId(), game.userId(), game.betAmount());
        }
    }

    /**
     * 봇 시작 시 호출한다. 진행 중인 게임은 메모리에만 있으므로 남아 있는 베팅(HELD)은 모두 환불한다.
     *
     * @return 환불한 베팅 수
     */
    public int refundOrphanedBets() throws SQLException {
        List<Card21Repository.HeldBet> held;
        try (Connection connection = databaseManager.getConnection()) {
            held = repository.findHeldBets(connection);
        }
        int refunded = 0;
        for (Card21Repository.HeldBet bet : held) {
            if (games.values().stream().anyMatch(g -> g.betId() == bet.id())) {
                continue;   // 지금 진행 중인 게임의 베팅
            }
            if (refund(bet.id(), bet.guildId(), bet.userId(), bet.amount())) {
                refunded++;
            }
        }
        return refunded;
    }

    private void refundOrphanedBet(long guildId, long userId) throws SQLException {
        Optional<Card21Repository.HeldBet> held;
        try (Connection connection = databaseManager.getConnection()) {
            held = repository.findHeldBet(connection, guildId, userId);
        }
        if (held.isPresent()) {
            Card21Repository.HeldBet bet = held.get();
            refund(bet.id(), bet.guildId(), bet.userId(), bet.amount());
        }
    }

    /** HELD인 베팅만 REFUNDED로 바꾸고 전액 지급한다. 이번 호출로 환불했으면 true */
    private boolean refund(long betId, long guildId, long userId, long amount) throws SQLException {
        return databaseManager.executeInTransaction(connection -> {
            if (!repository.markBetSettled(connection, betId, BetStatus.REFUNDED, amount)) {
                return false;
            }
            economyService.credit(connection, guildId, userId, amount, REFUND_REASON);
            return true;
        });
    }

    private void refundQuietly(long betId, long guildId, long userId, long amount) {
        try {
            refund(betId, guildId, userId, amount);
        } catch (SQLException e) {
            log.error("21점 카드게임 베팅 {}을 환불하지 못했습니다. 다음 게임 시작이나 봇 재시작 때 환불됩니다: {}",
                    betId, e.getMessage());
        }
    }

    // ===== 전적 =====

    /** 이 서버에서 해당 사용자의 21점 카드게임 전적 */
    public Card21Record getRecord(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return repository.findRecord(connection, guildId, userId);
        }
    }

    /** 진행 중인 게임 수 (테스트, 점검용) */
    public int activeGameCount() {
        return games.size();
    }

    // ===== 내부 =====

    private ActionResult act(long guildId, long userId, long gameId,
                             Function<Card21Game, Card21Game.Action> action) {
        Card21Game game = games.get(gameId);
        // 다른 서버의 게임은 없는 것처럼 취급한다.
        if (game == null || game.guildId() != guildId) {
            return notFound();
        }
        if (game.userId() != userId) {
            return new ActionResult(ActionResult.Status.NOT_OWNER, null, null, null);
        }
        return apply(game, action);
    }

    private ActionResult apply(Card21Game game, Function<Card21Game, Card21Game.Action> action) {
        Card21Game.Action result = action.apply(game);
        Card21Game.View view = game.view();
        return switch (result) {
            case CONTINUE -> new ActionResult(ActionResult.Status.CONTINUE, view, null, null);
            case FINISHED -> {
                // 정산이 끝난 뒤에 진행 목록에서 뺀다. (그 사이 새 게임 시작이 이 베팅을 환불하지 않도록)
                Settlement settlement = settle(game, view);
                games.remove(game.id());
                activeByUser.remove(key(game.guildId(), game.userId()), game.id());
                yield new ActionResult(ActionResult.Status.FINISHED, view, settlement.record(),
                        settlement.bet());
            }
            case IGNORED -> notFound();
        };
    }

    /**
     * 끝난 게임의 베팅 정산과 전적 기록을 하나의 트랜잭션으로 처리한다. 게임이 끝나는 호출에서 한 번만 불린다.
     * 실패하면 모두 취소된 뒤 베팅을 전액 환불하고, 전적은 기록하지 않는다.
     */
    private Settlement settle(Card21Game game, Card21Game.View view) {
        RacePlayer player = game.player();
        try {
            return databaseManager.executeInTransaction(connection -> {
                userRepository.ensureGuildAndUser(connection, game.guildId(), game.guildName(),
                        player.userId(), player.username(), player.displayName());
                Card21BetResult bet = settleBet(connection, game, view);
                Card21Record record = repository.recordOutcome(connection, game.guildId(),
                        player.userId(), view.ending().outcome());
                return new Settlement(record, bet);
            });
        } catch (SQLException e) {
            log.error("21점 카드게임 {}을 정산하지 못해 베팅을 환불합니다: {}", game.id(), e.getMessage());
            if (game.betId() <= 0) {
                return new Settlement(null, Card21BetResult.none());
            }
            refundQuietly(game.betId(), game.guildId(), game.userId(), game.betAmount());
            return new Settlement(null, new Card21BetResult(game.betAmount(), BetStatus.REFUNDED,
                    game.betAmount(), -1));
        }
    }

    /** 베팅이 있는 게임이면 결과대로 정산한다. 이기면 2배 지급, 지면 지급 없음, 비기면 전액 환불. */
    private Card21BetResult settleBet(Connection connection, Card21Game game, Card21Game.View view)
            throws SQLException {
        if (game.betId() <= 0) {
            return Card21BetResult.none();
        }
        long amount = game.betAmount();
        BetStatus status = switch (view.ending().outcome()) {
            case PLAYER_WIN -> BetStatus.WON;
            case DEALER_WIN -> BetStatus.LOST;
            case DRAW -> BetStatus.REFUNDED;
        };
        long payout = switch (status) {
            case WON -> amount * 2;
            case REFUNDED -> amount;
            default -> 0;
        };
        if (!repository.markBetSettled(connection, game.betId(), status, payout)) {
            throw new SQLException("이미 정산되었거나 진행 중이 아닌 베팅입니다: " + game.betId());
        }
        long balanceAfter = payout > 0
                ? economyService.credit(connection, game.guildId(), game.userId(), payout,
                        status == BetStatus.WON ? WIN_REASON : REFUND_REASON)
                : economyService.getBalance(connection, game.guildId(), game.userId());
        return new Card21BetResult(amount, status, payout, balanceAfter);
    }

    private boolean isExpired(Card21Game game) {
        return clock.millis() - game.startedAtMillis() >= TURN_TIMEOUT.toMillis();
    }

    private static ActionResult notFound() {
        return new ActionResult(ActionResult.Status.NOT_FOUND, null, null, null);
    }

    private static String key(long guildId, long userId) {
        return guildId + ":" + userId;
    }

    /** 트랜잭션 전체를 취소하기 위해 던지는 내부 신호. 스택 정보가 필요 없어서 만들지 않는다. */
    private static final class Abort extends RuntimeException {

        Abort() {
            super(null, null, false, false);
        }
    }
}
