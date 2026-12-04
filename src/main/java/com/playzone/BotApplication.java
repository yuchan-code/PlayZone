
package com.playzone;

import com.playzone.command.SlashCommandRegistrar;
import com.playzone.config.BotConfig;
import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.listener.AttendanceCommandListener;
import com.playzone.listener.Card21Listener;
import com.playzone.listener.NumberGuessListener;
import com.playzone.listener.LottoDrawTask;
import com.playzone.listener.LottoListener;
import com.playzone.listener.ShopListener;
import com.playzone.listener.TransferListener;
import com.playzone.listener.UserDuelListener;
import com.playzone.listener.CardDuelListener;
import com.playzone.listener.EconomyCommandListener;
import com.playzone.listener.HorseRaceListener;
import com.playzone.listener.ProfileCommandListener;
import com.playzone.listener.ReadyListener;
import com.playzone.listener.SlashCommandListener;
import com.playzone.listener.UserStatsListener;
import com.playzone.repository.AttendanceRepository;
import com.playzone.repository.Card21Repository;
import com.playzone.repository.CardPvpRepository;
import com.playzone.repository.NumberGuessRepository;
import com.playzone.repository.LottoRepository;
import com.playzone.repository.ShopRepository;
import com.playzone.repository.TransferRepository;
import com.playzone.repository.CardDuelRepository;
import com.playzone.repository.CooldownRepository;
import com.playzone.repository.BalanceRankingRepository;
import com.playzone.repository.HorseRaceBetRepository;
import com.playzone.repository.HorseRaceRepository;
import com.playzone.repository.UserRepository;
import com.playzone.repository.WalletRepository;
import com.playzone.service.ActiveRaceRegistry;
import com.playzone.service.AttendanceService;
import com.playzone.service.Card21Service;
import com.playzone.service.CardPvpService;
import com.playzone.service.DuelInviteRegistry;
import com.playzone.service.NumberGuessService;
import com.playzone.service.LottoService;
import com.playzone.service.PendingLottoPurchases;
import com.playzone.service.PendingShopPurchases;
import com.playzone.service.ShopService;
import com.playzone.service.PendingTransfers;
import com.playzone.service.TransferService;
import com.playzone.service.CardDuelService;
import com.playzone.service.EconomyService;
import com.playzone.service.HorseBettingService;
import com.playzone.service.HorseRaceService;
import com.playzone.service.MoneyClaimService;
import com.playzone.service.UserStatsService;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.OnlineStatus;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.exceptions.InvalidTokenException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.Collections;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledExecutorService;

/**
 * PlayZone 진입점.
 *
 * 데이터베이스를 준비하고, 환경변수에서 토큰을 읽어 Discord에 로그인한 뒤,
 * 봇이 준비되면 전역 슬래시 명령어를 등록한다.
 */
public class BotApplication {

    private static final Logger log =
            LoggerFactory.getLogger(BotApplication.class);

    /**
     * 멤버 목록에서 봇 이름 아래에 표시되는 커스텀 상태 문구
     */
    private static final String STATUS_MESSAGE =
            "다양한 게임과 함께하는 PlayZone!";

    /**
     * 동시에 진행할 수 있는 경마 경주의 최대 수 (Discord 메시지 수정 요청이 폭증하지 않도록 제한)
     */
    private static final int MAX_CONCURRENT_RACES = 20;

    public static void main(String[] args) {

        // 1. 토큰이 설정되어 있는지 확인한다.
        if (!BotConfig.hasToken()) {
            log.error(
                    "환경변수 {} 가 설정되어 있지 않습니다. " +
                            "Windows 사용자 환경변수에 등록한 뒤 IntelliJ를 완전히 재시작하세요.",
                    BotConfig.TOKEN_ENV_NAME
            );

            System.exit(1);
        }

        // 2. 데이터베이스를 준비한다.
        DatabaseManager databaseManager = new DatabaseManager();

        try {
            new DatabaseInitializer(databaseManager).initialize();

        } catch (SQLException e) {
            log.error(
                    "데이터베이스를 준비하지 못했습니다. 위치: {} / 원인: {}",
                    databaseManager.getDatabasePath(),
                    e.getMessage()
            );

            System.exit(1);
        }

        try {

            // 3. 경제 시스템과 출석 기능에 필요한 객체를 조립한다.
            // (Repository -> Service 순서로 전달한다. 출석 보상은 EconomyService를 통해 지급된다.)
            EconomyService economyService =
                    new EconomyService(
                            new WalletRepository(databaseManager),
                            databaseManager
                    );
            AttendanceService attendanceService =
                    new AttendanceService(
                            new AttendanceRepository(databaseManager),
                            economyService,
                            databaseManager
                    );
            // /돈줘: 쿨타임(10분)과 보상(1,000원). 지급은 EconomyService를 통해 처리된다.
            MoneyClaimService moneyClaimService =
                    new MoneyClaimService(
                            new CooldownRepository(),
                            new UserRepository(),
                            economyService,
                            databaseManager
                    );

            // /경마: AI 대결 경마. 경주 화면은 별도 스레드에서 1초 간격으로 갱신된다.
            ScheduledExecutorService raceScheduler =
                    Executors.newScheduledThreadPool(2, runnable -> {
                        Thread thread = new Thread(runnable, "horse-race");
                        thread.setDaemon(true);
                        return thread;
                    });
            HorseRaceRepository horseRaceRepository = new HorseRaceRepository(databaseManager);
            HorseRaceService horseRaceService = new HorseRaceService(horseRaceRepository);
            ActiveRaceRegistry activeRaceRegistry =
                    new ActiveRaceRegistry(MAX_CONCURRENT_RACES);

            // 경마 베팅. 이전 실행에서 정산되지 못하고 남은 베팅은 모두 환불한다.
            // (봇이 새로 시작되었다면 진행 중인 경주는 없으므로, 남아 있는 베팅은 모두 비정상 상태이다.)
            HorseBettingService horseBettingService =
                    new HorseBettingService(
                            new HorseRaceBetRepository(),
                            economyService,
                            new UserRepository(),
                            databaseManager
                    );
            try {
                int refunded = horseBettingService.refundOrphanedBets();
                if (refunded > 0) {
                    log.warn("이전 실행에서 정산되지 못한 경마 베팅 {}건을 환불했습니다.", refunded);
                }
            } catch (SQLException e) {
                // 환불하지 못한 베팅은 10분 뒤 해당 사용자의 다음 베팅 때 자동으로 환불된다.
                log.error("남은 경마 베팅을 환불하지 못했습니다: {}", e.getMessage());
            }

            // 카드 대결: 선택형 베팅 게임. 베팅 차감과 지급은 EconomyService를 통해서만 처리한다.
            CardDuelService cardDuelService =
                    new CardDuelService(
                            new CardDuelRepository(),
                            new UserRepository(),
                            economyService,
                            databaseManager
                    );
            try {
                // 봇이 다시 시작되면 자동 공개 예약이 사라지므로, 결과가 공개되지 않은 게임은 모두
                // 이미 정해진 결과대로 정산한다. (정산이 불가능하면 취소하고 베팅을 전액 환불한다.)
                int recovered = cardDuelService.recoverPendingGames();
                if (recovered > 0) {
                    log.warn("이전 실행에서 마무리되지 못한 카드 대결 {}건을 정산했습니다.", recovered);
                }
            } catch (SQLException e) {
                // 처리하지 못한 게임은 해당 사용자의 다음 게임 시작 때 자동으로 처리된다.
                log.error("마무리되지 못한 카드 대결을 정산하지 못했습니다: {}", e.getMessage());
            }

            // 21점 카드게임: 베팅 필수 게임. 진행 중인 게임은 메모리에만 있으므로,
            // 이전 실행에서 정산되지 못하고 남은 베팅은 모두 환불한다.
            Card21Service card21Service =
                    new Card21Service(new Card21Repository(), new UserRepository(),
                            economyService, databaseManager);
            try {
                int refunded = card21Service.refundOrphanedBets();
                if (refunded > 0) {
                    log.warn("이전 실행에서 정산되지 못한 21점 카드게임 베팅 {}건을 환불했습니다.", refunded);
                }
            } catch (SQLException e) {
                // 환불하지 못한 베팅은 해당 사용자의 다음 게임 시작 때 자동으로 환불된다.
                log.error("남은 21점 카드게임 베팅을 환불하지 못했습니다: {}", e.getMessage());
            }

            // 숫자 맞추기: 베팅 필수 게임. 진행 중인 게임은 DB에 있으므로, 봇이 다시 시작되면
            // 끝나지 않은 게임의 남은 기회를 자동 진행해 정해진 정답대로 정산한다.
            NumberGuessService numberGuessService =
                    new NumberGuessService(new NumberGuessRepository(), new UserRepository(),
                            economyService, databaseManager);
            try {
                int recovered = numberGuessService.recoverPendingGames();
                if (recovered > 0) {
                    log.warn("이전 실행에서 마무리되지 못한 숫자 맞추기 {}건을 정산했습니다.", recovered);
                }
            } catch (SQLException e) {
                // 처리하지 못한 게임은 해당 사용자의 다음 게임 시작 때 다시 처리된다.
                log.error("마무리되지 못한 숫자 맞추기를 정산하지 못했습니다: {}", e.getMessage());
            }

            // 카드 대결 유저 대결: 공개되지 않은 게임은 DB에 남으므로, 봇이 다시 시작되면 정해진 결과대로 정산한다.
            CardPvpService cardPvpService = new CardPvpService(new CardPvpRepository(), new UserRepository(),
                    economyService, databaseManager);
            try {
                int recovered = cardPvpService.recoverPendingGames();
                if (recovered > 0) {
                    log.warn("이전 실행에서 마무리되지 못한 카드 유저 대결 {}건을 정산했습니다.", recovered);
                }
            } catch (SQLException e) {
                log.error("마무리되지 못한 카드 유저 대결을 정산하지 못했습니다: {}", e.getMessage());
            }
            // 유저 대결 초대는 재화 차감 전 단계라 메모리에만 둔다. (경마 유저 대결의 남은 베팅은 위의 경마 복구가 환불한다)
            DuelInviteRegistry duelInviteRegistry = new DuelInviteRegistry();

            // 송금: 확인 대기는 재화 이동 전 단계라 메모리에만 둔다. 잔액 변경은 EconomyService로만 한다.
            TransferService transferService = new TransferService(new TransferRepository(),
                    new AttendanceRepository(databaseManager), new UserRepository(), economyService, databaseManager);

            // 주간 로또: 회차와 티켓은 DB에 있다. 추첨은 Discord 연결 뒤 스케줄러가 1분마다 확인한다.
            LottoService lottoService = new LottoService(new LottoRepository(), new UserRepository(),
                    economyService, databaseManager);

            // 상점: 첫 상품은 로또 보너스 번호. 확인 대기는 재화 이동 전 단계라 메모리에만 둔다.
            ShopService shopService = new ShopService(new ShopRepository(), new LottoRepository(), economyService,
                    databaseManager);

            // /내정보: 기존 게임별 전적(순수 승패)을 합산한다. /랭킹: 서버별 잔액 순위.
            UserStatsService userStatsService =
                    new UserStatsService(horseRaceService, cardDuelService, card21Service, cardPvpService,
                            numberGuessService,
                            new BalanceRankingRepository(databaseManager));

            // 4. Discord 봇에 로그인한다.
            // create()를 사용하여 일반 JDA 빌더 설정을 사용한다.
            // 기존처럼 Gateway Intent는 별도로 활성화하지 않는다.
            JDA jda = JDABuilder.create(
                            BotConfig.requireToken(),
                            Collections.emptyList()
                    )
                    .setStatus(OnlineStatus.ONLINE)
                    .setActivity(Activity.customStatus(STATUS_MESSAGE))
                    .addEventListeners(
                            new ReadyListener(),
                            new SlashCommandListener(),
                            new AttendanceCommandListener(attendanceService),
                            new ProfileCommandListener(attendanceService),
                            new EconomyCommandListener(economyService, moneyClaimService),
                            new TransferListener(transferService, new PendingTransfers(), raceScheduler),
                            new LottoListener(lottoService, new PendingLottoPurchases(), raceScheduler),
                            new ShopListener(shopService, new PendingShopPurchases(), raceScheduler),
                            new HorseRaceListener(horseRaceService, horseBettingService, raceScheduler, activeRaceRegistry),
                            new CardDuelListener(cardDuelService, cardPvpService, raceScheduler),
                            new UserDuelListener(duelInviteRegistry, horseRaceService, horseBettingService,
                                    horseRaceRepository, cardPvpService, raceScheduler),
                            new Card21Listener(card21Service, raceScheduler),
                            new NumberGuessListener(numberGuessService, raceScheduler),
                            new UserStatsListener(userStatsService)
                    )
                    .build();

            // 5. 프로그램이 종료될 때 경주 스케줄러와 Discord 연결을 닫는다.
            Runtime.getRuntime().addShutdownHook(
                    new Thread(() -> {
                        raceScheduler.shutdownNow();
                        jda.shutdown();
                    })
            );

            // 6. Discord 연결이 준비될 때까지 기다린다.
            jda.awaitReady();

            // 로또: 바로 한 번(밀린 회차 추첨) 실행하고, 이후 매 분 정각 직후(1초 뒤)마다 추첨 대상 회차를 확인한다.
            // 정각에 맞춰 두면 21:00 추첨이 최대 1분 늦어지지 않고 21:00:01쯤 처리된다.
            LottoDrawTask lottoDrawTask = new LottoDrawTask(lottoService, LottoDrawTask.jdaSender(jda));
            raceScheduler.execute(lottoDrawTask);
            raceScheduler.scheduleAtFixedRate(lottoDrawTask,
                    LottoDrawTask.millisUntilNextCheck(System.currentTimeMillis()),
                    LottoDrawTask.CHECK_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);

            // 7. 준비가 끝나면 전역 슬래시 명령어를 등록한다.
            new SlashCommandRegistrar().registerGlobalCommands(jda);

        } catch (InvalidTokenException e) {

            log.error(
                    "토큰이 올바르지 않습니다. Developer Portal에서 토큰을 다시 발급받아 " +
                            "환경변수 {} 를 갱신하세요.",
                    BotConfig.TOKEN_ENV_NAME
            );

            System.exit(1);

        } catch (InterruptedException e) {

            Thread.currentThread().interrupt();

            log.error("봇 시작 중 작업이 중단되었습니다.");

            System.exit(1);

        } catch (Exception e) {

            // 토큰이 노출되지 않도록 예외 종류만 기록한다.
            log.error(
                    "봇 시작에 실패했습니다. 오류 종류: {}",
                    e.getClass().getSimpleName()
            );

            System.exit(1);
        }
    }
}
