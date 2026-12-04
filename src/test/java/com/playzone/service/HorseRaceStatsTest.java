package com.playzone.service;

import com.playzone.RaceTestSupport;
import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.Horse;
import com.playzone.model.HorseRaceRankEntry;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RacePlayer;
import com.playzone.model.RaceType;
import com.playzone.repository.HorseRaceRepository;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 경주 유형별 전적, 유저 대결 기록, 랭킹, 기존 전적 이전을 임시 DB로 검증한다. */
class HorseRaceStatsTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;

    private static final RacePlayer MINSU = new RacePlayer(1L, "minsu", "민수");
    private static final RacePlayer JIMIN = new RacePlayer(2L, "jimin", "지민");
    private static final RacePlayer DOYUN = new RacePlayer(3L, "doyun", "도윤");
    private static final RacePlayer SEOYEON = new RacePlayer(4L, "seoyeon", "서연");

    @TempDir
    Path tempDir;

    private Path dbFile;
    private DatabaseManager databaseManager;
    private HorseRaceRepository repository;
    private HorseRaceService service;

    @BeforeEach
    void setUp() throws Exception {
        dbFile = tempDir.resolve("test.db");
        databaseManager = new DatabaseManager(dbFile);
        new DatabaseInitializer(databaseManager).initialize();
        repository = new HorseRaceRepository(databaseManager);
        service = new HorseRaceService(repository);
    }

    // ===== 유형별 전적 =====

    @Test
    void PlayZone_대결과_유저_대결_전적이_따로_저장된다() throws Exception {
        service.recordResult(GUILD_A, "서버A", MINSU.userId(), MINSU.username(), MINSU.displayName(),
                RaceTestSupport.match(Horse.WHITE, Horse.WHITE));
        service.recordResult(GUILD_A, "서버A", MINSU.userId(), MINSU.username(), MINSU.displayName(),
                RaceTestSupport.match(Horse.WHITE, Horse.BLACK));
        repository.recordDuelResult(GUILD_A, "서버A", MINSU, JIMIN);

        Map<RaceType, HorseRaceRecord> records = service.getRecordsByType(GUILD_A, MINSU.userId());

        assertEquals(new HorseRaceRecord(2, 1, 1), records.get(RaceType.VS_PLAYZONE));
        assertEquals(new HorseRaceRecord(1, 1, 0), records.get(RaceType.VS_USER));
        // 총 전적은 두 유형의 합계
        assertEquals(new HorseRaceRecord(3, 2, 1), service.getRecord(GUILD_A, MINSU.userId()));
    }

    @Test
    void 기록이_없는_유형은_0으로_조회된다() throws Exception {
        Map<RaceType, HorseRaceRecord> records = service.getRecordsByType(GUILD_A, MINSU.userId());

        assertEquals(HorseRaceRecord.empty(), records.get(RaceType.VS_PLAYZONE));
        assertEquals(HorseRaceRecord.empty(), records.get(RaceType.VS_USER));
        assertEquals(0, count("horse_race_stats"));   // 조회만으로 기록이 생기지 않는다
    }

    @Test
    void 유저_대결_결과는_승자와_패자_모두에게_기록된다() throws Exception {
        List<HorseRaceRecord> updated = repository.recordDuelResult(GUILD_A, "서버A", MINSU, JIMIN);

        assertEquals(new HorseRaceRecord(1, 1, 0), updated.get(0));   // 승자
        assertEquals(new HorseRaceRecord(1, 0, 1), updated.get(1));   // 패자
        assertEquals(new HorseRaceRecord(1, 1, 0),
                service.getRecordsByType(GUILD_A, MINSU.userId()).get(RaceType.VS_USER));
        assertEquals(new HorseRaceRecord(1, 0, 1),
                service.getRecordsByType(GUILD_A, JIMIN.userId()).get(RaceType.VS_USER));
    }

    @Test
    void 유저_대결은_PlayZone_대결_전적에_영향을_주지_않는다() throws Exception {
        repository.recordDuelResult(GUILD_A, "서버A", MINSU, JIMIN);

        assertEquals(HorseRaceRecord.empty(),
                service.getRecordsByType(GUILD_A, MINSU.userId()).get(RaceType.VS_PLAYZONE));
        assertEquals(HorseRaceRecord.empty(),
                service.getRecordsByType(GUILD_A, JIMIN.userId()).get(RaceType.VS_PLAYZONE));
    }

    @Test
    void 서버가_다르면_유형별_전적도_분리된다() throws Exception {
        repository.recordDuelResult(GUILD_A, "서버A", MINSU, JIMIN);
        repository.recordDuelResult(GUILD_A, "서버A", MINSU, JIMIN);
        repository.recordDuelResult(GUILD_B, "서버B", JIMIN, MINSU);

        assertEquals(new HorseRaceRecord(2, 2, 0),
                service.getRecordsByType(GUILD_A, MINSU.userId()).get(RaceType.VS_USER));
        assertEquals(new HorseRaceRecord(1, 0, 1),
                service.getRecordsByType(GUILD_B, MINSU.userId()).get(RaceType.VS_USER));
    }

    @Test
    void 동시에_여러_유저_대결을_기록해도_승자와_패자_횟수가_맞는다() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return repository.recordDuelResult(GUILD_A, "서버A", MINSU, JIMIN);
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }

            assertEquals(new HorseRaceRecord(8, 8, 0),
                    service.getRecordsByType(GUILD_A, MINSU.userId()).get(RaceType.VS_USER));
            assertEquals(new HorseRaceRecord(8, 0, 8),
                    service.getRecordsByType(GUILD_A, JIMIN.userId()).get(RaceType.VS_USER));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 알_수_없는_경주_유형은_DB에_저장되지_않는다() throws Exception {
        repository.recordDuelResult(GUILD_A, "서버A", MINSU, JIMIN);

        assertThrows(SQLException.class, () -> {
            try (Connection connection = databaseManager.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.executeUpdate("UPDATE horse_race_stats SET race_type = 'OTHER'");
            }
        });
    }

    @Test
    void 경마는_지갑과_출석_기록을_바꾸지_않는다() throws Exception {
        repository.recordDuelResult(GUILD_A, "서버A", MINSU, JIMIN);
        service.recordResult(GUILD_A, "서버A", MINSU.userId(), MINSU.username(), MINSU.displayName(),
                RaceTestSupport.match(Horse.WHITE, Horse.WHITE));

        assertEquals(0, count("wallets"));
        assertEquals(0, count("wallet_transactions"));
        assertEquals(0, count("attendance_records"));
    }

    // ===== 랭킹 =====

    @Test
    void 랭킹은_승수가_많은_순이고_승수가_같으면_승률이_높은_순이다() throws Exception {
        // 민수: 3승 1패(75%), 지민: 3승 3패(50%), 도윤: 5승 0패(100%), 서연: 1승 0패
        record(MINSU, 3, 1);
        record(JIMIN, 3, 3);
        record(DOYUN, 5, 0);
        record(SEOYEON, 1, 0);

        List<HorseRaceRankEntry> ranking = service.getRanking(GUILD_A, null, 10);

        assertEquals(List.of(
                new HorseRaceRankEntry(1, DOYUN.userId(), "도윤", 5, 5, 0),
                new HorseRaceRankEntry(2, MINSU.userId(), "민수", 4, 3, 1),
                new HorseRaceRankEntry(3, JIMIN.userId(), "지민", 6, 3, 3),
                new HorseRaceRankEntry(4, SEOYEON.userId(), "서연", 1, 1, 0)),
                ranking);
    }

    @Test
    void 승수와_승률이_모두_같으면_같은_순위이고_다음_순위는_건너뛴다() throws Exception {
        record(MINSU, 3, 1);    // 3승 1패
        record(JIMIN, 3, 1);    // 3승 1패 (민수와 동점)
        record(DOYUN, 1, 0);

        List<HorseRaceRankEntry> ranking = service.getRanking(GUILD_A, null, 10);

        assertEquals(List.of(1, 1, 3),
                ranking.stream().map(HorseRaceRankEntry::rank).toList());
        // 같은 순위 안에서는 사용자 ID 순으로 고정된다.
        assertEquals(List.of(MINSU.userId(), JIMIN.userId(), DOYUN.userId()),
                ranking.stream().map(HorseRaceRankEntry::userId).toList());
    }

    @Test
    void 랭킹은_다른_서버의_기록을_포함하지_않는다() throws Exception {
        record(MINSU, 2, 0);
        for (int i = 0; i < 5; i++) {
            repository.recordDuelResult(GUILD_B, "서버B", JIMIN, DOYUN);
        }

        List<HorseRaceRankEntry> ranking = service.getRanking(GUILD_A, null, 10);

        assertEquals(1, ranking.size());
        assertEquals(MINSU.userId(), ranking.get(0).userId());
    }

    @Test
    void 유형을_지정하면_그_유형의_기록만_집계된다() throws Exception {
        // 민수: PlayZone 대결 3승 / 유저 대결 0승 2패, 지민: 유저 대결 2승
        record(MINSU, 3, 0);
        repository.recordDuelResult(GUILD_A, "서버A", JIMIN, MINSU);
        repository.recordDuelResult(GUILD_A, "서버A", JIMIN, MINSU);

        List<HorseRaceRankEntry> playzone = service.getRanking(GUILD_A, RaceType.VS_PLAYZONE, 10);
        List<HorseRaceRankEntry> user = service.getRanking(GUILD_A, RaceType.VS_USER, 10);
        List<HorseRaceRankEntry> all = service.getRanking(GUILD_A, null, 10);

        assertEquals(List.of(MINSU.userId()),
                playzone.stream().map(HorseRaceRankEntry::userId).toList());
        assertEquals(3, playzone.get(0).wins());

        assertEquals(JIMIN.userId(), user.get(0).userId());   // 유저 대결 1위는 지민
        assertEquals(2, user.get(0).wins());
        assertEquals(MINSU.userId(), user.get(1).userId());   // 민수는 0승 2패로 2위
        assertEquals(0, user.get(1).wins());

        // 전체 랭킹: 민수 3승 2패 → 3승, 지민 2승 → 민수가 1위
        assertEquals(MINSU.userId(), all.get(0).userId());
        assertEquals(new HorseRaceRankEntry(1, MINSU.userId(), "민수", 5, 3, 2), all.get(0));
    }

    @Test
    void 랭킹은_요청한_인원수까지만_반환한다() throws Exception {
        record(MINSU, 3, 0);
        record(JIMIN, 2, 0);
        record(DOYUN, 1, 0);

        assertEquals(2, service.getRanking(GUILD_A, null, 2).size());
        assertThrows(IllegalArgumentException.class, () -> service.getRanking(GUILD_A, null, 0));
    }

    @Test
    void 기록이_없으면_랭킹은_비어_있다() throws Exception {
        assertTrue(service.getRanking(GUILD_A, null, 10).isEmpty());
    }

    @Test
    void 랭킹_이름은_서버_표시_이름이_우선이다() throws Exception {
        repository.recordResult(GUILD_A, "서버A", new RacePlayer(9L, "realname", "서버닉네임"),
                RaceType.VS_PLAYZONE, true);

        assertEquals("서버닉네임", service.getRanking(GUILD_A, null, 10).get(0).name());
    }

    // ===== 기존 전적 이전 =====

    @Test
    void 기존_전적은_PlayZone_대결로_복사되고_기존_테이블은_그대로_남는다() throws Exception {
        insertLegacy(GUILD_A, MINSU.userId(), 3, 2, 1);
        insertLegacy(GUILD_A, JIMIN.userId(), 1, 1, 0);

        new DatabaseInitializer(databaseManager).initialize();   // 봇 시작 시 실행되는 초기화

        assertEquals(new HorseRaceRecord(3, 2, 1),
                service.getRecordsByType(GUILD_A, MINSU.userId()).get(RaceType.VS_PLAYZONE));
        assertEquals(new HorseRaceRecord(1, 1, 0),
                service.getRecordsByType(GUILD_A, JIMIN.userId()).get(RaceType.VS_PLAYZONE));
        assertEquals(HorseRaceRecord.empty(),
                service.getRecordsByType(GUILD_A, MINSU.userId()).get(RaceType.VS_USER));
        // 기존 테이블은 읽기만 했으므로 행과 값이 그대로여야 한다.
        assertEquals(2, count("horse_race_records"));
        assertEquals(new HorseRaceRecord(3, 2, 1), readLegacy(GUILD_A, MINSU.userId()));
        assertEquals(new HorseRaceRecord(1, 1, 0), readLegacy(GUILD_A, JIMIN.userId()));
    }

    @Test
    void 초기화를_여러_번_실행해도_전적이_중복되지_않는다() throws Exception {
        insertLegacy(GUILD_A, MINSU.userId(), 3, 2, 1);

        for (int i = 0; i < 4; i++) {
            new DatabaseInitializer(databaseManager).initialize();
        }

        assertEquals(1, count("horse_race_stats"));
        assertEquals(new HorseRaceRecord(3, 2, 1),
                service.getRecordsByType(GUILD_A, MINSU.userId()).get(RaceType.VS_PLAYZONE));
    }

    @Test
    void 이전_후_새로_쌓인_전적은_재시작해도_옛_값으로_덮어쓰이지_않는다() throws Exception {
        insertLegacy(GUILD_A, MINSU.userId(), 3, 2, 1);
        new DatabaseInitializer(databaseManager).initialize();

        // 이전 이후에 새 경주를 한다. (새 테이블에만 기록된다)
        service.recordResult(GUILD_A, "서버A", MINSU.userId(), MINSU.username(), MINSU.displayName(),
                RaceTestSupport.match(Horse.WHITE, Horse.WHITE));
        new DatabaseInitializer(databaseManager).initialize();   // 봇 재시작

        assertEquals(new HorseRaceRecord(4, 3, 1),
                service.getRecordsByType(GUILD_A, MINSU.userId()).get(RaceType.VS_PLAYZONE));
        assertEquals(new HorseRaceRecord(3, 2, 1), readLegacy(GUILD_A, MINSU.userId()));   // 기존 값은 불변
    }

    @Test
    void 새_테이블이_없던_예전_DB도_기존_전적을_보존하며_이전된다() throws Exception {
        insertLegacy(GUILD_A, MINSU.userId(), 3, 2, 1);
        // 예전 DB를 재현: 새 테이블이 없는 상태
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DROP TABLE horse_race_stats");
        }

        new DatabaseInitializer(databaseManager).initialize();

        assertEquals(new HorseRaceRecord(3, 2, 1),
                service.getRecordsByType(GUILD_A, MINSU.userId()).get(RaceType.VS_PLAYZONE));
        assertEquals(1, count("horse_race_records"));
    }

    @Test
    void 이전된_전적도_랭킹에_반영된다() throws Exception {
        insertLegacy(GUILD_A, MINSU.userId(), 3, 2, 1);
        new DatabaseInitializer(databaseManager).initialize();

        List<HorseRaceRankEntry> ranking = service.getRanking(GUILD_A, RaceType.VS_PLAYZONE, 10);

        assertEquals(new HorseRaceRankEntry(1, MINSU.userId(), "민수", 3, 2, 1), ranking.get(0));
    }

    // ===== 도우미 =====

    /** 해당 사용자의 PlayZone 대결 승패를 wins승 losses패로 만든다. */
    private void record(RacePlayer player, int wins, int losses) throws SQLException {
        for (int i = 0; i < wins; i++) {
            repository.recordResult(GUILD_A, "서버A", player, RaceType.VS_PLAYZONE, true);
        }
        for (int i = 0; i < losses; i++) {
            repository.recordResult(GUILD_A, "서버A", player, RaceType.VS_PLAYZONE, false);
        }
    }

    /** 유형 구분이 없던 시절의 테이블(horse_race_records)에 기존 전적을 넣는다. */
    private void insertLegacy(long guildId, long userId, int total, int wins, int losses)
            throws SQLException {
        databaseManager.executeInTransaction(connection -> {
            new UserRepository().ensureGuildAndUser(connection, guildId, "서버", userId,
                    "user" + userId, userId == MINSU.userId() ? "민수" : "닉네임" + userId);
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO horse_race_records (guild_id, user_id, total_races, wins, losses) "
                            + "VALUES (?, ?, ?, ?, ?)")) {
                ps.setLong(1, guildId);
                ps.setLong(2, userId);
                ps.setInt(3, total);
                ps.setInt(4, wins);
                ps.setInt(5, losses);
                ps.executeUpdate();
            }
            return null;
        });
    }

    private HorseRaceRecord readLegacy(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT total_races, wins, losses FROM horse_race_records "
                             + "WHERE guild_id = ? AND user_id = ?")) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new HorseRaceRecord(rs.getLong(1), rs.getLong(2), rs.getLong(3));
            }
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
}
