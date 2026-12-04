package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.BetPlacement;
import com.playzone.model.BetPreview;
import com.playzone.model.BetRecord;
import com.playzone.model.BetSettlement;
import com.playzone.model.BetStatus;
import com.playzone.model.DuelBetPlacement;
import com.playzone.model.RacePlayer;
import com.playzone.model.RaceType;
import com.playzone.repository.HorseRaceBetRepository;
import com.playzone.repository.UserRepository;
import com.playzone.repository.WalletRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 경마 베팅의 재화 이동, 정산, 환불, 중복 방지, 동시성, 서버 분리를 임시 DB로 검증한다.
 * 실제 data/playzone.db는 사용하지 않는다.
 */
class HorseBettingServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;

    private static final RacePlayer P1 = new RacePlayer(1L, "player1", "플레이어1");
    private static final RacePlayer P2 = new RacePlayer(2L, "player2", "플레이어2");

    @TempDir
    Path tempDir;

    private DatabaseManager databaseManager;
    private EconomyService economy;
    private HorseRaceBetRepository betRepository;
    private HorseBettingService service;

    @BeforeEach
    void setUp() throws Exception {
        databaseManager = new DatabaseManager(tempDir.resolve("test.db"));
        new DatabaseInitializer(databaseManager).initialize();
        economy = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        betRepository = new HorseRaceBetRepository();
        service = newService(economy, Clock.systemUTC());
    }

    // ===== 베팅 금액 규칙 =====

    @Test
    void 최소_베팅_금액_1000원은_정상_처리된다() throws Exception {
        fund(GUILD_A, P1, 1_000);

        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 1_000);

        assertTrue(placement.placed());
        assertEquals(0, placement.balance());
        assertEquals(0, balance(GUILD_A, P1));
        BetRecord bet = bet(placement.betId());
        assertEquals(BetStatus.HELD, bet.status());
        assertEquals(1_000, bet.amount());
    }

    @Test
    void 천원_미만이거나_양수가_아닌_금액은_거부되고_아무것도_바뀌지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        int transactionsBefore = count("wallet_transactions");

        for (long amount : new long[]{999, 1, 0, -1_000}) {
            BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, amount);

            assertEquals(BetPlacement.Status.AMOUNT_TOO_LOW, placement.status(), "amount " + amount);
            assertEquals(50_000, placement.balance());
        }
        assertEquals(50_000, balance(GUILD_A, P1));
        assertEquals(0, count("horse_race_bets"));
        assertEquals(transactionsBefore, count("wallet_transactions"));
    }

    @Test
    void 잔액보다_큰_금액은_거부되고_아무것도_바뀌지_않는다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        int transactionsBefore = count("wallet_transactions");

        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 5_001);

        assertEquals(BetPlacement.Status.INSUFFICIENT_FUNDS, placement.status());
        assertEquals(5_000, placement.balance());
        assertEquals(5_000, balance(GUILD_A, P1));
        assertEquals(0, count("horse_race_bets"));
        assertEquals(transactionsBefore, count("wallet_transactions"));
    }

    @Test
    void 최대_베팅_금액은_보유_잔액_전부이다() throws Exception {
        fund(GUILD_A, P1, 5_000);

        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 5_000);

        assertTrue(placement.placed());
        assertEquals(0, balance(GUILD_A, P1));
    }

    @Test
    void 지갑이_없는_사용자는_베팅할_수_없다() throws Exception {
        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 1_000);

        assertEquals(BetPlacement.Status.INSUFFICIENT_FUNDS, placement.status());
        assertEquals(0, count("horse_race_bets"));
        assertEquals(0, count("wallets"));
    }

    @Test
    void 베팅_전_확인은_금액을_차감하지_않고_예상_잔액을_알려준다() throws Exception {
        fund(GUILD_A, P1, 50_000);

        BetPreview ok = service.previewBet(GUILD_A, P1.userId(), 10_000);
        BetPreview low = service.previewBet(GUILD_A, P1.userId(), 999);
        BetPreview insufficient = service.previewBet(GUILD_A, P1.userId(), 50_001);

        assertEquals(BetPreview.Status.OK, ok.status());
        assertEquals(50_000, ok.balance());
        assertEquals(40_000, ok.balanceAfter());
        assertEquals(BetPreview.Status.AMOUNT_TOO_LOW, low.status());
        assertEquals(BetPreview.Status.INSUFFICIENT_FUNDS, insufficient.status());
        assertEquals(50_000, balance(GUILD_A, P1));
        assertEquals(0, count("horse_race_bets"));
    }

    // ===== 승리, 패배, 환불 =====

    @Test
    void 베팅하면_먼저_차감되고_승리하면_원금_포함_2배가_지급된다() throws Exception {
        fund(GUILD_A, P1, 50_000);

        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);
        assertEquals(40_000, placement.balance());
        assertEquals(40_000, balance(GUILD_A, P1));   // 경주 시작 전에 이미 차감됨

        BetSettlement settlement = service.settleRace(placement.betId(), true).orElseThrow();

        assertEquals(BetStatus.WON, settlement.status());
        assertEquals(10_000, settlement.amount());
        assertEquals(20_000, settlement.payout());          // 원금 10,000 + 순이익 10,000
        assertEquals(10_000, settlement.netProfit());
        assertEquals(60_000, settlement.balanceAfter());
        assertEquals(60_000, balance(GUILD_A, P1));
        assertEquals(BetStatus.WON, bet(placement.betId()).status());
        assertEquals(20_000, bet(placement.betId()).payout());
    }

    @Test
    void 패배하면_베팅_금액을_돌려받지_못한다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);
        int transactionsBefore = count("wallet_transactions");

        BetSettlement settlement = service.settleRace(placement.betId(), false).orElseThrow();

        assertEquals(BetStatus.LOST, settlement.status());
        assertEquals(0, settlement.payout());
        assertEquals(-10_000, settlement.netProfit());
        assertEquals(40_000, settlement.balanceAfter());
        assertEquals(40_000, balance(GUILD_A, P1));
        assertEquals(transactionsBefore, count("wallet_transactions"));   // 패배는 지급 거래가 없다
    }

    @Test
    void 경주가_취소되면_전액_환불된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);

        BetSettlement refund = service.refund(placement.betId()).orElseThrow();

        assertEquals(BetStatus.REFUNDED, refund.status());
        assertEquals(10_000, refund.payout());
        assertEquals(0, refund.netProfit());
        assertEquals(50_000, balance(GUILD_A, P1));
        assertEquals(BetStatus.REFUNDED, bet(placement.betId()).status());
    }

    @Test
    void 거래_내역에_베팅_차감_승리_보상_환불이_구분되어_기록된다() throws Exception {
        fund(GUILD_A, P1, 50_000);

        BetPlacement won = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);
        service.settleRace(won.betId(), true);
        BetPlacement refunded = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 4_000);
        service.refund(refunded.betId());

        List<String> rows = transactions(GUILD_A, P1);
        assertEquals(List.of(
                "EARN TEST_FUNDS 50000 -> 50000",
                "SPEND HORSE_BET 10000 -> 40000",
                "EARN HORSE_WIN 20000 -> 60000",
                "SPEND HORSE_BET 4000 -> 56000",
                "EARN HORSE_REFUND 4000 -> 60000"), rows);
    }

    // ===== 오류 상황 =====

    @Test
    void 경주_시작에_실패해_환불하면_차감한_금액이_모두_돌아온다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);
        assertEquals(40_000, balance(GUILD_A, P1));

        // 경주를 시작하지 못했다고 가정하고 환불한다.
        assertTrue(service.refund(placement.betId()).isPresent());

        assertEquals(50_000, balance(GUILD_A, P1));
        // 환불 뒤에는 다시 베팅할 수 있다.
        assertTrue(service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000).placed());
    }

    @Test
    void 정산_중_지급이_실패하면_전체가_취소되어_베팅이_진행_중으로_남고_나중에_환불할_수_있다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);
        HorseBettingService failing = newService(failingCredit(), Clock.systemUTC());

        assertThrows(SQLException.class, () -> failing.settleRace(placement.betId(), true));

        // 지급만 되거나 상태만 바뀌는 일이 없어야 한다.
        assertEquals(BetStatus.HELD, bet(placement.betId()).status());
        assertEquals(40_000, balance(GUILD_A, P1));
        // 정상 상태로 돌아오면 환불할 수 있다.
        assertEquals(50_000, service.refund(placement.betId()).orElseThrow().balanceAfter());
    }

    @Test
    void 차감이_실패하면_베팅_기록도_남지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        HorseBettingService failing = newService(failingSpend(), Clock.systemUTC());

        assertThrows(SQLException.class,
                () -> failing.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000));

        // 차감과 베팅 기록 생성은 한 트랜잭션이다. 경주 상태만 남는 일이 없어야 한다.
        assertEquals(0, count("horse_race_bets"));
        assertEquals(50_000, balance(GUILD_A, P1));
        assertTrue(service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000).placed());
    }

    // ===== 중복 정산, 중복 환불 방지 =====

    @Test
    void 같은_경주를_두_번_정산해도_보상은_한_번만_지급된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);

        assertTrue(service.settleRace(placement.betId(), true).isPresent());
        int transactionsAfterFirst = count("wallet_transactions");

        assertTrue(service.settleRace(placement.betId(), true).isEmpty());
        assertTrue(service.settleRace(placement.betId(), true).isEmpty());

        assertEquals(60_000, balance(GUILD_A, P1));
        assertEquals(transactionsAfterFirst, count("wallet_transactions"));
    }

    @Test
    void 정산이_끝난_베팅은_결과를_바꾸거나_환불할_수_없다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement won = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);
        service.settleRace(won.betId(), true);
        BetPlacement lost = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);
        service.settleRace(lost.betId(), false);

        assertTrue(service.refund(won.betId()).isEmpty());                 // 이긴 뒤 환불 불가
        assertTrue(service.refund(lost.betId()).isEmpty());                // 진 뒤 환불 불가
        assertTrue(service.settleRace(lost.betId(), true).isEmpty());      // 진 결과를 이긴 걸로 바꿀 수 없음
        assertEquals(50_000, balance(GUILD_A, P1));                        // 50,000 -10,000 +20,000 -10,000 = 50,000
    }

    @Test
    void 환불은_두_번_실행되지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);

        assertTrue(service.refund(placement.betId()).isPresent());
        assertTrue(service.refund(placement.betId()).isEmpty());
        assertTrue(service.settleRace(placement.betId(), true).isEmpty());   // 환불된 베팅을 승리로 정산 불가

        assertEquals(50_000, balance(GUILD_A, P1));
    }

    @Test
    void 존재하지_않는_베팅은_정산되지_않는다() throws Exception {
        assertTrue(service.settleRace(999_999L, true).isEmpty());
        assertTrue(service.refund(999_999L).isEmpty());
    }

    @Test
    void 동시에_여러_번_정산해도_보상은_한_번만_지급된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);

        List<Optional<BetSettlement>> results = runConcurrently(8,
                () -> service.settleRace(placement.betId(), true));

        assertEquals(1, results.stream().filter(Optional::isPresent).count());
        assertEquals(60_000, balance(GUILD_A, P1));
    }

    @Test
    void 동시에_정산과_환불이_겹쳐도_둘_중_하나만_적용된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Optional<BetSettlement>> settle = pool.submit(() -> {
                start.await();
                return service.settleRace(placement.betId(), true);
            });
            Future<Optional<BetSettlement>> refund = pool.submit(() -> {
                start.await();
                return service.refund(placement.betId());
            });
            start.countDown();

            int applied = (settle.get().isPresent() ? 1 : 0) + (refund.get().isPresent() ? 1 : 0);
            assertEquals(1, applied);
            // 어느 쪽이 적용되어도 잔액은 60,000(승리) 또는 50,000(환불) 중 하나여야 한다.
            long finalBalance = balance(GUILD_A, P1);
            assertTrue(finalBalance == 60_000 || finalBalance == 50_000, "잔액: " + finalBalance);
        } finally {
            pool.shutdownNow();
        }
    }

    // ===== 버튼 중복 클릭, 동시 실행 =====

    @Test
    void 이미_진행_중인_베팅이_있으면_다시_베팅할_수_없고_중복_차감되지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        assertTrue(service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000).placed());

        BetPlacement second = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);

        assertEquals(BetPlacement.Status.ALREADY_BETTING, second.status());
        assertEquals(40_000, balance(GUILD_A, P1));   // 한 번만 차감
        assertEquals(1, count("horse_race_bets"));
    }

    @Test
    void 같은_사용자가_동시에_여러_번_눌러도_한_번만_차감된다() throws Exception {
        fund(GUILD_A, P1, 50_000);

        List<BetPlacement> results = runConcurrently(8,
                () -> service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000));

        assertEquals(1, results.stream().filter(BetPlacement::placed).count());
        assertEquals(7, results.stream()
                .filter(r -> r.status() == BetPlacement.Status.ALREADY_BETTING).count());
        assertEquals(40_000, balance(GUILD_A, P1));
        assertEquals(1, count("horse_race_bets"));
    }

    @Test
    void 정산이_끝나면_같은_사용자가_다시_베팅할_수_있다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement first = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);
        service.settleRace(first.betId(), false);

        assertTrue(service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000).placed());
    }

    @Test
    void 여러_사용자가_동시에_경주를_시작하고_끝내도_잔액이_정확하다() throws Exception {
        int users = 20;
        List<RacePlayer> players = new ArrayList<>();
        for (int i = 0; i < users; i++) {
            RacePlayer player = new RacePlayer(1_000 + i, "user" + i, "닉네임" + i);
            players.add(player);
            fund(GUILD_A, player, 10_000);
        }

        // 동시에 5,000원씩 베팅
        ExecutorService pool = Executors.newFixedThreadPool(users);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<BetPlacement>> placements = new ArrayList<>();
            for (RacePlayer player : players) {
                placements.add(pool.submit(() -> {
                    start.await();
                    return service.placeBet(GUILD_A, "서버A", player, RaceType.VS_PLAYZONE, 5_000);
                }));
            }
            start.countDown();
            List<Long> betIds = new ArrayList<>();
            for (Future<BetPlacement> future : placements) {
                BetPlacement placement = future.get();
                assertTrue(placement.placed());
                betIds.add(placement.betId());
            }

            // 동시에 정산: 짝수 번째는 승리, 홀수 번째는 패배
            CountDownLatch settleStart = new CountDownLatch(1);
            List<Future<Optional<BetSettlement>>> settlements = new ArrayList<>();
            for (int i = 0; i < users; i++) {
                long betId = betIds.get(i);
                boolean win = i % 2 == 0;
                settlements.add(pool.submit(() -> {
                    settleStart.await();
                    return service.settleRace(betId, win);
                }));
            }
            settleStart.countDown();
            for (Future<Optional<BetSettlement>> future : settlements) {
                assertTrue(future.get().isPresent());
            }
        } finally {
            pool.shutdownNow();
        }

        long total = 0;
        for (int i = 0; i < users; i++) {
            long expected = i % 2 == 0 ? 15_000 : 5_000;   // 승: 10,000-5,000+10,000 / 패: 10,000-5,000
            assertEquals(expected, balance(GUILD_A, players.get(i)), "user " + i);
            total += balance(GUILD_A, players.get(i));
        }
        assertEquals(users * 10_000L, total);   // 승패가 같은 수라서 총량이 보존된다
    }

    // ===== 서버별 분리 =====

    @Test
    void 서버가_다르면_잔액과_베팅이_분리된다() throws Exception {
        fund(GUILD_A, P1, 10_000);

        // 서버 B에는 잔액이 없다.
        BetPlacement inB = service.placeBet(GUILD_B, "서버B", P1, RaceType.VS_PLAYZONE, 1_000);
        assertEquals(BetPlacement.Status.INSUFFICIENT_FUNDS, inB.status());

        BetPlacement inA = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 4_000);
        assertTrue(inA.placed());
        assertEquals(6_000, balance(GUILD_A, P1));
        assertEquals(0, balance(GUILD_B, P1));
    }

    @Test
    void 서로_다른_서버에서_같은_사용자가_동시에_베팅과_정산을_해도_섞이지_않는다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_B, P1, 20_000);

        BetPlacement inA = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 5_000);
        BetPlacement inB = service.placeBet(GUILD_B, "서버B", P1, RaceType.VS_PLAYZONE, 8_000);
        assertTrue(inA.placed() && inB.placed());

        service.settleRace(inA.betId(), true);    // 서버A 승리
        service.settleRace(inB.betId(), false);   // 서버B 패배

        assertEquals(15_000, balance(GUILD_A, P1));   // 10,000-5,000+10,000
        assertEquals(12_000, balance(GUILD_B, P1));   // 20,000-8,000
    }

    @Test
    void 한_사용자의_베팅은_다른_사용자의_잔액에_영향을_주지_않는다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_A, P2, 10_000);

        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 5_000);
        service.settleRace(placement.betId(), true);

        assertEquals(10_000, balance(GUILD_A, P2));
        assertEquals(1, transactions(GUILD_A, P2).size());   // 처음 지급 내역뿐
    }

    // ===== 재시작, 오래된 베팅 복구 =====

    @Test
    void 재시작하면_정산되지_못한_베팅이_모두_환불된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        fund(GUILD_B, P2, 30_000);
        BetPlacement held1 = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);
        BetPlacement held2 = service.placeBet(GUILD_B, "서버B", P2, RaceType.VS_PLAYZONE, 5_000);
        // 이미 정산된 베팅은 건드리면 안 된다.
        fund(GUILD_A, P2, 20_000);
        BetPlacement done = service.placeBet(GUILD_A, "서버A", P2, RaceType.VS_PLAYZONE, 20_000);
        service.settleRace(done.betId(), false);

        // 재시작 시뮬레이션: 같은 DB 파일을 새 객체들로 다시 연다.
        DatabaseManager restarted = new DatabaseManager(tempDir.resolve("test.db"));
        new DatabaseInitializer(restarted).initialize();
        EconomyService restartedEconomy = new EconomyService(new WalletRepository(restarted), restarted);
        HorseBettingService restartedService = new HorseBettingService(
                new HorseRaceBetRepository(), restartedEconomy, new UserRepository(), restarted);

        assertEquals(2, restartedService.refundOrphanedBets());

        assertEquals(50_000, restartedEconomy.getBalance(GUILD_A, P1.userId()));
        assertEquals(30_000, restartedEconomy.getBalance(GUILD_B, P2.userId()));
        assertEquals(0, restartedEconomy.getBalance(GUILD_A, P2.userId()));   // 정산된 패배는 그대로
        assertEquals(BetStatus.REFUNDED, bet(held1.betId()).status());
        assertEquals(BetStatus.REFUNDED, bet(held2.betId()).status());
        assertEquals(BetStatus.LOST, bet(done.betId()).status());
        // 다시 실행해도 아무 것도 바뀌지 않는다.
        assertEquals(0, restartedService.refundOrphanedBets());
        assertEquals(50_000, restartedEconomy.getBalance(GUILD_A, P1.userId()));
    }

    @Test
    void 오래된_진행_중_베팅은_다음_베팅_때_자동_환불되어_영원히_막히지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement stuck = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);

        // 5분 뒤에는 아직 정상 진행 중일 수 있으므로 막는다.
        Clock fiveMinutesLater = Clock.fixed(Instant.now().plus(Duration.ofMinutes(5)), ZoneOffset.UTC);
        assertEquals(BetPlacement.Status.ALREADY_BETTING,
                newService(economy, fiveMinutesLater)
                        .placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000).status());

        // 11분 뒤에는 오래된 베팅으로 보고 환불한 뒤 새 베팅을 받는다.
        Clock elevenMinutesLater = Clock.fixed(Instant.now().plus(Duration.ofMinutes(11)), ZoneOffset.UTC);
        BetPlacement fresh = newService(economy, elevenMinutesLater)
                .placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);

        assertTrue(fresh.placed());
        assertEquals(BetStatus.REFUNDED, bet(stuck.betId()).status());
        assertEquals(40_000, balance(GUILD_A, P1));   // 환불 50,000 → 새 베팅 10,000 차감
    }

    // ===== DB 제약 =====

    @Test
    void DB도_한_사용자의_진행_중_베팅_두_개를_허용하지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);

        // 서비스를 거치지 않고 직접 넣어도 부분 유니크 인덱스가 막는다.
        assertThrows(SQLException.class, () -> insertHeldDirectly(GUILD_A, P1.userId(), 1_000));

        service.refund(placement.betId());
        insertHeldDirectly(GUILD_A, P1.userId(), 1_000);   // 정산된 뒤에는 새 진행 중 베팅이 가능
        assertEquals(2, count("horse_race_bets"));
    }

    @Test
    void DB는_0원_이하의_베팅_금액을_저장하지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);

        assertThrows(SQLException.class, () -> insertHeldDirectly(GUILD_A, P1.userId(), 0));
        assertThrows(SQLException.class, () -> insertHeldDirectly(GUILD_A, P1.userId(), -5));
    }

    @Test
    void 초기화를_다시_실행해도_진행_중인_베팅과_잔액이_유지된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        BetPlacement placement = service.placeBet(GUILD_A, "서버A", P1, RaceType.VS_PLAYZONE, 10_000);

        new DatabaseInitializer(databaseManager).initialize();

        assertEquals(BetStatus.HELD, bet(placement.betId()).status());
        assertEquals(40_000, balance(GUILD_A, P1));
    }

    // ===== 유저 대결 베팅 (서비스 기능) =====

    @Test
    void 유저_대결은_양쪽_금액을_같은_금액으로_차감한다() throws Exception {
        fund(GUILD_A, P1, 20_000);
        fund(GUILD_A, P2, 20_000);

        DuelBetPlacement placement = service.placeDuelBets(GUILD_A, "서버A", P1, P2, 5_000);

        assertTrue(placement.placed());
        assertEquals(15_000, balance(GUILD_A, P1));
        assertEquals(15_000, balance(GUILD_A, P2));
        assertEquals(RaceType.VS_USER, bet(placement.firstBetId()).raceType());
        assertEquals(RaceType.VS_USER, bet(placement.secondBetId()).raceType());
        assertEquals("SPEND DUEL_BET 5000 -> 15000", transactions(GUILD_A, P1).get(1));
        assertEquals("SPEND DUEL_BET 5000 -> 15000", transactions(GUILD_A, P2).get(1));
    }

    @Test
    void 유저_대결에서_승자는_두_사람의_금액을_모두_가져가고_패자는_잃는다() throws Exception {
        fund(GUILD_A, P1, 20_000);
        fund(GUILD_A, P2, 20_000);
        DuelBetPlacement placement = service.placeDuelBets(GUILD_A, "서버A", P1, P2, 5_000);

        List<BetSettlement> settlements = service.settleDuel(
                placement.firstBetId(), placement.secondBetId(), true).orElseThrow();

        assertEquals(BetStatus.WON, settlements.get(0).status());
        assertEquals(10_000, settlements.get(0).payout());   // 자기 5,000 + 상대 5,000
        assertEquals(BetStatus.LOST, settlements.get(1).status());
        assertEquals(0, settlements.get(1).payout());
        assertEquals(25_000, balance(GUILD_A, P1));
        assertEquals(15_000, balance(GUILD_A, P2));
        assertEquals(40_000, balance(GUILD_A, P1) + balance(GUILD_A, P2));   // 재화가 새로 생기지 않는다
        assertEquals("EARN DUEL_WIN 10000 -> 25000", transactions(GUILD_A, P1).get(2));
    }

    @Test
    void 두_번째_사용자가_이겨도_승자_정산이_맞다() throws Exception {
        fund(GUILD_A, P1, 20_000);
        fund(GUILD_A, P2, 20_000);
        DuelBetPlacement placement = service.placeDuelBets(GUILD_A, "서버A", P1, P2, 5_000);

        service.settleDuel(placement.firstBetId(), placement.secondBetId(), false).orElseThrow();

        assertEquals(15_000, balance(GUILD_A, P1));
        assertEquals(25_000, balance(GUILD_A, P2));
    }

    @Test
    void 유저_대결을_취소하면_양쪽_모두_전액_환불된다() throws Exception {
        fund(GUILD_A, P1, 20_000);
        fund(GUILD_A, P2, 20_000);
        DuelBetPlacement placement = service.placeDuelBets(GUILD_A, "서버A", P1, P2, 5_000);

        List<BetSettlement> refunds = service.refundDuel(
                placement.firstBetId(), placement.secondBetId()).orElseThrow();

        assertEquals(BetStatus.REFUNDED, refunds.get(0).status());
        assertEquals(BetStatus.REFUNDED, refunds.get(1).status());
        assertEquals(20_000, balance(GUILD_A, P1));
        assertEquals(20_000, balance(GUILD_A, P2));
        assertEquals("EARN DUEL_REFUND 5000 -> 20000", transactions(GUILD_A, P1).get(2));
    }

    @Test
    void 한쪽_잔액이_부족하면_양쪽_모두_차감되지_않는다() throws Exception {
        fund(GUILD_A, P1, 20_000);
        fund(GUILD_A, P2, 1_000);

        DuelBetPlacement placement = service.placeDuelBets(GUILD_A, "서버A", P1, P2, 5_000);

        assertEquals(DuelBetPlacement.Status.SECOND_INSUFFICIENT_FUNDS, placement.status());
        assertEquals(20_000, balance(GUILD_A, P1));   // 먼저 처리된 쪽도 되돌아가야 한다
        assertEquals(1_000, balance(GUILD_A, P2));
        assertEquals(0, count("horse_race_bets"));

        DuelBetPlacement reversed = service.placeDuelBets(GUILD_A, "서버A", P2, P1, 5_000);
        assertEquals(DuelBetPlacement.Status.FIRST_INSUFFICIENT_FUNDS, reversed.status());
        assertEquals(20_000, balance(GUILD_A, P1));
        assertEquals(0, count("horse_race_bets"));
    }

    @Test
    void 한쪽이_이미_다른_베팅_중이면_양쪽_모두_차감되지_않는다() throws Exception {
        fund(GUILD_A, P1, 20_000);
        fund(GUILD_A, P2, 20_000);
        service.placeBet(GUILD_A, "서버A", P2, RaceType.VS_PLAYZONE, 5_000);   // P2는 이미 베팅 중

        DuelBetPlacement placement = service.placeDuelBets(GUILD_A, "서버A", P1, P2, 5_000);

        assertEquals(DuelBetPlacement.Status.SECOND_ALREADY_BETTING, placement.status());
        assertEquals(20_000, balance(GUILD_A, P1));
        assertEquals(15_000, balance(GUILD_A, P2));   // 기존 베팅 차감만 남아 있다
        assertEquals(1, count("horse_race_bets"));
    }

    @Test
    void 유저_대결_금액이_너무_작거나_같은_사용자끼리면_거부된다() throws Exception {
        fund(GUILD_A, P1, 20_000);
        fund(GUILD_A, P2, 20_000);

        assertEquals(DuelBetPlacement.Status.AMOUNT_TOO_LOW,
                service.placeDuelBets(GUILD_A, "서버A", P1, P2, 999).status());
        assertThrows(IllegalArgumentException.class,
                () -> service.placeDuelBets(GUILD_A, "서버A", P1, P1, 5_000));
        assertEquals(20_000, balance(GUILD_A, P1));
        assertEquals(0, count("horse_race_bets"));
    }

    @Test
    void 유저_대결도_중복_정산과_중복_환불이_되지_않는다() throws Exception {
        fund(GUILD_A, P1, 20_000);
        fund(GUILD_A, P2, 20_000);
        DuelBetPlacement placement = service.placeDuelBets(GUILD_A, "서버A", P1, P2, 5_000);
        service.settleDuel(placement.firstBetId(), placement.secondBetId(), true);

        assertTrue(service.settleDuel(placement.firstBetId(), placement.secondBetId(), true).isEmpty());
        assertTrue(service.settleDuel(placement.firstBetId(), placement.secondBetId(), false).isEmpty());
        assertTrue(service.refundDuel(placement.firstBetId(), placement.secondBetId()).isEmpty());

        assertEquals(25_000, balance(GUILD_A, P1));
        assertEquals(15_000, balance(GUILD_A, P2));
    }

    @Test
    void 유저_대결을_동시에_정산해도_한_번만_지급된다() throws Exception {
        fund(GUILD_A, P1, 20_000);
        fund(GUILD_A, P2, 20_000);
        DuelBetPlacement placement = service.placeDuelBets(GUILD_A, "서버A", P1, P2, 5_000);

        List<Optional<List<BetSettlement>>> results = runConcurrently(8,
                () -> service.settleDuel(placement.firstBetId(), placement.secondBetId(), true));

        assertEquals(1, results.stream().filter(Optional::isPresent).count());
        assertEquals(25_000, balance(GUILD_A, P1));
        assertEquals(15_000, balance(GUILD_A, P2));
    }

    @Test
    void 유저_대결_정산_중_오류가_나면_양쪽_모두_원래_상태로_남는다() throws Exception {
        fund(GUILD_A, P1, 20_000);
        fund(GUILD_A, P2, 20_000);
        DuelBetPlacement placement = service.placeDuelBets(GUILD_A, "서버A", P1, P2, 5_000);
        HorseBettingService failing = newService(failingCredit(), Clock.systemUTC());

        assertThrows(SQLException.class,
                () -> failing.settleDuel(placement.firstBetId(), placement.secondBetId(), true));

        assertEquals(BetStatus.HELD, bet(placement.firstBetId()).status());
        assertEquals(BetStatus.HELD, bet(placement.secondBetId()).status());
        assertEquals(15_000, balance(GUILD_A, P1));
        assertEquals(15_000, balance(GUILD_A, P2));
        // 이후 환불로 양쪽 모두 복구된다.
        service.refundDuel(placement.firstBetId(), placement.secondBetId()).orElseThrow();
        assertEquals(20_000, balance(GUILD_A, P1));
        assertEquals(20_000, balance(GUILD_A, P2));
    }

    // ===== 도우미 =====

    private HorseBettingService newService(EconomyService economyService, Clock clock) {
        return new HorseBettingService(betRepository, economyService, new UserRepository(),
                databaseManager, clock);
    }

    /** 지급(credit)이 항상 실패하는 경제 서비스 */
    private EconomyService failingCredit() {
        return new EconomyService(new WalletRepository(databaseManager), databaseManager) {
            @Override
            public long credit(Connection connection, long guildId, long userId,
                               long amount, String reason) throws SQLException {
                throw new SQLException("테스트용 지급 실패");
            }
        };
    }

    /** 차감(spend)이 항상 실패하는 경제 서비스 */
    private EconomyService failingSpend() {
        return new EconomyService(new WalletRepository(databaseManager), databaseManager) {
            @Override
            public java.util.OptionalLong spend(Connection connection, long guildId, long userId,
                                                long amount, String reason) throws SQLException {
                throw new SQLException("테스트용 차감 실패");
            }
        };
    }

    /** 사용자 정보를 등록하고 잔액을 채운다. */
    private void fund(long guildId, RacePlayer player, long amount) throws SQLException {
        databaseManager.executeInTransaction(connection -> {
            new UserRepository().ensureGuildAndUser(connection, guildId, "서버" + guildId,
                    player.userId(), player.username(), player.displayName());
            return economy.credit(connection, guildId, player.userId(), amount, "TEST_FUNDS");
        });
    }

    private long balance(long guildId, RacePlayer player) throws SQLException {
        return economy.getBalance(guildId, player.userId());
    }

    private BetRecord bet(long betId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return betRepository.findById(connection, betId).orElseThrow();
        }
    }

    /** 거래 내역을 "종류 사유 금액 -> 직후 잔액" 문자열 목록으로 반환한다. (오래된 순) */
    private List<String> transactions(long guildId, RacePlayer player) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT transaction_type, reason, amount, balance_after FROM wallet_transactions "
                             + "WHERE guild_id = ? AND user_id = ? ORDER BY id")) {
            ps.setLong(1, guildId);
            ps.setLong(2, player.userId());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(rs.getString(1) + " " + rs.getString(2) + " "
                            + rs.getLong(3) + " -> " + rs.getLong(4));
                }
            }
        }
        return rows;
    }

    private void insertHeldDirectly(long guildId, long userId, long amount) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "INSERT INTO horse_race_bets (guild_id, user_id, race_type, amount, status) "
                             + "VALUES (?, ?, 'VS_PLAYZONE', ?, 'HELD')")) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setLong(3, amount);
            ps.executeUpdate();
        }
    }

    private int count(String table) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /** 같은 작업을 여러 스레드가 동시에 시작해서 실행하고 결과를 모은다. */
    private <T> List<T> runConcurrently(int threads, java.util.concurrent.Callable<T> task)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
