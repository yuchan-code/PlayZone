package com.playzone.service;

import com.playzone.database.DatabaseManager;
import com.playzone.model.RacePlayer;
import com.playzone.repository.AttendanceRepository;
import com.playzone.repository.TransferRepository;
import com.playzone.repository.UserRepository;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.OptionalLong;

/**
 * 유저 간 송금(/송금)의 규칙을 담당하는 클래스. 정책 값은 {@link TransferPolicy}에 있다.
 *
 * 규칙
 * - 같은 서버 사용자에게만 보낸다. 자기 자신과 봇에게는 보낼 수 없다.
 * - 수수료(최소 100원, 금액의 10% 올림)는 보내는 사람이 추가로 부담하고 누구에게도 지급되지 않고 소멸한다.
 * - 보내는 사람은 이 서버에서 서로 다른 날짜로 3번 이상 출석해야 한다. 받는 사람에게는 조건이 없다.
 * - 하루(한국 시간 자정 기준) 5회, 같은 상대에게 하루 2회, 송금 간격 1분. 받는 횟수는 제한하지 않는다.
 *
 * 안전장치
 * - 한 번의 송금은 하나의 트랜잭션이다: 기록 삽입 → 송금액 차감 → 수수료 차감 → 받는 사람 지급.
 *   어느 하나라도 실패하면 전부 취소되어 잔액도 횟수도 바뀌지 않는다.
 * - 횟수, 같은 상대, 간격 검사와 기록 삽입은 SQL 한 문장이라 동시에 요청해도 한도를 넘지 못한다.
 * - 잔액 변경은 EconomyService의 spend(), credit()만 거친다. spend()는 잔액이 부족하면 차감하지 않으므로 음수가 될 수 없다.
 */
public class TransferService {

    /** wallet_transactions.reason: 보내는 사람의 송금액 차감 (SPEND) */
    public static final String SEND_REASON = "TRANSFER_SEND";

    /** wallet_transactions.reason: 보내는 사람의 수수료 차감 (SPEND). 지급되지 않고 소멸한다. */
    public static final String FEE_REASON = "TRANSFER_FEE";

    /** wallet_transactions.reason: 받는 사람 지급 (EARN) */
    public static final String RECEIVE_REASON = "TRANSFER_RECEIVE";

    /** 송금 가능 여부 */
    public enum Status {
        OK,
        SELF,
        BOT,
        AMOUNT_TOO_LOW,
        NOT_ELIGIBLE,
        INSUFFICIENT_FUNDS,
        DAILY_LIMIT,
        RECIPIENT_LIMIT,
        TOO_SOON
    }

    /**
     * 미리 확인한 결과 또는 송금 결과.
     *
     * @param balance         확인 시점(미리 확인) 또는 송금 직후(완료)의 보내는 사람 잔액
     * @param remainingToday  오늘 남은 송금 횟수 (완료라면 이번 송금 뒤)
     * @param attendanceDays  이 서버의 출석 일수
     * @param waitMillis      TOO_SOON일 때 더 기다려야 하는 시간
     * @param transferId      완료된 송금의 기록 번호 (미리 확인이면 0)
     */
    public record Check(Status status, long amount, long fee, long balance, int remainingToday,
                        long attendanceDays, long waitMillis, long transferId) {

        public boolean ok() {
            return status == Status.OK;
        }

        public long total() {
            return amount + fee;
        }

        /** 미리 확인: 보낸 뒤 예상 잔액 */
        public long balanceAfterTransfer() {
            return balance - total();
        }
    }

    private final TransferPolicy policy;
    private final TransferRepository repository;
    private final AttendanceRepository attendanceRepository;
    private final UserRepository userRepository;
    private final EconomyService economyService;
    private final DatabaseManager databaseManager;
    private final Clock clock;

    public TransferService(TransferRepository repository, AttendanceRepository attendanceRepository,
                           UserRepository userRepository, EconomyService economyService,
                           DatabaseManager databaseManager) {
        this(TransferPolicy.DEFAULT, repository, attendanceRepository, userRepository, economyService,
                databaseManager, Clock.systemUTC());
    }

    /** 테스트에서 정책과 시각을 바꿀 수 있도록 받는다. 어떤 시간대의 Clock이든 한국 시간으로 바꿔 쓴다. */
    public TransferService(TransferPolicy policy, TransferRepository repository,
                           AttendanceRepository attendanceRepository, UserRepository userRepository,
                           EconomyService economyService, DatabaseManager databaseManager, Clock clock) {
        this.policy = policy;
        this.repository = repository;
        this.attendanceRepository = attendanceRepository;
        this.userRepository = userRepository;
        this.economyService = economyService;
        this.databaseManager = databaseManager;
        this.clock = clock.withZone(AttendanceService.SEOUL);
    }

    public TransferPolicy policy() {
        return policy;
    }

    // ===== 미리 확인 (재화 이동 없음) =====

    /** 자격, 잔액, 오늘 남은 횟수, 같은 상대 횟수, 간격을 재화 이동 없이 확인한다. */
    public Check preview(long guildId, long senderId, long recipientId, boolean recipientIsBot, long amount)
            throws SQLException {
        Status basic = basicCheck(senderId, recipientId, recipientIsBot, amount);
        long fee = amount >= policy.minAmount() ? policy.fee(amount) : 0;
        long attendance = attendanceRepository.countAttendance(guildId, senderId);
        String today = today();
        try (Connection connection = databaseManager.getConnection()) {
            long balance = economyService.getBalance(connection, guildId, senderId);
            int sentToday = repository.countToday(connection, guildId, senderId, today);
            int remaining = Math.max(0, policy.dailyLimit() - sentToday);
            if (basic != Status.OK) {
                return new Check(basic, amount, fee, balance, remaining, attendance, 0, 0);
            }
            if (attendance < policy.requiredAttendanceDays()) {
                return new Check(Status.NOT_ELIGIBLE, amount, fee, balance, remaining, attendance, 0, 0);
            }
            Status limit = limitStatus(connection, guildId, senderId, recipientId, today, sentToday);
            long wait = limit == Status.TOO_SOON ? waitMillis(connection, guildId, senderId) : 0;
            if (limit != Status.OK) {
                return new Check(limit, amount, fee, balance, remaining, attendance, wait, 0);
            }
            if (balance < policy.totalCost(amount)) {
                return new Check(Status.INSUFFICIENT_FUNDS, amount, fee, balance, remaining, attendance, 0, 0);
            }
            return new Check(Status.OK, amount, fee, balance, remaining, attendance, 0, 0);
        }
    }

    // ===== 송금 =====

    /**
     * 송금한다. 확인 버튼을 누른 시점에 모든 조건을 다시 검사하고, 기록과 차감과 지급을 한 트랜잭션으로 처리한다.
     * 실패하면 아무 것도 바뀌지 않는다(횟수도 소모되지 않는다).
     */
    public Check transfer(long guildId, String guildName, RacePlayer sender, RacePlayer recipient,
                          boolean recipientIsBot, long amount) throws SQLException {
        Status basic = basicCheck(sender.userId(), recipient.userId(), recipientIsBot, amount);
        if (basic != Status.OK) {
            return failure(basic, guildId, sender.userId(), recipient.userId(), amount);
        }
        long attendance = attendanceRepository.countAttendance(guildId, sender.userId());
        if (attendance < policy.requiredAttendanceDays()) {
            return failure(Status.NOT_ELIGIBLE, guildId, sender.userId(), recipient.userId(), amount);
        }
        long fee = policy.fee(amount);
        String today = today();
        long now = clock.millis();
        try {
            return databaseManager.executeInTransaction(connection -> {
                userRepository.ensureGuildAndUser(connection, guildId, guildName,
                        sender.userId(), sender.username(), sender.displayName());
                userRepository.ensureGuildAndUser(connection, guildId, guildName,
                        recipient.userId(), recipient.username(), recipient.displayName());
                // ① 기록 삽입 (횟수, 같은 상대, 간격 검사 포함)
                OptionalLong transferId = repository.insertIfAllowed(connection, guildId, sender.userId(),
                        recipient.userId(), amount, fee, today, now, policy.dailyLimit(),
                        policy.perRecipientDailyLimit(), now - policy.minInterval().toMillis());
                if (transferId.isEmpty()) {
                    throw new Abort(null);   // 어떤 한도에 걸렸는지는 롤백 뒤에 조회로 구분한다
                }
                // ② 송금액 차감, ③ 수수료 차감
                if (economyService.spend(connection, guildId, sender.userId(), amount, SEND_REASON).isEmpty()) {
                    throw new Abort(Status.INSUFFICIENT_FUNDS);
                }
                OptionalLong afterFee = economyService.spend(connection, guildId, sender.userId(), fee, FEE_REASON);
                if (afterFee.isEmpty()) {
                    throw new Abort(Status.INSUFFICIENT_FUNDS);
                }
                // ④ 받는 사람 지급 (수수료는 누구에게도 지급하지 않는다)
                economyService.credit(connection, guildId, recipient.userId(), amount, RECEIVE_REASON);

                int sentToday = repository.countToday(connection, guildId, sender.userId(), today);
                return new Check(Status.OK, amount, fee, afterFee.getAsLong(),
                        Math.max(0, policy.dailyLimit() - sentToday), attendance, 0, transferId.getAsLong());
            });
        } catch (Abort abort) {
            // 트랜잭션 전체가 취소된 상태이다.
            Status status = abort.status;
            if (status == null) {
                try (Connection connection = databaseManager.getConnection()) {
                    status = limitStatus(connection, guildId, sender.userId(), recipient.userId(), today,
                            repository.countToday(connection, guildId, sender.userId(), today));
                }
                if (status == Status.OK) {
                    status = Status.TOO_SOON;   // 그 사이 다른 송금이 끝나 조건이 풀린 경우. 다시 시도하면 된다.
                }
            }
            return failure(status, guildId, sender.userId(), recipient.userId(), amount);
        }
    }

    // ===== 내부 =====

    private Status basicCheck(long senderId, long recipientId, boolean recipientIsBot, long amount) {
        if (senderId == recipientId) {
            return Status.SELF;
        }
        if (recipientIsBot) {
            return Status.BOT;
        }
        if (amount < policy.minAmount()) {
            return Status.AMOUNT_TOO_LOW;
        }
        return Status.OK;
    }

    /** 하루 횟수 → 같은 상대 → 간격 순서로 검사한다. */
    private Status limitStatus(Connection connection, long guildId, long senderId, long recipientId,
                               String today, int sentToday) throws SQLException {
        if (sentToday >= policy.dailyLimit()) {
            return Status.DAILY_LIMIT;
        }
        if (repository.countTodayTo(connection, guildId, senderId, recipientId, today)
                >= policy.perRecipientDailyLimit()) {
            return Status.RECIPIENT_LIMIT;
        }
        if (waitMillis(connection, guildId, senderId) > 0) {
            return Status.TOO_SOON;
        }
        return Status.OK;
    }

    private long waitMillis(Connection connection, long guildId, long senderId) throws SQLException {
        OptionalLong last = repository.lastSentAt(connection, guildId, senderId);
        if (last.isEmpty()) {
            return 0;
        }
        return Math.max(0, last.getAsLong() + policy.minInterval().toMillis() - clock.millis());
    }

    private Check failure(Status status, long guildId, long senderId, long recipientId, long amount)
            throws SQLException {
        long fee = amount >= policy.minAmount() ? policy.fee(amount) : 0;
        String today = today();
        try (Connection connection = databaseManager.getConnection()) {
            long wait = status == Status.TOO_SOON ? waitMillis(connection, guildId, senderId) : 0;
            return new Check(status, amount, fee, economyService.getBalance(connection, guildId, senderId),
                    Math.max(0, policy.dailyLimit() - repository.countToday(connection, guildId, senderId, today)),
                    attendanceRepository.countAttendance(guildId, senderId), wait, 0);
        }
    }

    /** 오늘의 한국 시간 날짜 (출석과 같은 기준) */
    private String today() {
        return LocalDate.now(clock).toString();
    }

    private static final class Abort extends RuntimeException {

        private final transient Status status;

        Abort(Status status) {
            super(null, null, false, false);
            this.status = status;
        }
    }
}
