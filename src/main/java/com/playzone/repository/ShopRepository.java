package com.playzone.repository;

import com.playzone.model.LottoNumbers;
import com.playzone.model.LottoRound;
import com.playzone.model.LottoTicket;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 상점 구매 기록(shop_purchases)과 상점 상품이 바꾸는 값(로또 보너스 번호)을 저장하고 읽는 클래스.
 *
 * 호출한 쪽이 넘겨준 Connection을 사용하므로 그쪽의 트랜잭션에 함께 참여한다. 잔액은 다루지 않는다.
 */
public class ShopRepository {

    // 보너스 번호를 붙일 수 있는 조건을 모두 WHERE 절에 넣은 조건부 UPDATE.
    // 티켓 주인, 같은 서버, 아직 보너스 없음, 회차가 판매 중(OPEN)이고 마감 전일 때만 1행이 바뀐다.
    // 구매 트랜잭션의 첫 문장이라서 추첨(OPEN→DRAWN)과 DB 쓰기 잠금으로 직렬화된다.
    private static final String SET_BONUS_IF_ALLOWED = """
            UPDATE lotto_tickets SET bonus_number = ?
            WHERE id = ? AND user_id = ? AND guild_id = ? AND bonus_number IS NULL
              AND EXISTS (SELECT 1 FROM lotto_rounds r
                          WHERE r.id = lotto_tickets.round_id AND r.status = 'OPEN' AND r.close_at > ?)
            """;

    private static final String INSERT_PURCHASE = """
            INSERT INTO shop_purchases (guild_id, user_id, item_code, price, target_ticket_id, detail, purchased_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            RETURNING id
            """;

    // 이 서버에서 판매 중이고 마감 전인 회차의, 이 사용자의 보너스 없는 티켓
    private static final String ELIGIBLE_TICKETS = """
            SELECT t.id, t.round_id, r.round_no, t.user_id, t.numbers
            FROM lotto_tickets t JOIN lotto_rounds r ON r.id = t.round_id
            WHERE t.guild_id = ? AND t.user_id = ? AND t.bonus_number IS NULL
              AND r.status = 'OPEN' AND r.close_at > ?
            ORDER BY t.id LIMIT ?
            """;

    /** 보너스 번호를 붙인다. 조건에 맞지 않으면 아무 것도 바뀌지 않고 false */
    public boolean setLottoBonusIfAllowed(Connection connection, long guildId, long userId, long ticketId, int bonus,
                                          long nowMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SET_BONUS_IF_ALLOWED)) {
            ps.setInt(1, bonus);
            ps.setLong(2, ticketId);
            ps.setLong(3, userId);
            ps.setLong(4, guildId);
            ps.setLong(5, nowMillis);
            return ps.executeUpdate() == 1;
        }
    }

    /** 구매 기록을 남긴다. */
    public long insertPurchase(Connection connection, long guildId, long userId, String itemCode, long price,
                               Long targetTicketId, String detail, long nowMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_PURCHASE)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setString(3, itemCode);
            ps.setLong(4, price);
            if (targetTicketId == null) {
                ps.setNull(5, Types.INTEGER);
            } else {
                ps.setLong(5, targetTicketId);
            }
            ps.setString(6, detail);
            ps.setLong(7, nowMillis);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** 보너스를 살 수 있는 내 티켓 (최대 limit장) */
    public List<LottoTicket> findBonusEligibleTickets(Connection connection, long guildId, long userId, long nowMillis,
                                                      int limit) throws SQLException {
        List<LottoTicket> tickets = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(ELIGIBLE_TICKETS)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setLong(3, nowMillis);
            ps.setInt(4, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    tickets.add(new LottoTicket(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getLong(4),
                            LottoNumbers.fromKey(rs.getString(5)), -1, 0, 0, false, 0, false));
                }
            }
        }
        return tickets;
    }

    /** 티켓 한 장과 그 회차. 없으면 비어 있다. (어느 서버, 누구의 티켓인지는 호출한 쪽이 확인한다) */
    public Optional<TicketInRound> findTicket(Connection connection, long ticketId, LottoRepository lottoRepository)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT t.guild_id, t.user_id, t.numbers, t.bonus_number, t.round_id, r.round_no "
                        + "FROM lotto_tickets t JOIN lotto_rounds r ON r.id = t.round_id WHERE t.id = ?")) {
            ps.setLong(1, ticketId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                long guildId = rs.getLong(1);
                long userId = rs.getLong(2);
                LottoNumbers numbers = LottoNumbers.fromKey(rs.getString(3));
                int bonus = rs.getInt(4);
                long roundId = rs.getLong(5);
                int roundNo = rs.getInt(6);
                LottoRound round = lottoRepository.findById(connection, roundId).orElseThrow();
                return Optional.of(new TicketInRound(guildId, new LottoTicket(ticketId, roundId, roundNo, userId,
                        numbers, -1, 0, 0, false, bonus, false), round));
            }
        }
    }

    /** 티켓과 그 티켓이 속한 회차 */
    public record TicketInRound(long guildId, LottoTicket ticket, LottoRound round) {
    }
}
