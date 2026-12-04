package com.playzone.service;

import com.playzone.database.DatabaseManager;
import com.playzone.model.LottoTicket;
import com.playzone.model.RacePlayer;
import com.playzone.repository.LottoRepository;
import com.playzone.repository.ShopRepository;
import com.playzone.repository.ShopRepository.TicketInRound;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.random.RandomGenerator;

/**
 * 상점(/상점)의 구매 규칙을 담당하는 클래스. 상품은 {@link ShopCatalog}에 있다.
 *
 * 로또 보너스 번호
 * - 이번 회차(판매 중, 마감 전) 내 티켓 한 장에 번호 1개를 붙인다. 티켓 번호와 겹치지 않는 범위 안의 번호이다.
 * - 티켓당 1개. 한 번 사면 바꾸거나 환불할 수 없다. (회차 취소 시에만 LottoService가 환불한다)
 * - 구매는 한 트랜잭션이다: ① 조건부 UPDATE로 보너스 번호 설정(티켓, 주인, 서버, 보너스 없음, 회차 OPEN, 마감 전)
 *   → ② EconomyService.spend → ③ 구매 기록. 하나라도 실패하면 모두 취소되어 티켓도 그대로이다.
 * - ①이 트랜잭션의 첫 문장이라서 같은 티켓에 동시에 요청해도 한 번만 통과하고, 추첨과도 직렬화된다.
 *   구매 기록에는 티켓별 유니크 인덱스가 있어 DB 수준에서도 중복이 막힌다.
 */
public class ShopService {

    /** wallet_transactions.reason: 로또 보너스 번호 구매 (SPEND) */
    public static final String LOTTO_BONUS_REASON = "SHOP_LOTTO_BONUS";

    /** wallet_transactions.reason: 회차 취소로 보너스 번호 구매액 환불 (EARN) */
    public static final String LOTTO_BONUS_REFUND_REASON = "SHOP_LOTTO_BONUS_REFUND";

    /** 보너스를 고를 티켓 목록에 보여줄 최대 장수 (Select Menu) */
    public static final int MAX_TICKET_CHOICES = 10;

    public enum Status {
        OK,
        NO_TICKET,
        CLOSED,
        ALREADY_HAS_BONUS,
        INVALID_NUMBER,
        INSUFFICIENT_FUNDS
    }

    /**
     * 보너스 구매 확인(미리 보기) 또는 구매 결과.
     *
     * @param balance 미리 보기: 현재 잔액 / 구매 완료: 구매 뒤 잔액
     * @param message INVALID_NUMBER의 이유 등
     */
    public record BonusPurchase(Status status, String message, LottoTicket ticket, int bonus, long price,
                                long balance) {

        public boolean ok() {
            return status == Status.OK;
        }
    }

    private final LottoConfig lottoConfig;
    private final ShopRepository repository;
    private final LottoRepository lottoRepository;
    private final EconomyService economyService;
    private final DatabaseManager databaseManager;
    private final Clock clock;
    private final RandomGenerator random;

    public ShopService(ShopRepository repository, LottoRepository lottoRepository, EconomyService economyService,
                       DatabaseManager databaseManager) {
        this(LottoConfig.DEFAULT, repository, lottoRepository, economyService, databaseManager, Clock.systemUTC(),
                new SecureRandom());
    }

    public ShopService(LottoConfig lottoConfig, ShopRepository repository, LottoRepository lottoRepository,
                       EconomyService economyService, DatabaseManager databaseManager, Clock clock,
                       RandomGenerator random) {
        this.lottoConfig = lottoConfig;
        this.repository = repository;
        this.lottoRepository = lottoRepository;
        this.economyService = economyService;
        this.databaseManager = databaseManager;
        this.clock = clock;
        this.random = random;
    }

    /** 판매 중인 상품 목록 */
    public List<ShopCatalog.ShopItem> items() {
        return ShopCatalog.items(lottoConfig);
    }

    public long getBalance(long guildId, long userId) throws SQLException {
        return economyService.getBalance(guildId, userId);
    }

    // ===== 로또 보너스 번호 =====

    /** 보너스를 붙일 수 있는 내 티켓 (이 서버, 판매 중이고 마감 전인 회차, 보너스 없음, 최대 10장) */
    public List<LottoTicket> bonusEligibleTickets(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return repository.findBonusEligibleTickets(connection, guildId, userId, clock.millis(), MAX_TICKET_CHOICES);
        }
    }

    /**
     * 보너스 구매 확인 화면용 미리 보기. 재화를 차감하지 않는다.
     *
     * @param bonus 직접 고른 번호. null이면 자동(무작위)으로 고른다.
     */
    public BonusPurchase previewBonus(long guildId, long userId, long ticketId, Integer bonus) throws SQLException {
        long price = ShopCatalog.LOTTO_BONUS_PRICE;
        try (Connection connection = databaseManager.getConnection()) {
            long balance = economyService.getBalance(connection, guildId, userId);
            Optional<TicketInRound> found = repository.findTicket(connection, ticketId, lottoRepository);
            Status base = baseCheck(found, guildId, userId);
            if (base != Status.OK) {
                return new BonusPurchase(base, "", found.map(TicketInRound::ticket).orElse(null), 0, price, balance);
            }
            TicketInRound target = found.get();
            int chosen = bonus == null ? randomBonus(target) : bonus;
            String invalid = numberProblem(target, chosen);
            if (invalid != null) {
                return new BonusPurchase(Status.INVALID_NUMBER, invalid, target.ticket(), chosen, price, balance);
            }
            if (balance < price) {
                return new BonusPurchase(Status.INSUFFICIENT_FUNDS, "", target.ticket(), chosen, price, balance);
            }
            return new BonusPurchase(Status.OK, "", target.ticket(), chosen, price, balance);
        }
    }

    /** 보너스 번호를 산다. 확인 시점에 모든 조건을 다시 검사한다. 실패하면 아무 것도 바뀌지 않는다. */
    public BonusPurchase buyBonus(long guildId, long userId, long ticketId, int bonus) throws SQLException {
        long price = ShopCatalog.LOTTO_BONUS_PRICE;
        Optional<TicketInRound> found;
        try (Connection connection = databaseManager.getConnection()) {
            found = repository.findTicket(connection, ticketId, lottoRepository);
        }
        Status base = baseCheck(found, guildId, userId);
        if (base != Status.OK) {
            return failure(base, "", found.map(TicketInRound::ticket).orElse(null), bonus, guildId, userId);
        }
        String invalid = numberProblem(found.get(), bonus);
        if (invalid != null) {
            return failure(Status.INVALID_NUMBER, invalid, found.get().ticket(), bonus, guildId, userId);
        }
        long now = clock.millis();
        try {
            return databaseManager.executeInTransaction(connection -> {
                // ① 첫 문장: 조건부 UPDATE. 1행이 바뀔 때만 진행한다.
                if (!repository.setLottoBonusIfAllowed(connection, guildId, userId, ticketId, bonus, now)) {
                    throw new Abort(null);
                }
                // ② 차감
                OptionalLong after = economyService.spend(connection, guildId, userId, price, LOTTO_BONUS_REASON);
                if (after.isEmpty()) {
                    throw new Abort(Status.INSUFFICIENT_FUNDS);
                }
                // ③ 구매 기록 (티켓별 유니크 인덱스로 DB 수준 중복 방지)
                repository.insertPurchase(connection, guildId, userId, ShopCatalog.LOTTO_BONUS, price, ticketId,
                        "bonus=" + bonus, now);
                TicketInRound updated = repository.findTicket(connection, ticketId, lottoRepository).orElseThrow();
                return new BonusPurchase(Status.OK, "", updated.ticket(), bonus, price, after.getAsLong());
            });
        } catch (Abort abort) {
            // 트랜잭션 전체가 취소된 상태이다. 어떤 조건에 걸렸는지 다시 읽어 구분한다.
            Status status = abort.status;
            if (status == null) {
                try (Connection connection = databaseManager.getConnection()) {
                    status = baseCheck(repository.findTicket(connection, ticketId, lottoRepository), guildId, userId);
                }
                if (status == Status.OK) {
                    status = Status.CLOSED;
                }
            }
            return failure(status, "", found.get().ticket(), bonus, guildId, userId);
        }
    }

    /** 티켓이 있고, 이 서버의 내 티켓이며, 회차가 판매 중이고 마감 전이며, 아직 보너스가 없는지 */
    private Status baseCheck(Optional<TicketInRound> found, long guildId, long userId) {
        if (found.isEmpty() || found.get().guildId() != guildId || found.get().ticket().userId() != userId) {
            return Status.NO_TICKET;   // 다른 사람, 다른 서버의 티켓은 없는 것처럼 다룬다
        }
        if (!found.get().round().onSale(clock.millis())) {
            return Status.CLOSED;
        }
        if (found.get().ticket().hasBonus()) {
            return Status.ALREADY_HAS_BONUS;
        }
        return Status.OK;
    }

    /** 보너스 번호 규칙 위반 이유. 문제가 없으면 null */
    private static String numberProblem(TicketInRound target, int bonus) {
        LottoConfig config = target.round().config();
        if (bonus < config.minNumber() || bonus > config.maxNumber()) {
            return "보너스 번호는 " + config.minNumber() + "~" + config.maxNumber() + " 사이여야 합니다. (입력: " + bonus + ")";
        }
        if (target.ticket().numbers().numbers().contains(bonus)) {
            return "티켓에 이미 있는 번호는 보너스 번호로 고를 수 없습니다. (입력: " + bonus + ")";
        }
        return null;
    }

    /** 티켓 번호와 겹치지 않는 범위 안의 무작위 번호 */
    private int randomBonus(TicketInRound target) {
        LottoConfig config = target.round().config();
        List<Integer> candidates = new ArrayList<>();
        for (int n = config.minNumber(); n <= config.maxNumber(); n++) {
            if (!target.ticket().numbers().numbers().contains(n)) {
                candidates.add(n);
            }
        }
        return candidates.get(random.nextInt(candidates.size()));
    }

    /** 직접 입력한 문자열을 번호로 바꾼다. 숫자가 아니면 IllegalArgumentException */
    public static int parseBonus(String text) {
        try {
            return Integer.parseInt(text == null ? "" : text.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("보너스 번호는 숫자로 입력해 주세요. (입력: " + text + ")");
        }
    }

    private BonusPurchase failure(Status status, String message, LottoTicket ticket, int bonus, long guildId,
                                  long userId) throws SQLException {
        return new BonusPurchase(status, message, ticket, bonus, ShopCatalog.LOTTO_BONUS_PRICE,
                economyService.getBalance(guildId, userId));
    }

    private static final class Abort extends RuntimeException {

        private final transient Status status;

        Abort(Status status) {
            super(null, null, false, false);
            this.status = status;
        }
    }
}
