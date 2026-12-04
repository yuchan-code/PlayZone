package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.listener.LottoDrawTask;
import com.playzone.model.LottoNumbers;
import com.playzone.model.LottoRound;
import com.playzone.model.LottoTicket;
import com.playzone.model.RacePlayer;
import com.playzone.repository.LottoRepository;
import com.playzone.repository.UserRepository;
import com.playzone.repository.WalletRepository;
import com.playzone.service.LottoService.Purchase;
import com.playzone.service.LottoService.PurchaseStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 주간 로또의 확률, 번호 검증, 구매, 추첨과 지급, 복구, 회차별 설정, 서버별 분리를 임시 DB로 검증한다. */
class LottoServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final RacePlayer P1 = new RacePlayer(1L, "p1", "플레이어1");
    private static final RacePlayer P2 = new RacePlayer(2L, "p2", "플레이어2");
    private static final RacePlayer P3 = new RacePlayer(3L, "p3", "플레이어3");
    private static final LottoConfig CONFIG = LottoConfig.DEFAULT;

    /** 2026-11-29(일) 12:00 한국 시간. 이번 회차 추첨은 같은 날 21:00, 마감 20:50 */
    private static final Instant SUNDAY_NOON = Instant.parse("2026-11-29T03:00:00Z");
    private static final Instant CLOSE = Instant.parse("2026-11-29T11:50:00Z");
    private static final Instant DRAW = Instant.parse("2026-11-29T12:00:00Z");

    /** 항상 0을 돌려주는 난수: 당첨 번호는 1 2 3 4 5 6이 된다 */
    private static final Random ZERO = new Random() {
        @Override
        public int nextInt(int bound) {
            return 0;
        }
    };
    private static final LottoNumbers WIN = numbers(1, 2, 3, 4, 5, 6);

    @TempDir
    Path tempDir;

    private Path dbFile;
    private DatabaseManager databaseManager;
    private EconomyService economy;
    private MutableClock clock;
    private LottoService service;

    @BeforeEach
    void setUp() throws Exception {
        dbFile = tempDir.resolve("test.db");
        databaseManager = new DatabaseManager(dbFile);
        new DatabaseInitializer(databaseManager).initialize();
        economy = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        clock = new MutableClock(SUNDAY_NOON);
        service = newService(CONFIG, economy, ZERO);
    }

    // ===== 확률 =====

    @Test
    void 모든_조합의_일치_개수_분포와_장당_기대_환급액이_맞다() {
        long[] byMatch = new long[7];
        List<Integer> combo = new ArrayList<>();
        enumerate(1, combo, byMatch);

        assertEquals(38_760, java.util.Arrays.stream(byMatch).sum());
        assertEquals(1, byMatch[6]);
        assertEquals(84, byMatch[5]);
        assertEquals(1_365, byMatch[4]);
        assertEquals(7_280, byMatch[3]);
        assertEquals(15_015, byMatch[2]);
        assertEquals(15_015, byMatch[1] + byMatch[0]);
        double expected = 0;
        for (int matches = 2; matches <= 6; matches++) {
            int rank = CONFIG.rankFor(matches);
            expected += byMatch[matches] * (double) CONFIG.prize(rank);
        }
        expected /= 38_760;
        System.out.printf("[로또] 장당 기대 환급액 = %.2f원 (가격 %d원)%n", expected, CONFIG.ticketPrice());
        assertEquals(9_048.8, expected, 0.1);
        assertEquals(0, CONFIG.rankFor(1));
        assertEquals(0, CONFIG.rankFor(0));
    }

    private static void enumerate(int start, List<Integer> combo, long[] byMatch) {
        if (combo.size() == 6) {
            byMatch[new LottoNumbers(combo).matchCount(WIN)]++;
            return;
        }
        for (int n = start; n <= 20; n++) {
            combo.add(n);
            enumerate(n + 1, combo, byMatch);
            combo.remove(combo.size() - 1);
        }
    }

    // ===== 번호 검증 =====

    @Test
    void 중복_범위_밖_개수_문자는_거부되고_순서가_달라도_같은_조합이다() {
        for (String bad : new String[]{"1 1 2 3 4 5", "0 1 2 3 4 5", "1 2 3 4 5 21", "1 2 3 4 5",
                "1 2 3 4 5 6 7", "1 2 3 a 5 6", ""}) {
            assertThrows(IllegalArgumentException.class, () -> LottoNumbers.parse(bad, CONFIG), bad);
        }
        LottoNumbers a = LottoNumbers.parse("20 3 15 7 18 12", CONFIG);
        LottoNumbers b = LottoNumbers.parse("3, 7, 12, 15, 18, 20", CONFIG);
        assertEquals(a, b);
        assertEquals("3,7,12,15,18,20", a.key());
        assertEquals("03 07 12 15 18 20", a.display());
    }

    @Test
    void 자동_구매_번호는_서로_겹치지_않고_이미_산_조합과도_겹치지_않는다() throws Exception {
        LottoService randomService = newService(CONFIG, economy, new Random(7));
        fund(GUILD_A, P1, 1_000_000);
        buy(randomService, P1, "1 2 3 4 5 6");

        Purchase preview = randomService.preview(GUILD_A, "서버", P1, 9, null);

        Set<String> keys = new HashSet<>();
        for (LottoNumbers pick : preview.picks()) {
            assertTrue(keys.add(pick.key()));
            assertEquals(6, pick.numbers().stream().distinct().count());
        }
        assertFalse(keys.contains("1,2,3,4,5,6"));
        assertEquals(PurchaseStatus.OK, preview.status());
    }

    // ===== 구매 =====

    @Test
    void 열_장까지_살_수_있고_열한_번째는_거부된다() throws Exception {
        LottoService randomService = newService(CONFIG, economy, new Random(1));
        fund(GUILD_A, P1, 200_000);

        Purchase preview = randomService.preview(GUILD_A, "서버", P1, 10, null);
        Purchase done = randomService.purchase(GUILD_A, "서버", P1, preview.picks());

        assertEquals(PurchaseStatus.OK, done.status());
        assertEquals(10, done.owned());
        assertEquals(100_000, done.balance());
        assertEquals(PurchaseStatus.LIMIT, randomService.preview(GUILD_A, "서버", P1, 1, null).status());
        assertEquals(PurchaseStatus.LIMIT, buy(randomService, P1, "15 16 17 18 19 20").status());
        assertEquals(100_000, balance(GUILD_A, P1));
    }

    @Test
    void 동시에_20번_요청해도_한_사람은_10장을_넘지_못한다() throws Exception {
        fund(GUILD_A, P1, 1_000_000);
        List<Callable<Purchase>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            int a = 1 + i;
            tasks.add(() -> service.purchase(GUILD_A, "서버", P1,
                    List.of(LottoNumbers.of(List.of(a % 20 + 1, (a + 1) % 20 + 1, (a + 2) % 20 + 1,
                            (a + 3) % 20 + 1, (a + 4) % 20 + 1, (a + 5) % 20 + 1), CONFIG))));
        }

        List<Purchase> results = runConcurrently(tasks);

        assertEquals(10, results.stream().filter(Purchase::ok).count());
        assertEquals(10, countWhere("lotto_tickets", "user_id = 1"));
        assertEquals(1_000_000 - 100_000, balance(GUILD_A, P1));
    }

    @Test
    void 잔액이_부족하면_티켓도_차감도_남지_않는다() throws Exception {
        fund(GUILD_A, P1, 19_999);
        LottoService randomService = newService(CONFIG, economy, new Random(3));
        Purchase preview = randomService.preview(GUILD_A, "서버", P1, 2, null);
        assertEquals(PurchaseStatus.INSUFFICIENT_FUNDS, preview.status());

        Purchase done = randomService.purchase(GUILD_A, "서버", P1, preview.picks());

        assertEquals(PurchaseStatus.INSUFFICIENT_FUNDS, done.status());
        assertEquals(19_999, balance(GUILD_A, P1));
        assertEquals(0, count("lotto_tickets"));
        assertEquals(PurchaseStatus.OK, buy(service, P1, "1 2 3 4 5 6").status());   // 1장은 가능
        assertEquals(9_999, balance(GUILD_A, P1));
    }

    @Test
    void 마감_경계는_20시_49분_59초_허용_20시_50분_거부이다() throws Exception {
        fund(GUILD_A, P1, 100_000);
        clock.set(CLOSE.minusSeconds(1));
        assertEquals(PurchaseStatus.OK, buy(service, P1, "1 2 3 4 5 6").status());

        clock.set(CLOSE);
        assertEquals(PurchaseStatus.CLOSED, buy(service, P1, "1 2 3 4 5 7").status());
        assertEquals(PurchaseStatus.CLOSED, service.preview(GUILD_A, "서버", P1, null, "1 2 3 4 5 8").status());
        assertEquals(90_000, balance(GUILD_A, P1));
    }

    @Test
    void 같은_번호_조합은_순서가_달라도_두_번_살_수_없다() throws Exception {
        fund(GUILD_A, P1, 100_000);
        assertEquals(PurchaseStatus.OK, buy(service, P1, "1 2 3 4 5 6").status());

        assertEquals(PurchaseStatus.DUPLICATE, buy(service, P1, "6 5 4 3 2 1").status());
        assertEquals(PurchaseStatus.DUPLICATE, service.preview(GUILD_A, "서버", P1, null, "6 5 4 3 2 1").status());
        assertEquals(90_000, balance(GUILD_A, P1));
        fund(GUILD_A, P2, 100_000);
        assertEquals(PurchaseStatus.OK, buy(service, P2, "1 2 3 4 5 6").status());   // 다른 사람은 가능
    }

    @Test
    void 수량과_번호를_둘_다_주거나_둘_다_안_주면_거부된다() throws Exception {
        assertEquals(PurchaseStatus.INVALID_REQUEST, service.preview(GUILD_A, "서버", P1, 1, "1 2 3 4 5 6").status());
        assertEquals(PurchaseStatus.INVALID_REQUEST, service.preview(GUILD_A, "서버", P1, null, null).status());
        assertEquals(PurchaseStatus.INVALID_NUMBERS, service.preview(GUILD_A, "서버", P1, null, "1 2 3").status());
    }

    // ===== 추첨 =====

    @Test
    void 추첨_시각이_되기_전에는_추첨하지_않는다() throws Exception {
        fund(GUILD_A, P1, 100_000);
        buy(service, P1, "1 2 3 4 5 6");
        clock.set(DRAW.minusSeconds(1));

        assertTrue(service.processDueRounds().isEmpty());
        assertEquals(LottoRound.Status.OPEN, round(1).status());
    }

    @Test
    void 등수_판정과_지급액이_정확하고_같은_사용자는_합산해서_지급된다() throws Exception {
        fund(GUILD_A, P1, 100_000);
        fund(GUILD_A, P2, 100_000);
        buy(service, P1, "1 2 3 4 5 7");    // 5개 → 2등 1,500,000
        buy(service, P1, "1 2 3 4 7 8");    // 4개 → 3등 70,000
        buy(service, P2, "1 2 3 7 8 9");    // 3개 → 4등 5,000
        buy(service, P2, "1 2 7 8 9 10");   // 2개 → 5등 1,000
        buy(service, P2, "1 7 8 9 10 11");  // 1개 → 꽝
        clock.set(DRAW);

        LottoService.DrawResult result = service.processDueRounds().get(0);

        assertEquals(WIN, result.round().winning());
        assertEquals(List.of(0L, 0L, 1L, 1L, 1L, 1L), java.util.Arrays.stream(result.rankCounts()).boxed().toList());
        assertEquals(80_000 + 1_570_000, balance(GUILD_A, P1));
        assertEquals(70_000 + 6_000, balance(GUILD_A, P2));
        assertEquals(1, countWhere("wallet_transactions", "reason = 'LOTTO_PRIZE' AND user_id = 1"));   // 합산 지급
        assertEquals(50_000, result.totalSales());
        assertEquals(List.of("플레이어1"), result.secondWinners());
        assertEquals(2, result.nextRound().roundNo());
        assertEquals(DRAW.plus(Duration.ofDays(7)).toEpochMilli(), result.nextRound().drawAtMillis());
    }

    @Test
    void 일등이_여러_명이면_상금을_균등_분할하고_내림한다() throws Exception {
        for (RacePlayer p : List.of(P1, P2, P3)) {
            fund(GUILD_A, p, 10_000);
            buy(service, p, "6 5 4 3 2 1");
        }
        clock.set(DRAW);

        LottoService.DrawResult result = service.processDueRounds().get(0);

        assertEquals(25_923_333, result.firstPrizeEach());   // 77,770,000 / 3 내림
        for (RacePlayer p : List.of(P1, P2, P3)) {
            assertEquals(25_923_333, balance(GUILD_A, p));
        }
        assertEquals(3, result.firstWinners().size());
    }

    @Test
    void 판매가_0장이면_추첨하지_않고_다음_회차를_만든다() throws Exception {
        service.status(GUILD_A, "서버", P1);   // 회차 생성
        clock.set(DRAW);

        LottoService.DrawResult result = service.processDueRounds().get(0);

        assertFalse(result.drawn());
        assertEquals(LottoRound.Status.NO_SALES, round(1).status());
        assertEquals(null, round(1).winning());
        assertEquals(2, result.nextRound().roundNo());
        assertEquals(LottoRound.Status.OPEN, round(2).status());
    }

    @Test
    void 동시에_8번_추첨해도_상태는_한_번만_바뀌고_지급도_한_번이다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        buy(service, P1, "1 2 3 4 5 6");
        clock.set(DRAW);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> service.processDueRounds().size());
        }

        List<Integer> results = runConcurrently(tasks);

        assertEquals(1, results.stream().mapToInt(Integer::intValue).sum());
        assertEquals(77_770_000, balance(GUILD_A, P1));
        assertEquals(1, countWhere("wallet_transactions", "reason = 'LOTTO_PRIZE'"));
        assertEquals(1, countWhere("lotto_rounds", "status = 'OPEN'"));   // 다음 회차도 하나만
    }

    @Test
    void 지급이_실패하면_전체가_취소되고_다시_추첨할_수_있다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        buy(service, P1, "1 2 3 4 5 7");
        clock.set(DRAW);
        LottoService broken = newService(CONFIG, new EconomyService(new WalletRepository(databaseManager), databaseManager) {
            @Override
            public long credit(Connection connection, long guildId, long userId, long amount, String reason)
                    throws SQLException {
                if (LottoService.PRIZE_REASON.equals(reason)) {
                    throw new SQLException("테스트용 지급 실패");
                }
                return super.credit(connection, guildId, userId, amount, reason);
            }
        }, ZERO);

        assertTrue(broken.processDueRounds().isEmpty());

        assertEquals(LottoRound.Status.OPEN, round(1).status());
        assertEquals(0, countWhere("lotto_tickets", "match_count IS NOT NULL"));
        assertEquals(1, count("lotto_rounds"));
        assertEquals(0, balance(GUILD_A, P1));

        assertEquals(1, service.processDueRounds().size());   // 재시도
        assertEquals(1_500_000, balance(GUILD_A, P1));
    }

    @Test
    void 밀린_회차는_시작할_때_추첨되고_재시작해도_두_번_지급되지_않는다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        buy(service, P1, "1 2 3 4 5 7");
        clock.set(DRAW.plus(Duration.ofHours(30)));   // 봇이 꺼져 있던 사이 추첨 시각이 지났다

        LottoService started = restartedService();
        assertEquals(1, started.processDueRounds().size());
        LottoService startedAgain = restartedService();
        assertTrue(startedAgain.processDueRounds().isEmpty());

        assertEquals(1_500_000, balance(GUILD_A, P1));
        LottoRound next = round(2);
        assertTrue(next.drawAtMillis() > clock.instant().toEpochMilli());   // 다음 회차는 앞으로의 일요일
    }

    @Test
    void 회차를_만들_때의_설정이_보존되어_설정을_바꿔도_기존_회차는_그대로이다() throws Exception {
        fund(GUILD_A, P1, 100_000);
        buy(service, P1, "1 2 3 4 5 7");   // 기존 설정(10,000원)으로 1회차 생성
        LottoConfig changed = new LottoConfig(5_000, 1, 30, 6, 3, List.of(1L, 2L, 3L, 4L, 5L));
        LottoService newRules = newService(changed, economy, ZERO);

        assertEquals(PurchaseStatus.OK, buy(newRules, P1, "1 2 3 4 5 8").status());
        assertEquals(80_000, balance(GUILD_A, P1));   // 1회차는 여전히 10,000원
        assertEquals(PurchaseStatus.INVALID_NUMBERS, buy(newRules, P1, "1 2 3 4 5 25").status());   // 1회차 범위 1~20
        clock.set(DRAW);
        newRules.processDueRounds();

        assertEquals(80_000 + 2 * 1_500_000, balance(GUILD_A, P1));   // 두 장 모두 5개 일치: 1회차 상금표 그대로
        assertEquals(5_000, round(2).config().ticketPrice());     // 새 회차부터 새 설정
    }

    @Test
    void 서버별로_회차와_티켓과_잔액이_분리된다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_B, P1, 10_000);
        buy(service, P1, "1 2 3 4 5 6");
        assertEquals(PurchaseStatus.OK, service.purchase(GUILD_B, "서버B", P1,
                List.of(LottoNumbers.parse("1 2 3 4 5 6", CONFIG))).status());   // 다른 서버는 같은 조합 가능

        assertEquals(2, count("lotto_rounds"));
        assertEquals(0, balance(GUILD_A, P1));
        assertEquals(0, balance(GUILD_B, P1));
        assertEquals(1, service.status(GUILD_A, "서버", P1).totalSold());
    }

    @Test
    void 공지_채널이_없거나_전송에_실패해도_지급은_정상이다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_B, P2, 10_000);
        buy(service, P1, "1 2 3 4 5 7");
        service.purchase(GUILD_B, "서버B", P2, List.of(LottoNumbers.parse("1 2 3 4 5 7", CONFIG)));
        service.setAnnounceChannel(GUILD_B, "서버B", P2, 999L);
        clock.set(DRAW);
        AtomicInteger sent = new AtomicInteger();

        new LottoDrawTask(service, (channelId, embed, onSuccess, onFailure) -> {
            sent.incrementAndGet();
            throw new IllegalStateException("권한 부족");
        }).run();

        assertEquals(1, sent.get());   // 채널이 있는 B만 시도
        assertEquals(1_500_000, balance(GUILD_A, P1));
        assertEquals(1_500_000, balance(GUILD_B, P2));
        assertTrue(service.latestResult(GUILD_A).isPresent());
        new LottoDrawTask(service, (channelId, embed, onSuccess, onFailure) -> sent.incrementAndGet()).run();
        assertEquals(1, sent.get());   // 다시 추첨하거나 공지하지 않는다
    }

    @Test
    void 취소하면_모든_티켓이_전액_환불된다() throws Exception {
        fund(GUILD_A, P1, 30_000);
        buy(service, P1, "1 2 3 4 5 6");
        buy(service, P1, "1 2 3 4 5 7");

        assertTrue(service.cancelRound(round(1).id()));
        assertFalse(service.cancelRound(round(1).id()));

        assertEquals(30_000, balance(GUILD_A, P1));
        assertEquals(1, countWhere("wallet_transactions", "reason = 'LOTTO_REFUND'"));
        assertEquals(LottoRound.Status.OPEN, round(2).status());
        assertEquals(0, service.myLotto(GUILD_A, "서버", P1).totalSpent());   // 취소 회차는 구매액에서 제외
    }

    @Test
    void 내_로또는_구매액과_당첨금과_순손익을_보여준다() throws Exception {
        fund(GUILD_A, P1, 30_000);
        buy(service, P1, "1 2 3 7 8 9");   // 4등 5,000
        buy(service, P1, "7 8 9 10 11 12");
        clock.set(DRAW);
        service.processDueRounds();

        LottoService.MyLotto my = service.myLotto(GUILD_A, "서버", P1);

        assertEquals(20_000, my.totalSpent());
        assertEquals(5_000, my.totalWon());
        assertEquals(-15_000, my.netProfit());
        assertEquals(1, my.winnings().size());
        assertEquals(4, my.winnings().get(0).rank());
        assertTrue(my.currentTickets().isEmpty());
        assertEquals(2, my.round().roundNo());
    }

    @Test
    void 다시_초기화해도_로또_데이터가_유지된다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        buy(service, P1, "1 2 3 4 5 6");

        new DatabaseInitializer(databaseManager).initialize();
        new DatabaseInitializer(databaseManager).initialize();

        assertEquals(1, count("lotto_tickets"));
        assertEquals(LottoRound.Status.OPEN, round(1).status());
        assertThrows(SQLException.class, () -> execute("INSERT INTO lotto_rounds (guild_id, round_no, status, "
                + "close_at, draw_at, ticket_price, min_number, max_number, pick_count, max_tickets, prize_1, prize_2, "
                + "prize_3, prize_4, prize_5, created_at) VALUES (" + GUILD_A
                + ", 9, 'OPEN', 0, 0, 1, 1, 20, 6, 10, 1, 1, 1, 1, 1, 0)"));   // 서버당 OPEN 하나
    }

    @Test
    void 다음_추첨_시각은_마감_전이면_이번_주_일요일이고_마감_후면_다음_주이다() {
        assertEquals(DRAW, LottoService.nextDrawAt(SUNDAY_NOON));
        assertEquals(DRAW, LottoService.nextDrawAt(CLOSE.minusSeconds(1)));
        assertEquals(DRAW.plus(Duration.ofDays(7)), LottoService.nextDrawAt(CLOSE));
        assertEquals(DRAW, LottoService.nextDrawAt(Instant.parse("2026-11-24T00:00:00Z")));   // 화요일
    }

    // ===== 도우미 =====

    private LottoService newService(LottoConfig config, EconomyService economyService, Random random) {
        return new LottoService(config, new LottoRepository(), new UserRepository(), economyService, databaseManager,
                clock, random);
    }

    private LottoService restartedService() throws SQLException {
        DatabaseManager restarted = new DatabaseManager(dbFile);
        new DatabaseInitializer(restarted).initialize();
        return new LottoService(CONFIG, new LottoRepository(), new UserRepository(),
                new EconomyService(new WalletRepository(restarted), restarted), restarted, clock, ZERO);
    }

    private Purchase buy(LottoService target, RacePlayer player, String numbers) throws SQLException {
        try {
            return target.purchase(GUILD_A, "서버", player, List.of(LottoNumbers.parse(numbers, CONFIG)));
        } catch (IllegalArgumentException e) {
            return target.purchase(GUILD_A, "서버", player, List.of(new LottoNumbers(
                    java.util.Arrays.stream(numbers.split(" ")).map(Integer::parseInt).toList())));
        }
    }

    private static LottoNumbers numbers(Integer... values) {
        return new LottoNumbers(List.of(values));
    }

    private LottoRound round(int roundNo) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT id FROM lotto_rounds WHERE guild_id = " + GUILD_A
                     + " AND round_no = " + roundNo)) {
            rs.next();
            return new LottoRepository().findById(connection, rs.getLong(1)).orElseThrow();
        }
    }

    private void fund(long guildId, RacePlayer player, long amount) throws SQLException {
        databaseManager.executeInTransaction(connection -> {
            new UserRepository().ensureGuildAndUser(connection, guildId, "서버", player.userId(),
                    player.username(), player.displayName());
            return economy.credit(connection, guildId, player.userId(), amount, "TEST");
        });
    }

    private long balance(long guildId, RacePlayer player) throws SQLException {
        return economy.getBalance(guildId, player.userId());
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private int count(String table) throws SQLException {
        return countWhere(table, "1 = 1");
    }

    private int countWhere(String table, String condition) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE " + condition)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static <T> List<T> runConcurrently(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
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

    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void set(Instant instant) {
            now = instant;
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
