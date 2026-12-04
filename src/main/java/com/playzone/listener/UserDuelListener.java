package com.playzone.listener;

import com.playzone.command.BetMessages;
import com.playzone.command.CardPvpEmbedFactory;
import com.playzone.command.CommandNames;
import com.playzone.command.DuelCustomId;
import com.playzone.command.HorseDuelEmbedFactory;
import com.playzone.model.BetPreview;
import com.playzone.model.BetSettlement;
import com.playzone.model.CardPvpGame;
import com.playzone.model.DuelBetPlacement;
import com.playzone.model.Horse;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RaceFrame;
import com.playzone.model.RaceMatch;
import com.playzone.model.RacePlayer;
import com.playzone.repository.HorseRaceRepository;
import com.playzone.service.CardPvpService;
import com.playzone.service.DuelInviteRegistry;
import com.playzone.service.DuelInviteRegistry.Game;
import com.playzone.service.DuelInviteRegistry.Invite;
import com.playzone.service.HorseBettingService;
import com.playzone.service.HorseDuelSelection;
import com.playzone.service.HorseRaceService;
import com.playzone.service.RacePlayback;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 같은 서버 사용자끼리의 1대1 대결(경마, 카드 대결)을 처리하는 리스너.
 *
 * /경마 베팅:금액 상대:@유저, /카드대결 베팅:금액 상대:@유저 로 시작한다. (상대를 생략하면 기존 PlayZone 대결)
 * 지갑은 직접 바꾸지 않는다. 경마는 HorseBettingService, 카드는 CardPvpService가 재화를 처리한다.
 *
 * 흐름
 * 1. 초대: 양쪽 잔액을 확인만 하고(차감 없음) 초대 메시지와 [수락] [거절]을 보여준다. 60초 뒤 만료된다.
 * 2. 수락(상대만): 양쪽 베팅을 한 트랜잭션으로 동시에 차감한다. 한쪽이라도 부족하면 아무도 차감되지 않는다.
 * 3-경마. 각자 서로 다른 말을 고른다. 60초 안에 둘 다 고르지 않으면 양쪽 모두 전액 환불한다.
 *        둘 다 고르면 기존 경주 엔진으로 경주한다. 출발 화면이 표시되는 순간 정해진 결과대로 정산과 전적을
 *        한 트랜잭션으로 처리하고, 이후에는 화면만 보여준다. (화면 실패, 삭제, 재시작과 무관)
 * 3-카드. 카드와 결과가 정해져 저장되고 각자 첫 번째 카드만 보인다. 참가자 누구든 결과 확인을 누르면 공개된다.
 *        3분이 지나면 자동 공개된다. 진행 화면을 보여주지 못하면 취소하고 양쪽 모두 환불한다.
 */
public class UserDuelListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(UserDuelListener.class);

    /** 경마 경주 화면 수정 간격(밀리초). PlayZone 대결과 같다. */
    private static final long FRAME_INTERVAL_MILLIS = HorseRaceListener.FRAME_INTERVAL_MILLIS;
    private static final long RESULT_DELAY_MILLIS = HorseRaceListener.RESULT_DELAY_MILLIS;

    /** 경마 말 선택 시간(밀리초) */
    static final long HORSE_SELECTION_MILLIS = DuelInviteRegistry.INVITE_TIMEOUT.toMillis();

    /** 카드 자동 공개까지의 시간(밀리초). 서비스의 방치 기준보다 약간 길다. */
    static final long CARD_AUTO_REVEAL_MILLIS = CardPvpService.REVEAL_TIMEOUT.toMillis() + 2_000;

    private final DuelInviteRegistry registry;
    private final HorseRaceService raceService;
    private final HorseBettingService bettingService;
    private final HorseRaceRepository raceRepository;
    private final CardPvpService cardService;
    private final ScheduledExecutorService scheduler;

    /** 초대 번호 → 초대 정보 (응답 전) */
    private final Map<Long, InviteInfo> invites = new ConcurrentHashMap<>();
    /** 초대 번호 → 진행 중인 경마 대결 */
    private final Map<Long, HorseDuel> horseDuels = new ConcurrentHashMap<>();
    /** 카드 게임 번호 → 진행 중인 카드 대결 */
    private final Map<Long, InviteInfo> cardDuels = new ConcurrentHashMap<>();

    public UserDuelListener(DuelInviteRegistry registry, HorseRaceService raceService,
                            HorseBettingService bettingService, HorseRaceRepository raceRepository,
                            CardPvpService cardService, ScheduledExecutorService scheduler) {
        this.registry = registry;
        this.raceService = raceService;
        this.bettingService = bettingService;
        this.raceRepository = raceRepository;
        this.cardService = cardService;
        this.scheduler = scheduler;
    }

    /** 초대한 서버, 두 참가자, 금액 */
    private record InviteInfo(Invite invite, String guildName, RacePlayer challenger, RacePlayer opponent) {
    }

    // ===== 초대 =====

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        Game game = switch (event.getName()) {
            case CommandNames.HORSE_RACE -> Game.HORSE_RACE;
            case CommandNames.CARD_DUEL -> Game.CARD_DUEL;
            default -> null;
        };
        OptionMapping opponentOption = event.getOption(CommandNames.OPTION_OPPONENT);
        if (game == null || opponentOption == null) {
            return;   // 상대가 없으면 기존 PlayZone 대결 리스너가 처리한다.
        }
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        String betOptionName = game == Game.HORSE_RACE ? CommandNames.HORSE_OPTION_BET : CommandNames.CARD_OPTION_BET;
        long minBet = game == Game.HORSE_RACE ? HorseBettingService.MIN_BET : CardPvpService.MIN_BET;
        OptionMapping betOption = event.getOption(betOptionName);
        if (betOption == null) {
            event.reply(BetMessages.betRequired(event.getName(), betOptionName, minBet)).setEphemeral(true).queue();
            return;
        }
        Member challenger = event.getMember();
        Member opponent = opponentOption.getAsMember();
        if (opponent == null) {
            event.reply("같은 서버의 사용자만 대결 상대로 초대할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        if (opponent.getUser().isBot()) {
            event.reply("봇은 초대할 수 없습니다. 상대를 생략하면 PlayZone과 대결합니다.").setEphemeral(true).queue();
            return;
        }
        if (opponent.getIdLong() == challenger.getIdLong()) {
            event.reply("자기 자신은 초대할 수 없습니다.").setEphemeral(true).queue();
            return;
        }
        long amount = betOption.getAsLong();
        long guildId = event.getGuild().getIdLong();
        try {
            // 초대 단계에서는 양쪽 잔액을 확인만 하고 차감하지 않는다.
            BetPreview mine = bettingService.previewBet(guildId, challenger.getIdLong(), amount);
            if (!mine.ok()) {
                event.reply(mine.status() == BetPreview.Status.AMOUNT_TOO_LOW
                        ? BetMessages.amountTooLow(minBet, amount)
                        : BetMessages.insufficientFunds(mine.balance(), amount, minBet)).setEphemeral(true).queue();
                return;
            }
            BetPreview theirs = bettingService.previewBet(guildId, opponent.getIdLong(), amount);
            if (!theirs.ok()) {
                event.reply("상대의 잔액이 베팅 금액보다 적어 초대할 수 없습니다.").setEphemeral(true).queue();
                return;
            }
        } catch (SQLException e) {
            log.error("대결 초대 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
            return;
        }

        DuelInviteRegistry.CreateResult created = registry.create(game, guildId,
                challenger.getIdLong(), opponent.getIdLong(), amount);
        switch (created.status()) {
            case SELF -> {
                event.reply("자기 자신은 초대할 수 없습니다.").setEphemeral(true).queue();
                return;
            }
            case CHALLENGER_BUSY -> {
                event.reply("이미 초대 중이거나 진행 중인 대결이 있습니다. 끝난 뒤에 다시 시도해 주세요.")
                        .setEphemeral(true).queue();
                return;
            }
            case OPPONENT_BUSY -> {
                event.reply("상대가 이미 다른 대결을 초대 중이거나 진행 중입니다.").setEphemeral(true).queue();
                return;
            }
            case CREATED -> {
                // 아래에서 초대 메시지를 보낸다.
            }
        }
        Invite invite = created.invite();
        InviteInfo info = new InviteInfo(invite, event.getGuild().getName(), player(challenger), player(opponent));
        invites.put(invite.id(), info);

        MessageEmbed embed = game == Game.HORSE_RACE
                ? HorseDuelEmbedFactory.invite(challenger.getEffectiveName(), opponent.getEffectiveName(), amount)
                : CardPvpEmbedFactory.invite(challenger.getEffectiveName(), opponent.getEffectiveName(), amount);
        event.reply(opponent.getAsMention()).addEmbeds(embed)
                .addComponents(HorseDuelEmbedFactory.inviteRow(invite.id()))
                .queue(hook -> scheduler.schedule(() -> expireInvite(hook, invite.id()),
                                DuelInviteRegistry.INVITE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS),
                        failure -> {
                            registry.expire(invite.id());
                            invites.remove(invite.id());
                        });
    }

    private void expireInvite(InteractionHook hook, long inviteId) {
        if (registry.expire(inviteId).isPresent()) {
            invites.remove(inviteId);
            hook.editOriginalEmbeds(HorseDuelEmbedFactory.inviteClosed("초대가 만료되었습니다."))
                    .setComponents(Collections.emptyList())
                    .queue(null, failure -> log.debug("만료된 초대 화면을 갱신하지 못했습니다."));
        }
    }

    private static RacePlayer player(Member member) {
        return new RacePlayer(member.getIdLong(), member.getUser().getName(), member.getEffectiveName());
    }

    // ===== 버튼 =====

    @Override
    public void onButtonInteraction(@NotNull ButtonInteractionEvent event) {
        String id = event.getComponentId();
        if (!DuelCustomId.isAccept(id) && !DuelCustomId.isDecline(id) && !DuelCustomId.isHorsePick(id)
                && !DuelCustomId.isCardReveal(id)) {
            return;   // 다른 기능의 버튼
        }
        if (!event.isFromGuild()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        if (DuelCustomId.isAccept(id) || DuelCustomId.isDecline(id)) {
            handleAnswer(event, DuelCustomId.isAccept(id));
        } else if (DuelCustomId.isHorsePick(id)) {
            handleHorsePick(event);
        } else {
            handleCardReveal(event);
        }
    }

    private void handleAnswer(ButtonInteractionEvent event, boolean accept) {
        Optional<Long> inviteId = DuelCustomId.parseInviteId(event.getComponentId());
        if (inviteId.isEmpty()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        long userId = event.getUser().getIdLong();
        DuelInviteRegistry.AnswerResult answer = accept
                ? registry.accept(inviteId.get(), userId)
                : registry.decline(inviteId.get(), userId);
        switch (answer.status()) {
            case NOT_OPPONENT -> {
                event.reply("초대받은 사용자만 수락하거나 거절할 수 있습니다.").setEphemeral(true).queue();
                return;
            }
            case NOT_PENDING -> {
                event.reply("이미 응답했거나 만료된 초대입니다.").setEphemeral(true).queue();
                return;
            }
            case EXPIRED -> {
                invites.remove(inviteId.get());
                event.editMessageEmbeds(HorseDuelEmbedFactory.inviteClosed("초대가 만료되었습니다."))
                        .setComponents(Collections.emptyList()).queue();
                return;
            }
            case DONE -> {
                // 아래에서 처리한다.
            }
        }
        InviteInfo info = invites.remove(inviteId.get());
        if (!accept) {
            event.editMessageEmbeds(HorseDuelEmbedFactory.inviteClosed(safeName(info, false) + "님이 대결을 거절했습니다."))
                    .setComponents(Collections.emptyList()).queue();
            return;
        }
        if (info == null) {   // 정보가 없으면 (이론상 없음) 대결을 시작하지 않는다.
            registry.finish(answer.invite());
            event.reply("대결 정보를 찾을 수 없습니다. 다시 초대해 주세요.").setEphemeral(true).queue();
            return;
        }
        // DB 처리 시간이 걸릴 수 있으므로 먼저 응답한다.
        event.deferEdit().queue(hook -> {
            if (info.invite().game() == Game.HORSE_RACE) {
                startHorseDuel(hook, info);
            } else {
                startCardDuel(hook, info);
            }
        }, failure -> registry.finish(info.invite()));
    }

    private static String safeName(InviteInfo info, boolean challenger) {
        if (info == null) {
            return "상대";
        }
        return challenger ? info.challenger().displayName() : info.opponent().displayName();
    }

    // ===== 경마 유저 대결 =====

    private void startHorseDuel(InteractionHook hook, InviteInfo info) {
        Invite invite = info.invite();
        DuelBetPlacement placement;
        try {
            placement = bettingService.placeDuelBets(invite.guildId(), info.guildName(), info.challenger(),
                    info.opponent(), invite.amount());
        } catch (SQLException e) {
            log.error("경마 대결 베팅 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            closeInvite(hook, info, "일시적인 오류로 대결을 시작하지 못했습니다.");
            return;
        }
        if (!placement.placed()) {
            closeInvite(hook, info, switch (placement.status()) {
                case FIRST_INSUFFICIENT_FUNDS -> info.challenger().displayName() + "님의 잔액이 부족해 대결이 취소되었습니다.";
                case SECOND_INSUFFICIENT_FUNDS -> info.opponent().displayName() + "님의 잔액이 부족해 대결이 취소되었습니다.";
                case FIRST_ALREADY_BETTING, SECOND_ALREADY_BETTING -> "이미 진행 중인 경마 베팅이 있어 대결이 취소되었습니다.";
                default -> "대결을 시작하지 못했습니다.";
            });
            return;
        }
        HorseDuel duel = new HorseDuel(info, placement.firstBetId(), placement.secondBetId(), hook);
        horseDuels.put(invite.id(), duel);
        hook.editOriginalEmbeds(selectionEmbed(duel))
                .setComponents(HorseDuelEmbedFactory.selectionRow(invite.id(), null, null))
                .queue(success -> scheduler.schedule(() -> selectionTimeout(duel), HORSE_SELECTION_MILLIS,
                                TimeUnit.MILLISECONDS),
                        failure -> {
                            // 말 선택 화면을 보여주지 못했다: 경주 시작 전이므로 양쪽 모두 환불한다.
                            log.warn("경마 대결 선택 화면을 표시하지 못해 환불합니다: {}", failure.getMessage());
                            if (duel.selection.close()) {
                                refundHorseDuel(duel);
                            }
                        });
    }

    private void closeInvite(InteractionHook hook, InviteInfo info, String reason) {
        registry.finish(info.invite());
        hook.editOriginalEmbeds(HorseDuelEmbedFactory.inviteClosed(reason))
                .setComponents(Collections.emptyList())
                .queue(null, failure -> log.debug("대결 화면을 갱신하지 못했습니다."));
    }

    private static MessageEmbed selectionEmbed(HorseDuel duel) {
        InviteInfo info = duel.info;
        return HorseDuelEmbedFactory.selection(info.challenger().displayName(), info.opponent().displayName(),
                info.invite().amount(), duel.selection.horseOf(info.challenger().userId()).orElse(null),
                duel.selection.horseOf(info.opponent().userId()).orElse(null));
    }

    private void handleHorsePick(ButtonInteractionEvent event) {
        Optional<DuelCustomId.HorsePick> parsed = DuelCustomId.parseHorsePick(event.getComponentId());
        HorseDuel duel = parsed.map(p -> horseDuels.get(p.inviteId())).orElse(null);
        if (duel == null) {
            event.reply("이미 끝났거나 찾을 수 없는 대결입니다.").setEphemeral(true).queue();
            return;
        }
        HorseDuelSelection.PickStatus status = duel.selection.pick(event.getUser().getIdLong(), parsed.get().horse());
        switch (status) {
            case NOT_PARTICIPANT -> event.reply("대결 참가자만 말을 고를 수 있습니다.").setEphemeral(true).queue();
            case ALREADY_PICKED -> event.reply("이미 말을 골랐습니다.").setEphemeral(true).queue();
            case HORSE_TAKEN -> event.reply("상대가 이미 고른 말입니다. 다른 말을 골라 주세요.").setEphemeral(true).queue();
            case CLOSED -> event.reply("말 선택 시간이 끝났습니다.").setEphemeral(true).queue();
            case PICKED -> {
                Horse picked = parsed.get().horse();
                event.editMessageEmbeds(selectionEmbed(duel))
                        .setComponents(HorseDuelEmbedFactory.selectionRow(duel.info.invite().id(), picked, null))
                        .queue(null, failure -> log.debug("말 선택 화면을 갱신하지 못했습니다."));
            }
            case BOTH_PICKED -> startHorseRace(event, duel);
        }
    }

    /** 선택 시간이 지났는데 둘 다 고르지 않았으면 대결을 취소하고 양쪽 모두 환불한다. */
    private void selectionTimeout(HorseDuel duel) {
        if (!duel.selection.close()) {
            return;   // 이미 둘 다 골라 경주가 시작되었다.
        }
        refundHorseDuel(duel);
        duel.hook.editOriginalEmbeds(HorseDuelEmbedFactory.selectionCanceled(
                        "말 선택 시간이 지나 대결이 취소되었습니다.", duel.info.invite().amount()))
                .setComponents(Collections.emptyList())
                .queue(null, failure -> log.debug("취소된 대결 화면을 갱신하지 못했습니다."));
    }

    private void refundHorseDuel(HorseDuel duel) {
        try {
            bettingService.refundDuel(duel.challengerBetId, duel.opponentBetId);
        } catch (SQLException e) {
            log.error("경마 대결 환불에 실패했습니다. 다음 봇 시작 때 환불됩니다: {}", e.getMessage());
        } finally {
            horseDuels.remove(duel.info.invite().id());
            registry.finish(duel.info.invite());
        }
    }

    private void startHorseRace(ButtonInteractionEvent event, HorseDuel duel) {
        InviteInfo info = duel.info;
        Horse challengerHorse = duel.selection.horseOf(info.challenger().userId()).orElseThrow();
        RaceMatch match;
        try {
            // 도전자의 말을 userHorse로 만든다. 상대의 말은 자동으로 반대 말(aiHorse)이 된다.
            match = raceService.createMatch(challengerHorse);
        } catch (RuntimeException e) {
            log.error("경마 대결 경주를 만들지 못했습니다: {}", e.getClass().getSimpleName());
            refundHorseDuel(duel);
            event.reply("경주를 시작하지 못했습니다. 두 사람 모두 환불되었습니다.").setEphemeral(true).queue();
            return;
        }
        event.editMessageEmbeds(HorseDuelEmbedFactory.raceFrame(info.challenger().displayName(),
                        info.opponent().displayName(), match, match.frames().get(0), info.invite().amount()))
                .setComponents(Collections.emptyList())
                .queue(success -> playHorseRace(event.getHook(), duel, match),
                        failure -> {
                            // 경주 화면을 보여주지 못했다 = 경주가 시작되지 않았다: 양쪽 모두 환불한다.
                            log.warn("경마 대결 시작 화면을 표시하지 못해 환불합니다: {}", failure.getMessage());
                            refundHorseDuel(duel);
                        });
    }

    /**
     * 출발 화면이 표시되었다 = 경주가 시작되었다. 결과는 이미 정해져 있으므로 이 시점에 바로 정산하고
     * 전적까지 하나의 트랜잭션으로 기록한 뒤 화면만 순서대로 보여준다.
     * 그래서 이후 메시지 수정 실패, 메시지 삭제, 봇 재시작이 있어도 결과는 바뀌지 않고 환불되지 않는다.
     */
    private void playHorseRace(InteractionHook hook, HorseDuel duel, RaceMatch match) {
        duel.completion = completeHorseDuel(duel, match);
        AtomicReference<RacePlayback> ref = new AtomicReference<>();
        RacePlayback playback = new RacePlayback(scheduler, match.frames(), FRAME_INTERVAL_MILLIS,
                frame -> showHorseFrame(hook, duel, match, frame, ref),
                error -> log.error("경마 대결 화면 진행 중 오류가 발생했습니다. 정산은 이미 끝났습니다: {}",
                        error.getClass().getSimpleName()));
        ref.set(playback);
        playback.start();
    }

    private void showHorseFrame(InteractionHook hook, HorseDuel duel, RaceMatch match, RaceFrame frame,
                                AtomicReference<RacePlayback> ref) {
        InviteInfo info = duel.info;
        hook.editOriginalEmbeds(HorseDuelEmbedFactory.raceFrame(info.challenger().displayName(),
                        info.opponent().displayName(), match, frame, info.invite().amount()))
                .queue(null, failure -> {
                    // 메시지가 지워지거나 수정할 수 없으면 화면 진행만 멈춘다. (정산은 이미 끝났다)
                    log.warn("경마 대결 메시지를 수정하지 못해 화면 진행을 멈춥니다: {}", failure.getMessage());
                    RacePlayback playback = ref.get();
                    if (playback != null) {
                        playback.cancel();
                    }
                });
        if (frame.finished()) {
            scheduler.schedule(() -> finishHorseRace(hook, duel, match), RESULT_DELAY_MILLIS, TimeUnit.MILLISECONDS);
        }
    }

    private void finishHorseRace(InteractionHook hook, HorseDuel duel, RaceMatch match) {
        HorseCompletion completion = duel.completion;
        InviteInfo info = duel.info;
        hook.editOriginalEmbeds(HorseDuelEmbedFactory.raceResult(info.challenger().displayName(),
                        info.opponent().displayName(), match, info.invite().amount(),
                        completion == null ? null : completion.settlements,
                        completion == null ? null : completion.records))
                .queue(null, failure -> log.warn("경마 대결 결과 화면을 표시하지 못했습니다: {}", failure.getMessage()));
    }

    /**
     * 정산과 전적 기록을 하나의 트랜잭션으로 한 번만 실행한다. 이미 실행되었으면 null.
     * 실패하면 모두 취소되어 두 베팅은 진행 중(HELD)으로 남고, 다음 봇 시작 때 양쪽 모두 환불된다.
     */
    private HorseCompletion completeHorseDuel(HorseDuel duel, RaceMatch match) {
        if (!duel.completed.compareAndSet(false, true)) {
            return null;
        }
        InviteInfo info = duel.info;
        boolean challengerWon = match.userWon();
        RacePlayer winner = challengerWon ? info.challenger() : info.opponent();
        RacePlayer loser = challengerWon ? info.opponent() : info.challenger();
        HorseCompletion completion = new HorseCompletion(null, null);
        try {
            completion = bettingService.settleDuelAndRecord(duel.challengerBetId, duel.opponentBetId,
                            challengerWon, connection -> {
                                List<HorseRaceRecord> byResult = raceRepository.recordDuelResult(connection,
                                        info.invite().guildId(), info.guildName(), winner, loser);
                                // {승자, 패자} → {도전자, 상대} 순서로 바꾼다.
                                return challengerWon ? byResult : List.of(byResult.get(1), byResult.get(0));
                            })
                    .map(outcome -> new HorseCompletion(outcome.settlements(), outcome.records()))
                    .orElse(completion);
        } catch (SQLException e) {
            log.error("경마 대결 정산에 실패했습니다. 다음 봇 시작 때 양쪽 모두 환불됩니다: {}", e.getMessage());
        }
        horseDuels.remove(info.invite().id());
        registry.finish(info.invite());
        return completion;
    }

    /** 진행 중인 경마 대결 하나 */
    private static final class HorseDuel {
        private final InviteInfo info;
        private final long challengerBetId;
        private final long opponentBetId;
        private final InteractionHook hook;
        private final HorseDuelSelection selection;
        private final AtomicBoolean completed = new AtomicBoolean(false);
        /** 경주 시작 때 끝난 정산과 전적 (결과 화면용) */
        private volatile HorseCompletion completion;

        private HorseDuel(InviteInfo info, long challengerBetId, long opponentBetId, InteractionHook hook) {
            this.info = info;
            this.challengerBetId = challengerBetId;
            this.opponentBetId = opponentBetId;
            this.hook = hook;
            this.selection = new HorseDuelSelection(info.challenger().userId(), info.opponent().userId());
        }
    }

    /** {도전자, 상대} 순서의 정산 결과와 전적. 실패했으면 null */
    private record HorseCompletion(List<BetSettlement> settlements, List<HorseRaceRecord> records) {
    }

    // ===== 카드 유저 대결 =====

    private void startCardDuel(InteractionHook hook, InviteInfo info) {
        Invite invite = info.invite();
        CardPvpService.StartResult started;
        try {
            started = cardService.start(invite.guildId(), info.guildName(), info.challenger(), info.opponent(),
                    invite.amount());
        } catch (SQLException e) {
            log.error("카드 대결 유저 대결 시작 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            closeInvite(hook, info, "일시적인 오류로 대결을 시작하지 못했습니다.");
            return;
        }
        if (started.status() != CardPvpService.StartResult.Status.STARTED) {
            closeInvite(hook, info, switch (started.status()) {
                case CHALLENGER_INSUFFICIENT_FUNDS -> info.challenger().displayName() + "님의 잔액이 부족해 대결이 취소되었습니다.";
                case OPPONENT_INSUFFICIENT_FUNDS -> info.opponent().displayName() + "님의 잔액이 부족해 대결이 취소되었습니다.";
                case CHALLENGER_BUSY, OPPONENT_BUSY -> "이미 진행 중인 카드 유저 대결이 있어 대결이 취소되었습니다.";
                default -> "대결을 시작하지 못했습니다.";
            });
            return;
        }
        CardPvpGame game = started.game();
        cardDuels.put(game.id(), info);
        hook.editOriginalEmbeds(CardPvpEmbedFactory.inProgress(info.challenger().displayName(),
                        info.opponent().displayName(), game))
                .setComponents(CardPvpEmbedFactory.revealRow(game.id()))
                .queue(success -> scheduler.schedule(() -> autoRevealCard(hook, game.id()), CARD_AUTO_REVEAL_MILLIS,
                                TimeUnit.MILLISECONDS),
                        failure -> {
                            // 두 사람이 카드를 볼 수 없었으므로 취소하고 양쪽 모두 환불한다.
                            log.warn("카드 유저 대결 화면을 표시하지 못해 취소하고 환불합니다: {}", failure.getMessage());
                            try {
                                cardService.cancelAndRefund(game.id());
                            } catch (SQLException e) {
                                log.error("카드 유저 대결 환불에 실패했습니다. 봇 시작 때 다시 처리됩니다: {}", e.getMessage());
                            }
                            finishCard(game.id());
                        });
    }

    private void handleCardReveal(ButtonInteractionEvent event) {
        Optional<Long> gameId = DuelCustomId.parseCardReveal(event.getComponentId());
        if (gameId.isEmpty()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        long guildId = event.getGuild().getIdLong();
        long userId = event.getUser().getIdLong();
        event.deferEdit().queue(hook -> {
            try {
                CardPvpService.RevealResult result = cardService.reveal(guildId, userId, gameId.get());
                switch (result.status()) {
                    case REVEALED -> showCardResult(hook, result);
                    case ALREADY_DONE -> showCardDone(hook, result.game());
                    case NOT_PARTICIPANT -> hook.sendMessage("대결 참가자만 결과를 확인할 수 있습니다.")
                            .setEphemeral(true).queue();
                    case NOT_FOUND -> hook.sendMessage("대결을 찾을 수 없습니다.").setEphemeral(true).queue();
                }
            } catch (SQLException e) {
                log.error("카드 유저 대결 공개 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
                hook.sendMessage("일시적인 오류가 발생했습니다. 결과 확인하기를 다시 눌러 주세요.").setEphemeral(true).queue();
            }
        });
    }

    private void autoRevealCard(InteractionHook hook, long gameId) {
        try {
            cardService.revealIfStale(gameId).ifPresent(result -> showCardResult(hook, result));
            cardService.find(gameId).filter(game -> !game.dealt()).ifPresent(game -> finishCard(gameId));
        } catch (SQLException | RuntimeException e) {
            log.error("방치된 카드 유저 대결을 자동으로 공개하지 못했습니다. 나중에 다시 처리됩니다: {}", e.getMessage());
        }
    }

    private void showCardResult(InteractionHook hook, CardPvpService.RevealResult result) {
        CardPvpGame game = result.game();
        String[] names = cardNames(game);
        finishCard(game.id());
        hook.editOriginalEmbeds(CardPvpEmbedFactory.result(names[0], names[1], game, result.challengerBalance(),
                        result.opponentBalance(), result.challengerRecord(), result.opponentRecord()))
                .setComponents(Collections.emptyList())
                .queue(null, failure -> log.warn("카드 유저 대결 결과 화면을 표시하지 못했습니다: {}", failure.getMessage()));
    }

    /** 이미 공개되었거나 취소된 게임: 정산은 다시 하지 않고 화면만 보여준다. */
    private void showCardDone(InteractionHook hook, CardPvpGame game) {
        String[] names = cardNames(game);
        finishCard(game.id());
        MessageEmbed embed = game.status() == CardPvpGame.Status.VOIDED
                ? CardPvpEmbedFactory.voided(game.betAmount())
                : CardPvpEmbedFactory.result(names[0], names[1], game, -1, -1, null, null);
        hook.editOriginalEmbeds(embed).setComponents(Collections.emptyList())
                .queue(null, failure -> log.debug("끝난 카드 유저 대결 화면을 갱신하지 못했습니다."));
    }

    private String[] cardNames(CardPvpGame game) {
        InviteInfo info = cardDuels.get(game.id());
        if (info == null) {
            return new String[]{"도전자", "상대"};   // 봇 재시작 등으로 이름을 모르는 경우
        }
        return new String[]{info.challenger().displayName(), info.opponent().displayName()};
    }

    private void finishCard(long gameId) {
        InviteInfo info = cardDuels.remove(gameId);
        if (info != null) {
            registry.finish(info.invite());
        }
    }
}
