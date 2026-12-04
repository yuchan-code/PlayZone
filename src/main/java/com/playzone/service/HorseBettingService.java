package com.playzone.service;

import com.playzone.database.DatabaseManager;
import com.playzone.model.BetPlacement;
import com.playzone.model.BetPreview;
import com.playzone.model.BetRecord;
import com.playzone.model.BetSettlement;
import com.playzone.model.BetStatus;
import com.playzone.model.DuelBetPlacement;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RacePlayer;
import com.playzone.model.RaceType;
import com.playzone.repository.HorseRaceBetRepository;
import com.playzone.repository.UserRepository;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * 경마 베팅(가상 재화 "원")의 규칙을 담당하는 클래스. 실제 돈과 무관하다.
 *
 * 규칙
 * - 최소 베팅 금액은 1,000원이고, 최대는 현재 잔액이다. 금액은 양의 정수이다.
 * - 베팅하면 금액이 먼저 차감된다. (베팅 기록 생성과 차감은 하나의 트랜잭션)
 * - 이기면 원금을 포함해 베팅 금액의 2배를 받고, 지면 돌려받지 못한다.
 * - 취소, 오류, 재시작 등으로 결과를 확정할 수 없으면 전액 환불한다.
 *
 * 안전장치
 * - 잔액의 모든 변경은 EconomyService의 spend()와 credit()만 거친다. (직접 wallets를 바꾸지 않는다)
 * - 한 사용자는 한 서버에서 진행 중인 베팅을 하나만 가질 수 있다. DB의 부분 유니크 인덱스가 보장하므로
 *   버튼을 연타하거나 동시에 요청해도 두 번 차감되지 않는다.
 * - 정산과 환불은 "진행 중(HELD)인 베팅"에만 한 번 적용된다. 같은 베팅을 두 번 정산하거나 환불할 수 없다.
 * - 정산 중 오류가 나면 그 트랜잭션 전체가 취소된다. (지급만 되고 상태가 안 바뀌는 일이 없다)
 *
 * 유저 대결(두 사용자의 베팅)용 기능도 포함한다. (UserDuelListener가 사용한다)
 */
public class HorseBettingService {

    /** 최소 베팅 금액(원) */
    public static final long MIN_BET = 1_000;

    /** 이 시간이 지나도 진행 중인 베팅은 정상 경주가 아니라고 보고 자동 환불한다. (경주는 길어도 1분 안팎) */
    public static final Duration STALE_AFTER = Duration.ofMinutes(10);

    /** DB의 created_at과 같은 형식(UTC)으로 시각을 표시하기 위한 형식 */
    private static final DateTimeFormatter DB_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);

    private final HorseRaceBetRepository betRepository;
    private final EconomyService economyService;
    private final UserRepository userRepository;
    private final DatabaseManager databaseManager;
    private final Clock clock;

    public HorseBettingService(HorseRaceBetRepository betRepository, EconomyService economyService,
                               UserRepository userRepository, DatabaseManager databaseManager) {
        this(betRepository, economyService, userRepository, databaseManager, Clock.systemUTC());
    }

    /** 테스트에서 시각을 조절할 수 있도록 Clock을 받는다. */
    public HorseBettingService(HorseRaceBetRepository betRepository, EconomyService economyService,
                               UserRepository userRepository, DatabaseManager databaseManager,
                               Clock clock) {
        this.betRepository = betRepository;
        this.economyService = economyService;
        this.userRepository = userRepository;
        this.databaseManager = databaseManager;
        this.clock = clock;
    }

    // ===== 베팅 전 확인 =====

    /** 베팅 금액이 유효한지 미리 확인한다. 재화를 차감하지 않는다. */
    public BetPreview previewBet(long guildId, long userId, long amount) throws SQLException {
        long balance = economyService.getBalance(guildId, userId);
        if (amount < MIN_BET) {
            return new BetPreview(BetPreview.Status.AMOUNT_TOO_LOW, amount, balance);
        }
        if (amount > balance) {
            return new BetPreview(BetPreview.Status.INSUFFICIENT_FUNDS, amount, balance);
        }
        return new BetPreview(BetPreview.Status.OK, amount, balance);
    }

    // ===== PlayZone 대결 베팅 =====

    /**
     * 베팅한다. 성공하면 베팅 금액이 차감되고 진행 중(HELD)인 베팅이 만들어진다.
     * 실패하면 아무 것도 바뀌지 않는다.
     */
    public BetPlacement placeBet(long guildId, String guildName, RacePlayer player,
                                 RaceType type, long amount) throws SQLException {
        if (amount < MIN_BET) {
            return new BetPlacement(BetPlacement.Status.AMOUNT_TOO_LOW, 0,
                    economyService.getBalance(guildId, player.userId()));
        }
        refundStaleBets(guildId, player.userId());

        try {
            return databaseManager.executeInTransaction(connection -> {
                Placed placed = placeOrAbort(connection, guildId, guildName, player, type, amount,
                        BetPlacement.Status.ALREADY_BETTING, BetPlacement.Status.INSUFFICIENT_FUNDS);
                return new BetPlacement(BetPlacement.Status.PLACED, placed.betId, placed.balanceAfter);
            });
        } catch (Abort abort) {
            // 트랜잭션이 전부 취소된 상태이다.
            return new BetPlacement((BetPlacement.Status) abort.reason, 0,
                    economyService.getBalance(guildId, player.userId()));
        }
    }

    /** 경주 결과로 정산한다. 이겼으면 2배 지급, 졌으면 지급 없음. 이미 정산된 베팅이면 비어 있다. */
    public Optional<BetSettlement> settleRace(long betId, boolean userWon) throws SQLException {
        return settle(betId, userWon ? BetStatus.WON : BetStatus.LOST);
    }

    /** 전액 환불한다. 이미 정산되었거나 환불된 베팅이면 비어 있다. (중복 환불 불가) */
    public Optional<BetSettlement> refund(long betId) throws SQLException {
        return settle(betId, BetStatus.REFUNDED);
    }

    /**
     * 베팅을 정산한다. 하나의 트랜잭션에서 상태 변경과 지급이 함께 처리되고,
     * 어느 하나라도 실패하면 모두 취소된다.
     *
     * @param outcome WON, LOST, REFUNDED 중 하나
     * @return 정산 결과. 이미 정산된 베팅이거나 없는 베팅이면 비어 있다.
     */
    public Optional<BetSettlement> settle(long betId, BetStatus outcome) throws SQLException {
        if (outcome == BetStatus.HELD) {
            throw new IllegalArgumentException("정산 결과는 HELD가 될 수 없습니다.");
        }
        return databaseManager.executeInTransaction(
                connection -> settleInTransaction(connection, betId, outcome));
    }

    // ===== 복구 =====

    /**
     * 봇 시작 시 호출한다. 이전 실행에서 정산되지 못하고 남은(HELD) 베팅을 모두 환불한다.
     * 봇이 새로 시작되었다면 진행 중인 경주는 없으므로, 남아 있는 HELD 베팅은 모두 비정상 상태이다.
     *
     * @return 환불한 베팅 수
     */
    public int refundOrphanedBets() throws SQLException {
        List<Long> heldIds;
        try (Connection connection = databaseManager.getConnection()) {
            heldIds = betRepository.findAllHeldIds(connection);
        }
        int refunded = 0;
        for (long betId : heldIds) {
            if (refund(betId).isPresent()) {
                refunded++;
            }
        }
        return refunded;
    }

    /** 해당 사용자의 오래된(STALE_AFTER 이상) 진행 중 베팅을 환불한다. 새 베팅이 영원히 막히지 않게 한다. */
    private void refundStaleBets(long guildId, long userId) throws SQLException {
        String cutoff = DB_TIME.format(clock.instant().minus(STALE_AFTER));
        List<Long> staleIds;
        try (Connection connection = databaseManager.getConnection()) {
            staleIds = betRepository.findStaleHeldIds(connection, guildId, userId, cutoff);
        }
        for (long betId : staleIds) {
            refund(betId);
        }
    }

    // ===== 유저 대결 베팅 (Discord와 아직 연결되지 않은 서비스 기능) =====

    /**
     * 유저 대결에서 두 사용자의 베팅을 동시에 만든다. 같은 금액이 양쪽에서 차감된다.
     * 둘 다 성공하거나 둘 다 실패한다. (한쪽만 차감되는 일이 없다)
     * 상대방이 수락한 뒤에 호출해야 한다. 초대, 거절, 만료 단계에서는 재화가 이동하지 않는다.
     */
    public DuelBetPlacement placeDuelBets(long guildId, String guildName, RacePlayer first,
                                          RacePlayer second, long amount) throws SQLException {
        if (first.userId() == second.userId()) {
            throw new IllegalArgumentException("같은 사용자끼리는 대결할 수 없습니다.");
        }
        if (amount < MIN_BET) {
            return new DuelBetPlacement(DuelBetPlacement.Status.AMOUNT_TOO_LOW, 0, 0);
        }
        refundStaleBets(guildId, first.userId());
        refundStaleBets(guildId, second.userId());

        try {
            return databaseManager.executeInTransaction(connection -> {
                Placed a = placeOrAbort(connection, guildId, guildName, first, RaceType.VS_USER, amount,
                        DuelBetPlacement.Status.FIRST_ALREADY_BETTING,
                        DuelBetPlacement.Status.FIRST_INSUFFICIENT_FUNDS);
                Placed b = placeOrAbort(connection, guildId, guildName, second, RaceType.VS_USER, amount,
                        DuelBetPlacement.Status.SECOND_ALREADY_BETTING,
                        DuelBetPlacement.Status.SECOND_INSUFFICIENT_FUNDS);
                return new DuelBetPlacement(DuelBetPlacement.Status.PLACED, a.betId, b.betId);
            });
        } catch (Abort abort) {
            return new DuelBetPlacement((DuelBetPlacement.Status) abort.reason, 0, 0);
        }
    }

    /**
     * 유저 대결을 정산한다. 승자는 두 사람의 베팅 금액을 모두 가져가고(자기 금액의 2배), 패자는 잃는다.
     * 하나의 트랜잭션이라서 한쪽만 정산되는 일이 없다.
     *
     * @return {첫 번째 사용자의 정산, 두 번째 사용자의 정산}. 이미 정산된 대결이면 비어 있다.
     */
    public Optional<List<BetSettlement>> settleDuel(long firstBetId, long secondBetId,
                                                    boolean firstWon) throws SQLException {
        return settleBoth(firstBetId, secondBetId,
                firstWon ? BetStatus.WON : BetStatus.LOST,
                firstWon ? BetStatus.LOST : BetStatus.WON);
    }

    /** 같은 트랜잭션 안에서 유저 대결 전적을 기록하는 작업 */
    @FunctionalInterface
    public interface DuelRecorder {
        List<HorseRaceRecord> record(Connection connection) throws SQLException;
    }

    /** 유저 대결 정산과 전적 기록 결과. 둘 다 {첫 번째 사용자, 두 번째 사용자} 순서이다. */
    public record DuelOutcome(List<BetSettlement> settlements, List<HorseRaceRecord> records) {
    }

    /**
     * 유저 대결을 정산하고 전적까지 하나의 트랜잭션으로 기록한다.
     * 어느 하나라도 실패하면 모두 취소되어 두 베팅은 진행 중(HELD)으로 남는다.
     *
     * @param recorder 같은 트랜잭션에서 전적을 기록하고 {첫 번째, 두 번째} 순서의 전적을 돌려준다
     * @return 이미 정산된 대결이면 비어 있다 (두 번 지급되거나 기록되지 않는다)
     */
    public Optional<DuelOutcome> settleDuelAndRecord(long firstBetId, long secondBetId, boolean firstWon,
                                                     DuelRecorder recorder) throws SQLException {
        try {
            return Optional.of(databaseManager.executeInTransaction(connection -> {
                Optional<BetSettlement> first = settleInTransaction(connection, firstBetId,
                        firstWon ? BetStatus.WON : BetStatus.LOST);
                Optional<BetSettlement> second = settleInTransaction(connection, secondBetId,
                        firstWon ? BetStatus.LOST : BetStatus.WON);
                if (first.isEmpty() || second.isEmpty()) {
                    throw new Abort(null);   // 이미 정산된 대결: 전부 취소
                }
                return new DuelOutcome(List.of(first.get(), second.get()), recorder.record(connection));
            }));
        } catch (Abort abort) {
            return Optional.empty();
        }
    }

    /** 유저 대결을 취소하고 양쪽 모두에게 전액 환불한다. 이미 정산된 대결이면 비어 있다. */
    public Optional<List<BetSettlement>> refundDuel(long firstBetId, long secondBetId)
            throws SQLException {
        return settleBoth(firstBetId, secondBetId, BetStatus.REFUNDED, BetStatus.REFUNDED);
    }

    private Optional<List<BetSettlement>> settleBoth(long firstBetId, long secondBetId,
                                                     BetStatus firstOutcome, BetStatus secondOutcome)
            throws SQLException {
        try {
            return Optional.of(databaseManager.executeInTransaction(connection -> {
                Optional<BetSettlement> first = settleInTransaction(connection, firstBetId, firstOutcome);
                Optional<BetSettlement> second = settleInTransaction(connection, secondBetId, secondOutcome);
                if (first.isEmpty() || second.isEmpty()) {
                    throw new Abort(null);   // 이미 정산된 대결: 한쪽만 바뀌지 않도록 전부 취소
                }
                return List.of(first.get(), second.get());
            }));
        } catch (Abort abort) {
            return Optional.empty();
        }
    }

    // ===== 같은 트랜잭션 안에서 실행되는 내부 메서드 =====

    /**
     * 베팅 기록을 만들고 금액을 차감한다. 실패하면 Abort를 던져서 트랜잭션 전체를 취소한다.
     */
    private Placed placeOrAbort(Connection connection, long guildId, String guildName,
                                RacePlayer player, RaceType type, long amount,
                                Object alreadyBetting, Object insufficientFunds) throws SQLException {
        userRepository.ensureGuildAndUser(connection, guildId, guildName,
                player.userId(), player.username(), player.displayName());

        OptionalLong betId = betRepository.insertHeld(connection, guildId, player.userId(), type, amount);
        if (betId.isEmpty()) {
            throw new Abort(alreadyBetting);
        }
        OptionalLong balanceAfter = economyService.spend(
                connection, guildId, player.userId(), amount, BetReasons.bet(type));
        if (balanceAfter.isEmpty()) {
            throw new Abort(insufficientFunds);
        }
        return new Placed(betId.getAsLong(), balanceAfter.getAsLong());
    }

    private Optional<BetSettlement> settleInTransaction(Connection connection, long betId,
                                                        BetStatus outcome) throws SQLException {
        // 가장 먼저 "진행 중인 베팅만" 상태를 바꾼다. 이미 정산된 베팅이면 여기서 끝난다.
        Optional<BetRecord> settled = betRepository.markSettled(connection, betId, outcome);
        if (settled.isEmpty()) {
            return Optional.empty();
        }
        BetRecord bet = settled.get();

        long balanceAfter;
        if (bet.payout() > 0) {
            String reason = outcome == BetStatus.WON
                    ? BetReasons.win(bet.raceType())
                    : BetReasons.refund(bet.raceType());
            balanceAfter = economyService.credit(
                    connection, bet.guildId(), bet.userId(), bet.payout(), reason);
        } else {
            balanceAfter = economyService.getBalance(connection, bet.guildId(), bet.userId());
        }
        return Optional.of(new BetSettlement(
                bet.id(), outcome, bet.amount(), bet.payout(), balanceAfter));
    }

    /** 차감 직후의 결과 */
    private record Placed(long betId, long balanceAfter) {
    }

    /** 트랜잭션 전체를 취소하기 위해 던지는 내부 신호. 스택 정보가 필요 없어서 만들지 않는다. */
    private static final class Abort extends RuntimeException {

        private final transient Object reason;

        Abort(Object reason) {
            super(null, null, false, false);
            this.reason = reason;
        }
    }
}
