package com.playzone.config;

/**
 * 봇 설정을 읽는 클래스.
 *
 * 토큰은 코드나 파일에 적지 않고 환경변수(DISCORD_TOKEN)에서만 읽는다.
 * 토큰 값은 어디에도 출력하지 않는다.
 */
public final class BotConfig {

    /** 토큰을 담고 있는 환경변수 이름 */
    public static final String TOKEN_ENV_NAME = "DISCORD_TOKEN";

    // 객체를 만들 필요가 없는 유틸리티 클래스이므로 생성자를 막는다.
    private BotConfig() {
    }

    /** 토큰이 설정되어 있는지만 확인한다. 값은 읽어서 비교만 하고 반환하지 않는다. */
    public static boolean hasToken() {
        String token = System.getenv(TOKEN_ENV_NAME);
        return token != null && !token.isBlank();
    }

    /**
     * 토큰을 반환한다.
     *
     * @throws IllegalStateException 환경변수가 없거나 비어 있을 때 (메시지에 토큰 값은 들어가지 않는다)
     */
    public static String requireToken() {
        String token = System.getenv(TOKEN_ENV_NAME);
        if (token == null || token.isBlank()) {
            throw new IllegalStateException(
                    "환경변수 " + TOKEN_ENV_NAME + " 가 설정되어 있지 않습니다.");
        }
        return token.trim();
    }
}
