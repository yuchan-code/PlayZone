package com.playzone.listener;

import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 봇이 Discord와의 연결을 마치고 준비되었을 때 호출되는 리스너.
 *
 * ListenerAdapter를 상속하면 관심 있는 이벤트 메서드만 골라서 재정의할 수 있다.
 */
public class ReadyListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(ReadyListener.class);

    @Override
    public void onReady(@NotNull ReadyEvent event) {
        log.info("PlayZone 준비 완료! 봇 이름: {}, 접속 서버 수: {}",
                event.getJDA().getSelfUser().getName(),
                event.getGuildTotalCount());
    }
}
