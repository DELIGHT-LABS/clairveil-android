# V2 노트·감사·Disclosure

## 적용 범위와 경계

체인 중립적인 `core.note.v2`, `core.disclosure.v2`, `core.audit.v2`, `core.transaction.v2`는 Clairveil `v0.6.1`의 고정 payload와 감사 Suite 2
규격을 구현합니다. 기준 commit은 `fad307abddd0daa1c880f2e423668f5c58a0e578`입니다.
Cosmos/EVM, 노드/prover URL, DB 엔진에 의존하지 않으며 단일 AAR 배포를 유지합니다.
향후 체인별 모듈도 이 공통 기능을 참조할 수 있습니다.

실행 경로는 V2 하나이며 [지갑 API](WALLET_API_KR.md)가 이 primitive,
[V2 Prover](V2_PROVER_KR.md), [내장 검증기](NATIVE_PROOF_VERIFICATION_KR.md)와
[공통 거래 lifecycle](V2_TRANSACTIONS_KR.md)을 조립합니다.
과거 note/Disclosure codec과 writer는 제거했습니다. 실제 배포별 EVM V2 ABI와 노드 E2E는 별도 연동 작업입니다.

## 데이터 규격

| 데이터 | 크기 | API |
| --- | ---: | --- |
| 노트 평문 | 358바이트 | `V2NoteCodec` |
| 사용자/full disclosure 평문 | 400바이트 | `V2DisclosureCodec` |
| Deposit 복구 envelope | 406바이트 | `V2NoteCipher` |
| Transfer 복구 envelope | 438바이트 | `V2NoteCipher` |
| 사용자/self-view 암호화 disclosure | 480바이트 | `V2DisclosureService` |
| 필수 deposit 감사 envelope | 336바이트 | `AuditEnvelopeV2` |
| 필수 withdraw 감사 envelope | 208바이트 | `AuditEnvelopeV2` |
| 필수 transfer 감사 envelope | 560바이트 | `AuditEnvelopeV2` |
| 필수 batch 감사 envelope | 5808바이트 | `AuditEnvelopeV2` |

`privacy-fixed-v2`는 binary version 2, unsigned 16바이트 금액, canonical BN254 Fr 필드,
항등원이 아닌 prime-subgroup 공개키, 최대 128바이트의 올바른 UTF-8 memo와 0 padding을 사용합니다.
이전 domain/version, reserved bit, 추가 바이트, 잘못된 공개키, 비정규 필드 표현을 거부합니다.
V1이나 JSON decoder로 자동 fallback하지 않으며 과거 runtime 경로는 제거했습니다.

`V2NoteCipher.recover`는 소유자, 예상 commitment, output index에 묶인 transfer view tag까지
검사합니다. 복호화 성공은 체인 포함 여부나 미사용 증거가 아닙니다.
Scan 출처를 검증하고 소비 전에 nullifier를 다시 확인해야 합니다.

## 출력 준비와 Disclosure

`V2OutputBuilder`는 공개 `V2OutputEffect`와 별도의 비공개 disclosure blinding을 만듭니다.
Effect에는 노트 복구 암호문, view tag, 사용자 disclosure 정보와 self-view만 포함됩니다.
준비 객체는 신뢰된 지갑 메모리에 유지하고, 적절한 경우 공개 effect만 저장하거나 전송합니다.
Blinding은 사용자가 승인한 신뢰된 prover에만 명시적으로 export하고 준비 객체를 닫습니다.

Deposit과 transfer의 change 출력은 사용자/self disclosure 필드를 **모두 생략**합니다.
Change는 소유자에게 돌아가야 합니다. Transfer 수신 출력과 batch 출력은 full-disclosure digest를
갖고 self-view 암호문은 선택 사항입니다. All-private 사용자 disclosure에는 target/digest/payload가
없습니다. 정책 1..7은 bit 1/2/4로 금액/수신자/발신자를 선택하며 공개하지 않는 필드는 정확히 0입니다.
Asset 식별자는 항상 포함합니다. Public과 recipient-encrypted 모드는 같은 선택 평문을 사용합니다.
Full 평문은 policy `0xffffffff`, bitmap 7을 사용합니다.

Transfer와 batch는 consensus digest domain과 필드 순서가 다릅니다. Batch 준비/검증 시
`AuditKind`를 명시해야 합니다. 평문이 같아도 digest는 같지 않습니다.
`V2DisclosureService`는 복호화/디코딩 후 plane, digest, commitment, output index를 확인합니다.
거래 proof, 체인 포함 여부, 원본 데이터 제공자의 진위까지 검증하는 기능은 아닙니다.

`V2OutputEffects.encodeAux`/`auxDigest`는 길이 prefix와 0 digest sentinel을 포함한 정규 Aux를
구현합니다. Commitment, proof, 감사 envelope, creator, 수수료 납부자는 Aux에 포함되지 않습니다.
Commitment와 감사 암호문 root는 V2 PI23/proof 경로에서 결합하고 Cosmos adapter는 deposit creator의
principal 일치도 강제합니다. 수수료 납부자가 principal을 대체하거나 proof에 암묵적으로 포함되는 것은
아닙니다. Withdraw는 relayer/creator가 아닌 수신자를 proof에 결합합니다.

## 필수 감사 Suite 2

필수 감사는 예전 출력별 ECIES audit disclosure가 아닙니다. 거래 전체를 대상으로 하는 Suite 2
필드 암호이며, 암호문 root가 proof의 public input에 포함됩니다.

- `AuditKeyV2`: 64바이트 공개키와 suite에 묶인 key ID를 검사합니다.
- `AuditContextV2`: PI0..20, 정수 범위, 거래 종류/입출력 수, key ID를 검사합니다.
  Network digest는 chain ID, genesis nonce, circuit set `privacy-note-v1-u128-audit-field-v1`에 묶입니다.
- `AuditPlaintext.fromNotes`: 선택 노트로 정확한 평문을 만듭니다. Deposit은 asset/금액/수신 키,
  withdraw는 asset과 **입력 commitment**이며 출금 금액이 아닙니다. Transfer는 입력 commitment와
  출력 금액/키를 포함하고 batch는 입력 16개, 출력 32개 용량까지 0 padding합니다.
  해당되는 소유권, 중복, 금액 보존, uint128 합계도 검사합니다.
- `AuditEnvelopeV2`: version 2/suite 2 header, nonce, 임시 공개키, 정규 암호문 필드와 tag를
  검사합니다. 구조 검사가 인증 성공을 뜻하지는 않습니다.
- `AuditEncryptionProvider`/`AuditDecryptionProvider`: 신뢰된 암호 구현을 주입하는 port입니다.
  Native 구현은 `parse`로 envelope를 만들고 `fromProvider`로 암호화 결과를 반환할 수 있습니다.
  비밀 scalar 검증과 암호 연산의 정확성은 provider 책임입니다. 공개 root 검사만으로 proof나
  provider 자체를 신뢰할 수는 없습니다.
- 매 암호화 시 새 scalar와 nonce를 사용합니다. Context가 달라진 재시도/proving은 새 준비가
  필요하며 기존 암호화 결과를 다른 context에 재결합할 수 없습니다.
- `AuditAuthorizationV2`: key ID, 양수 uint64 epoch, 공개 envelope를 전달합니다. 검증 범위는
  metadata/shape이며 proof 검증이 아닙니다. Registry 신뢰, 활성/만료 여부, 체인 정책은
  context 생성 전 검증된 runtime 설정으로 확인해야 합니다.

`AuditFieldCipher.developmentJvm()`은 명시적인 **개발/conformance 전용**입니다.
Poseidon2, SAFE 순서, 암복호화는 Go 고정 벡터와 일치하지만 JVM `BigInteger` 필드/곡선 연산은
variable-time입니다. 어떤 client도 이를 기본 선택하지 않습니다.
운영용 감사 기능에는 검토된 constant-time native provider가 필요하며 현재 SDK에는 포함되지 않습니다.
재사용한 JVM ECIES/키 파생 역시 upstream native constant-time/secure-memory 조건을 만족한다고
주장하지 않습니다. `close()`는 소유한 byte array만 지우며 immutable 숫자, export된 복사본,
JVM 전체 메모리를 지우지는 못합니다. 이번 작업은 secure-memory나 `v0.6.1` 운영 준비 완료 선언이 아닙니다.

## Storage 계약

저장 note는 `AUDIT_V2`만 사용하고 legacy serializer·개별 cursor setter는 제거했습니다.
Note randomness는 과거 rho/blinding 별칭 없이 정규 필드 하나이고 수신자 키는 shielded address에서 가져옵니다.
Note의 기본 문자열 표현도 비밀 값을 노출하지 않습니다.

V2 영속 저장에는 **row version 3**인 `StoredNoteRecordCodec`을 사용합니다.
저장 row version은 binary payload version 2, reservation schema version과 별개입니다.
먼저 전용 partition을 바인딩합니다.

```kotlin
val scope = PrivacyNoteScope.auditV2(chainId, pool, material.shieldedAddress.encoded, genesisNonce)
store.bindScope(scope)
val record = StoredNote(
    chainId = chainId,
    commitment = core.noteCommitment(note),
    note = note,
    nullifier = core.nullifier(note),
    format = ClairveilNoteFormat.AUDIT_V2
)
val row = StoredNoteRecordCodec.encode(record, scope)
val restored = StoredNoteRecordCodec.decode(row, scope)
```

`genesisNonce`는 임의 원격 응답이 아니라 신뢰된 네트워크 설정에서 가져옵니다.
각 row는 chain/pool/shielded owner/network digest/payload version에 묶이고, commitment,
선택적 nullifier, asset metadata와 소유권을 다시 검사합니다. 알 수 없는 필드와 잘못된 row는 거부합니다.
Room/SQL 암호화, 키 보관, 트랜잭션과 프로세스 간 잠금은 앱 책임입니다.
Codec 출력은 평문이므로 로그나 암호화되지 않은 저장소에 남기지 않습니다.

재로드한 `VERIFIED_UNSPENT`는 `UNVERIFIED`로 바뀌며 `SPENT`/`UNKNOWN`은 유지됩니다.
캐시된 Merkle path는 저장하지 않습니다. 계획/proving 전에 nullifier를 갱신하고 현재 root 기준
path를 구합니다. 사용 여부 갱신만을 위해 genesis부터 재스캔할 필요는 없습니다.

`commitScan`은 노트, nullifier 상태, 전체 cursor, validation snapshot을 원자적으로 저장하고
예상 이전 cursor가 일치하는지 검사해야 합니다. V2 commit에는 정확한 `scope`도 포함해야 합니다.
메모리 참조 구현은 어떤 값도 수정하기 전에 scope를 확인하고 format이 섞인 쓰기를 거부합니다.
커스텀 저장소는 같은 검증을 DB 트랜잭션 안에서 구현해야 합니다. Row codec만으로 scan 일관성,
rollback 처리, reservation lifecycle 원자성이 생기지는 않습니다.

V1 row/cursor를 V2로 이름만 바꾸거나 자동 재해석하지 말고, 미해결 reservation/제출 journal도
삭제하지 않습니다. 새 namespace를 열고 기존 증거를 reconciliation용으로 보존한 뒤,
필요하면 신뢰된 checkpoint에서 명시적으로 rescan/backfill합니다.
이전 row는 `STORAGE_MIGRATION_REQUIRED`, network/owner 불일치는 `STORAGE_SCOPE_MISMATCH`입니다.
자동 V1→V2 자금 변환이나 체인 migration은 제공하지 않습니다.

## 참조 검증

`conformance/audit_v2/final_{deposit,spend,join,batch}.json`은 위 commit의
`x/privacy/crypto/auditfield/testdata`에서 수정 없이 가져온 고정 KAT입니다.
정확한 envelope, cipher root, 복호화 필드를 확인합니다. 테스트 전용 결정적 암호화는 scalar 101과
fixture nonce를 사용하며 공개 API로 결정적 암호화를 제공하지 않습니다.

`privacy_fixed_v2_go_v0_6_1.json`은 `tools/generate-v2-fixture.sh`가 고정 Go 구현으로 생성합니다.
금액 123, `2^64`, `2^128-1`, 노트 인코딩, commitment/nullifier, 7가지 정책과 full disclosure,
transfer/batch digest, Go가 암호화한 복구/disclosure 데이터, deposit Aux를 포함합니다.
평문/digest는 결정적이고 암호문은 실행마다 새로 생성됩니다. Upstream checkout은 변경하지 않습니다.

```sh
bash tools/generate-v2-fixture.sh /path/to/clairveil
```

Android 테스트는 변조, 잘못된 키/context/output index, 모든 frame 종류, sentinel, padding/UTF-8,
소유권/change, batch padding/overflow, 명시적인 비밀값 수명, DB 재로드와 partition의 원자적 거부도
검증합니다. 로컬 unit/conformance 검증이며 노드/prover E2E, proof 성공이나 side-channel 인증은 아닙니다.
