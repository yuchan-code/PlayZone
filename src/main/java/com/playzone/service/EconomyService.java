package com.playzone.service;

import com.playzone.database.DatabaseManager;
import com.playzone.repository.WalletRepository;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.OptionalLong;

/**
 * PlayZone 경제 시스템(가상 재화 "원")의 지급과 차감 규칙을 담당하는 클래스.
 *
 * 이 금액은 PlayZone 안에서만 쓰는 가상 재화이며 실제 돈과 무관하다.
 * 출석 보상, 미니게임 보상, 상점 구매 등 모든 기능이 잔액을 바꿀 때는 이 클래스만 사용한다.
 *
 * - 금액은 항상 양수의 정수(원)이다.
 * - 잔액은 0원 미만이 될 수 없다. (잔액이 부족하면 차감이 실패한다)
 * - 모든 지급과 차감은 거래 기록(wallet_transactions)을 남긴다.
 *
 * Connection을 받는 메서드는 호출한 쪽의 트랜잭션에 함께 참여한다.
 * (예: 출석 기록과 보상 지급을 한 번에 저장하거나 모두 취소)
 */
public class EconomyService {

    private final WalletRepository walletRepository;
    private final DatabaseManager databaseManager;

    public EconomyService(WalletRepository walletRepository, DatabaseManager databaseManager) {
        this.walletRepository = walletRepository;
        this.databaseManager = databaseManager;
    }

    /** 이 서버에서 해당 사용자의 잔액(원). 경제 시스템을 쓴 적 없는 사용자는 0이다. */
    public long getBalance(long guildId, long userId) throws SQLException {
        return walletRepository.findBalance(guildId, userId);
    }

    /** 이 서버에서 해당 사용자의 잔액(원). 호출한 쪽의 트랜잭션 안에서 읽는다. */
    public long getBalance(Connection connection, long guildId, long userId)
            throws SQLException {
        return walletRepository.findBalance(connection, guildId, userId);
    }

    /**
     * 잔액을 지급한다. (단독 실행: 이 지급만 하나의 트랜잭션으로 처리한다)
     *
     * @return 지급 직후의 잔액
     */
    public long credit(long guildId, long userId, long amount, String reason)
            throws SQLException {
        return databaseManager.executeInTransaction(
                connection -> credit(connection, guildId, userId, amount, reason));
    }

    /**
     * 잔액을 지급한다. (호출한 쪽의 트랜잭션에 참여한다)
     * 사용자 정보(users)가 먼저 저장되어 있어야 한다.
     *
     * @param reason 거래 사유 코드 (예: "ATTENDANCE_REWARD")
     * @return 지급 직후의 잔액
     * @throws IllegalArgumentException 금액이 1원 미만이거나 사유가 비어 있을 때
     */
    public long credit(Connection connection, long guildId, long userId,
                       long amount, String reason) throws SQLException {
        validate(amount, reason);
        return walletRepository.addBalance(connection, guildId, userId, amount, reason);
    }

    /**
     * 잔액을 차감한다. (단독 실행)
     *
     * @return 차감 직후의 잔액. 잔액이 부족하면 비어 있고 아무 것도 바뀌지 않는다.
     */
    public OptionalLong spend(long guildId, long userId, long amount, String reason)
            throws SQLException {
        return databaseManager.executeInTransaction(
                connection -> spend(connection, guildId, userId, amount, reason));
    }

    /**
     * 잔액을 차감한다. (호출한 쪽의 트랜잭션에 참여한다)
     *
     * @return 차감 직후의 잔액. 잔액이 부족하면 비어 있고 아무 것도 바뀌지 않는다.
     * @throws IllegalArgumentException 금액이 1원 미만이거나 사유가 비어 있을 때
     */
    public OptionalLong spend(Connection connection, long guildId, long userId,
                              long amount, String reason) throws SQLException {
        validate(amount, reason);
        return walletRepository.subtractBalance(connection, guildId, userId, amount, reason);
    }

    private static void validate(long amount, String reason) {
        if (amount <= 0) {
            throw new IllegalArgumentException("금액은 1원 이상이어야 합니다: " + amount);
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("거래 사유가 필요합니다.");
        }
    }
}
