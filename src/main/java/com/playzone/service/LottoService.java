package com.playzone.service;

import com.playzone.database.DatabaseManager;
import com.playzone.model.LottoNumbers;
import com.playzone.model.LottoRound;
import com.playzone.model.LottoTicket;
import com.playzone.model.RacePlayer;
import com.playzone.repository.LottoRepository;
import com.playzone.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * 주간 로또의 규칙을 담당하는 클래스. 규칙 값은 {@link LottoConfig}에 있고 회차별로 DB에 저장된다.
 *
 * 구매
 * - 티켓 생성과 금액 차감은 하나의 트랜잭션이다. 잔액이 부족하면 티켓도 남지 않는다.
 * - 마감 검사와 1인 한도 검사는 티켓 삽입과 같은 SQL 한 문장이라 동시에 요청해도 한도를 넘지 못한다.
 * - 같은 사용자는 같은 회차에 같은 조합을 두 번 살 수 없다. (DB 유니크 제약)
 *
 * 추첨
 * - 추첨 시각(매주 일요일 21:00, 한국 시간)이 지나면 당첨 번호를 SecureRandom으로 뽑는다. (미리 정해 두지 않음)
 * - 회차 상태 변경(OPEN→DRAWN, 한 번만), 당첨 번호 저장, 티켓별 등수와 지급액, 사용자별 지급, 다음 회차 생성이
 *   하나의 트랜잭션이다. 하나라도 실패하면 모두 취소되어 회차는 OPEN으로 남고 다음 확인 때 다시 추첨한다.
 * - 판매 0장이면 추첨하지 않고(NO_SALES) 다음 회차를 만든다.
 * - 1등은 고정 상금을 당첨 티켓 수로 균등 분할(내림)한다. 나머지 등수는 고정액이다.
 * - 잔액 변경은 EconomyService의 spend(), credit()만 거친다.
 */
public class LottoService {

    private static final Logger log = LoggerFactory.getLogger(LottoService.class);

    /** wallet_transactions.reason: 티켓 구매 (SPEND) */
    public static final String TICKET_REASON = "LOTTO_TICKET";

    /** wallet_transactions.reason: 당첨금 (EARN) */
    public static final String PRIZE_REASON = "LOTTO_PRIZE";

    /** wallet_transactions.reason: 회차 취소 환불 (EARN) */
    public static final String REFUND_REASON = "LOTTO_REFUND";

    /** /내로또에 보여줄 지난 당첨 내역 수 */
    private static final int WINNING_HISTORY_SIZE = 10;

    public enum PurchaseStatus {
        OK,
        INVALID_REQUEST,
        INVALID_NUMBERS,
        CLOSED,
        LIMIT,
        DUPLICATE,
        INSUFFICIENT_FUNDS
    }

    /**
     * 구매 확인(미리 보기) 또는 구매 결과.
     *
     * @param message   INVALID_NUMBERS의 이유 등 추가 안내 (없으면 빈 문자열)
     * @param picks     살 번호 조합
     * @param balance   미리 보기: 현재 잔액 / 구매 완료: 구매 뒤 잔액
     * @param owned     미리 보기: 이미 가진 장수 / 구매 완료: 구매 뒤 장수
     */
    public record Purchase(PurchaseStatus status, String message, LottoRound round, List<LottoNumbers> picks,
                           long balance, int owned) {

        public boolean ok() {
            return status == PurchaseStatus.OK;
        }

        public long total() {
            return round == null ? 0 : round.config().ticketPrice() * picks.size();
        }

        /** 구매 뒤 남은 구매 가능 장수 */
        public int remainingAfter(boolean completed) {
            if (round == null) {
                return 0;
            }
            return Math.max(0, round.config().maxTicketsPerUser() - owned - (completed ? 0 : picks.size()));
        }
    }

    /**
     * 추첨 결과.
     *
     * @param rankCounts      등수별 당첨 티켓 수 (인덱스 1~5)
     * @param firstPrizeEach  1등 티켓 한 장의 지급액 (1등이 없으면 0)
     * @param nextRound       새로 만든 다음 회차
     * @param bonusHits       보너스 번호가 당첨 번호와 일치한 티켓 수
     */
    public record DrawResult(LottoRound round, long[] rankCounts, List<String> firstWinners,
                             List<String> secondWinners, int ticketCount, long totalSales, long firstPrizeEach,
                             LottoRound nextRound, int bonusHits) {

        public boolean drawn() {
            return round.status() == LottoRound.Status.DRAWN;
        }
    }

    /** /로또 화면 정보 */
    public record RoundStatus(LottoRound round, int totalSold, List<LottoTicket> myTickets) {
    }

    /** /내로또 화면 정보 */
    public record MyLotto(LottoRound round, List<LottoTicket> currentTickets, List<LottoTicket> winnings,
                          long totalSpent, long totalWon) {

        public long netProfit() {
            return totalWon - totalSpent;
        }
    }

    private final LottoConfig config;
    private final LottoRepository repository;
    private final UserRepository userRepository;
    private final EconomyService economyService;
    private final DatabaseManager databaseManager;
    private final Clock clock;
    private final RandomGenerator random;

    public LottoService(LottoRepository repository, UserRepository userRepository, EconomyService economyService,
                        DatabaseManager databaseManager) {
        this(LottoConfig.DEFAULT, repository, userRepository, economyService, databaseManager, Clock.systemUTC(),
                new SecureRandom());
    }

    /** 테스트에서 규칙, 시각, 난수를 바꿀 수 있도록 받는다. */
    public LottoService(LottoConfig config, LottoRepository repository, UserRepository userRepository,
                        EconomyService economyService, DatabaseManager databaseManager, Clock clock,
                        RandomGenerator random) {
        this.config = config;
        this.repository = repository;
        this.userRepository = userRepository;
        this.economyService = economyService;
        this.databaseManager = databaseManager;
        this.clock = clock;
        this.random = random;
    }

    public LottoConfig config() {
        return config;
    }

    // ===== 회차 =====

    /**
     * 이 시각 다음의 추첨 시각: 마감(추첨 10분 전)이 아직 지나지 않은 가장 가까운 일요일 21:00(한국 시간).
     */
    public static Instant nextDrawAt(Instant now) {
        ZonedDateTime local = now.atZone(LottoConfig.ZONE);
        ZonedDateTime draw = local.with(TemporalAdjusters.nextOrSame(LottoConfig.DRAW_DAY))
                .with(LottoConfig.DRAW_TIME).withSecond(0).withNano(0);
        if (!draw.minus(LottoConfig.SALES_CLOSE_BEFORE).toInstant().isAfter(now)) {
            draw = draw.plusWeeks(1);
        }
        return draw.toInstant();
    }

    /** 이 서버의 판매 중인 회차. 없으면 만든다. (같은 트랜잭션 안에서 사용) */
    private LottoRound openRound(Connection connection, long guildId) throws SQLException {
        Optional<LottoRound> open = repository.findOpen(connection, guildId);
        if (open.isPresent()) {
            return open.get();
        }
        return createRound(connection, guildId);
    }

    private LottoRound createRound(Connection connection, long guildId) throws SQLException {
        long now = clock.millis();
        Instant drawAt = nextDrawAt(Instant.ofEpochMilli(now));
        long closeAt = drawAt.minus(LottoConfig.SALES_CLOSE_BEFORE).toEpochMilli();
        repository.insertRound(connection, guildId, repository.nextRoundNo(connection, guildId), closeAt,
                drawAt.toEpochMilli(), config, now);
        return repository.findOpen(connection, guildId).orElseThrow();
    }

    /** /로또: 현재 회차와 전체 판매 장수, 내 티켓. 회차가 없으면 만든다. */
    public RoundStatus status(long guildId, String guildName, RacePlayer player) throws SQLException {
        return databaseManager.executeInTransaction(connection -> {
            userRepository.ensureGuildAndUser(connection, guildId, guildName, player.userId(), player.username(),
                    player.displayName());
            LottoRound round = openRound(connection, guildId);
            return new RoundStatus(round, repository.countTickets(connection, round.id()),
                    repository.findUserTickets(connection, round.id(), player.userId()));
        });
    }

    // ===== 구매 =====

    /**
     * 구매 확인 화면용 미리 보기. 재화를 차감하지 않는다. 자동 구매면 여기서 중복 없는 번호를 정한다.
     *
     * @param count  자동 구매 장수 (수동이면 null)
     * @param manual 수동 번호 문자열 (자동이면 null)
     */
    public Purchase preview(long guildId, String guildName, RacePlayer player, Integer count, String manual)
            throws SQLException {
        if ((count == null) == (manual == null)) {
            return new Purchase(PurchaseStatus.INVALID_REQUEST, "수량 또는 번호 중 하나만 입력해 주세요.", null,
                    List.of(), 0, 0);
        }
        return databaseManager.executeInTransaction(connection -> {
            userRepository.ensureGuildAndUser(connection, guildId, guildName, player.userId(), player.username(),
                    player.displayName());
            LottoRound round = openRound(connection, guildId);
            LottoConfig roundConfig = round.config();
            long balance = economyService.getBalance(connection, guildId, player.userId());
            Set<String> owned = repository.userCombos(connection, round.id(), player.userId());

            List<LottoNumbers> picks;
            if (manual != null) {
                try {
                    picks = List.of(LottoNumbers.parse(manual, roundConfig));
                } catch (IllegalArgumentException e) {
                    return new Purchase(PurchaseStatus.INVALID_NUMBERS, e.getMessage(), round, List.of(), balance,
                            owned.size());
                }
            } else {
                if (count < 1 || count > roundConfig.maxTicketsPerUser()) {
                    return new Purchase(PurchaseStatus.INVALID_REQUEST, "수량은 1~" + roundConfig.maxTicketsPerUser()
                            + "장이어야 합니다.", round, List.of(), balance, owned.size());
                }
                picks = randomPicks(roundConfig, count, owned);
            }
            PurchaseStatus status = check(round, picks, owned, balance);
            return new Purchase(status, "", round, picks, balance, owned.size());
        });
    }

    private PurchaseStatus check(LottoRound round, List<LottoNumbers> picks, Set<String> owned, long balance) {
        if (!round.onSale(clock.millis())) {
            return PurchaseStatus.CLOSED;
        }
        if (owned.size() + picks.size() > round.config().maxTicketsPerUser()) {
            return PurchaseStatus.LIMIT;
        }
        for (LottoNumbers pick : picks) {
            if (owned.contains(pick.key())) {
                return PurchaseStatus.DUPLICATE;
            }
        }
        if (balance < round.config().ticketPrice() * picks.size()) {
            return PurchaseStatus.INSUFFICIENT_FUNDS;
        }
        return PurchaseStatus.OK;
    }

    /** 이미 가진 조합과 서로 겹치지 않는 무작위 조합 */
    List<LottoNumbers> randomPicks(LottoConfig roundConfig, int count, Set<String> owned) {
        Set<String> used = new HashSet<>(owned);
        List<LottoNumbers> picks = new ArrayList<>();
        while (picks.size() < count) {
            List<Integer> pool = new ArrayList<>();
            for (int n = roundConfig.minNumber(); n <= roundConfig.maxNumber(); n++) {
                pool.add(n);
            }
            List<Integer> chosen = new ArrayList<>();
            for (int i = 0; i < roundConfig.pickCount(); i++) {
                chosen.add(pool.remove(random.nextInt(pool.size())));
            }
            LottoNumbers numbers = new LottoNumbers(chosen);
            if (used.add(numbers.key())) {
                picks.add(numbers);
            }
        }
        return picks;
    }

    /**
     * 티켓을 산다. 확인 시점에 마감, 한도, 중복, 잔액을 다시 검사한다.
     * 티켓 생성과 금액 차감은 하나의 트랜잭션이라서 하나라도 실패하면 아무 것도 남지 않는다.
     */
    public Purchase purchase(long guildId, String guildName, RacePlayer player, List<LottoNumbers> picks)
            throws SQLException {
        if (picks.isEmpty()) {
            return new Purchase(PurchaseStatus.INVALID_REQUEST, "", null, List.of(), 0, 0);
        }
        long now = clock.millis();
        try {
            return databaseManager.executeInTransaction(connection -> {
                userRepository.ensureGuildAndUser(connection, guildId, guildName, player.userId(),
                        player.username(), player.displayName());
                LottoRound round = openRound(connection, guildId);
                for (LottoNumbers pick : picks) {
                    // 수동 번호가 회차 규칙에 맞는지 다시 확인한다.
                    LottoNumbers.of(pick.numbers(), round.config());
                    if (repository.insertTicketIfAllowed(connection, round.id(), player.userId(), pick, now).isEmpty()) {
                        throw new Abort(null, round);   // 이유는 롤백 뒤에 구분한다
                    }
                }
                long total = round.config().ticketPrice() * picks.size();
                OptionalLong after = economyService.spend(connection, guildId, player.userId(), total, TICKET_REASON);
                if (after.isEmpty()) {
                    throw new Abort(PurchaseStatus.INSUFFICIENT_FUNDS, round);
                }
                return new Purchase(PurchaseStatus.OK, "", round, picks, after.getAsLong(),
                        repository.countUserTickets(connection, round.id(), player.userId()));
            });
        } catch (Abort abort) {
            try (Connection connection = databaseManager.getConnection()) {
                LottoRound round = repository.findById(connection, abort.round.id()).orElse(abort.round);
                Set<String> owned = repository.userCombos(connection, round.id(), player.userId());
                long balance = economyService.getBalance(connection, guildId, player.userId());
                PurchaseStatus status = abort.status != null ? abort.status : check(round, picks, owned, balance);
                if (status == PurchaseStatus.OK) {
                    status = PurchaseStatus.LIMIT;   // 그 사이 상태가 바뀐 경우. 다시 시도하면 된다.
                }
                return new Purchase(status, "", round, picks, balance, owned.size());
            }
        } catch (IllegalArgumentException e) {
            return new Purchase(PurchaseStatus.INVALID_NUMBERS, e.getMessage(), null, picks, 0, 0);
        }
    }

    // ===== 추첨 =====

    /**
     * 추첨 시각이 지난 모든 회차를 추첨한다. 스케줄러가 1분마다, 봇이 시작될 때 한 번 호출한다.
     * 한 회차에서 오류가 나도 나머지는 계속 처리한다. 실패한 회차는 OPEN으로 남아 다음 호출 때 다시 추첨된다.
     */
    public List<DrawResult> processDueRounds() throws SQLException {
        List<Long> due;
        try (Connection connection = databaseManager.getConnection()) {
            due = repository.findDueOpenIds(connection, clock.millis());
        }
        List<DrawResult> results = new ArrayList<>();
        for (long roundId : due) {
            try {
                draw(roundId).ifPresent(results::add);
            } catch (SQLException | RuntimeException e) {
                log.error("로또 회차 {} 추첨에 실패했습니다. 다음 확인 때 다시 추첨합니다: {}", roundId, e.getMessage());
            }
        }
        return results;
    }

    /**
     * 한 회차를 추첨한다. 모든 단계가 하나의 트랜잭션이다.
     *
     * @return 이번 호출로 추첨(또는 판매 0장 처리)했으면 결과. 이미 추첨했거나 아직 시각이 안 되었으면 비어 있다.
     */
    public Optional<DrawResult> draw(long roundId) throws SQLException {
        long now = clock.millis();
        LottoRound before;
        try (Connection connection = databaseManager.getConnection()) {
            before = repository.findById(connection, roundId).orElse(null);
        }
        if (before == null || before.status() != LottoRound.Status.OPEN) {
            return Optional.empty();
        }
        // 당첨 번호는 추첨 시점에 뽑는다. (미리 정해 두지 않는다)
        LottoNumbers winning = drawNumbers(before.config());
        try {
            return Optional.of(databaseManager.executeInTransaction(connection -> {
                // 트랜잭션의 첫 문장으로 OPEN→DRAWN 조건부 변경: 동시에 여러 번 호출해도 한 번만 통과한다.
                if (!repository.markDrawn(connection, roundId, winning, now)) {
                    throw new Abort(null, null);
                }
                List<LottoTicket> tickets = repository.findTickets(connection, roundId);
                long[] counts = new long[LottoConfig.RANKS + 1];
                long firstEach = 0;
                if (tickets.isEmpty()) {
                    repository.markNoSales(connection, roundId);
                } else {
                    firstEach = settleTickets(connection, before, winning, tickets, counts);
                }
                LottoRound drawn = repository.findById(connection, roundId).orElseThrow();
                LottoRound next = createRound(connection, before.guildId());
                return new DrawResult(drawn, counts,
                        tickets.isEmpty() ? List.of() : repository.winnerNames(connection, roundId, 1),
                        tickets.isEmpty() ? List.of() : repository.winnerNames(connection, roundId, 2),
                        tickets.size(), before.config().ticketPrice() * tickets.size(), firstEach, next,
                        bonusHits(tickets, winning));
            }));
        } catch (Abort abort) {
            return Optional.empty();
        }
    }

    /** 티켓별 등수와 지급액을 기록하고 사용자별로 합산해 지급한다. @return 1등 한 장의 지급액 */
    private long settleTickets(Connection connection, LottoRound round, LottoNumbers winning,
                               List<LottoTicket> tickets, long[] counts) throws SQLException {
        LottoConfig roundConfig = round.config();
        int[] ranks = new int[tickets.size()];
        int[] matches = new int[tickets.size()];
        for (int i = 0; i < tickets.size(); i++) {
            matches[i] = tickets.get(i).matchesWith(winning);   // 보너스 번호가 있으면 포함한다
            ranks[i] = roundConfig.rankFor(matches[i]);
            counts[ranks[i]]++;
        }
        counts[0] = 0;   // 꽝은 세지 않는다
        long firstEach = counts[1] == 0 ? 0 : roundConfig.prize(1) / counts[1];   // 균등 분할(내림)

        Map<Long, Long> payoutByUser = new LinkedHashMap<>();
        for (int i = 0; i < tickets.size(); i++) {
            LottoTicket ticket = tickets.get(i);
            long payout = switch (ranks[i]) {
                case 0 -> 0;
                case 1 -> firstEach;
                default -> roundConfig.prize(ranks[i]);
            };
            repository.updateTicketResult(connection, ticket.id(), matches[i], ranks[i], payout);
            if (payout > 0) {
                payoutByUser.merge(ticket.userId(), payout, Long::sum);
            }
        }
        for (Map.Entry<Long, Long> entry : payoutByUser.entrySet()) {
            economyService.credit(connection, round.guildId(), entry.getKey(), entry.getValue(), PRIZE_REASON);
        }
        return firstEach;
    }

    private static int bonusHits(List<LottoTicket> tickets, LottoNumbers winning) {
        return (int) tickets.stream().filter(t -> t.bonusHit(winning)).count();
    }

    /** 범위 안에서 서로 다른 번호를 SecureRandom(기본)으로 뽑는다. */
    LottoNumbers drawNumbers(LottoConfig roundConfig) {
        return randomPicks(roundConfig, 1, Set.of()).get(0);
    }

    // ===== 취소 (정상 운영에서는 쓰지 않음) =====

    /**
     * 판매 중인 회차를 취소하고 모든 티켓과 보너스 번호 구매액을 전액 환불한 뒤 다음 회차를 만든다. 하나의 트랜잭션이다.
     *
     * @return 이번 호출로 취소되었으면 true
     */
    public boolean cancelRound(long roundId) throws SQLException {
        return databaseManager.executeInTransaction(connection -> {
            if (!repository.markCanceled(connection, roundId)) {
                return false;
            }
            LottoRound round = repository.findById(connection, roundId).orElseThrow();
            Map<Long, Long> refunds = new LinkedHashMap<>();
            for (LottoTicket ticket : repository.findTickets(connection, roundId)) {
                refunds.merge(ticket.userId(), round.config().ticketPrice(), Long::sum);
            }
            for (Map.Entry<Long, Long> entry : refunds.entrySet()) {
                economyService.credit(connection, round.guildId(), entry.getKey(), entry.getValue(), REFUND_REASON);
            }
            // 이 회차 티켓에 산 상점 보너스 번호도 함께 환불한다. (상점 전용 사유)
            for (Map.Entry<Long, Long> entry : repository.bonusSpendByUser(connection, roundId).entrySet()) {
                economyService.credit(connection, round.guildId(), entry.getKey(), entry.getValue(),
                        ShopService.LOTTO_BONUS_REFUND_REASON);
            }
            createRound(connection, round.guildId());
            return true;
        });
    }

    // ===== 조회 =====

    /** /내로또 */
    public MyLotto myLotto(long guildId, String guildName, RacePlayer player) throws SQLException {
        return databaseManager.executeInTransaction(connection -> {
            userRepository.ensureGuildAndUser(connection, guildId, guildName, player.userId(), player.username(),
                    player.displayName());
            LottoRound round = openRound(connection, guildId);
            long[] totals = repository.userTotals(connection, guildId, player.userId());
            return new MyLotto(round, repository.findUserTickets(connection, round.id(), player.userId()),
                    repository.findUserWinningTickets(connection, guildId, player.userId(), WINNING_HISTORY_SIZE),
                    totals[0], totals[1]);
        });
    }

    /** /로또결과: 가장 최근에 추첨한 회차. 없으면 비어 있다. */
    public Optional<DrawResult> latestResult(long guildId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            Optional<LottoRound> round = repository.findLatestDrawn(connection, guildId);
            if (round.isEmpty()) {
                return Optional.empty();
            }
            LottoRound r = round.get();
            long[] counts = repository.rankCounts(connection, r.id());
            int tickets = repository.countTickets(connection, r.id());
            long firstEach = counts[1] == 0 ? 0 : r.config().prize(1) / counts[1];
            return Optional.of(new DrawResult(r, counts, repository.winnerNames(connection, r.id(), 1),
                    repository.winnerNames(connection, r.id(), 2), tickets, r.config().ticketPrice() * tickets,
                    firstEach, null, bonusHits(repository.findTickets(connection, r.id()), r.winning())));
        }
    }

    // ===== 설정 =====

    public void setAnnounceChannel(long guildId, String guildName, RacePlayer admin, long channelId)
            throws SQLException {
        databaseManager.executeInTransaction(connection -> {
            userRepository.ensureGuildAndUser(connection, guildId, guildName, admin.userId(), admin.username(),
                    admin.displayName());
            repository.saveAnnounceChannel(connection, guildId, channelId);
            return null;
        });
    }

    public OptionalLong announceChannel(long guildId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return repository.findAnnounceChannel(connection, guildId);
        }
    }

    public long now() {
        return clock.millis();
    }

    private static final class Abort extends RuntimeException {

        private final transient PurchaseStatus status;
        private final transient LottoRound round;

        Abort(PurchaseStatus status, LottoRound round) {
            super(null, null, false, false);
            this.status = status;
            this.round = round;
        }
    }
}
