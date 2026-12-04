package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.RacePlayer;
import com.playzone.repository.AttendanceRepository;
import com.playzone.repository.TransferRepository;
import com.playzone.repository.UserRepository;
import com.playzone.repository.WalletRepository;
import com.playzone.service.TransferService.Check;
import com.playzone.service.TransferService.Status;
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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 유저 간 송금의 수수료, 잔액, 자격, 한도, 동시성, 보존 법칙, 롤백, 서버별 분리를 임시 DB로 검증한다. */
class TransferServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final RacePlayer SENDER = new RacePlayer(1L, "sender", "보내는사람");
    private static final RacePlayer R1 = new RacePlayer(2L, "r1", "받는사람1");
    private static final RacePlayer R2 = new RacePlayer(3L, "r2", "받는사람2");
    private static final RacePlayer R3 = new RacePlayer(4L, "r3", "받는사람3");

    /** 기본 정책에서 간격만 0으로 둔 정책 (한도 테스트용) */
    private static final TransferPolicy NO_INTERVAL = new TransferPolicy(1_000, 10, 100, 5, 2, Duration.ZERO, 3);

    @TempDir
    Path tempDir;

    private Path dbFile;
    private DatabaseManager databaseManager;
    private EconomyService economy;
    private MutableClock clock;

    @BeforeEach
    void setUp() throws Exception {
        dbFile = tempDir.resolve("test.db");
        databaseManager = new DatabaseManager(dbFile);
        new DatabaseInitializer(databaseManager).initialize();
        economy = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        // 한국 시간 2026-11-30 12:00:00
        clock = new MutableClock(Instant.parse("2026-11-30T03:00:00Z"));
    }

    // ===== 수수료 =====

    @Test
    void 수수료는_10퍼센트_올림이고_최소_100원이다() {
        TransferPolicy policy = TransferPolicy.DEFAULT;
        assertEquals(100, policy.fee(1_000));
        assertEquals(101, policy.fee(1_001));       // 100.1 → 올림
        assertEquals(1_000, policy.fee(10_000));
        assertEquals(11_000, policy.totalCost(10_000));
        assertEquals(100_000_000_000L, policy.fee(1_000_000_000_000L));   // 상한 없음
        TransferPolicy smallMin = new TransferPolicy(1, 10, 100, 5, 2, Duration.ZERO, 0);
        assertEquals(100, smallMin.fee(50));        // 5원이지만 최소 100원
        assertEquals(100, smallMin.fee(999));       // 99.9 → 100
    }

    @Test
    void 천원_미만은_거부되고_아무것도_바뀌지_않는다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 50_000, NO_INTERVAL);

        for (long amount : new long[]{999, 1, 0, -1_000}) {
            assertEquals(Status.AMOUNT_TOO_LOW, send(service, GUILD_A, R1, amount).status(), "amount " + amount);
        }
        assertEquals(50_000, balance(GUILD_A, SENDER));
        assertEquals(0, count("wallet_transfers"));
    }

    @Test
    void 금액_상한은_없고_보유_범위_안의_큰_금액도_보낼_수_있다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 1_100_000_000_000L, NO_INTERVAL);

        Check done = send(service, GUILD_A, R1, 1_000_000_000_000L);

        assertEquals(Status.OK, done.status());
        assertEquals(0, balance(GUILD_A, SENDER));
        assertEquals(1_000_000_000_000L, balance(GUILD_A, R1));
    }

    @Test
    void 만원을_보내면_받는_사람은_만원을_받고_보내는_사람은_만천원이_차감된다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 50_000, NO_INTERVAL);

        Check done = send(service, GUILD_A, R1, 10_000);

        assertEquals(Status.OK, done.status());
        assertEquals(1_000, done.fee());
        assertEquals(11_000, done.total());
        assertEquals(39_000, done.balance());
        assertEquals(4, done.remainingToday());
        assertEquals(39_000, balance(GUILD_A, SENDER));
        assertEquals(10_000, balance(GUILD_A, R1));
    }

    // ===== 잔액 =====

    @Test
    void 잔액이_송금액과_수수료의_합과_정확히_같으면_성공하고_1원_부족하면_실패한다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 10_999, NO_INTERVAL);

        Check fail = send(service, GUILD_A, R1, 10_000);
        assertEquals(Status.INSUFFICIENT_FUNDS, fail.status());
        assertEquals(Status.INSUFFICIENT_FUNDS, service.preview(GUILD_A, SENDER.userId(), R1.userId(), false, 10_000).status());
        assertEquals(10_999, balance(GUILD_A, SENDER));
        assertEquals(0, balance(GUILD_A, R1));
        assertEquals(0, count("wallet_transfers"));
        assertEquals(5, fail.remainingToday());   // 실패는 횟수를 소모하지 않는다

        fund(GUILD_A, SENDER, 1);
        assertEquals(Status.OK, send(service, GUILD_A, R1, 10_000).status());
        assertEquals(0, balance(GUILD_A, SENDER));   // 음수가 되지 않는다
    }

    // ===== 자격 (출석) =====

    @Test
    void 출석_2일은_거부되고_3일이면_허용된다() throws Exception {
        TransferService service = service(NO_INTERVAL);
        fund(GUILD_A, SENDER, 50_000);
        attend(GUILD_A, SENDER, "2026-11-01", "2026-11-02");

        Check notYet = send(service, GUILD_A, R1, 1_000);
        assertEquals(Status.NOT_ELIGIBLE, notYet.status());
        assertEquals(2, notYet.attendanceDays());

        attend(GUILD_A, SENDER, "2026-11-03");
        assertEquals(Status.OK, send(service, GUILD_A, R1, 1_000).status());
    }

    @Test
    void 같은_날_중복_출석은_1회이고_다른_서버_출석은_인정하지_않는다() throws Exception {
        TransferService service = service(NO_INTERVAL);
        fund(GUILD_A, SENDER, 50_000);
        attend(GUILD_A, SENDER, "2026-11-01", "2026-11-02", "2026-11-02");   // 같은 날 두 번
        attend(GUILD_B, SENDER, "2026-11-03", "2026-11-04", "2026-11-05");   // 다른 서버

        Check check = service.preview(GUILD_A, SENDER.userId(), R1.userId(), false, 1_000);

        assertEquals(Status.NOT_ELIGIBLE, check.status());
        assertEquals(2, check.attendanceDays());
    }

    @Test
    void 받는_사람은_출석_기록도_사용자_정보도_없어도_받을_수_있다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 50_000, NO_INTERVAL);

        assertEquals(Status.OK, send(service, GUILD_A, R3, 5_000).status());   // R3는 users 행도 없다
        assertEquals(5_000, balance(GUILD_A, R3));
    }

    // ===== 대상 =====

    @Test
    void 자기_자신과_봇에게는_보낼_수_없다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 50_000, NO_INTERVAL);

        assertEquals(Status.SELF, send(service, GUILD_A, SENDER, 1_000).status());
        assertEquals(Status.BOT, service.transfer(GUILD_A, "서버", SENDER, R1, true, 1_000).status());
        assertEquals(Status.BOT, service.preview(GUILD_A, SENDER.userId(), R1.userId(), true, 1_000).status());
        assertEquals(50_000, balance(GUILD_A, SENDER));
        assertEquals(0, count("wallet_transfers"));
    }

    // ===== 한도 =====

    @Test
    void 하루_5회를_넘으면_거부되고_한국_시간_자정에_초기화된다() throws Exception {
        clock.set(Instant.parse("2026-11-30T14:59:00Z"));   // 한국 시간 23:59:00
        TransferService service = eligibleSender(GUILD_A, 100_000, NO_INTERVAL);
        RacePlayer[] targets = {R1, R1, R2, R2, R3};
        for (RacePlayer target : targets) {
            assertEquals(Status.OK, send(service, GUILD_A, target, 1_000).status());
        }
        clock.set(Instant.parse("2026-11-30T14:59:59Z"));   // 23:59:59
        Check sixth = send(service, GUILD_A, new RacePlayer(9L, "r9", "r9"), 1_000);
        assertEquals(Status.DAILY_LIMIT, sixth.status());
        assertEquals(0, sixth.remainingToday());

        clock.set(Instant.parse("2026-11-30T15:00:00Z"));   // 다음 날 00:00:00
        Check nextDay = send(service, GUILD_A, R1, 1_000);
        assertEquals(Status.OK, nextDay.status());
        assertEquals(4, nextDay.remainingToday());
    }

    @Test
    void 같은_상대에게는_하루_2회까지이다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 100_000, NO_INTERVAL);

        assertEquals(Status.OK, send(service, GUILD_A, R1, 1_000).status());
        assertEquals(Status.OK, send(service, GUILD_A, R1, 1_000).status());
        assertEquals(Status.RECIPIENT_LIMIT, send(service, GUILD_A, R1, 1_000).status());
        assertEquals(Status.OK, send(service, GUILD_A, R2, 1_000).status());   // 다른 상대는 가능
    }

    @Test
    void 송금_간격은_1분이다_59초는_거부되고_60초는_허용된다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 100_000, TransferPolicy.DEFAULT);

        assertEquals(Status.OK, send(service, GUILD_A, R1, 1_000).status());
        clock.advance(Duration.ofSeconds(59));
        Check tooSoon = send(service, GUILD_A, R2, 1_000);
        assertEquals(Status.TOO_SOON, tooSoon.status());
        assertEquals(1_000, tooSoon.waitMillis());
        clock.advance(Duration.ofSeconds(1));
        assertEquals(Status.OK, send(service, GUILD_A, R2, 1_000).status());
    }

    @Test
    void 실패한_송금은_횟수를_소모하지_않는다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 5_500, NO_INTERVAL);

        for (int i = 0; i < 10; i++) {
            send(service, GUILD_A, R1, 10_000);   // 잔액 부족
        }
        assertEquals(0, count("wallet_transfers"));
        assertEquals(5, service.preview(GUILD_A, SENDER.userId(), R1.userId(), false, 1_000).remainingToday());
        assertEquals(Status.OK, send(service, GUILD_A, R1, 5_000).status());
    }

    // ===== 동시성 =====

    @Test
    void 동시에_20번_요청해도_정확히_5건만_성공한다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 1_000_000, NO_INTERVAL);
        List<RacePlayer> targets = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            targets.add(new RacePlayer(100 + i, "t" + i, "t" + i));
        }
        List<Callable<Check>> tasks = new ArrayList<>();
        for (RacePlayer target : targets) {
            tasks.add(() -> send(service, GUILD_A, target, 1_000));
        }

        List<Check> results = runConcurrently(tasks);

        assertEquals(5, results.stream().filter(Check::ok).count());
        assertEquals(15, results.stream().filter(r -> r.status() == Status.DAILY_LIMIT).count());
        assertEquals(5, count("wallet_transfers"));
        assertEquals(1_000_000 - 5 * 1_100, balance(GUILD_A, SENDER));
    }

    @Test
    void 같은_확인_버튼을_동시에_8번_눌러도_한_번만_꺼내진다() throws Exception {
        PendingTransfers pending = new PendingTransfers(clock);
        PendingTransfers.Pending created = pending.create(GUILD_A, "서버", SENDER, R1, 1_000);
        List<Callable<PendingTransfers.TakeStatus>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> pending.take(created.id(), SENDER.userId()).status());
        }

        List<PendingTransfers.TakeStatus> results = runConcurrently(tasks);

        assertEquals(1, results.stream().filter(s -> s == PendingTransfers.TakeStatus.TAKEN).count());
        assertEquals(7, results.stream().filter(s -> s == PendingTransfers.TakeStatus.NOT_FOUND).count());
    }

    @Test
    void 서로_다른_보내는_사람의_한도는_독립이다() throws Exception {
        TransferService service = service(NO_INTERVAL);
        List<Callable<Check>> tasks = new ArrayList<>();
        for (int s = 0; s < 4; s++) {
            RacePlayer sender = new RacePlayer(500 + s, "s" + s, "s" + s);
            fund(GUILD_A, sender, 100_000);
            attend(GUILD_A, sender, "2026-11-01", "2026-11-02", "2026-11-03");
            for (int i = 0; i < 5; i++) {
                RacePlayer target = new RacePlayer(600 + s * 10 + i, "x", "x");
                tasks.add(() -> service.transfer(GUILD_A, "서버", sender, target, false, 1_000));
            }
        }

        List<Check> results = runConcurrently(tasks);

        assertEquals(20, results.stream().filter(Check::ok).count());
    }

    // ===== 보존 법칙, 거래 내역 =====

    @Test
    void 전체_재화의_감소량은_수수료_합계와_같다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 100_000, NO_INTERVAL);
        fund(GUILD_A, R1, 30_000);
        attend(GUILD_A, R1, "2026-11-01", "2026-11-02", "2026-11-03");
        long before = totalBalance(GUILD_A);

        send(service, GUILD_A, R1, 12_345);
        send(service, GUILD_A, R2, 1_001);
        service.transfer(GUILD_A, "서버", R1, R2, false, 7_000);
        send(service, GUILD_A, R2, 999_999);   // 잔액 부족 (실패)

        assertEquals(before - sumFees(GUILD_A), totalBalance(GUILD_A));
        assertEquals(1_235 + 101 + 700, sumFees(GUILD_A));
    }

    @Test
    void 거래_내역에_사유와_금액과_직후_잔액이_기록된다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 50_000, NO_INTERVAL);

        send(service, GUILD_A, R1, 10_000);

        assertEquals(List.of("EARN TEST 50000 -> 50000", "SPEND TRANSFER_SEND 10000 -> 40000",
                "SPEND TRANSFER_FEE 1000 -> 39000"), transactions(GUILD_A, SENDER));
        assertEquals(List.of("EARN TRANSFER_RECEIVE 10000 -> 10000"), transactions(GUILD_A, R1));
    }

    // ===== 오류와 롤백 =====

    @Test
    void 지급이_실패하면_차감과_기록과_횟수가_모두_원상복구된다() throws Exception {
        eligibleSender(GUILD_A, 50_000, NO_INTERVAL);
        TransferService broken = service(NO_INTERVAL, new EconomyService(new WalletRepository(databaseManager), databaseManager) {
            @Override
            public long credit(Connection connection, long guildId, long userId, long amount, String reason)
                    throws SQLException {
                if (TransferService.RECEIVE_REASON.equals(reason)) {
                    throw new SQLException("테스트용 지급 실패");
                }
                return super.credit(connection, guildId, userId, amount, reason);
            }
        });

        assertThrows(SQLException.class, () -> broken.transfer(GUILD_A, "서버", SENDER, R1, false, 10_000));

        assertEquals(50_000, balance(GUILD_A, SENDER));
        assertEquals(0, balance(GUILD_A, R1));
        assertEquals(0, count("wallet_transfers"));
        assertEquals(0, countWhere("wallet_transactions", "reason LIKE 'TRANSFER_%'"));
    }

    @Test
    void 수수료_차감이_실패하면_전체가_취소된다() throws Exception {
        eligibleSender(GUILD_A, 50_000, NO_INTERVAL);
        TransferService broken = service(NO_INTERVAL, new EconomyService(new WalletRepository(databaseManager), databaseManager) {
            @Override
            public OptionalLong spend(Connection connection, long guildId, long userId, long amount, String reason)
                    throws SQLException {
                if (TransferService.FEE_REASON.equals(reason)) {
                    throw new SQLException("테스트용 수수료 차감 실패");
                }
                return super.spend(connection, guildId, userId, amount, reason);
            }
        });

        assertThrows(SQLException.class, () -> broken.transfer(GUILD_A, "서버", SENDER, R1, false, 10_000));

        assertEquals(50_000, balance(GUILD_A, SENDER));
        assertEquals(0, balance(GUILD_A, R1));
        assertEquals(0, count("wallet_transfers"));
    }

    // ===== 서버별 분리, 재시작 =====

    @Test
    void 서버_A의_송금은_서버_B의_잔액과_횟수와_자격에_영향이_없다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 100_000, NO_INTERVAL);
        fund(GUILD_B, SENDER, 100_000);
        for (int i = 0; i < 5; i++) {
            send(service, GUILD_A, new RacePlayer(700 + i, "y", "y"), 1_000);
        }

        Check inB = service.preview(GUILD_B, SENDER.userId(), R1.userId(), false, 1_000);

        assertEquals(Status.NOT_ELIGIBLE, inB.status());   // B 서버에는 출석이 없다
        assertEquals(5, inB.remainingToday());
        assertEquals(100_000, balance(GUILD_B, SENDER));
        attend(GUILD_B, SENDER, "2026-11-01", "2026-11-02", "2026-11-03");
        assertEquals(Status.OK, send(service, GUILD_B, R1, 1_000).status());
    }

    @Test
    void 봇을_재시작해도_오늘_횟수가_유지된다() throws Exception {
        TransferService service = eligibleSender(GUILD_A, 100_000, NO_INTERVAL);
        for (int i = 0; i < 3; i++) {
            send(service, GUILD_A, new RacePlayer(800 + i, "z", "z"), 1_000);
        }

        DatabaseManager restarted = new DatabaseManager(dbFile);
        new DatabaseInitializer(restarted).initialize();
        TransferService again = new TransferService(NO_INTERVAL, new TransferRepository(),
                new AttendanceRepository(restarted), new UserRepository(),
                new EconomyService(new WalletRepository(restarted), restarted), restarted, clock);

        assertEquals(2, again.preview(GUILD_A, SENDER.userId(), R1.userId(), false, 1_000).remainingToday());
    }

    @Test
    void DB도_자기_자신에게_보내는_기록과_잘못된_금액을_허용하지_않는다() throws Exception {
        eligibleSender(GUILD_A, 1_000, NO_INTERVAL);
        assertThrows(SQLException.class, () -> execute("INSERT INTO wallet_transfers (guild_id, sender_id, "
                + "recipient_id, amount, fee, transfer_date, created_at) VALUES (" + GUILD_A + ", 1, 1, 1000, 100, '2026-11-30', 0)"));
        assertThrows(SQLException.class, () -> execute("INSERT INTO wallet_transfers (guild_id, sender_id, "
                + "recipient_id, amount, fee, transfer_date, created_at) VALUES (" + GUILD_A + ", 1, 2, 0, 100, '2026-11-30', 0)"));
    }

    // ===== 도우미 =====

    private TransferService service(TransferPolicy policy) {
        return service(policy, economy);
    }

    private TransferService service(TransferPolicy policy, EconomyService economyService) {
        return new TransferService(policy, new TransferRepository(), new AttendanceRepository(databaseManager),
                new UserRepository(), economyService, databaseManager, clock);
    }

    /** 출석 3일과 잔액을 갖춘 보내는 사람을 만들고 서비스를 돌려준다. */
    private TransferService eligibleSender(long guildId, long balance, TransferPolicy policy) throws SQLException {
        fund(guildId, SENDER, balance);
        attend(guildId, SENDER, "2026-11-01", "2026-11-02", "2026-11-03");
        return service(policy);
    }

    private Check send(TransferService service, long guildId, RacePlayer recipient, long amount) throws SQLException {
        return service.transfer(guildId, "서버", SENDER, recipient, false, amount);
    }

    private void fund(long guildId, RacePlayer player, long amount) throws SQLException {
        databaseManager.executeInTransaction(connection -> {
            new UserRepository().ensureGuildAndUser(connection, guildId, "서버", player.userId(),
                    player.username(), player.displayName());
            return economy.credit(connection, guildId, player.userId(), amount, "TEST");
        });
    }

    /** 기존 출석 기록을 흉내 내 직접 넣는다. 같은 날짜는 UNIQUE 제약 때문에 한 번만 남는다. */
    private void attend(long guildId, RacePlayer player, String... dates) throws SQLException {
        databaseManager.executeInTransaction(connection -> {
            new UserRepository().ensureGuildAndUser(connection, guildId, "서버", player.userId(),
                    player.username(), player.displayName());
            for (String date : dates) {
                try (PreparedStatement ps = connection.prepareStatement("INSERT OR IGNORE INTO attendance_records "
                        + "(guild_id, user_id, attendance_date) VALUES (?, ?, ?)")) {
                    ps.setLong(1, guildId);
                    ps.setLong(2, player.userId());
                    ps.setString(3, date);
                    ps.executeUpdate();
                }
            }
            return null;
        });
    }

    private long balance(long guildId, RacePlayer player) throws SQLException {
        return economy.getBalance(guildId, player.userId());
    }

    private long totalBalance(long guildId) throws SQLException {
        return queryLong("SELECT COALESCE(SUM(balance), 0) FROM wallets WHERE guild_id = " + guildId);
    }

    private long sumFees(long guildId) throws SQLException {
        return queryLong("SELECT COALESCE(SUM(fee), 0) FROM wallet_transfers WHERE guild_id = " + guildId);
    }

    private List<String> transactions(long guildId, RacePlayer player) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT transaction_type, reason, amount, balance_after "
                     + "FROM wallet_transactions WHERE guild_id = " + guildId + " AND user_id = " + player.userId()
                     + " ORDER BY id")) {
            while (rs.next()) {
                rows.add(rs.getString(1) + " " + rs.getString(2) + " " + rs.getLong(3) + " -> " + rs.getLong(4));
            }
        }
        return rows;
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private long queryLong(String sql) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private int count(String table) throws SQLException {
        return countWhere(table, "1 = 1");
    }

    private int countWhere(String table, String condition) throws SQLException {
        return (int) queryLong("SELECT COUNT(*) FROM " + table + " WHERE " + condition);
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

        void advance(Duration duration) {
            now = now.plus(duration);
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
            return new Clock() {
                @Override
                public ZoneId getZone() {
                    return zone;
                }

                @Override
                public Clock withZone(ZoneId other) {
                    return MutableClock.this.withZone(other);
                }

                @Override
                public Instant instant() {
                    return now;
                }
            };
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
