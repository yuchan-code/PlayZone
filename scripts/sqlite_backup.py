"""
PlayZone DB 온라인 백업 도우미 (backup-db.bat / backup-db.sh 가 sqlite3 명령이 없을 때 사용한다).

SQLite의 백업 API(sqlite3.Connection.backup)를 쓰므로 봇이 실행 중이어도 일관된 복사본이 만들어진다.
원본은 읽기 전용으로 열어 절대 바꾸지 않는다. 백업 뒤에 PRAGMA integrity_check 로 결과 파일을 검사한다.

사용법: python sqlite_backup.py <원본 DB> <백업 파일>
종료 코드: 0 성공, 1 실패
"""
import pathlib
import sqlite3
import sys


def main() -> int:
    if len(sys.argv) != 3:
        print("사용법: python sqlite_backup.py <원본 DB> <백업 파일>", file=sys.stderr)
        return 1
    source = pathlib.Path(sys.argv[1]).resolve()
    target = pathlib.Path(sys.argv[2]).resolve()
    if not source.is_file():
        print(f"원본 DB가 없습니다: {source}", file=sys.stderr)
        return 1
    if target.exists():
        print(f"백업 파일이 이미 있습니다: {target}", file=sys.stderr)
        return 1

    src = sqlite3.connect(f"{source.as_uri()}?mode=ro", uri=True, timeout=30)
    dst = sqlite3.connect(str(target))
    try:
        src.backup(dst)
        result = dst.execute("PRAGMA integrity_check").fetchone()[0]
    finally:
        dst.close()
        src.close()
    if result != "ok":
        print(f"백업 파일 검사 실패: {result}", file=sys.stderr)
        return 1
    print(f"백업 완료(무결성 검사 ok): {target}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
