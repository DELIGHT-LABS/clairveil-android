# 검증 요약

## 범위

현재 실행 기준은 Clairveil v0.6.1 V2 audit-field이며
commit `fad307abddd0daa1c880f2e423668f5c58a0e578`에 고정합니다.
공통 wallet runtime을 Cosmos와 명시적 downstream EVM V2 adapter가 공유합니다.
V1 privacy writer·Prover·codec과 이벤트·로그 scan fallback은 더 이상 배포하지 않습니다.

제거한 V1 구현 전용 테스트는 함께 정리했습니다. 동결된 기준값은
`src/test/resources/conformance/history/v1`에 보존하되 현재 호환성 증거로 세지 않습니다.
Reservation fixture 버전은 거래·노트 버전과 별개입니다.

## 현재 검증

SDK 단위 테스트는 **Debug·Release 각각 182개**, 샘플앱 단위 테스트는 **각각 2개**를 통과했습니다.
실제 Cosmos E2E 3개는 별도로 집계합니다. 이전 Android API 36 arm64 실행 결과는 이번 변경의 실기기 통과 증거가 아닙니다.
SDK·앱 ktlint 및 Android lint, SDK 경계 독립 컴파일, 네이티브 ABI 4종 검사와 Go race 테스트,
릴리스 AAR·소스 JAR·R8 적용 샘플앱 빌드를 구분해서 검증합니다. 실기기에 넣을 실제 프로필로 서명 계정 3개,
체인 신뢰 기준, signer·Prover를 연결하지 않은 지갑 조회, 별도의 Prover 준비 상태를 호스트에서 읽기 전용으로 확인했습니다. 이는 Android SQLite·Keystore·화면 실행과는 별개입니다.
Lint 통과가 권고성 경고까지 없다는 뜻은 아닙니다.

- 태그 Go의 uint128 바이트·정규 문자열·상위 field bit 거부·overflow를 피하는 입력 선택.
- uint128 note/저장 row, 전체 잔액의 uint128 비제한과 fail-closed 미사용 갱신.
- 감사 Suite 2 KAT 네 개, Go note/Disclosure/Aux, 모든 공개 정책과 두 digest 계열.
- Genesis/circuit/key/PoP 신뢰 기준, 전체 uint64 epoch, 같은 높이 조회와 보수적 runtime 검사.
- Typed scan의 이벤트 중간 재시작, 원자 checkpoint/CAS, 변조 거부, rollback과 spent 대조.
- 입력 전체 원자 예약, lease owner/token, proof 실패 정리와 불확실한 방송 복구.
- Immutable intent/PI23, 일반 note witness layout, 정확한 V2 HTTP와 응답 결합.
- 태그 Go protobuf/Cosmos와 네 종류 메시지·SignDoc·서명 거래 전체 바이트 비교.
- 테스트 V2 ABI adapter를 통한 EVM chain/signer/value/deployment/simulation/접수/영수증 검사.
- 일회용 앱 API, 최종 withdraw만 relay 허용, 유저 부담 helper 준비와 민감한 승인 요약.
- 조회 전용 전체 자산 복구, 한 높이 기준 증분 잔액, 부분 결과·미확인과 실제 0 구분, 저장소 재읽기 시 미검증 처리, 충돌하는 소비 증거.
- 조회 월렛과 거래 월렛의 동일 입력 예약 확인. 승인 취소 또는 준비 기록 저장 오류 시 미제출 입력을 정리하고, 이미 시도한 거래는 재전송하지 않음.
- 준비 handle을 호출자에게 반환하는 dispatch 중 취소되면 잃어버릴 예약을 discard하는 회귀 검증.
- 지갑 경로에 암묵적 legacy route/codec이나 기본 proof 검증 우회가 없는지 검사.
- Root 생성 높이와 조회 블록 높이를 분리해 빈 블록 후 경로 준비가 실패하는 문제를 수정.
- 누락·충돌한 높이 헤더, 요청하지 않은 nullifier 응답, 비정상 Cosmos 영수증·EVM RPC 숫자를 성공으로
  취급하지 않으며 취소가 재방송으로 이어지지 않는지 확인.
- 작은 지갑의 입력 선택을 모든 조합과 대조. 노트 12,000개, 단순 선택으로 찾지 못하는 정확한 배치 입력,
  수수료 발생 전 잔액 부족 거부, uint128 예약 해시를 검증.
- 사용 증거가 일부면 해당 작업 전체만 보류. 다른 예약을 변경하거나 기존 작업에 입력을 나중에 추가하거나,
  다른 작업자의 임대를 덮어쓸 수 없는지 검증.

## 실제 로컬 Cosmos V2 E2E

[재현 스크립트](COSMOS_V2_LOCAL_E2E_KR.md)로 고정 태그의 노드·Prover를 실제 빌드하고,
동일한 개발용 artifact bundle을 연결했습니다. HTTP 서버에 연결한 테스트 3개가 모두 통과했습니다.

- 전체 지갑 흐름: 실제 확정 거래 12건으로 deposit, zero-note, transfer, batch·잔돈, exact-note 준비,
  직접 출금, 최종 단계만 relay 출금, merge와 이후 transfer를 검증.
- Batch 최대 용량: 실제 확정 거래 3건으로 입력 16개·출력 32개 활성 batch까지 검증.
  이번 실행에서 관측한 최대 용량 거래의 gas는 21,602,594이며 수수료 정책이나 성능 보장이 아닌 로컬 정확성 사례입니다.
- 복구: 실제 확정 거래 2건과 함께 승인 만료, 중복 예약 차단, 실제 성공 후 접수 응답 유실을 검증.
  재방송 없이 scan으로 Unknown 예약을 ConfirmedSpent로 복구.

거래 총 17건이 모두 성공 확정되었습니다. Transparent 원금·수수료·출금액, 유저·relayer 비용 구분,
scan 기반 잔액, spent nullifier·예약, 모듈 준비금 불변식을 대조합니다. 체인에 기록한 공개·수신자·self-view
Disclosure 복호화, 출력 한 개씩 끊은 scan 재개와 row·checkpoint 재구성도 검증합니다.
Commitment 변경 없는 블록이 지난 뒤의 root metadata·query 높이 구분도 포함합니다.
Live XML/HTML은 별도 `cosmosV2LiveE2e` 경로에 보존해 일반 단위 테스트가 덮어쓰지 않습니다.

## 실제 Proof 증거

`privacy_groth16_v2_go_v0_6_1.json`에는 정확한 upstream 회로와 새 개발 setup으로 생성·검증한
Deposit·Withdraw·Transfer·Batch proof가 있습니다.
Android의 일반 합성 note에서 만든 witness이며 2^64 금액과 depth-32 경로를 포함합니다.
Batch는 16/32 용량 회로의 활성 입력·출력 두 개이며 최대 활성 크기 benchmark는 아닙니다.

기본 native verifier·기본 proof session·새 wallet 준비 조립이 실제 proof를 통과합니다.
공개 field 23개 각각의 변조, 다른 VK·정상 곡선 위의 다른 proof 점, frame/count와 가짜 infinity proof는 거부합니다.
오프라인 공개 transfer·최종 withdraw·exact-note helper 테스트는 같은 실제 검증기와 체인 test double을 사용합니다.
일부 단위 테스트는 witness 구성 후 의도적으로 Prover를 중단합니다. 이와 별개의 live 테스트에서
0-note, batch·잔돈, 최대 16/32 batch와 직접·relay 출금의 실제 proof 생성·방송까지 검증했습니다.
Codec/lifecycle 합성 proof fixture를 증명 성공 증거로 간주하지 않습니다.

Android API 36 arm64 instrumentation으로 실제 JNI 검증을 실행합니다.
ABI 네 개는 cross-compile·JNI export·16 KB ELF 정렬을 검사하며 에뮬레이터 runtime은 4 KB page입니다.
Go race/fuzz·악의적 디코딩 검증은 [native 검증 문서](NATIVE_PROOF_VERIFICATION_KR.md)에 설명합니다.

## 재현

```sh
./gradlew :clairveil:ktlintCheck :app:ktlintCheck
./gradlew :clairveil:testDebugUnitTest :clairveil:testReleaseUnitTest :app:testDebugUnitTest
./gradlew :app:testReleaseUnitTest :app:assembleRelease :app:assembleDebugAndroidTest :app:lintDebug
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyAuditVerifierBinaries
./gradlew :clairveil:lintDebug :clairveil:assembleRelease :clairveil:releaseSourcesJar :app:assembleDebug
./gradlew :clairveil:connectedDebugAndroidTest
bash tools/cosmos-v2-e2e.sh serve # 별도 터미널
bash tools/cosmos-v2-e2e.sh test
bash tools/sample-app-local.sh check # 실기기·거래 방송 없는 읽기 전용 검사
bash tools/cosmos-v2-e2e.sh stop
```

SDK 소스 빌드·테스트에는 문서의 Go/NDK/JDK가 필요하고 AAR 사용자에게는 필요 없습니다.
Architecture 검증은 공통·Cosmos·EVM을 각각 독립 컴파일하고 패키지·파일·의존성 규칙도 검사합니다.
릴리스에는 테스트·역사적 fixture·witness·proving key·제거한 V1 class가 없어야 합니다.

## 검증하지 않은 것

운영 trusted setup 승인, 독립 암호 감사, constant-time JVM 연산, native 비밀 메모리 kernel,
EVM live E2E, 실기기 E2E, 16 KB runtime과 minified 기기 실행은 완료했다고 주장하지 않습니다.
배포별 EVM V2 ABI와 인증된 relay 서비스는 연동 책임입니다.
로컬 검증이 신뢰 Prover에 이미 보낸 witness를 회수하지는 않습니다.
Live relay는 네트워크 relay 서버가 아니라 별도의 로컬 signer입니다. In-memory 노트·예약 저장소와
row·checkpoint 재구성이 Room/SQLCipher나 실제 프로세스 종료 후 영속성을 보장하는 증거는 아닙니다.

고정한 native 의존성 조합은 이전 reachable-function 취약점 검사를 통과했지만
module/package advisory는 남아 있습니다. 모든 의존성이 취약점 없이 안전하다는 선언은 아닙니다.
