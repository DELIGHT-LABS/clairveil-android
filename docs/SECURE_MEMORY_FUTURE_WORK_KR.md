# 민감정보 수명 및 Secure Memory 향후 작업

## 문서 상태

- 상태: Future Work
- 대상: `clairveil-android` 차기 breaking release 또는 그에 준하는 security-focused release
- 범위: SDK가 생성·파생·복호화하는 Clairveil 민감정보의 메모리 수명과 저장 경계
- 구현 여부: 아래 전체 native/vault 설계는 향후 작업이다. 현재는 `SecretBytes32` 소유권, close·로그 가리기, 공개값만 담는 주소와 교체 가능한 V2 복구 port를 우선 보강했다. [현재 경계](V2_RUNTIME_AND_SCAN_KR.md#비밀-수명과-이관)를 함께 참고한다.

[내장 native proof 검증기](NATIVE_PROOF_VERIFICATION_KR.md)는 공개 VK/PI23/proof만 처리합니다.
이 문서의 private key/witness kernel이나 암호화 vault를 구현한 것은 아닙니다.
- 사용 목적: 현재 SDK 구조의 한계를 추적하고, 추후 secure memory 작업을 시작할 때 API 경계, 저장소 경계, 테스트 기준을 고정하는 기준 문서로 사용한다.

## 배경

현재 SDK는 프로토콜 호환성과 기능 검증을 우선하여 Kotlin/JVM 모델을 중심으로 구현되어 있다.
키 배열에는 소유권과 로그 가리기·정리 wrapper를 추가했지만 복호화된 note와 private scalar 중간값은
여전히 일반 JVM 객체, 바이트 배열, immutable 숫자와 문자열로 표현된다.

이 구조는 기능 구현에는 단순하지만 아래 한계가 있다.

- immutable `String`과 `BigInteger`는 사용 후 내용을 덮어쓸 수 없다.
- `ByteArray.copyOf()`, data class `copy()`, hex/JSON 변환 과정에서 복사본이 만들어진다.
- GC가 객체의 실제 폐기 시점을 결정한다.
- 공개 모델이 비밀값을 장시간 참조한다.
- 복호화된 note를 직렬화하면 평문이 hex `String`으로 변환된다.
- Kotlin에서 비밀 scalar 연산을 수행하면 off-heap 원본을 사용하더라도 JVM heap에 중간값이 생성된다.

따라서 `ByteBuffer.allocateDirect()`를 개별 타입에 적용하는 것만으로는 의미 있는 보안 경계를
만들 수 없다. 비밀값의 생성, 연산, 사용, 폐기 전체를 하나의 소유권 경계 안으로 옮기는
API 변경이 필요하다.

## 향후 작업 목표

1. 장기 비밀값을 일반 Kotlin public model에서 제거한다.
2. 비밀값의 정상 폐기 시점을 GC가 아니라 명시적인 `close()`로 결정한다.
3. root seed와 파생 private key가 SDK consumer에게 raw bytes로 노출되지 않도록 한다.
4. private scalar와 note plaintext의 연산 중간값을 가능한 한 native-owned memory 안에 유지한다.
5. 저장되는 note는 평문이 아니라 host가 제공하는 encrypted-at-rest vault에 보관한다.
6. 정상 경로, 예외, coroutine 취소, 인증 취소 모두에서 동일한 폐기 규칙을 적용한다.
7. 기존 Go/JS conformance fixture와 프로토콜 결과의 byte-for-byte 호환성을 유지한다.

## 비목표와 보장 한계

이 향후 작업은 다음을 보장하지 않는다.

- root 권한을 가진 공격자 또는 이미 장악된 프로세스로부터의 완전한 보호
- native process dump, debugger, side-channel 공격에 대한 완전한 보호
- Android framework, Credential Manager, 네트워크 stack이 내부적으로 만든 모든 복사본의 삭제
- UI에 표시하거나 사용자가 입력한 `String`의 완전한 zeroization
- ciphertext, commitment, nullifier, transaction hash처럼 공개 또는 체인에 게시되는 데이터의 은닉

보안 목표는 “모든 메모리에서 삭제 보장”이 아니라 아래로 정의한다.

> SDK가 직접 소유하는 암호학적 비밀값의 복사 횟수와 수명을 최소화하고,
> 소유한 native memory는 결정적으로 덮어쓴 뒤 해제한다.

## 위협 모델

우선 방어 대상:

- heap dump, crash dump 또는 과도한 로깅에서 장기 비밀값이 노출되는 경우
- 종료된 privacy operation의 비밀값이 살아 있는 SDK 객체에 계속 남는 경우
- SDK consumer가 public API를 통해 root/spend/view/disclosure key를 쉽게 추출하는 경우
- note database 또는 backup에서 복호화된 note가 평문으로 노출되는 경우
- 예외와 coroutine 취소 시 임시 plaintext/witness가 정리되지 않는 경우

초기 범위 밖:

- 악성 OS/kernel
- 물리 메모리 공격
- native cryptography 자체의 constant-time 보장
- prover 또는 backend가 수신하는 데이터에 대한 서버 측 위협

## 데이터 분류

### S0: 공개 데이터

일반 immutable Kotlin 모델을 계속 사용할 수 있다.

- chain id, asset id
- transparent/shielded public address
- public key
- commitment와 이미 공개된 nullifier
- Merkle root와 path의 공개 구성요소
- proof bytes와 public inputs
- encrypted note와 encrypted disclosure
- transaction calldata, transaction hash, receipt
- KYC 및 denylist의 허용/거부 결과

### S1: 개인정보성 메타데이터

앱 UI와 네트워크 경계 때문에 완전한 zeroization은 보장하지 않지만 수명과 저장을 제한한다.

- 금액
- 수신 주소
- memo
- 선택한 note와 잔액의 연관관계
- privacy operation 진행 상태
- Passkey assertion JSON

정책:

- Route, `SavedStateHandle`, analytics, exception message, 일반 로그에 넣지 않는다.
- UI 및 operation scope 이상으로 보유하지 않는다.
- Passkey assertion은 검증 또는 서명 adapter에 전달한 뒤 참조를 제거한다.

### S2: 암호학적 비밀값

native secret boundary 적용 대상이다.

- root seed
- spend private key/scalar
- view private key/scalar
- disclosure private key/scalar
- note plaintext와 note randomness 중 비공개 상태인 값
- 복호화된 disclosure plaintext
- witness의 private input
- 암호화 및 key derivation의 임시 key material

### S3: 외부 보안 시스템 소유 키

- Passkey private key
- Android Keystore non-exportable key

이 값은 Clairveil SDK 메모리로 가져오지 않는다. SDK는 signing challenge와 검증 가능한 결과만
주고받는다.

## 현재 구조에서 변경이 필요한 지점

### Secret model

- `RootSeed`는 이제 `close()`를 지원하지만 소유한 복사본을 `toByteArray()`로 내보낼 수 있다.
- `PrivacyMaterial`은 정리·로그 가리기를 지원하는 `SecretBytes32`를 소유한다. 명시적인 byte/hex export는 남아 있으며 native opaque handle은 후속 작업이다.
- `ShieldedAddress.depositEncryptionSeed`는 제거했다. 공개 주소 모델에 비밀 상태를 다시 넣지 않는다.
- JVM wrapper로 private `BigInteger`, 문자열이나 runtime/provider 복사본을 지울 수는 없다.

### Private arithmetic

- key derivation과 private scalar 연산이 immutable `BigInteger`를 사용한다.
- Direct Buffer에 seed를 보관해도 연산 시 JVM heap에 private scalar와 중간값이 생성된다.
- 의미 있는 native boundary를 만들려면 private scalar 연산까지 native implementation으로 이동해야 한다.

### Note lifecycle

- `StoredNote`가 복호화된 `ClairveilNote`를 직접 보유한다.
- `StoredNoteRecordCodec`은 note hex를 포함한 V2 평문 row를 `String`으로 만들며 앱 저장 암호화가 여전히 필요하다.
- `InMemoryClairveilNoteStore`가 복호화된 note object graph를 장시간 보유한다.

### Serialization and transport

- hex, JSON, protobuf 변환은 추가 복사본을 만들 수 있다.
- remote prover에 private input을 전송하는 현재 contract가 있다면 client-side zeroization만으로
  서버 측 데이터 수명은 통제할 수 없다.

## 목표 아키텍처

```text
Host application
  ├─ UI operation state (S1, short-lived)
  ├─ Passkey / 7702 signer (private key is non-exportable)
  └─ encrypted note vault implementation
             │
             ▼
Clairveil public Kotlin API
  ├─ public account/address
  ├─ chain gateway
  ├─ opaque secret session
  └─ public transaction/proof result
             │ opaque handle only
             ▼
Clairveil native secret kernel
  ├─ root seed and derived keys
  ├─ private scalar arithmetic
  ├─ note decryption/encryption
  ├─ private witness construction
  └─ secure zero + free
```

### Public account와 secret session 분리

기존 `PrivacyMaterial`을 public/private 두 부분으로 나눈다.

```kotlin
public data class ClairveilPublicAccount(
    val accountId: String,
    val shieldedAddress: ShieldedAddress,
    val rootFingerprint: Bytes32,
    val spendPublicKey: ShieldedPublicKey,
    val viewPublicKey: ShieldedPublicKey,
    val disclosurePublicKey: ShieldedPublicKey,
)

public interface ClairveilSecretSession : AutoCloseable {
    val publicAccount: ClairveilPublicAccount

    suspend fun scanAndOpen(
        encryptedNotes: List<EncryptedNote>,
    ): List<OpenedNoteRef>

    suspend fun prepareDeposit(
        request: DepositRequest,
    ): PreparedDeposit

    suspend fun prepareTransfer(
        request: TransferRequest,
    ): PreparedTransfer

    suspend fun prepareWithdraw(
        request: WithdrawRequest,
    ): PreparedWithdraw

    override fun close()
}
```

`OpenedNoteRef`는 note plaintext가 아니라 session 내부 객체를 가리키는 불투명 식별자다.

```kotlin
@JvmInline
public value class OpenedNoteRef internal constructor(
    internal val value: Long,
)
```

실제 구현에서는 raw native pointer를 공개하지 않고 session-local handle table을 사용하는 것을 권장한다.
다른 session의 ref 재사용, use-after-close, 중복 해제를 검증할 수 있어야 한다.

### Secret 타입 규칙

S2 타입에는 아래 기능을 제공하지 않는다.

- `toByteArray()`
- `toHex()`
- `toString()`에 실제 값 출력
- data class `copy()`
- 실제 값 기반 `hashCode()`
- serialization annotation
- Parcelable/Serializable

필요한 raw import는 일회성 callback 또는 native import API로 제한한다.

```kotlin
public fun interface SecretImporter {
    fun importInto(destination: SecretSink)
}
```

호출자가 제공한 원본까지 SDK가 삭제할 수는 없으므로 API 문서에서 원본 소유자에게 즉시 wipe 책임이
있음을 명시한다. 가능하면 root material은 raw seed import보다 Android Keystore/Passkey 기반
derivation provider 또는 signer callback으로 얻는다.

### Native memory ownership

권장 방식:

- native code가 메모리를 직접 할당한다.
- Kotlin은 opaque handle만 보유한다.
- native operation이 동일한 메모리에서 값을 소비한다.
- `close()`는 비밀 buffer를 최적화로 제거되지 않는 방식으로 덮어쓴 후 해제한다.
- close는 idempotent하게 동작하거나 중복 close를 명확히 검출한다.
- 모든 native entry point는 closed/invalid handle을 거부한다.

비권장 방식:

- Kotlin에서 `ByteBuffer.allocateDirect()` 후 여러 계층에 전달
- Direct Buffer를 public API로 반환
- Cleaner 실행을 정상적인 해제 방법으로 사용
- native buffer를 `ByteArray` 또는 `BigInteger`로 변환해 연산

`ByteBuffer.allocateDirect()`는 제한된 JNI I/O buffer에는 사용할 수 있지만 secret session의
주 소유권 모델로 사용하지 않는다. 할당과 해제 시점, alias, slice/duplicate의 추적이 더 어렵기 때문이다.

### Close 및 coroutine 취소

모든 고수준 operation은 아래 형태를 기본으로 한다.

```kotlin
secretSessionFactory.open(accountRef).use { session ->
    session.prepareTransfer(request)
}
```

요구사항:

- 정상 반환 전에 operation-local secret을 폐기한다.
- 예외 발생 시 `finally`에서 폐기한다.
- coroutine 취소도 동일한 폐기 경로를 탄다.
- network request가 취소되어도 native input buffer를 즉시 폐기한다.
- `Prepared*` 결과에는 S2 데이터가 포함되지 않아야 한다.
- Cleaner는 consumer가 `close()`를 누락한 경우의 leak 제한용 fallback으로만 사용한다.

## Note 저장소 향후 작업

### 저장 모델

`ClairveilNoteStore`가 복호화된 `ClairveilNote`를 직접 영속화하지 않도록 변경한다.

```kotlin
public data class EncryptedStoredNote(
    val chainId: String,
    val accountId: String,
    val commitment: Bytes32,
    val encryptedPayload: ByteArray,
    val state: NoteSpendState,
    val source: NoteSource?,
    val encryptedMetadata: ByteArray?,
)
```

금액, asset, recipient, randomness처럼 wallet 소유 관계를 드러낼 수 있는 값은 기본적으로
`encryptedPayload` 안에 둔다. 조회 최적화를 위해 평문 index를 추가하려면 각 필드의 유출 영향과
필요성을 별도로 승인해야 한다.

### Host 제공 vault

SDK는 Room이나 SQLCipher를 강제하지 않고 암호화 경계를 interface로 제공한다.

```kotlin
public interface ClairveilNoteVault {
    suspend fun commitScan(update: EncryptedScanCommit)
    suspend fun listCandidates(accountId: String): List<EncryptedStoredNote>
    suspend fun updateSpendStates(updates: List<SpendStateUpdate>)
    suspend fun rollbackTo(heightOrBlock: Long)
}
```

Production 구현 요구사항:

- Android Keystore의 non-exportable key 또는 동등한 보호 수단 사용
- database, journal, backup에 평문 note를 기록하지 않음
- note/cursor/spend-state의 atomic commit 유지
- key invalidation 및 복구 정책 명시
- account/wallet별 partition
- migration 중 기존 평문 record를 읽은 즉시 암호화하고 가능한 범위에서 제거

Passkey assertion은 안정적인 encryption key가 아니므로 assertion bytes에서 note vault key를
직접 파생하지 않는다. 실행마다 사용자 인증이 필요하다면 Android Keystore key에 per-use user
authentication 정책을 적용하는 adapter를 검토한다. 다만 background scan과 인증 정책이 충돌할 수
있으므로 제품 요구사항으로 별도 결정한다.

## Passkey 및 EIP-7702 경계

Clairveil SDK는 Passkey private key 또는 7702 signing key를 소유하지 않는다.

```kotlin
public fun interface ClairveilAuthorizer {
    suspend fun authorize(request: AuthorizationRequest): AuthorizationResult
}
```

정책:

- `AuthorizationRequest`에는 domain, chain id, account, operation digest, expiry만 포함한다.
- host가 Passkey 인증과 7702 signing/delegation을 수행한다.
- assertion JSON은 S1으로 취급하며 로그 및 영속 저장을 금지한다.
- SDK는 assertion 원문이 아니라 검증된 signature/result만 가능한 한 짧게 보유한다.
- 재시도는 새 authorization request를 만들며 이전 결과를 재사용하지 않는다.

## Native 구현 및 배포 영향

native kernel 도입 시 아래가 release contract에 추가된다.

- 지원 ABI: 최소 `arm64-v8a`; emulator/test 정책에 따라 `x86_64`
- 필요한 경우 `armeabi-v7a` 지원 여부 명시
- CMake/NDK toolchain version 고정
- stripped symbol과 별도 native symbol archive 보관
- JNI method 등록 방식과 targeted R8 consumer rule
- native crash symbolication 절차
- Maven AAR의 ABI별 크기 검증
- sanitizer build와 device/instrumentation test

native kernel 구현 언어는 별도 결정한다.

- C/C++: Android NDK와 직접 통합하기 쉽지만 memory safety 검토가 중요하다.
- Rust: memory safety 측면의 장점이 있으나 Android toolchain과 artifact 관리가 추가된다.
- 기존 Go 구현 재사용: conformance 장점이 있지만 gomobile/FFI와 binary size를 평가해야 한다.

어떤 언어를 선택하든 public Kotlin API는 native 구현 세부사항에 의존하지 않도록 한다.

## 오류 및 로깅 정책

- secret value를 exception message에 포함하지 않는다.
- `Bytes32.toString()`은 S0 타입에서만 허용한다.
- S2 handle의 `toString()`은 타입명과 lifecycle 상태만 표시한다.
- release build 로그에는 amount/address/note selection도 기본적으로 기록하지 않는다.
- native error는 안정적인 error code로 변환하고 native message를 그대로 노출하지 않는다.
- crash report breadcrumb에 request JSON, calldata 작성 전 원본, assertion을 넣지 않는다.

## 향후 API 전환

### 제거 또는 breaking change 대상

- `RootSeed.toByteArray()`
- secret 용도의 `Bytes32`
- `PrivacyMaterial`의 root/spend/view/disclosure key property
- `ShieldedAddress.depositEncryptionSeed`
- `StoredNote.note`
- `StoredNoteRecordCodec.encode(...): String`
- consumer에게 note plaintext를 장기 반환하는 scan API

### 유지 가능한 공개 타입

- `Bytes32`: S0 전용임을 명시한 뒤 commitment/nullifier/public input에만 사용
- `ShieldedAddress`: public address와 public key만 포함하도록 변경
- `EncryptedNote`
- chain gateway와 public query models
- proof/public input/transaction result

### Legacy 호환 정책

프로덕션 전 breaking release를 권장한다.

- deprecated legacy secret API를 release artifact에 남기지 않는다.
- migration guide와 compile-time error를 제공한다.
- 필요하면 별도의 일회성 migration tool에서만 legacy decode를 허용한다.
- legacy bridge가 새 secret session에서 raw key를 추출할 수 있게 만들지 않는다.

## 작업 단계

### Phase 0: 분류 및 계약 고정

- public API의 모든 필드를 S0~S3로 분류한다.
- operation별 민감정보 data-flow diagram을 작성한다.
- dump/log/storage 금지 항목을 테스트 가능한 규칙으로 만든다.
- Go/JS fixture 기준 결과를 baseline으로 고정한다.

완료 조건:

- 모든 S2 값의 생성자, 복사 지점, consumer, 폐기 시점이 문서화됨
- 미분류 public field가 없음

### Phase 1: Kotlin API 경계 정리

- `ClairveilPublicAccount`와 `ClairveilSecretSession`을 도입한다.
- `PrivacyMaterial`과 raw key export를 제거한다.
- `ShieldedAddress`에서 deposit encryption seed를 제거한다.
- S2 타입에 `AutoCloseable` lifecycle을 적용한다.
- Kotlin 임시 배열은 `finally`에서 best-effort wipe한다.

완료 조건:

- 일반 SDK consumer가 root/spend/view/disclosure raw bytes를 꺼낼 public API가 없음
- close/cancel/error lifecycle 단위 테스트 통과

### Phase 2: Encrypted note vault

- `StoredNote`를 encrypted storage model로 교체한다.
- host vault contract와 sample Keystore-backed adapter를 제공한다.
- 기존 plaintext serializer를 제거한다.
- legacy note migration 및 key invalidation 정책을 정의한다.

완료 조건:

- production storage interface를 통해 plaintext note `String`이 생성되지 않음
- database/backup inspection test에서 note plaintext가 검출되지 않음

### Phase 3: Native secret kernel

- root/key derivation과 private scalar 연산을 native로 이동한다.
- note encrypt/decrypt와 witness private input 처리를 native로 이동한다.
- opaque session/note handle table을 구현한다.
- deterministic zeroization/free를 구현한다.

완료 조건:

- private scalar 연산에 JVM `BigInteger`를 사용하지 않음
- native session close 이후 handle 재사용이 거부됨
- sanitizer 및 stress test 통과

### Phase 4: 통합과 검증

- Cosmos/EVM client를 새 session API로 전환한다.
- Passkey/7702 authorizer adapter contract를 연결한다.
- Deposit/Transfer/Withdraw/Disclosure conformance를 재검증한다.
- AAR ABI, size, R8, crash symbolication을 검증한다.

완료 조건:

- 기존 conformance fixture와 byte-for-byte 결과 일치
- 모든 state-changing 실행이 새 authorization 결과를 요구함
- release build에서 legacy raw secret API가 존재하지 않음

## 테스트 전략

### API guard test

- reflection/API dump로 금지된 raw export method가 없는지 확인
- S2 타입에 serialization/Parcelable 지원이 없는지 확인
- secret `toString()`이 값을 포함하지 않는지 확인

### Lifecycle test

- 정상 완료, 예외, timeout, coroutine cancel, 인증 취소 후 session close 확인
- double-close, stale handle, cross-session handle 사용 거부
- native allocation 반복 생성/폐기 stress test

### Memory-oriented test

완전한 부재 증명이 아니라 회귀 탐지를 목적으로 한다.

- 알려진 canary secret으로 operation 실행
- close 후 native-owned region이 overwrite 되었는지 debug hook으로 확인
- heap dump에서 장기 secret model 또는 평문 serializer가 남지 않는지 점검
- native heap leak 및 use-after-free를 sanitizer로 검사

테스트용 debug hook은 release artifact에서 제거하고 build-time 검사를 추가한다.

### Storage test

- DB, WAL/journal, backup에서 plaintext note canary 검색
- atomic scan commit과 rollback 유지
- Keystore key invalidation 시 fail-closed
- legacy migration 실패 시 원본을 삭제하지 않고 안전하게 중단

### Conformance test

- root derivation 결과
- spend/view/disclosure public key
- shielded address
- note encryption/decryption
- commitment/nullifier
- transfer/withdraw payload hash
- disclosure encode/decode
- prover request/public input

native 전환 전후 결과가 기존 fixture와 일치해야 한다.

## 완료 기준

다음 조건을 모두 만족하면 secure memory 향후 작업을 완료한 것으로 본다.

1. SDK public API에서 S2 raw key 추출 경로가 없다.
2. private scalar와 private witness가 JVM `BigInteger`로 생성되지 않는다.
3. secret session이 정상·오류·취소 경로에서 결정적으로 닫힌다.
4. SDK가 소유한 native S2 memory가 close 과정에서 overwrite 후 해제된다.
5. 평문 note의 hex/JSON 영속 직렬화가 제거된다.
6. production note vault가 encrypted-at-rest와 fail-closed 동작을 제공한다.
7. Passkey private key는 SDK에 유입되지 않는다.
8. Cosmos/EVM conformance fixture가 기존 결과와 일치한다.
9. ABI별 release AAR, R8, native symbolication 검증이 통과한다.
10. 보장 한계와 host application 책임이 public 문서에 명시된다.

## 주요 위험과 대응

### 큰 breaking change

대응:

- 프로덕션 release 전에 적용한다.
- API migration guide를 제공한다.
- legacy 호환 API 대신 별도 migration utility를 둔다.

### Native binary 크기와 운영 복잡도

대응:

- 지원 ABI를 명시적으로 제한한다.
- native kernel을 S2 연산으로만 제한한다.
- artifact size budget과 symbol archive를 CI에서 검증한다.

### 잘못된 “완전 삭제” 기대

대응:

- best-effort와 deterministic owned-memory wipe를 구분해 문서화한다.
- S0~S3 분류를 public security documentation에 포함한다.
- UI `String`, framework copy, process compromise는 보장 범위 밖임을 명시한다.

### Background scan과 per-use 인증 충돌

대응:

- public event scan과 encrypted payload 수집은 인증 없이 허용할 수 있다.
- note plaintext 열기, 잔액 계산, spending preparation 시점에 인증을 요구하는 profile을 제공한다.
- 실제 제품 요구사항에 따라 view-only key access 정책을 별도 결정한다.

## 착수 전 결정이 필요한 항목

1. breaking API release를 즉시 허용할지 여부
2. native kernel 구현 언어와 기존 Go code 재사용 여부
3. `viewKey`도 매 실행 인증 대상으로 잠글지, background scan을 위해 별도 정책을 둘지
4. remote prover가 받는 private input의 범위와 서버 측 보존 정책
5. production note vault의 기본 adapter를 SDK가 제공할지 host contract만 제공할지
6. 지원 ABI와 최소 Android API level
7. 기존 plaintext note 저장 데이터의 migration 책임

## 권장 작업 방향

- 현재 pre-production 단계에서 legacy secret API를 남기지 않는 breaking release를 진행한다.
- Kotlin API 경계와 encrypted vault를 먼저 정리한 후 native kernel을 도입한다.
- native kernel은 private scalar 연산까지 포함한다.
- Passkey/7702는 host signer가 담당하고 Clairveil은 operation digest만 제공한다.
- `viewKey`의 인증 정책은 background privacy balance 요구사항을 확인한 뒤 별도 확정한다.
