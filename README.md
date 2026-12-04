# PlayZone

PlayZone은 디스코드 서버에서 출석, 포인트, 미니게임, 주간 로또를 즐길 수 있는 디스코드 봇입니다.

> **포인트 안내**
> PlayZone의 포인트(화면 단위: 원)는 봇 안에서만 쓰는 **가상 점수**입니다.
> 현금 충전, 환전, 현금 가치가 **전혀 없으며** 실제 돈과 무관합니다.
> 모든 데이터(포인트, 출석, 전적)는 디스코드 서버별로 따로 저장됩니다.

## 기능

| 분류 | 기능 |
|---|---|
| 출석 | 하루 한 번 출석하고 10,000원 받기 (한국 시간 자정 기준), 출석 기록, 출석 랭킹 |
| 포인트 | 잔액 확인, 10분마다 1,000원 받기, 다른 사용자에게 송금 (수수료 10%, 하루 횟수 제한, 출석 3일 이상 조건) |
| 프로필과 기록 | 프로필, 게임 전체 기록, 보유 포인트 랭킹 TOP 10 |
| 경마 | 말 한 마리를 골라 경주에 베팅 (이기면 2배). 상대를 지정하면 1대1 유저 대결 |
| 카드 대결 | 카드 두 장의 점수 합으로 승부 (이기면 2배, 무승부 환불). 상대를 지정하면 1대1 유저 대결 |
| 카드21 | 딜러와 21점에 가까운 쪽을 겨루는 카드 게임 |
| 숫자 맞히기 | 1~10 중 정답을 5번 안에 맞히기 (빨리 맞힐수록 많이 받음, 힌트 없음) |
| 주간 로또 | 1~20 중 6개 번호, 장당 10,000원, 1인 회차당 10장, 매주 일요일 21:00 추첨 (20:50 마감) |
| 상점 | 로또 보너스 번호 (이번 회차 내 티켓 한 장에 번호 1개 추가, 50,000원) |

모든 게임은 베팅이 필요합니다(최소 1,000원). 자세한 규칙은 봇에서 `/도움말`로 볼 수 있습니다.

## 명령어

모든 명령어는 서버 안에서만 쓸 수 있습니다. (`/ping`, `/도움말`은 DM에서도 사용 가능)

| 분류 | 명령어 |
|---|---|
| 기본 | `/ping`, `/도움말` |
| 출석과 포인트 | `/출석`, `/출석조회`, `/출석랭킹`, `/잔액`, `/돈줘`, `/송금 대상:@유저 금액:정수` |
| 프로필과 기록 | `/프로필 [사용자:@유저]`, `/내정보`, `/랭킹` |
| 게임 | `/경마 베팅:금액 [상대:@유저]`, `/경마전적`, `/경마랭킹 [유형]`, `/카드대결 베팅:금액 [상대:@유저]`, `/카드전적`, `/카드21 베팅:금액`, `/숫자맞추기 베팅:금액`, `/숫자전적` |
| 로또와 상점 | `/로또구매 수량:장수` 또는 `/로또구매 번호:3 7 12 15 18 20`, `/로또`, `/내로또`, `/로또결과`, `/로또설정 채널:#채널` (서버 관리자 전용), `/상점` |

명령어는 전역(Global) 명령어로 등록됩니다. 새 명령어가 디스코드에 보이기까지 시간이 걸릴 수 있습니다.
봇이 시작되면 콘솔에 `명령어 -> </명령어:ID>` 멘션 목록이 출력되며, 공지글에 붙여 넣으면 클릭할 수 있는 명령어가 됩니다.

## 기술 스택

- Java 25 (Temurin 25 권장)
- [JDA](https://github.com/discord-jda/JDA) 6.7.0 (Discord API)
- SQLite (sqlite-jdbc 3.53.2.1)
- Logback 1.5.18
- JUnit 5.13.4
- Maven (maven-shade-plugin으로 실행용 jar 생성)

## 패키지 구조

```
src/main/java/com/playzone
├── BotApplication.java   실행 진입점 (서비스 조립, 시작 시 복구, Discord 연결, 명령어 등록)
├── config/               설정 (환경변수에서 봇 토큰 읽기)
├── command/              명령어 이름, 명령어 등록, 화면(Embed), 버튼 ID, 도움말 내용
├── listener/             Discord 이벤트(명령어, 버튼, 메뉴) 처리
├── service/              규칙과 처리 (출석, 경제, 게임, 송금, 로또, 상점)
├── repository/           DB 읽기와 쓰기
├── model/                데이터 객체
├── database/             DB 연결, 테이블 생성과 변경(마이그레이션)
└── util/                 금액, 시간 표시, 명령어 멘션
scripts/                  DB 백업 스크립트
```

계층 구조: Listener → Service → Repository → Database. 포인트 변경은 모두 `EconomyService`를 거치고, 포인트가 오가는 처리는 하나의 트랜잭션으로 묶여 있습니다.

## 실행 방법

### 1. 준비물
- JDK 25
- Maven 3.9 이상 (IntelliJ 내장 Maven도 가능)

### 2. 봇 토큰 발급
1. [Discord Developer Portal](https://discord.com/developers/applications)에서 애플리케이션을 만듭니다.
2. **Bot** 메뉴에서 **Reset Token**을 눌러 토큰을 발급받습니다.
3. **OAuth2 > URL Generator**에서 `bot`, `applications.commands` 범위를 골라 서버에 초대합니다.
   봇 권한은 채널 보기, 메시지 보내기, 링크 첨부(임베드)가 필요합니다.

> **경고: 봇 토큰은 비밀번호와 같습니다. 절대 공개하지 마세요.**
> 코드, 설정 파일, 스크린샷, 깃허브, 디스코드 채팅에 올리면 누구나 봇을 조종할 수 있습니다.
> 토큰이 노출되었다면 바로 Developer Portal에서 **Reset Token**으로 새 토큰을 발급받으세요.

### 3. 환경변수 설정
봇은 토큰을 **환경변수 `DISCORD_TOKEN`에서만** 읽습니다. 없으면 이유를 알려 주는 오류를 남기고 바로 종료합니다.
`.env.example`은 변수 목록 안내용입니다. 봇이 `.env` 파일을 직접 읽지는 않으므로 아래처럼 환경변수로 설정하세요.

Windows (PowerShell, 현재 창에서만):
```powershell
$env:DISCORD_TOKEN = "발급받은_토큰"
```
Windows에서 계속 쓰려면 "시스템 환경 변수 편집 > 사용자 변수"에 `DISCORD_TOKEN`을 추가하고 터미널(IntelliJ)을 다시 시작합니다.

Linux:
```bash
export DISCORD_TOKEN="발급받은_토큰"
```

### 4. 빌드
```bash
mvn package
```
테스트가 함께 실행되고, 모든 의존성이 들어간 실행용 jar가 `target/playzone-bot-0.1.0-SNAPSHOT.jar`로 만들어집니다.

### 5. 실행
```bash
java -jar target/playzone-bot-0.1.0-SNAPSHOT.jar
```
DB 파일은 **실행한 폴더 기준** `data/playzone.db`에 만들어집니다. 항상 같은 폴더에서 실행하세요.
처음 실행하면 테이블이 자동으로 만들어지고, 이후 실행에서도 기존 데이터는 그대로 유지됩니다.

## 테스트

```bash
mvn test
```
테스트는 임시 SQLite 파일만 사용하므로 `data/playzone.db`를 건드리지 않습니다.

> Windows에서 회사, 학교 네트워크나 백신 때문에 Maven 다운로드가 `PKIX path building failed` 오류로 실패하면,
> Windows 인증서 저장소를 쓰도록 한 번 지정해서 실행하세요.
> `$env:MAVEN_OPTS = "-Djavax.net.ssl.trustStoreType=Windows-ROOT"`

## DB 백업

`scripts/` 폴더의 스크립트가 `data/playzone.db`를 날짜가 붙은 이름(`playzone-20261204-091232.db`)으로 `backups/` 폴더에 백업합니다.

```bash
# Windows
scripts\backup-db.bat
# Linux
scripts/backup-db.sh
```

- **봇이 실행 중이어도 안전하게** 백업하도록 SQLite 온라인 백업을 씁니다. `sqlite3` 명령이 있으면 `.backup`, 없으면 Python의 `sqlite3` 백업 기능(`scripts/sqlite_backup.py`)을 쓰고, 백업 파일을 `PRAGMA integrity_check`로 검사합니다.
- 오래된 백업은 최신 14개만 남기고 지웁니다. (환경변수 `BACKUP_KEEP`로 개수 변경) 지우는 대상은 `backups/` 폴더 바로 안의 `playzone-*.db` 파일뿐입니다.
- 다른 DB나 백업 폴더를 쓰려면 `backup-db.bat [DB 경로] [백업 폴더]`처럼 지정합니다. 백업 폴더 이름은 반드시 `backups`여야 합니다.

**한계**
- `sqlite3`와 Python이 둘 다 없으면 백업하지 않고 오류로 끝납니다. (실행 중인 DB를 단순 복사하면 깨질 수 있기 때문입니다) 이 경우 `sqlite3`(Linux: `sudo apt install sqlite3`)나 Python을 설치하거나, 봇을 멈춘 뒤 파일을 직접 복사하세요.
- 백업 파일은 같은 컴퓨터에 남습니다. 디스크 고장에 대비하려면 `backups/` 폴더를 다른 곳에도 주기적으로 복사하세요.
- 복원은 봇을 멈춘 뒤 백업 파일을 `data/playzone.db`로 바꿔 넣으면 됩니다. (기존 파일은 미리 다른 이름으로 보관하세요)

## 배포 (Linux 서버, systemd 예시)

아래는 예시 안내입니다. 경로와 사용자 이름은 서버에 맞게 바꾸세요.

1. 서버에 JDK 25를 설치하고 실행 폴더를 만든 뒤 jar와 스크립트를 복사합니다.
   ```bash
   sudo useradd --system --home /opt/playzone --shell /usr/sbin/nologin playzone
   sudo mkdir -p /opt/playzone
   sudo cp target/playzone-bot-0.1.0-SNAPSHOT.jar /opt/playzone/playzone-bot.jar
   sudo cp -r scripts /opt/playzone/
   ```
2. 토큰 파일을 만들고 본인만 읽을 수 있게 합니다. (형식: `DISCORD_TOKEN=토큰`)
   ```bash
   sudo nano /opt/playzone/.env
   sudo chown -R playzone:playzone /opt/playzone
   sudo chmod 600 /opt/playzone/.env
   ```
3. `/etc/systemd/system/playzone.service` 파일을 만듭니다.
   ```ini
   [Unit]
   Description=PlayZone Discord Bot
   After=network-online.target
   Wants=network-online.target

   [Service]
   User=playzone
   WorkingDirectory=/opt/playzone
   EnvironmentFile=/opt/playzone/.env
   ExecStart=/usr/bin/java -jar /opt/playzone/playzone-bot.jar
   Restart=on-failure
   RestartSec=10

   [Install]
   WantedBy=multi-user.target
   ```
   `WorkingDirectory`가 DB 위치를 정합니다. (`/opt/playzone/data/playzone.db`)
4. 등록하고 시작합니다. `enable`을 하면 서버가 재부팅된 뒤에도 자동으로 시작됩니다.
   ```bash
   sudo systemctl daemon-reload
   sudo systemctl enable --now playzone
   sudo systemctl status playzone
   journalctl -u playzone -f        # 로그 보기
   ```
5. (선택) 매일 새벽 4시에 백업하려면 `sudo crontab -u playzone -e`에 추가합니다.
   ```
   0 4 * * * /opt/playzone/scripts/backup-db.sh /opt/playzone/data/playzone.db /opt/playzone/backups
   ```

새 버전으로 바꿀 때는 먼저 백업하고, jar를 교체한 뒤 `sudo systemctl restart playzone`을 실행합니다.
