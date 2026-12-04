package com.playzone.command;

/**
 * 슬래시 명령어 이름을 한 곳에서 관리한다.
 *
 * 명령어를 등록하는 쪽(SlashCommandRegistrar)과 처리하는 쪽(Listener)이 같은 상수를 쓰므로
 * 이름이 서로 어긋날 일이 없다.
 */
public final class CommandNames {

    /** /출석 */
    public static final String ATTENDANCE = "출석";

    /** /출석조회 */
    public static final String ATTENDANCE_INFO = "출석조회";

    /** /출석랭킹 */
    public static final String ATTENDANCE_RANKING = "출석랭킹";

    /** /잔액 */
    public static final String BALANCE = "잔액";

    /** /돈줘 */
    public static final String MONEY_CLAIM = "돈줘";

    /** /카드대결 */
    public static final String CARD_DUEL = "카드대결";

    /** /카드대결 의 선택 옵션: 베팅 금액 */
    public static final String CARD_OPTION_BET = "베팅";

    /** /카드21 */
    public static final String CARD21 = "카드21";

    /** /카드21 의 선택 옵션: 베팅 금액 */
    public static final String CARD21_OPTION_BET = "베팅";

    /** /카드전적 */
    public static final String CARD_RECORD = "카드전적";

    /** /경마 */
    public static final String HORSE_RACE = "경마";

    /** /경마 의 선택 옵션: 베팅 금액 */
    public static final String HORSE_OPTION_BET = "베팅";

    /** /경마전적 */
    public static final String HORSE_RECORD = "경마전적";

    /** /경마랭킹 */
    public static final String HORSE_RANKING = "경마랭킹";

    /** /경마랭킹 의 선택 옵션: 경주 유형 */
    public static final String HORSE_OPTION_TYPE = "유형";

    /** /경마랭킹 유형 옵션의 선택지 값 */
    public static final String HORSE_TYPE_ALL = "all";
    public static final String HORSE_TYPE_PLAYZONE = "playzone";
    public static final String HORSE_TYPE_USER = "user";

    /** /숫자맞추기 */
    public static final String NUMBER_GUESS = "숫자맞추기";

    /** /숫자맞추기 의 필수 옵션: 베팅 금액(원) */
    public static final String NUMBER_GUESS_OPTION_BET = "베팅";

    /** /숫자전적 */
    public static final String NUMBER_GUESS_RECORD = "숫자전적";

    /** /경마, /카드대결 의 선택 옵션: 대결 상대(같은 서버의 사용자) */
    public static final String OPTION_OPPONENT = "상대";

    /** /ping (응답 확인. 영어 이름 그대로 둔다) */
    public static final String PING = "ping";

    /** /도움말 (예전 이름: help) */
    public static final String HELP = "도움말";

    /** /송금 */
    public static final String TRANSFER = "송금";

    /** /송금 의 필수 옵션: 받는 사람 */
    public static final String TRANSFER_OPTION_TARGET = "대상";

    /** /송금 의 필수 옵션: 보낼 금액(원) */
    public static final String TRANSFER_OPTION_AMOUNT = "금액";

    /** /상점 */
    public static final String SHOP = "상점";

    /** /로또구매 */
    public static final String LOTTO_BUY = "로또구매";

    /** /로또구매 의 선택 옵션: 자동 구매 장수 */
    public static final String LOTTO_OPTION_COUNT = "수량";

    /** /로또구매 의 선택 옵션: 수동 번호 ("3 7 12 15 18 20") */
    public static final String LOTTO_OPTION_NUMBERS = "번호";

    /** /로또 */
    public static final String LOTTO = "로또";

    /** /내로또 */
    public static final String MY_LOTTO = "내로또";

    /** /로또결과 */
    public static final String LOTTO_RESULT = "로또결과";

    /** /로또설정 */
    public static final String LOTTO_SETTINGS = "로또설정";

    /** /로또설정 의 필수 옵션: 공지 채널 */
    public static final String LOTTO_OPTION_CHANNEL = "채널";

    /** /내정보 */
    public static final String MY_INFO = "내정보";

    /** /랭킹 */
    public static final String RANKING = "랭킹";

    /** /프로필 */
    public static final String PROFILE = "프로필";

    /** /프로필 의 선택 옵션: 프로필을 볼 사용자 */
    public static final String PROFILE_OPTION_USER = "사용자";

    private CommandNames() {
    }
}
