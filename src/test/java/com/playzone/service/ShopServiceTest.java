package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.LottoNumbers;
import com.playzone.model.LottoTicket;
import com.playzone.model.RacePlayer;
import com.playzone.repository.LottoRepository;
import com.playzone.repository.ShopRepository;
import com.playzone.repository.UserRepository;
import com.playzone.repository.WalletRepository;
import com.playzone.service.ShopService.BonusPurchase;
import com.playzone.service.ShopService.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 상점의 로또 보너스 번호: 확률, 규칙, 잔액, 중복과 동시성, 추첨 반영, 취소 환불, 마이그레이션을 임시 DB로 검증한다. */
class ShopServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final RacePlayer P1 = new RacePlayer(1L, "p1", "플레이어1");
    private static final RacePlayer P2 = new RacePlayer(2L, "p2", "플레이어2");
    private static final LottoConfig CONFIG = LottoConfig.DEFAULT;
    private static final long PRICE = ShopCatalog.LOTTO_BONUS_PRICE;

    /** 2026-11-29(일) 12:00 한국 시간. 마감 20:50(11:50Z), 추첨 21:00(12:00Z) */
    private static final Instant NOON = Instant.parse("2026-11-29T03:00:00Z");
    private static final Instant CLOSE = Instant.parse("2026-11-29T11:50:00Z");
    private static final Instant DRAW = Instant.parse("2026-11-29T12:00:00Z");

    /** 항상 0: 당첨 번호는 1 2 3 4 5 6, 자동 보너스는 남은 번호 중 가장 작은 수 */
    private static final Random ZERO = new Random() {
        @Override
        public int nextInt(int bound) {
            return 0;
        }
    };

    @TempDir
    Path tempDir;

    private Path dbFile;
    private DatabaseManager databaseManager;
    private EconomyService economy;
    private MutableClock clock;
    private LottoService lotto;
    private ShopService shop;

    @BeforeEach
    void setUp() throws Exception {
        dbFile = tempDir.resolve("test.db");
        databaseManager = new DatabaseManager(dbFile);
        new DatabaseInitializer(databaseManager).initialize();
        economy = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        clock = new MutableClock(NOON);
        lotto = new LottoService(CONFIG, new LottoRepository(), new UserRepository(), economy, databaseManager, clock, ZERO);
        shop = newShop(economy);
    }

    // ===== 확률 =====

    @Test
    void 보너스_티켓의_일치_개수_분포와_기대_상금이_맞고_보너스_없는_티켓은_그대로이다() {
        LottoTicket withBonus = ticket(List.of(1, 2, 3, 4, 5, 6), 7);
        LottoTicket without = ticket(List.of(1, 2, 3, 4, 5, 6), 0);
        long[] bonusDist = new long[8];
        long[] plainDist = new long[7];
        double bonusPrize = 0;
        double plainPrize = 0;
        List<List<Integer>> all = new ArrayList<>();
        combos(1, new ArrayList<>(), all);
        for (List<Integer> winningList : all) {
            LottoNumbers winning = new LottoNumbers(winningList);
            int b = withBonus.matchesWith(winning);
            int p = without.matchesWith(winning);
            bonusDist[b]++;
            plainDist[p]++;
            bonusPrize += CONFIG.rankFor(b) == 0 ? 0 : CONFIG.prize(CONFIG.rankFor(b));
            plainPrize += CONFIG.rankFor(p) == 0 ? 0 : CONFIG.prize(CONFIG.rankFor(p));
        }

        assertEquals(38_760, all.size());
        assertEquals(List.of(7L, 273L, 2_730L, 10_010L, 15_015L),
                List.of(bonusDist[6], bonusDist[5], bonusDist[4], bonusDist[3], bonusDist[2]));
        assertEquals(10_725, bonusDist[1] + bonusDist[0]);
        assertEquals(0, bonusDist[7]);
        System.out.printf("[보너스] 장당 기대 상금 = %.2f원 (보너스 없음 %.2f원)%n", bonusPrize / 38_760, plainPrize / 38_760);
        assertEquals(31_219, bonusPrize / 38_760, 0.5);
        assertEquals(9_048.89, plainPrize / 38_760, 0.01);
        assertEquals(31_219, CONFIG.expectedPayout(true), 0.5);
        assertEquals(9_048.89, CONFIG.expectedPayout(false), 0.01);
    }

    @Test
    void 상품_설명의_효과_수치는_규칙에서_계산한_값이다() {
        assertEquals(3.74, CONFIG.probabilityAtLeastRank(3, false) * 100, 0.01);
        assertEquals(7.77, CONFIG.probabilityAtLeastRank(3, true) * 100, 0.01);
        assertEquals(7.0, CONFIG.probabilityOfMatches(6, true) / CONFIG.probabilityOfMatches(6, false), 1e-9);
        String description = ShopCatalog.lottoBonus(CONFIG).description();
        assertTrue(description.contains("약 3.7% → 약 7.8%"), description);
        assertTrue(description.contains("1등 확률 7배"), description);
        assertEquals(50_000, ShopCatalog.lottoBonus(CONFIG).price());
    }

    private static void combos(int start, List<Integer> current, List<List<Integer>> out) {
        if (current.size() == 6) {
            out.add(List.copyOf(current));
            return;
        }
        for (int n = start; n <= 20; n++) {
            current.add(n);
            combos(n + 1, current, out);
            current.remove(current.size() - 1);
        }
    }

    // ===== 규칙 =====

    @Test
    void 티켓_번호와_겹치거나_범위_밖이거나_문자인_보너스는_거부된다() throws Exception {
        long ticketId = buyTicket(GUILD_A, P1, "3 7 12 15 18 20", PRICE * 2);

        for (int bad : new int[]{7, 0, 21}) {
            assertEquals(Status.INVALID_NUMBER, shop.previewBonus(GUILD_A, P1.userId(), ticketId, bad).status());
            assertEquals(Status.INVALID_NUMBER, shop.buyBonus(GUILD_A, P1.userId(), ticketId, bad).status());
        }
        assertThrows(IllegalArgumentException.class, () -> ShopService.parseBonus("a"));
        assertThrows(IllegalArgumentException.class, () -> ShopService.parseBonus(""));
        assertEquals(9, ShopService.parseBonus(" 9 "));
        assertEquals(PRICE * 2, balance(GUILD_A, P1));
        assertNull(bonusOf(ticketId));
    }

    @Test
    void 직접_입력과_자동_모두_구매되고_티켓당_한_개만_살_수_있다() throws Exception {
        long manual = buyTicket(GUILD_A, P1, "3 7 12 15 18 20", PRICE * 3);
        long auto = buyTicket(GUILD_A, P1, "1 2 3 4 5 6", 0);

        assertEquals(Status.OK, shop.buyBonus(GUILD_A, P1.userId(), manual, 9).status());
        BonusPurchase autoPreview = shop.previewBonus(GUILD_A, P1.userId(), auto, null);
        assertEquals(7, autoPreview.bonus());   // 1~6을 뺀 가장 작은 번호 (자동)
        assertEquals(Status.OK, shop.buyBonus(GUILD_A, P1.userId(), auto, autoPreview.bonus()).status());

        assertEquals(Status.ALREADY_HAS_BONUS, shop.previewBonus(GUILD_A, P1.userId(), manual, 10).status());
        assertEquals(Status.ALREADY_HAS_BONUS, shop.buyBonus(GUILD_A, P1.userId(), manual, 10).status());
        assertEquals(9, bonusOf(manual));
        assertEquals(PRICE, balance(GUILD_A, P1));
        assertTrue(shop.bonusEligibleTickets(GUILD_A, P1.userId()).isEmpty());
    }

    @Test
    void 다른_사람의_티켓과_다른_서버의_티켓은_거부된다() throws Exception {
        long ticketId = buyTicket(GUILD_A, P1, "3 7 12 15 18 20", 0);
        fund(GUILD_A, P2, PRICE);
        fund(GUILD_B, P1, PRICE);

        assertEquals(Status.NO_TICKET, shop.buyBonus(GUILD_A, P2.userId(), ticketId, 9).status());
        assertEquals(Status.NO_TICKET, shop.buyBonus(GUILD_B, P1.userId(), ticketId, 9).status());
        assertEquals(Status.NO_TICKET, shop.buyBonus(GUILD_A, P1.userId(), 999_999, 9).status());
        assertNull(bonusOf(ticketId));
        assertEquals(PRICE, balance(GUILD_A, P2));
        assertEquals(PRICE, balance(GUILD_B, P1));
    }

    @Test
    void 마감_경계는_20시_49분_59초_허용_20시_50분_거부이다() throws Exception {
        long a = buyTicket(GUILD_A, P1, "3 7 12 15 18 20", PRICE * 2);
        long b = buyTicket(GUILD_A, P1, "1 2 3 4 5 6", 0);

        clock.set(CLOSE.minusSeconds(1));
        assertEquals(Status.OK, shop.buyBonus(GUILD_A, P1.userId(), a, 9).status());
        clock.set(CLOSE);
        assertEquals(Status.CLOSED, shop.previewBonus(GUILD_A, P1.userId(), b, 9).status());
        assertEquals(Status.CLOSED, shop.buyBonus(GUILD_A, P1.userId(), b, 9).status());
        assertEquals(PRICE, balance(GUILD_A, P1));
        assertTrue(shop.bonusEligibleTickets(GUILD_A, P1.userId()).isEmpty());
    }

    @Test
    void 추첨된_회차의_티켓에는_살_수_없다() throws Exception {
        long ticketId = buyTicket(GUILD_A, P1, "3 7 12 15 18 20", PRICE);
        clock.set(DRAW);
        lotto.processDueRounds();

        assertEquals(Status.CLOSED, shop.buyBonus(GUILD_A, P1.userId(), ticketId, 9).status());
        assertNull(bonusOf(ticketId));
    }

    // ===== 잔액, 거래 내역 =====

    @Test
    void 정확히_오만원이면_성공하고_한_원_부족하면_아무것도_바뀌지_않는다() throws Exception {
        long ticketId = buyTicket(GUILD_A, P1, "3 7 12 15 18 20", PRICE - 1);

        BonusPurchase fail = shop.buyBonus(GUILD_A, P1.userId(), ticketId, 9);
        assertEquals(Status.INSUFFICIENT_FUNDS, fail.status());
        assertNull(bonusOf(ticketId));   // 티켓도 그대로
        assertEquals(0, count("shop_purchases"));
        assertEquals(PRICE - 1, balance(GUILD_A, P1));

        fund(GUILD_A, P1, 1);
        BonusPurchase done = shop.buyBonus(GUILD_A, P1.userId(), ticketId, 9);
        assertEquals(Status.OK, done.status());
        assertEquals(0, done.balance());
        assertEquals(9, bonusOf(ticketId));
        assertEquals("SPEND SHOP_LOTTO_BONUS 50000 -> 0", lastTransaction(GUILD_A, P1));
        assertEquals(1, countWhere("shop_purchases", "item_code = 'LOTTO_BONUS' AND price = 50000 AND detail = 'bonus=9'"));
    }

    // ===== 중복과 동시성 =====

    @Test
    void 확인_버튼을_동시에_8번_눌러도_한_번만_꺼내진다() throws Exception {
        PendingShopPurchases pending = new PendingShopPurchases(clock);
        PendingShopPurchases.Pending created = pending.create(GUILD_A, P1.userId(), 1, 9);
        List<Callable<PendingShopPurchases.TakeStatus>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> pending.take(created.id(), P1.userId()).status());
        }

        List<PendingShopPurchases.TakeStatus> results = runConcurrently(tasks);

        assertEquals(1, results.stream().filter(s -> s == PendingShopPurchases.TakeStatus.TAKEN).count());
        assertEquals(PendingShopPurchases.TakeStatus.NOT_OWNER, pending.take(
                pending.create(GUILD_A, P1.userId(), 1, 9).id(), P2.userId()).status());
    }

    @Test
    void 같은_티켓에_동시에_8번_구매해도_한_번만_반영된다() throws Exception {
        long ticketId = buyTicket(GUILD_A, P1, "3 7 12 15 18 20", PRICE * 8);
        List<Callable<BonusPurchase>> tasks = new ArrayList<>();
        int[] bonuses = {1, 2, 4, 5, 6, 8, 9, 10};
        for (int bonus : bonuses) {
            tasks.add(() -> shop.buyBonus(GUILD_A, P1.userId(), ticketId, bonus));
        }

        List<BonusPurchase> results = runConcurrently(tasks);

        assertEquals(1, results.stream().filter(BonusPurchase::ok).count());
        assertEquals(7, results.stream().filter(r -> r.status() == Status.ALREADY_HAS_BONUS).count());
        assertEquals(PRICE * 7, balance(GUILD_A, P1));
        assertEquals(1, count("shop_purchases"));
    }

    @Test
    void DB도_같은_티켓의_보너스_구매_기록을_두_번_허용하지_않는다() throws Exception {
        long ticketId = buyTicket(GUILD_A, P1, "3 7 12 15 18 20", PRICE);
        shop.buyBonus(GUILD_A, P1.userId(), ticketId, 9);

        assertThrows(SQLException.class, () -> databaseManager.executeInTransaction(connection ->
                new ShopRepository().insertPurchase(connection, GUILD_A, P1.userId(), ShopCatalog.LOTTO_BONUS, PRICE,
                        ticketId, "bonus=10", 0)));
        assertEquals(1, count("shop_purchases"));
    }

    @Test
    void 추첨과_구매가_겹쳐도_추첨_후에는_보너스가_붙지_않는다() throws Exception {
        long ticketId = buyTicket(GUILD_A, P1, "1 2 3 4 5 7", PRICE);
        clock.set(DRAW);
        List<Callable<Object>> tasks = new ArrayList<>();
        tasks.add(() -> lotto.processDueRounds().size());
        tasks.add(() -> shop.buyBonus(GUILD_A, P1.userId(), ticketId, 6).status());

        List<Object> results = runConcurrently(tasks);

        assertEquals(1, results.get(0));
        assertEquals(Status.CLOSED, results.get(1));
        assertNull(bonusOf(ticketId));
        assertEquals(PRICE + 1_500_000, balance(GUILD_A, P1));   // 보너스 없이 5개 일치 → 2등
    }

    // ===== 추첨 반영 =====

    @Test
    void 보너스로_5개와_6개_일치가_되면_2등과_1등_상금을_받고_보너스_없는_티켓은_그대로이다() throws Exception {
        long first = buyTicket(GUILD_A, P1, "1 2 3 4 5 7", PRICE);       // 5개 + 보너스 6 → 6개 = 1등
        long second = buyTicket(GUILD_A, P1, "1 2 3 4 8 9", PRICE);      // 4개 + 보너스 5 → 5개 = 2등
        long missed = buyTicket(GUILD_A, P1, "1 2 3 10 11 12", PRICE);  // 3개 + 보너스 13(빗나감) → 4등
        long plain = buyTicket(GUILD_A, P2, "1 2 3 4 5 7", PRICE);       // 보너스 없음 → 5개 = 2등
        shop.buyBonus(GUILD_A, P1.userId(), first, 6);
        shop.buyBonus(GUILD_A, P1.userId(), second, 5);
        shop.buyBonus(GUILD_A, P1.userId(), missed, 13);
        clock.set(DRAW);

        LottoService.DrawResult result = lotto.processDueRounds().get(0);

        assertEquals(List.of(1L, 2L, 0L, 1L, 0L), List.of(result.rankCounts()[1], result.rankCounts()[2],
                result.rankCounts()[3], result.rankCounts()[4], result.rankCounts()[5]));
        assertEquals(2, result.bonusHits());
        assertEquals(77_770_000L + 1_500_000 + 5_000, balance(GUILD_A, P1));   // 보너스 구매 뒤 잔액 0에서 시작
        assertEquals(PRICE + 1_500_000, balance(GUILD_A, P2));
        LottoTicket shown = ticketAfterDraw(first);
        assertEquals(6, shown.matchCount());
        assertTrue(shown.bonusMatched());
        assertEquals("01 02 03 04 05 07 + 보너스 6(적중)", shown.display());
        assertEquals("01 02 03 10 11 12 + 보너스 13", ticketAfterDraw(missed).display());
        assertEquals("01 02 03 04 05 07", ticketAfterDraw(plain).display());
    }

    @Test
    void 보너스로_1등이_된_티켓도_1등_균등_분할에_포함된다() throws Exception {
        long natural = buyTicket(GUILD_A, P1, "1 2 3 4 5 6", 0);
        long viaBonus = buyTicket(GUILD_A, P2, "1 2 3 4 5 20", PRICE);
        shop.buyBonus(GUILD_A, P2.userId(), viaBonus, 6);
        clock.set(DRAW);

        LottoService.DrawResult result = lotto.processDueRounds().get(0);

        assertEquals(2, result.rankCounts()[1]);
        assertEquals(38_885_000, result.firstPrizeEach());
        assertEquals(38_885_000, balance(GUILD_A, P1));
        assertEquals(38_885_000, balance(GUILD_A, P2));
        assertEquals(1, ticketAfterDraw(natural).rank());
    }

    @Test
    void 지난_회차의_결과는_다음_회차의_보너스_구매로_바뀌지_않는다() throws Exception {
        long old = buyTicket(GUILD_A, P1, "1 2 3 4 5 7", PRICE * 2);
        clock.set(DRAW);
        lotto.processDueRounds();
        LottoTicket before = ticketAfterDraw(old);

        clock.set(DRAW.plusSeconds(60));
        long next = buyTicket(GUILD_A, P1, "1 2 3 4 5 8", 0);
        assertEquals(Status.OK, shop.buyBonus(GUILD_A, P1.userId(), next, 9).status());
        assertEquals(Status.CLOSED, shop.buyBonus(GUILD_A, P1.userId(), old, 6).status());

        assertEquals(before, ticketAfterDraw(old));
    }

    @Test
    void 회차를_취소하면_보너스_구매액도_함께_환불된다() throws Exception {
        long ticketId = buyTicket(GUILD_A, P1, "3 7 12 15 18 20", PRICE);
        shop.buyBonus(GUILD_A, P1.userId(), ticketId, 9);
        assertEquals(0, balance(GUILD_A, P1));

        long roundId;
        try (Connection connection = databaseManager.getConnection()) {
            roundId = new LottoRepository().findOpen(connection, GUILD_A).orElseThrow().id();
        }
        assertTrue(lotto.cancelRound(roundId));

        assertEquals(PRICE + CONFIG.ticketPrice(), balance(GUILD_A, P1));
        assertEquals(1, countWhere("wallet_transactions", "reason = 'SHOP_LOTTO_BONUS_REFUND' AND amount = 50000"));
        assertEquals(1, countWhere("wallet_transactions", "reason = 'LOTTO_REFUND'"));
    }

    // ===== 마이그레이션 =====

    @Test
    void 다시_초기화해도_보너스와_구매_기록이_유지된다() throws Exception {
        long ticketId = buyTicket(GUILD_A, P1, "3 7 12 15 18 20", PRICE);
        shop.buyBonus(GUILD_A, P1.userId(), ticketId, 9);

        new DatabaseInitializer(databaseManager).initialize();
        new DatabaseInitializer(databaseManager).initialize();

        assertEquals(9, bonusOf(ticketId));
        assertEquals(1, count("shop_purchases"));
        assertEquals(1, count("lotto_tickets"));
    }

    // ===== 도우미 =====

    private ShopService newShop(EconomyService economyService) {
        return new ShopService(CONFIG, new ShopRepository(), new LottoRepository(), economyService, databaseManager,
                clock, ZERO);
    }

    /** 티켓 가격을 충전해서 한 장을 사고, extra만큼 더 충전한다. @return 티켓 번호 */
    private long buyTicket(long guildId, RacePlayer player, String numbers, long extra) throws SQLException {
        fund(guildId, player, CONFIG.ticketPrice() + extra);
        LottoService.Purchase done = lotto.purchase(guildId, "서버", player,
                List.of(LottoNumbers.parse(numbers, CONFIG)));
        assertTrue(done.ok(), done.status().name());
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT MAX(id) FROM lotto_tickets")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private LottoTicket ticketAfterDraw(long ticketId) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT round_id FROM lotto_tickets WHERE id = " + ticketId)) {
            rs.next();
            return new LottoRepository().findTickets(connection, rs.getLong(1)).stream()
                    .filter(t -> t.id() == ticketId).findFirst().orElseThrow();
        }
    }

    private Integer bonusOf(long ticketId) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT bonus_number FROM lotto_tickets WHERE id = " + ticketId)) {
            rs.next();
            int value = rs.getInt(1);
            return rs.wasNull() ? null : value;
        }
    }

    private void fund(long guildId, RacePlayer player, long amount) throws SQLException {
        if (amount <= 0) {
            return;
        }
        databaseManager.executeInTransaction(connection -> {
            new UserRepository().ensureGuildAndUser(connection, guildId, "서버", player.userId(),
                    player.username(), player.displayName());
            return economy.credit(connection, guildId, player.userId(), amount, "TEST");
        });
    }

    private long balance(long guildId, RacePlayer player) throws SQLException {
        return economy.getBalance(guildId, player.userId());
    }

    private String lastTransaction(long guildId, RacePlayer player) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT transaction_type, reason, amount, balance_after "
                     + "FROM wallet_transactions WHERE guild_id = " + guildId + " AND user_id = " + player.userId()
                     + " ORDER BY id DESC LIMIT 1")) {
            rs.next();
            return rs.getString(1) + " " + rs.getString(2) + " " + rs.getLong(3) + " -> " + rs.getLong(4);
        }
    }

    private static LottoTicket ticket(List<Integer> numbers, int bonus) {
        return new LottoTicket(1, 1, 1, 1, new LottoNumbers(numbers), -1, 0, 0, false, bonus, false);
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
