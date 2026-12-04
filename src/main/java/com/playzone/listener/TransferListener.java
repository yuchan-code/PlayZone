package com.playzone.listener;

import com.playzone.util.CommandMentions;
import com.playzone.command.CommandNames;
import com.playzone.command.TransferEmbedFactory;
import com.playzone.model.RacePlayer;
import com.playzone.service.PendingTransfers;
import com.playzone.service.TransferService;
import net.dv8tion.jda.api.entities.Member;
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
 * /송금 명령어와 [송금 확인] [취소] 버튼을 처리하는 리스너.
 *
 * 흐름
 * 1. /송금 대상:@유저 금액:정수 → 조건을 재화 이동 없이 확인하고 확인 화면을 보여준다. (60초 유효)
 * 2. [송금 확인] → 대기 상태를 한 번만 꺼내고, 모든 조건을 다시 검사해 한 트랜잭션으로 송금한 뒤 결과 화면으로 바꾼다.
 * 3. [취소] 또는 만료 → 아무 것도 기록하지 않는다. (횟수 소모 없음)
 * 버튼은 명령어를 실행한 사용자만 누를 수 있다. 지갑은 TransferService가 EconomyService로만 바꾼다.
 */
public class TransferListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(TransferListener.class);

    private final TransferService service;
    private final PendingTransfers pending;
    private final ScheduledExecutorService scheduler;

    public TransferListener(TransferService service, PendingTransfers pending, ScheduledExecutorService scheduler) {
        this.service = service;
        this.pending = pending;
        this.scheduler = scheduler;
    }

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        if (!CommandNames.TRANSFER.equals(event.getName())) {
            return;   // 다른 명령어는 다른 리스너가 처리한다.
        }
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        OptionMapping targetOption = event.getOption(CommandNames.TRANSFER_OPTION_TARGET);
        OptionMapping amountOption = event.getOption(CommandNames.TRANSFER_OPTION_AMOUNT);
        if (targetOption == null || amountOption == null) {
            event.reply(CommandMentions.mention(CommandNames.TRANSFER) + " `" + CommandNames.TRANSFER_OPTION_TARGET + ":@유저 "
                    + CommandNames.TRANSFER_OPTION_AMOUNT + ":금액` 으로 입력해 주세요.").setEphemeral(true).queue();
            return;
        }
        Member sender = event.getMember();
        Member recipient = targetOption.getAsMember();
        if (recipient == null) {
            event.reply("같은 서버의 사용자에게만 송금할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        long amount = amountOption.getAsLong();
        long guildId = event.getGuild().getIdLong();
        try {
            TransferService.Check check = service.preview(guildId, sender.getIdLong(), recipient.getIdLong(),
                    recipient.getUser().isBot(), amount);
            if (!check.ok()) {
                event.reply(TransferEmbedFactory.reason(check, service.policy())).setEphemeral(true).queue();
                return;
            }
            PendingTransfers.Pending created = pending.create(guildId, event.getGuild().getName(),
                    player(sender), player(recipient), amount);
            event.replyEmbeds(TransferEmbedFactory.confirm(recipient.getEffectiveName(), check, service.policy()))
                    .addComponents(TransferEmbedFactory.confirmRow(created.id()))
                    .queue(hook -> scheduler.schedule(() -> expire(hook, created.id()),
                                    PendingTransfers.CONFIRM_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS),
                            failure -> pending.expire(created.id()));
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}", event.getName(), e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    private void expire(InteractionHook hook, long pendingId) {
        if (pending.expire(pendingId).isPresent()) {
            hook.editOriginalEmbeds(TransferEmbedFactory.expired()).setComponents(Collections.emptyList())
                    .queue(null, failure -> log.debug("만료된 송금 화면을 갱신하지 못했습니다."));
        }
    }

    private static RacePlayer player(Member member) {
        return new RacePlayer(member.getIdLong(), member.getUser().getName(), member.getEffectiveName());
    }

    @Override
    public void onButtonInteraction(@NotNull ButtonInteractionEvent event) {
        String id = event.getComponentId();
        if (!TransferEmbedFactory.isTransferButton(id)) {
            return;   // 다른 기능의 버튼
        }
        Optional<Long> pendingId = TransferEmbedFactory.parsePendingId(id);
        if (pendingId.isEmpty() || !event.isFromGuild()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        // 대기 중인 송금을 원자적으로 한 번만 꺼낸다. (확인 버튼 연타, 동시 클릭 방지)
        PendingTransfers.TakeResult taken = pending.take(pendingId.get(), event.getUser().getIdLong());
        switch (taken.status()) {
            case NOT_OWNER -> {
                event.reply("송금을 요청한 사용자만 누를 수 있습니다.").setEphemeral(true).queue();
                return;
            }
            case NOT_FOUND -> {
                event.reply("이미 처리되었거나 취소된 송금입니다.").setEphemeral(true).queue();
                return;
            }
            case EXPIRED -> {
                event.editMessageEmbeds(TransferEmbedFactory.expired()).setComponents(Collections.emptyList()).queue();
                return;
            }
            case TAKEN -> {
                // 아래에서 처리한다.
            }
        }
        PendingTransfers.Pending request = taken.pending();
        if (!TransferEmbedFactory.isConfirm(id)) {
            event.editMessageEmbeds(TransferEmbedFactory.canceled()).setComponents(Collections.emptyList()).queue();
            return;
        }
        // DB 처리 시간이 걸릴 수 있으므로 먼저 응답한다.
        event.deferEdit().queue(hook -> confirm(hook, request));
    }

    private void confirm(InteractionHook hook, PendingTransfers.Pending request) {
        TransferService.Check done;
        try {
            // 확인 시점에 모든 조건을 다시 검사한다. (미리 확인 이후 상태가 바뀌었을 수 있다)
            done = service.transfer(request.guildId(), request.guildName(), request.sender(), request.recipient(),
                    false, request.amount());
        } catch (SQLException e) {
            log.error("송금 처리 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            hook.editOriginalEmbeds(TransferEmbedFactory.failed("일시적인 오류가 발생했습니다. 다시 시도해 주세요."))
                    .setComponents(Collections.emptyList()).queue();
            return;
        }
        hook.editOriginalEmbeds(done.ok()
                        ? TransferEmbedFactory.result(request.recipient().displayName(), done)
                        : TransferEmbedFactory.failed(TransferEmbedFactory.reason(done, service.policy())))
                .setComponents(Collections.emptyList())
                .queue(null, failure -> log.warn("송금 결과 화면을 표시하지 못했습니다: {}", failure.getMessage()));
    }
}
