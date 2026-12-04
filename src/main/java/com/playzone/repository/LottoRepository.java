package com.playzone.repository;

import com.playzone.model.LottoNumbers;
import com.playzone.model.LottoRound;
import com.playzone.model.LottoTicket;
import com.playzone.service.LottoConfig;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/**
 * 주간 로또 회차(lotto_rounds), 티켓(lotto_tickets), 설정(lotto_settings)을 저장하고 읽는 클래스.
 *
 * 호출한 쪽이 넘겨준 Connection을 사용하므로 그쪽의 트랜잭션에 함께 참여한다. 잔액은 다루지 않는다.
 */
public class LottoRepository {

    private static final String ROUND_COLUMNS = """
            id, guild_id, round_no, status, close_at, draw_at, winning_numbers, ticket_price,
            min_number, max_number, pick_count, max_tickets, prize_1, prize_2, prize_3, prize_4, prize_5
            """;

    // 판매 중인 회차가 이미 있으면 부분 유니크 인덱스 때문에 무시되고 아무 것도 돌려주지 않는다.
    private static final String INSERT_ROUND = """
            INSERT OR IGNORE INTO lotto_rounds
                (guild_id, round_no, status, close_at, draw_at, ticket_price, min_number, max_number,
                 pick_count, max_tickets, prize_1, prize_2, prize_3, prize_4, prize_5, created_at)
            VALUES (?, ?, 'OPEN', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            RETURNING id
            """;

    // 마감 검사와 1인 한도 검사와 삽입을 SQL 한 문장으로 처리한다. 같은 조합을 이미 샀으면 유니크 제약으로 무시된다.
    // 조건에 걸리면 0행이 삽입되고 아무 것도 돌려주지 않는다.
    private static final String INSERT_TICKET_IF_ALLOWED = """
            INSERT OR IGNORE INTO lotto_tickets (round_id, guild_id, user_id, numbers, purchased_at)
            SELECT r.id, r.guild_id, ?, ?, ?
            FROM lotto_rounds r
            WHERE r.id = ? AND r.status = 'OPEN' AND r.close_at > ?
              AND (SELECT COUNT(*) FROM lotto_tickets t WHERE t.round_id = r.id AND t.user_id = ?) < r.max_tickets
            RETURNING id
            """;

    private static final String TICKET_COLUMNS = """
            t.id, t.round_id, r.round_no, t.user_id, t.numbers, t.match_count, t.prize_rank, t.payout, t.paid,
            t.bonus_number, r.winning_numbers
            """;

    // ===== 회차 =====

    public OptionalLong insertRound(Connection connection, long guildId, int roundNo, long closeAt, long drawAt,
                                    LottoConfig config, long nowMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_ROUND)) {
            int i = 1;
            ps.setLong(i++, guildId);
            ps.setInt(i++, roundNo);
            ps.setLong(i++, closeAt);
            ps.setLong(i++, drawAt);
            ps.setLong(i++, config.ticketPrice());
            ps.setInt(i++, config.minNumber());
            ps.setInt(i++, config.maxNumber());
            ps.setInt(i++, config.pickCount());
            ps.setInt(i++, config.maxTicketsPerUser());
            for (int rank = 1; rank <= LottoConfig.RANKS; rank++) {
                ps.setLong(i++, config.prize(rank));
            }
            ps.setLong(i, nowMillis);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? OptionalLong.of(rs.getLong(1)) : OptionalLong.empty();
            }
        }
    }

    /** 이 서버의 다음 회차 번호 */
    public int nextRoundNo(Connection connection, long guildId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COALESCE(MAX(round_no), 0) + 1 FROM lotto_rounds WHERE guild_id = ?")) {
            ps.setLong(1, guildId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    public Optional<LottoRound> findOpen(Connection connection, long guildId) throws SQLException {
        return findRound(connection, "SELECT " + ROUND_COLUMNS
                + " FROM lotto_rounds WHERE guild_id = ? AND status = 'OPEN'", guildId);
    }

    public Optional<LottoRound> findById(Connection connection, long roundId) throws SQLException {
        return findRound(connection, "SELECT " + ROUND_COLUMNS + " FROM lotto_rounds WHERE id = ?", roundId);
    }

    /** 가장 최근에 추첨한 회차 */
    public Optional<LottoRound> findLatestDrawn(Connection connection, long guildId) throws SQLException {
        return findRound(connection, "SELECT " + ROUND_COLUMNS
                + " FROM lotto_rounds WHERE guild_id = ? AND status = 'DRAWN' ORDER BY round_no DESC LIMIT 1", guildId);
    }

    /** 추첨 시각이 지났는데 아직 판매 중인(추첨하지 않은) 회차 */
    public List<Long> findDueOpenIds(Connection connection, long nowMillis) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT id FROM lotto_rounds WHERE status = 'OPEN' AND draw_at <= ? ORDER BY id")) {
            ps.setLong(1, nowMillis);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    /** OPEN이고 추첨 시각이 지난 회차만 DRAWN으로 바꾸고 당첨 번호를 저장한다. 이미 바뀌었으면 false (한 번만) */
    public boolean markDrawn(Connection connection, long roundId, LottoNumbers winning, long nowMillis)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                UPDATE lotto_rounds SET status = 'DRAWN', winning_numbers = ?, drawn_at = ?
                WHERE id = ? AND status = 'OPEN' AND draw_at <= ?
                """)) {
            ps.setString(1, winning.key());
            ps.setLong(2, nowMillis);
            ps.setLong(3, roundId);
            ps.setLong(4, nowMillis);
            return ps.executeUpdate() == 1;
        }
    }

    /** 방금 DRAWN으로 바꾼 회차를 판매 0장(NO_SALES)으로 바꾼다. (같은 트랜잭션 안에서만 사용) */
    public void markNoSales(Connection connection, long roundId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE lotto_rounds SET status = 'NO_SALES', winning_numbers = NULL WHERE id = ? AND status = 'DRAWN'")) {
            ps.setLong(1, roundId);
            ps.executeUpdate();
        }
    }

    /** OPEN인 회차만 취소한다. 이미 끝났으면 false */
    public boolean markCanceled(Connection connection, long roundId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE lotto_rounds SET status = 'CANCELED' WHERE id = ? AND status = 'OPEN'")) {
            ps.setLong(1, roundId);
            return ps.executeUpdate() == 1;
        }
    }

    // ===== 티켓 =====

    public OptionalLong insertTicketIfAllowed(Connection connection, long roundId, long userId, LottoNumbers numbers,
                                              long nowMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_TICKET_IF_ALLOWED)) {
            ps.setLong(1, userId);
            ps.setString(2, numbers.key());
            ps.setLong(3, nowMillis);
            ps.setLong(4, roundId);
            ps.setLong(5, nowMillis);
            ps.setLong(6, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? OptionalLong.of(rs.getLong(1)) : OptionalLong.empty();
            }
        }
    }

    public int countUserTickets(Connection connection, long roundId, long userId) throws SQLException {
        return countInt(connection, "SELECT COUNT(*) FROM lotto_tickets WHERE round_id = ? AND user_id = ?",
                roundId, userId);
    }

    public int countTickets(Connection connection, long roundId) throws SQLException {
        return countInt(connection, "SELECT COUNT(*) FROM lotto_tickets WHERE round_id = ?", roundId);
    }

    /** 이 사용자가 이 회차에 이미 산 조합들 */
    public Set<String> userCombos(Connection connection, long roundId, long userId) throws SQLException {
        Set<String> keys = new HashSet<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT numbers FROM lotto_tickets WHERE round_id = ? AND user_id = ?")) {
            ps.setLong(1, roundId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    keys.add(rs.getString(1));
                }
            }
        }
        return keys;
    }

    public List<LottoTicket> findTickets(Connection connection, long roundId) throws SQLException {
        return readTickets(connection, "SELECT " + TICKET_COLUMNS
                + " FROM lotto_tickets t JOIN lotto_rounds r ON r.id = t.round_id WHERE t.round_id = ? ORDER BY t.id",
                roundId);
    }

    public List<LottoTicket> findUserTickets(Connection connection, long roundId, long userId) throws SQLException {
        return readTickets(connection, "SELECT " + TICKET_COLUMNS
                + " FROM lotto_tickets t JOIN lotto_rounds r ON r.id = t.round_id"
                + " WHERE t.round_id = ? AND t.user_id = ? ORDER BY t.id", roundId, userId);
    }

    /** 지난 회차에서 당첨된 티켓 (최근 순) */
    public List<LottoTicket> findUserWinningTickets(Connection connection, long guildId, long userId, int limit)
            throws SQLException {
        return readTickets(connection, "SELECT " + TICKET_COLUMNS
                + " FROM lotto_tickets t JOIN lotto_rounds r ON r.id = t.round_id"
                + " WHERE t.guild_id = ? AND t.user_id = ? AND t.prize_rank > 0 AND r.status = 'DRAWN'"
                + " ORDER BY r.round_no DESC, t.id LIMIT ?", guildId, userId, limit);
    }

    /** 추첨 결과를 티켓에 기록한다. */
    public void updateTicketResult(Connection connection, long ticketId, int matchCount, int rank, long payout)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE lotto_tickets SET match_count = ?, prize_rank = ?, payout = ?, paid = ? WHERE id = ?")) {
            ps.setInt(1, matchCount);
            ps.setInt(2, rank);
            ps.setLong(3, payout);
            ps.setInt(4, payout > 0 ? 1 : 0);
            ps.setLong(5, ticketId);
            ps.executeUpdate();
        }
    }

    /** {누적 구매액(취소 회차 제외), 누적 당첨금} */
    public long[] userTotals(Connection connection, long guildId, long userId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT COALESCE(SUM(CASE WHEN r.status <> 'CANCELED' THEN r.ticket_price ELSE 0 END), 0),
                       COALESCE(SUM(t.payout), 0)
                FROM lotto_tickets t JOIN lotto_rounds r ON r.id = t.round_id
                WHERE t.guild_id = ? AND t.user_id = ?
                """)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new long[]{rs.getLong(1), rs.getLong(2)};
            }
        }
    }

    /** 등수별 당첨 티켓 수. 인덱스 1~5 사용 */
    public long[] rankCounts(Connection connection, long roundId) throws SQLException {
        long[] counts = new long[LottoConfig.RANKS + 1];
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT prize_rank, COUNT(*) FROM lotto_tickets WHERE round_id = ? AND prize_rank > 0 GROUP BY prize_rank")) {
            ps.setLong(1, roundId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    counts[rs.getInt(1)] = rs.getLong(2);
                }
            }
        }
        return counts;
    }

    /** 이 등수에 당첨된 사용자 이름 (중복 제거) */
    public List<String> winnerNames(Connection connection, long roundId, int rank) throws SQLException {
        List<String> names = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT DISTINCT COALESCE(u.display_name, u.username)
                FROM lotto_tickets t JOIN users u ON u.guild_id = t.guild_id AND u.user_id = t.user_id
                WHERE t.round_id = ? AND t.prize_rank = ? ORDER BY 1
                """)) {
            ps.setLong(1, roundId);
            ps.setInt(2, rank);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        }
        return names;
    }

    /** 이 회차 티켓에 산 로또 보너스 번호의 사용자별 금액 합계 (회차 취소 환불용) */
    public Map<Long, Long> bonusSpendByUser(Connection connection, long roundId) throws SQLException {
        Map<Long, Long> sums = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT p.user_id, SUM(p.price) FROM shop_purchases p
                JOIN lotto_tickets t ON t.id = p.target_ticket_id
                WHERE t.round_id = ? AND p.item_code = 'LOTTO_BONUS'
                GROUP BY p.user_id ORDER BY p.user_id
                """)) {
            ps.setLong(1, roundId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    sums.put(rs.getLong(1), rs.getLong(2));
                }
            }
        }
        return sums;
    }

    // ===== 설정 =====

    public OptionalLong findAnnounceChannel(Connection connection, long guildId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT announce_channel_id FROM lotto_settings WHERE guild_id = ?")) {
            ps.setLong(1, guildId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return OptionalLong.empty();
                }
                long id = rs.getLong(1);
                return rs.wasNull() ? OptionalLong.empty() : OptionalLong.of(id);
            }
        }
    }

    public void saveAnnounceChannel(Connection connection, long guildId, long channelId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                INSERT INTO lotto_settings (guild_id, announce_channel_id) VALUES (?, ?)
                ON CONFLICT (guild_id) DO UPDATE SET
                    announce_channel_id = excluded.announce_channel_id, updated_at = CURRENT_TIMESTAMP
                """)) {
            ps.setLong(1, guildId);
            ps.setLong(2, channelId);
            ps.executeUpdate();
        }
    }

    // ===== 내부 =====

    private static Optional<LottoRound> findRound(Connection connection, String sql, long param) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                List<Long> prizes = new ArrayList<>();
                for (int rank = 1; rank <= LottoConfig.RANKS; rank++) {
                    prizes.add(rs.getLong("prize_" + rank));
                }
                LottoConfig config = new LottoConfig(rs.getLong("ticket_price"), rs.getInt("min_number"),
                        rs.getInt("max_number"), rs.getInt("pick_count"), rs.getInt("max_tickets"), prizes);
                String winning = rs.getString("winning_numbers");
                return Optional.of(new LottoRound(rs.getLong("id"), rs.getLong("guild_id"), rs.getInt("round_no"),
                        LottoRound.Status.valueOf(rs.getString("status")), rs.getLong("close_at"),
                        rs.getLong("draw_at"), winning == null ? null : LottoNumbers.fromKey(winning), config));
            }
        }
    }

    private static List<LottoTicket> readTickets(Connection connection, String sql, long... params)
            throws SQLException {
        List<LottoTicket> tickets = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setLong(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int match = rs.getInt("match_count");
                    if (rs.wasNull()) {
                        match = -1;
                    }
                    int bonus = rs.getInt("bonus_number");   // NULL이면 0
                    String winning = rs.getString("winning_numbers");
                    boolean bonusMatched = bonus > 0 && winning != null
                            && LottoNumbers.fromKey(winning).numbers().contains(bonus);
                    tickets.add(new LottoTicket(rs.getLong("id"), rs.getLong("round_id"), rs.getInt("round_no"),
                            rs.getLong("user_id"), LottoNumbers.fromKey(rs.getString("numbers")), match,
                            rs.getInt("prize_rank"), rs.getLong("payout"), rs.getInt("paid") == 1, bonus,
                            bonusMatched));
                }
            }
        }
        return tickets;
    }

    private static int countInt(Connection connection, String sql, long... params) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setLong(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }
}
