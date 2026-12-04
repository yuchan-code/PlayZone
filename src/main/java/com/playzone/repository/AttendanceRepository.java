package com.playzone.repository;

import com.playzone.database.DatabaseManager;
import com.playzone.model.AttendanceRankEntry;
import com.playzone.model.AttendanceSummary;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 출석 데이터를 SQLite에 저장하고 조회하는 클래스.
 *
 * SQL 처리만 담당하고, 출석 규칙(오늘 날짜 계산 등)은 AttendanceService가 맡는다.
 * 모든 조회와 저장은 guild_id 조건을 포함하므로 서버 간 데이터가 섞이지 않는다.
 */
public class AttendanceRepository {

    // UNIQUE (guild_id, user_id, attendance_date) 제약이 중복을 막는다.
    // 이미 있으면 에러 대신 "아무 것도 하지 않음"으로 처리하고, 변경된 행이 0개로 돌아온다.
    private static final String INSERT_ATTENDANCE = """
            INSERT INTO attendance_records (guild_id, user_id, attendance_date) VALUES (?, ?, ?)
            ON CONFLICT (guild_id, user_id, attendance_date) DO NOTHING
            """;

    private static final String COUNT_ATTENDANCE = """
            SELECT COUNT(*) FROM attendance_records WHERE guild_id = ? AND user_id = ?
            """;

    private static final String SELECT_SUMMARY = """
            SELECT COUNT(*)             AS total,
                   MIN(attendance_date) AS first_date,
                   MAX(attendance_date) AS last_date
            FROM attendance_records
            WHERE guild_id = ? AND user_id = ?
            """;

    // 순위 규칙: 누적 출석 횟수가 많을수록 앞이고, 횟수가 같으면 같은 순위(예: 1, 1, 3)이다.
    // 같은 순위 안의 표시 순서는 최초 출석일이 빠른 사용자 -> 사용자 ID 순으로 고정한다.
    private static final String SELECT_RANKING = """
            SELECT RANK() OVER (ORDER BY COUNT(*) DESC)      AS rnk,
                   a.user_id                                 AS user_id,
                   COALESCE(u.display_name, u.username)      AS name,
                   COUNT(*)                                  AS total
            FROM attendance_records a
            JOIN users u ON u.guild_id = a.guild_id AND u.user_id = a.user_id
            WHERE a.guild_id = ?
            GROUP BY a.user_id, u.display_name, u.username
            ORDER BY rnk, MIN(a.attendance_date), a.user_id
            LIMIT ?
            """;

    // 연속 출석 계산용: 출석한 날짜를 최신순으로 가져온다. (UNIQUE 인덱스로 조회된다)
    private static final String SELECT_ATTENDANCE_DATES = """
            SELECT attendance_date
            FROM attendance_records
            WHERE guild_id = ? AND user_id = ?
            ORDER BY attendance_date DESC
            """;

    private final DatabaseManager databaseManager;
    private final UserRepository userRepository = new UserRepository();

    public AttendanceRepository(DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /**
     * 출석을 기록한다. 서버와 사용자 정보도 함께 저장하며, 전체가 하나의 트랜잭션이다.
     *
     * @return 이번에 새로 기록되었으면 true, 같은 날짜의 출석이 이미 있어서 기록하지 않았으면 false
     * @throws SQLException DB 오류 (이 경우 저장된 내용은 모두 취소된다)
     */
    public boolean recordAttendance(long guildId, String guildName,
                                    long userId, String username, String displayName,
                                    LocalDate attendanceDate) throws SQLException {
        return databaseManager.executeInTransaction(connection -> recordAttendance(
                connection, guildId, guildName, userId, username, displayName, attendanceDate));
    }

    /**
     * 출석을 기록한다. 호출한 쪽의 트랜잭션 안에서 실행된다.
     * (출석 기록과 보상 지급처럼 여러 저장 작업을 하나로 묶을 때 사용한다)
     *
     * @return 이번에 새로 기록되었으면 true, 같은 날짜의 출석이 이미 있어서 기록하지 않았으면 false
     */
    public boolean recordAttendance(Connection connection, long guildId, String guildName,
                                    long userId, String username, String displayName,
                                    LocalDate attendanceDate) throws SQLException {
        userRepository.ensureGuildAndUser(
                connection, guildId, guildName, userId, username, displayName);
        return insertAttendance(connection, guildId, userId, attendanceDate);
    }

    /** 이 서버에서 해당 사용자의 누적 출석 횟수 */
    public long countAttendance(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(COUNT_ATTENDANCE)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    /** 이 서버에서 해당 사용자의 출석 요약. 출석 기록이 없으면 비어 있다. */
    public Optional<AttendanceSummary> findSummary(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(SELECT_SUMMARY)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getLong("total") == 0) {
                    return Optional.empty();
                }
                return Optional.of(new AttendanceSummary(
                        rs.getLong("total"),
                        LocalDate.parse(rs.getString("first_date")),
                        LocalDate.parse(rs.getString("last_date"))));
            }
        }
    }

    /** 이 서버의 누적 출석 랭킹. 최대 limit줄을 순위순으로 반환한다. */
    public List<AttendanceRankEntry> findRanking(long guildId, int limit) throws SQLException {
        List<AttendanceRankEntry> entries = new ArrayList<>();
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(SELECT_RANKING)) {
            ps.setLong(1, guildId);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    entries.add(new AttendanceRankEntry(
                            rs.getInt("rnk"),
                            rs.getLong("user_id"),
                            rs.getString("name"),
                            rs.getLong("total")));
                }
            }
        }
        return entries;
    }

    /** 이 서버에서 해당 사용자가 출석한 날짜 목록. 최신 날짜가 먼저 온다. */
    public List<LocalDate> findAttendanceDatesDescending(long guildId, long userId)
            throws SQLException {
        List<LocalDate> dates = new ArrayList<>();
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(SELECT_ATTENDANCE_DATES)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    dates.add(LocalDate.parse(rs.getString("attendance_date")));
                }
            }
        }
        return dates;
    }

    // ----- 같은 트랜잭션 안에서 실행되는 내부 메서드 -----

    private boolean insertAttendance(Connection connection, long guildId, long userId,
                                     LocalDate attendanceDate) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_ATTENDANCE)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setString(3, attendanceDate.toString());
            return ps.executeUpdate() == 1;
        }
    }
}
