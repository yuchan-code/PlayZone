package com.playzone.listener;

import com.playzone.command.CommandNames;
import com.playzone.command.LottoEmbedFactory;
import com.playzone.model.RacePlayer;
import com.playzone.service.LottoService;
import com.playzone.service.PendingLottoPurchases;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.unions.GuildChannelUnion;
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
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * /로또구매, /로또, /내로또, /로또결과, /로또설정 명령어와 구매 확인 버튼을 처리하는 리스너.
 * 규칙, 구매, 추첨은 LottoService가, 화면은 LottoEmbedFactory가 담당한다. 지갑을 직접 바꾸지 않는다.
 */
public class LottoListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(LottoListener.class);

    private final LottoService service;
    private final PendingLottoPurchases pending;
    private final ScheduledExecutorService scheduler;

    public LottoListener(LottoService service, PendingLottoPurchases pending, ScheduledExecutorService scheduler) {
        this.service = service;
        this.pending = pending;
        this.scheduler = scheduler;
    }

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        String name = event.getName();
        if (!name.equals(CommandNames.LOTTO_BUY) && !name.equals(CommandNames.LOTTO)
                && !name.equals(CommandNames.MY_LOTTO) && !name.equals(CommandNames.LOTTO_RESULT)
                && !name.equals(CommandNames.LOTTO_SETTINGS)) {
            return;   // 다른 명령어는 다른 리스너가 처리한다.
        }
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        Guild guild = event.getGuild();
        Member member = event.getMember();
        RacePlayer player = player(member);
        try {
            switch (name) {
                case CommandNames.LOTTO_BUY -> buy(event, guild, player);
                case CommandNames.LOTTO -> event.replyEmbeds(LottoEmbedFactory.status(
                        service.status(guild.getIdLong(), guild.getName(), player), service.now())).queue();
                case CommandNames.MY_LOTTO -> event.replyEmbeds(LottoEmbedFactory.myLotto(member.getEffectiveName(),
                        service.myLotto(guild.getIdLong(), guild.getName(), player))).queue();
                case CommandNames.LOTTO_RESULT -> event.replyEmbeds(LottoEmbedFactory.result(
                        service.latestResult(guild.getIdLong()))).queue();
                default -> settings(event, guild, member, player);
            }
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}", name, e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    /** /로또구매 수량:N 또는 번호:"..." → 확인 화면 (재화 차감 없음) */
    private void buy(SlashCommandInteractionEvent event, Guild guild, RacePlayer player) throws SQLException {
        OptionMapping count = event.getOption(CommandNames.LOTTO_OPTION_COUNT);
        OptionMapping numbers = event.getOption(CommandNames.LOTTO_OPTION_NUMBERS);
        LottoService.Purchase preview = service.preview(guild.getIdLong(), guild.getName(), player,
                count == null ? null : count.getAsInt(), numbers == null ? null : numbers.getAsString());
        if (!preview.ok()) {
            event.reply(LottoEmbedFactory.reason(preview)).setEphemeral(true).queue();
            return;
        }
        PendingLottoPurchases.Pending created = pending.create(guild.getIdLong(), guild.getName(), player,
                preview.picks());
        event.replyEmbeds(LottoEmbedFactory.confirm(preview))
                .addComponents(LottoEmbedFactory.confirmRow(created.id()))
                .queue(hook -> scheduler.schedule(() -> expire(hook, created.id()),
                                PendingLottoPurchases.CONFIRM_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS),
                        failure -> pending.expire(created.id()));
    }

    private void expire(InteractionHook hook, long pendingId) {
        if (pending.expire(pendingId).isPresent()) {
            hook.editOriginalEmbeds(LottoEmbedFactory.expired()).setComponents(Collections.emptyList())
                    .queue(null, failure -> log.debug("만료된 로또 구매 화면을 갱신하지 못했습니다."));
        }
    }

    /** /로또설정 채널:#채널 — 서버 관리 권한이 있는 사용자만 */
    private void settings(SlashCommandInteractionEvent event, Guild guild, Member member, RacePlayer player)
            throws SQLException {
        if (!member.hasPermission(Permission.MANAGE_SERVER)) {
            event.reply("서버 관리 권한이 있는 사용자만 설정할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        OptionMapping channel = event.getOption(CommandNames.LOTTO_OPTION_CHANNEL);
        if (channel == null) {
            event.reply("공지할 채널을 지정해 주세요.").setEphemeral(true).queue();
            return;
        }
        GuildChannelUnion target = channel.getAsChannel();
        if (!target.getType().isMessage()) {
            event.reply("메시지를 보낼 수 있는 텍스트 채널을 골라 주세요.").setEphemeral(true).queue();
            return;
        }
        long channelId = target.getIdLong();
        service.setAnnounceChannel(guild.getIdLong(), guild.getName(), player, channelId);
        // 설정한 채널에 실제로 안내 메시지를 보내 봐서, 봇에게 보내기 권한이 있는지 바로 알려 준다.
        event.deferReply(true).queue(hook -> target.asGuildMessageChannel()
                .sendMessageEmbeds(LottoEmbedFactory.channelConfigured())
                .queue(ok -> hook.sendMessage(LottoEmbedFactory.settingsSaved(channelId, true)).queue(),
                        failure -> {
                            log.warn("로또 공지 채널 확인 메시지를 보내지 못했습니다: {}", failure.getMessage());
                            hook.sendMessage(LottoEmbedFactory.settingsSaved(channelId, false)).queue();
                        }));
    }

    private static RacePlayer player(Member member) {
        return new RacePlayer(member.getIdLong(), member.getUser().getName(), member.getEffectiveName());
    }

    // ===== 버튼 =====

    @Override
    public void onButtonInteraction(@NotNull ButtonInteractionEvent event) {
        String id = event.getComponentId();
        if (!LottoEmbedFactory.isLottoButton(id)) {
            return;   // 다른 기능의 버튼
        }
        Optional<Long> pendingId = LottoEmbedFactory.parsePendingId(id);
        if (pendingId.isEmpty() || !event.isFromGuild()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        PendingLottoPurchases.TakeResult taken = pending.take(pendingId.get(), event.getUser().getIdLong());
        switch (taken.status()) {
            case NOT_OWNER -> {
                event.reply("구매를 요청한 사용자만 누를 수 있습니다.").setEphemeral(true).queue();
                return;
            }
            case NOT_FOUND -> {
                event.reply("이미 처리되었거나 취소된 구매입니다.").setEphemeral(true).queue();
                return;
            }
            case EXPIRED -> {
                event.editMessageEmbeds(LottoEmbedFactory.expired()).setComponents(Collections.emptyList()).queue();
                return;
            }
            case TAKEN -> {
                // 아래에서 처리한다.
            }
        }
        PendingLottoPurchases.Pending request = taken.pending();
        if (!LottoEmbedFactory.isConfirm(id)) {
            event.editMessageEmbeds(LottoEmbedFactory.canceled()).setComponents(Collections.emptyList()).queue();
            return;
        }
        event.deferEdit().queue(hook -> confirm(hook, request));
    }

    private void confirm(InteractionHook hook, PendingLottoPurchases.Pending request) {
        LottoService.Purchase done;
        try {
            // 확인 시점에 마감, 한도, 중복, 잔액을 다시 검사한다.
            done = service.purchase(request.guildId(), request.guildName(), request.buyer(), request.picks());
        } catch (SQLException e) {
            log.error("로또 구매 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            hook.editOriginalEmbeds(LottoEmbedFactory.failed("일시적인 오류가 발생했습니다. 다시 시도해 주세요."))
                    .setComponents(Collections.emptyList()).queue();
            return;
        }
        hook.editOriginalEmbeds(done.ok() ? LottoEmbedFactory.purchased(done)
                        : LottoEmbedFactory.failed(LottoEmbedFactory.reason(done)))
                .setComponents(Collections.emptyList())
                .queue(null, failure -> log.warn("로또 구매 결과 화면을 표시하지 못했습니다: {}", failure.getMessage()));
    }
}
