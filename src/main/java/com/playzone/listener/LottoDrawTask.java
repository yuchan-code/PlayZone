package com.playzone.listener;

import com.playzone.command.LottoEmbedFactory;
import com.playzone.service.LottoService;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.requests.Route;
import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;
import net.dv8tion.jda.internal.requests.RestActionImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.OptionalLong;
import java.util.function.Consumer;

/**
 * 매 분 정각 직후(그리고 봇이 시작될 때 한 번) 추첨 시각이 지난 로또 회차를 추첨하고, 설정된 채널에 결과를 공지한다.
 *
 * 추첨과 지급은 LottoService가 하나의 트랜잭션으로 처리한다. 공지는 그 뒤의 일이라서,
 * 공지 채널이 없거나 전송에 실패해도(권한 부족 등) 지급과 기록은 그대로이고 다시 추첨하지 않는다. (/로또결과로 확인 가능)
 */
public class LottoDrawTask implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(LottoDrawTask.class);

    /** 공지 채널로 메시지를 보내는 방법. 성공하면 onSuccess, 실패하면 onFailure를 호출한다. */
    @FunctionalInterface
    public interface AnnouncementSender {
        void send(long channelId, MessageEmbed embed, Runnable onSuccess, Consumer<Throwable> onFailure);
    }

    /** 추첨 대상 회차를 확인하는 간격(밀리초) */
    public static final long CHECK_INTERVAL_MILLIS = 60_000;

    /** 매 분 정각에서 이만큼 뒤에 확인한다. (추첨 시각 21:00:00이 확실히 지난 뒤) */
    static final long CHECK_OFFSET_MILLIS = 1_000;

    private final LottoService service;
    private final AnnouncementSender sender;

    public LottoDrawTask(LottoService service, AnnouncementSender sender) {
        this.service = service;
        this.sender = sender;
    }

    /** 지금부터 다음 확인 시각(다음 분 정각 + 1초)까지의 시간(밀리초) */
    public static long millisUntilNextCheck(long nowMillis) {
        long sinceMinute = Math.floorMod(nowMillis, CHECK_INTERVAL_MILLIS);
        long untilNext = CHECK_INTERVAL_MILLIS - sinceMinute + CHECK_OFFSET_MILLIS;
        return untilNext > CHECK_INTERVAL_MILLIS ? untilNext - CHECK_INTERVAL_MILLIS : untilNext;
    }

    /**
     * JDA로 채널에 메시지를 보낸다.
     * 채널이 캐시에 있으면 공개 API(sendMessageEmbeds)를 쓰고, 없으면(이 봇은 Gateway Intent를 켜지 않아 보통 없다)
     * 채널 객체 없이 Discord API(POST channels/{id}/messages)를 직접 호출한다. (JDA 내부 클래스를 쓰는 유일한 곳)
     */
    public static AnnouncementSender jdaSender(JDA jda) {
        return (channelId, embed, onSuccess, onFailure) -> {
            GuildMessageChannel cached = jda.getChannelById(GuildMessageChannel.class, channelId);
            if (cached != null) {
                cached.sendMessageEmbeds(embed).queue(ignored -> onSuccess.run(), onFailure);
                return;
            }
            DataObject body = DataObject.empty().put("embeds", DataArray.empty().add(embed.toData()));
            new RestActionImpl<Void>(jda, Route.Messages.SEND_MESSAGE.compile(Long.toUnsignedString(channelId)), body)
                    .queue(ignored -> onSuccess.run(), onFailure);
        };
    }

    @Override
    public void run() {
        List<LottoService.DrawResult> results;
        try {
            results = service.processDueRounds();
        } catch (Exception e) {
            // 스케줄러가 멈추지 않도록 모든 예외를 잡는다. 다음 확인 때 다시 시도한다.
            log.error("로또 추첨 확인 중 오류가 발생했습니다: {}", e.getMessage());
            return;
        }
        for (LottoService.DrawResult result : results) {
            announce(result);
        }
    }

    private void announce(LottoService.DrawResult result) {
        long guildId = result.round().guildId();
        OptionalLong channel;
        try {
            channel = service.announceChannel(guildId);
        } catch (Exception e) {
            log.warn("로또 공지 채널을 읽지 못했습니다. 결과는 /로또결과로 확인할 수 있습니다: {}", e.getMessage());
            return;
        }
        if (channel.isEmpty()) {
            log.info("서버 {}에 로또 공지 채널이 없어 {}회 결과를 공지하지 않았습니다.", guildId, result.round().roundNo());
            return;
        }
        try {
            sender.send(channel.getAsLong(), LottoEmbedFactory.announcement(result), () -> { },
                    failure -> log.warn("로또 {}회 결과 공지에 실패했습니다(지급은 정상 처리됨): {}",
                            result.round().roundNo(), failure.getMessage()));
        } catch (RuntimeException e) {
            log.warn("로또 {}회 결과 공지에 실패했습니다(지급은 정상 처리됨): {}", result.round().roundNo(), e.getMessage());
        }
    }
}
