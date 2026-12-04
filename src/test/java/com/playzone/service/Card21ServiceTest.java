package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.BetStatus;
import com.playzone.model.Card21BetResult;
import com.playzone.model.Card21Record;
import com.playzone.model.RacePlayer;
import com.playzone.repository.Card21Repository;
import com.playzone.repository.UserRepository;
import com.playzone.repository.WalletRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.playzone.Card21TestSupport.deck;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 21점 카드게임의 진행 관리, 권한, 중복 방지, 전적 기록을 임시 DB로 검증한다. 실제 data/playzone.db는 사용하지 않는다. */
class Card21ServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final RacePlayer P1 = new RacePlayer(1L, "player1", "플레이어1");
    private static final RacePlayer P2 = new RacePlayer(2L, "player2", "플레이어2");

    /** 플레이어 18 vs 딜러 17: 멈추면 플레이어 승리 */
    private static final String[] PLAYER_WINS = {"10S", "10H", "8D", "7C"};
    /** 플레이어 17 vs 딜러 19: 멈추면 플레이어 패배 */
    private static final String[] PLAYER_LOSES = {"10S", "10H", "7D", "9C"};
    /** 플레이어 A+K: 시작하자마자 21점 완성 */
    private static final String[] NATURAL = {"AS", "9H", "KD", "8C"};

    @TempDir
    Path tempDir;

    private DatabaseManager databaseManager;
    private EconomyService economy;
    private Card21Repository repository;
    private MutableClock clock;
    private Card21Service service;
    private volatile String[] nextDeal = PLAYER_WINS;

    @BeforeEach
    void setUp() throws Exception {
        databaseManager = new DatabaseManager(tempDir.resolve("test.db"));
        new DatabaseInitializer(databaseManager).initialize();
        clock = new MutableClock(Instant.parse("2026-11-29T03:00:00Z"));
        economy = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        repository = new Card21Repository();
        service = newService();
    }

    private Card21Service newService() {
        return new Card21Service(repository, new UserRepository(), economy, databaseManager,
                clock, () -> deck(nextDeal));
    }

    /** 최소 금액을 충전하고 최소 금액으로 시작한다. (베팅 필수) */
    private Card21Service.StartResult start(long guildId, RacePlayer player) throws SQLException {
        fund(guildId, player, Card21Service.MIN_BET);
        return service.start(guildId, "서버", player, Card21Service.MIN_BET);
    }

    private Card21Service.StartResult startWithBet(long guildId, RacePlayer player, long bet)
            throws SQLException {
        return service.start(guildId, "서버", player, bet);
    }

    private void fund(long guildId, RacePlayer player, long amount) throws SQLException {
        databaseManager.executeInTransaction(connection -> {
            new UserRepository().ensureGuildAndUser(connection, guildId, "서버",
                    player.userId(), player.username(), player.displayName());
            return economy.credit(connection, guildId, player.userId(), amount, "TEST");
        });
    }

    private long balance(long guildId, RacePlayer player) throws SQLException {
        return economy.getBalance(guildId, player.userId());
    }

    private int heldBets() throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return repository.findHeldBets(connection).size();
        }
    }

    @Test
    void 베팅_없이_0원이나_최소_금액_미만으로는_시작할_수_없고_아무것도_바뀌지_않는다() throws SQLException {
        fund(GUILD_A, P1, 5_000);

        for (long amount : new long[]{0, 999, -1}) {
            Card21Service.StartResult result = startWithBet(GUILD_A, P1, amount);
            assertEquals(Card21Service.StartResult.Status.AMOUNT_TOO_LOW, result.status(), "amount " + amount);
            assertNull(result.game());
        }
        assertEquals(5_000, balance(GUILD_A, P1));
        assertEquals(0, service.activeGameCount());
        assertEquals(0, heldBets());
    }

    @Test
    void 시작하면_진행_중인_게임이_만들어지고_아직_기록되지_않는다() throws SQLException {
        Card21Service.StartResult started = start(GUILD_A, P1);

        assertEquals(Card21Service.StartResult.Status.STARTED, started.status());
        assertTrue(!started.game().finished());
        assertNull(started.record());
        assertEquals(1, service.activeGameCount());
        assertEquals(Card21Record.empty(), service.getRecord(GUILD_A, P1.userId()));
    }

    @Test
    void 멈추면_결과가_정해지고_전적이_한_번_기록된다() throws SQLException {
        long gameId = start(GUILD_A, P1).game().gameId();

        Card21Service.ActionResult result = service.stand(GUILD_A, P1.userId(), gameId);

        assertEquals(Card21Service.ActionResult.Status.FINISHED, result.status());
        assertEquals(new Card21Record(1, 1, 0, 0), result.record());
        assertEquals(0, service.activeGameCount());

        // 중복 클릭: 아무 것도 바뀌지 않는다.
        assertEquals(Card21Service.ActionResult.Status.NOT_FOUND,
                service.stand(GUILD_A, P1.userId(), gameId).status());
        assertEquals(Card21Service.ActionResult.Status.NOT_FOUND,
                service.hit(GUILD_A, P1.userId(), gameId).status());
        assertEquals(new Card21Record(1, 1, 0, 0), service.getRecord(GUILD_A, P1.userId()));
    }

    @Test
    void 동시에_여러_번_눌러도_전적은_한_번만_기록된다() throws Exception {
        long gameId = start(GUILD_A, P1).game().gameId();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch ready = new CountDownLatch(1);
        List<Future<Card21Service.ActionResult>> futures = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> {
                ready.await();
                return service.stand(GUILD_A, P1.userId(), gameId);
            }));
        }
        ready.countDown();
        int finished = 0;
        for (Future<Card21Service.ActionResult> future : futures) {
            if (future.get(10, TimeUnit.SECONDS).status() == Card21Service.ActionResult.Status.FINISHED) {
                finished++;
            }
        }
        pool.shutdownNow();

        assertEquals(1, finished);
        assertEquals(new Card21Record(1, 1, 0, 0), service.getRecord(GUILD_A, P1.userId()));
    }

    @Test
    void 다른_사용자는_내_게임을_조작할_수_없다() throws SQLException {
        long gameId = start(GUILD_A, P1).game().gameId();

        assertEquals(Card21Service.ActionResult.Status.NOT_OWNER,
                service.hit(GUILD_A, P2.userId(), gameId).status());
        assertEquals(Card21Service.ActionResult.Status.NOT_OWNER,
                service.stand(GUILD_A, P2.userId(), gameId).status());
        assertEquals(2, service.hit(GUILD_A, P1.userId(), gameId).game().dealer().size());
    }

    @Test
    void 다른_서버에서는_게임이_보이지_않는다() throws SQLException {
        long gameId = start(GUILD_A, P1).game().gameId();

        assertEquals(Card21Service.ActionResult.Status.NOT_FOUND,
                service.stand(GUILD_B, P1.userId(), gameId).status());
        assertEquals(1, service.activeGameCount());
    }

    @Test
    void 진행_중인_게임이_있으면_새_게임을_만들지_않는다() throws SQLException {
        Card21Service.StartResult first = start(GUILD_A, P1);
        Card21Service.StartResult second = start(GUILD_A, P1);

        assertEquals(Card21Service.StartResult.Status.ALREADY_ACTIVE, second.status());
        assertEquals(first.game().gameId(), second.game().gameId());
        assertEquals(1, service.activeGameCount());

        // 다른 서버나 다른 사용자는 따로 시작할 수 있다.
        assertEquals(Card21Service.StartResult.Status.STARTED, start(GUILD_B, P1).status());
        assertEquals(Card21Service.StartResult.Status.STARTED, start(GUILD_A, P2).status());
    }

    @Test
    void 응답이_없는_게임은_자동으로_멈추기_처리되어_기록된다() throws SQLException {
        nextDeal = PLAYER_LOSES;
        long gameId = start(GUILD_A, P1).game().gameId();

        Card21Service.ActionResult result = service.timeOut(gameId);

        assertEquals(Card21Service.ActionResult.Status.FINISHED, result.status());
        assertTrue(result.game().timedOut());
        assertEquals(new Card21Record(1, 0, 1, 0), service.getRecord(GUILD_A, P1.userId()));
        // 이미 끝난 게임의 자동 처리는 아무 것도 하지 않는다.
        assertEquals(Card21Service.ActionResult.Status.NOT_FOUND, service.timeOut(gameId).status());
    }

    @Test
    void 시간이_지난_게임이_있으면_새_게임을_시작할_때_먼저_정리한다() throws SQLException {
        nextDeal = PLAYER_LOSES;
        long oldId = start(GUILD_A, P1).game().gameId();
        clock.advance(Card21Service.TURN_TIMEOUT.plusSeconds(1));

        nextDeal = PLAYER_WINS;
        Card21Service.StartResult next = start(GUILD_A, P1);

        assertEquals(Card21Service.StartResult.Status.STARTED, next.status());
        assertTrue(next.game().gameId() != oldId);
        assertEquals(new Card21Record(1, 0, 1, 0), service.getRecord(GUILD_A, P1.userId()));
        assertEquals(1, service.activeGameCount());
    }

    @Test
    void 처음_두_장으로_21점이면_시작하자마자_끝나고_기록된다() throws SQLException {
        nextDeal = NATURAL;
        Card21Service.StartResult started = start(GUILD_A, P1);

        assertTrue(started.game().finished());
        assertNotNull(started.record());
        assertEquals(new Card21Record(1, 1, 0, 0), service.getRecord(GUILD_A, P1.userId()));
        assertEquals(0, service.activeGameCount());
        // 진행 중인 게임이 남지 않으므로 바로 다시 시작할 수 있다.
        nextDeal = PLAYER_WINS;
        assertEquals(Card21Service.StartResult.Status.STARTED, start(GUILD_A, P1).status());
    }

    @Test
    void 화면을_보여주지_못한_게임은_기록하지_않고_버린다() throws SQLException {
        long gameId = start(GUILD_A, P1).game().gameId();

        service.discard(gameId);

        assertEquals(0, service.activeGameCount());
        assertEquals(Card21Record.empty(), service.getRecord(GUILD_A, P1.userId()));
        assertEquals(Card21Service.StartResult.Status.STARTED, start(GUILD_A, P1).status());
    }

    @Test
    void 전적은_서버별로_따로_쌓인다() throws SQLException {
        service.stand(GUILD_A, P1.userId(), start(GUILD_A, P1).game().gameId());
        nextDeal = PLAYER_LOSES;
        service.stand(GUILD_B, P1.userId(), start(GUILD_B, P1).game().gameId());
        nextDeal = new String[] {"10S", "10H", "8D", "8C"};   // 18 vs 18
        service.stand(GUILD_A, P1.userId(), start(GUILD_A, P1).game().gameId());

        assertEquals(new Card21Record(2, 1, 0, 1), service.getRecord(GUILD_A, P1.userId()));
        assertEquals(new Card21Record(1, 0, 1, 0), service.getRecord(GUILD_B, P1.userId()));
        assertEquals(Card21Record.empty(), service.getRecord(GUILD_A, P2.userId()));
    }

    // ===== 베팅 =====

    @Test
    void 베팅하면_시작할_때_차감되고_이기면_2배를_받는다() throws SQLException {
        fund(GUILD_A, P1, 10_000);
        long gameId = startWithBet(GUILD_A, P1, 3_000).game().gameId();
        assertEquals(7_000, balance(GUILD_A, P1));
        assertEquals(1, heldBets());

        Card21Service.ActionResult result = service.stand(GUILD_A, P1.userId(), gameId);

        assertEquals(new Card21BetResult(3_000, BetStatus.WON, 6_000, 13_000), result.bet());
        assertEquals(13_000, balance(GUILD_A, P1));
        assertEquals(0, heldBets());
    }

    @Test
    void 지면_베팅_금액을_잃고_비기면_전액_환불된다() throws SQLException {
        fund(GUILD_A, P1, 10_000);
        nextDeal = PLAYER_LOSES;
        service.stand(GUILD_A, P1.userId(), startWithBet(GUILD_A, P1, 2_000).game().gameId());
        assertEquals(8_000, balance(GUILD_A, P1));

        nextDeal = new String[] {"10S", "10H", "8D", "8C"};   // 18 vs 18
        Card21Service.ActionResult draw =
                service.stand(GUILD_A, P1.userId(), startWithBet(GUILD_A, P1, 5_000).game().gameId());
        assertEquals(BetStatus.REFUNDED, draw.bet().status());
        assertEquals(8_000, balance(GUILD_A, P1));
    }

    @Test
    void 처음_두_장으로_21점이면_바로_2배를_받는다() throws SQLException {
        fund(GUILD_A, P1, 5_000);
        nextDeal = NATURAL;
        Card21Service.StartResult started = startWithBet(GUILD_A, P1, 1_000);

        assertTrue(started.game().finished());
        assertEquals(BetStatus.WON, started.bet().status());
        assertEquals(6_000, balance(GUILD_A, P1));
    }

    @Test
    void 잔액이_부족하거나_최소_금액_미만이면_아무_것도_바뀌지_않는다() throws SQLException {
        fund(GUILD_A, P1, 2_000);

        Card21Service.StartResult poor = startWithBet(GUILD_A, P1, 3_000);
        assertEquals(Card21Service.StartResult.Status.INSUFFICIENT_FUNDS, poor.status());
        assertEquals(2_000, poor.balance());

        assertEquals(Card21Service.StartResult.Status.AMOUNT_TOO_LOW,
                startWithBet(GUILD_A, P1, 999).status());
        assertEquals(2_000, balance(GUILD_A, P1));
        assertEquals(0, heldBets());
        assertEquals(0, service.activeGameCount());
    }

    @Test
    void 동시에_여러_번_눌러도_한_번만_지급된다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        long gameId = startWithBet(GUILD_A, P1, 4_000).game().gameId();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch ready = new CountDownLatch(1);
        List<Future<Card21Service.ActionResult>> futures = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> {
                ready.await();
                return service.stand(GUILD_A, P1.userId(), gameId);
            }));
        }
        ready.countDown();
        for (Future<Card21Service.ActionResult> future : futures) {
            future.get(10, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(14_000, balance(GUILD_A, P1));   // 10,000 - 4,000 + 8,000
    }

    @Test
    void 응답이_없어_자동으로_끝나도_베팅이_정산된다() throws SQLException {
        fund(GUILD_A, P1, 10_000);
        nextDeal = PLAYER_LOSES;
        long gameId = startWithBet(GUILD_A, P1, 1_000).game().gameId();

        assertEquals(BetStatus.LOST, service.timeOut(gameId).bet().status());
        assertEquals(9_000, balance(GUILD_A, P1));
        assertEquals(0, heldBets());
    }

    @Test
    void 화면을_보여주지_못한_베팅_게임은_전액_환불된다() throws SQLException {
        fund(GUILD_A, P1, 10_000);
        long gameId = startWithBet(GUILD_A, P1, 6_000).game().gameId();

        service.discard(gameId);

        assertEquals(10_000, balance(GUILD_A, P1));
        assertEquals(0, heldBets());
        assertEquals(Card21Record.empty(), service.getRecord(GUILD_A, P1.userId()));
    }

    @Test
    void 봇이_다시_시작되면_남은_베팅을_모두_환불한다() throws SQLException {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_B, P2, 10_000);
        startWithBet(GUILD_A, P1, 2_000);
        startWithBet(GUILD_B, P2, 3_000);

        // 새로 시작한 봇에는 진행 중인 게임이 없다.
        Card21Service restarted = newService();
        assertEquals(2, restarted.refundOrphanedBets());
        assertEquals(0, restarted.refundOrphanedBets());

        assertEquals(10_000, balance(GUILD_A, P1));
        assertEquals(10_000, balance(GUILD_B, P2));
    }

    @Test
    void 진행_중인_게임의_베팅은_환불하지_않는다() throws SQLException {
        fund(GUILD_A, P1, 10_000);
        startWithBet(GUILD_A, P1, 2_000);

        assertEquals(0, service.refundOrphanedBets());
        assertEquals(8_000, balance(GUILD_A, P1));
    }

    @Test
    void 게임_없이_남은_베팅은_다음_게임을_시작할_때_환불된다() throws SQLException {
        fund(GUILD_A, P1, 10_000);
        newService().start(GUILD_A, "서버", P1, 2_000);   // 다른 실행에서 남은 베팅을 흉내 낸다.
        assertEquals(8_000, balance(GUILD_A, P1));

        startWithBet(GUILD_A, P1, 1_000);

        assertEquals(9_000, balance(GUILD_A, P1));   // 2,000 환불 후 1,000 차감
        assertEquals(1, heldBets());
    }

    @Test
    void 베팅_잔액은_서버별로_따로_계산된다() throws SQLException {
        fund(GUILD_A, P1, 5_000);

        assertEquals(Card21Service.StartResult.Status.INSUFFICIENT_FUNDS,
                startWithBet(GUILD_B, P1, 1_000).status());
        assertEquals(Card21Service.StartResult.Status.STARTED,
                startWithBet(GUILD_A, P1, 1_000).status());
    }

    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
