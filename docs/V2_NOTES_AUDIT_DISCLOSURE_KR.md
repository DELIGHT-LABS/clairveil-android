# 노트, 필수 감사, 선택적 공개

[English](V2_NOTES_AUDIT_DISCLOSURE.md) · [지갑 연동](WALLET_API_KR.md)

| 기록 | 필요한 이유 |
| --- | --- |
| 암호화된 노트 | 받는 지갑이 스캔 중 자기 결제를 찾아 복호화합니다. |
| 필수 감사 데이터 | 프로토콜이 정한 감사 정보를 현재 감사 키에 묶습니다. 사용자가 비공개를 선택해도 이 부분은 끌 수 없습니다. |
| 선택적 공개(Disclosure) | 보내는 사람이 어떤 결제 정보를 누구에게 공개할지 정합니다. 본인 열람(self-view)을 켜면 보낸 사람이 나중에 출력을 확인할 수도 있습니다. |

Cosmos와 EVM은 Clairveil v0.6.1의 Suite 2 형식을 공유합니다.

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

`privacy-fixed-v2`는 바이너리 버전 2, 부호 없는 16바이트 금액, 정규 BN254 Fr 필드,
항등원이 아닌 소수 위수 부분군의 공개키, 최대 128바이트 UTF-8 메모와 0 패딩을 사용합니다.
알 수 없는 도메인·버전, 예약 비트, 끝에 붙은 바이트, 잘못된 공개키와 비정규 필드는 거부합니다.

`V2NoteCipher.recover`는 소유자, 예상 커밋먼트, 송금 출력 순번에 묶인 뷰 태그를 검사합니다.
복호화는 체인 포함이나 미사용의 증거가 아닙니다. [스캔 검증](V2_RUNTIME_AND_SCAN_KR.md)을 참고하세요.

## 출력 준비와 Disclosure

`V2OutputBuilder`는 공개 `V2OutputEffect`와 비공개 블라인딩 값을 분리합니다. 블라인딩 값은
저장하거나 로그에 남기지 말고, 사용자 동의를 받은 뒤 신뢰하는 증명 서버에만 보내세요.
사용한 준비 객체는 닫습니다.

입금과 거스름 출력에는 사용자 공개·본인 열람 필드가 없습니다. 거스름 노트는 소유자에게
돌아갑니다. 송금 수신 출력과 일괄 송금 출력에는 전체 공개 다이제스트가 필요하며 본인 열람
암호문은 선택입니다. 모두 비공개라면 공개 대상·다이제스트·페이로드를 생략합니다. 정책 1–7은
비트 1·2·4로 금액·수신자·발신자를 선택합니다. 공개하지 않는 필드는 0이며, 공개용 평문에는
자산 식별값이 항상 들어갑니다. 공개 모드와 수신자용 암호화 모드는 같은 평문을 사용합니다.
전체 평문의 정책은 `0xffffffff`, 비트맵은 7입니다.

송금과 일괄 송금은 다이제스트 도메인과 필드 순서가 다릅니다. 일괄 송금 준비·검증에는
`AuditKind`를 명시하세요. `V2DisclosureService`는 공개 유형, 다이제스트, 커밋먼트, 출력 순번을
확인하지만 증명이나 체인 포함 여부, 데이터 제공자의 신원은 검증하지 않습니다.

`V2OutputEffects.encodeAux`와 `auxDigest`는 길이 접두사와 0 다이제스트를 사용합니다. 커밋먼트,
증명, 감사 봉투, 거래 생성자, 수수료 납부자는 Aux에 포함하지 않습니다. PI23은 커밋먼트와
감사 암호문 루트를 별도로 묶습니다. [주소 결합 규칙](V2_TRANSACTIONS_KR.md#메시지-결합)을 참고하세요.

`TransferDisclosurePolicy.fromFields(amount, recipient, sender)`로 공개할 항목을 고르고,
`TransferDisclosureOptions.recipientEncrypted(policy, recipientAddress)`로 수신자의 암호화 키를
사용합니다. 다른 공개 대상은 명시적으로 받은 경우에만 지정하세요. 검증한 스캔 출력의
`ScannedPaymentDisclosure.from(output)`은 선언된 공개 방식과 항목을 반환합니다. 결제 출력이
아니거나 지원하지 않는 선언이면 `null`입니다. 현재 계정으로 암호문을 인증할 수 있는지는
`opensFor(material)`로 확인합니다.

## 필수 감사 Suite 2

Suite 2 감사 봉투 하나가 거래 전체를 다룹니다. 감사 암호문의 루트는 증명의 공개 입력에 포함됩니다.

- `AuditKeyV2`는 64바이트 공개키와 Suite에 묶인 키 ID를 검사합니다. `AuditContextV2`는
  PI0..20, 값의 범위, 거래 종류, 입출력 수와 키 식별값을 검사합니다. 네트워크 다이제스트는
  체인 ID, 제네시스 논스, 회로 집합 `privacy-note-v1-u128-audit-field-v1`에 묶입니다.
- `AuditPlaintext.fromNotes`는 거래에 맞는 평문을 구성합니다. 입금은 자산·금액·수신 키, 출금은
  자산과 **입력 커밋먼트**를 담습니다. 출금 금액은 넣지 않습니다. 송금은 입력 커밋먼트와 출력
  금액·키를 담고 일괄 송금은 입력 16개와 출력 32개까지 패딩합니다. 소유권, 중복, 금액 보존과
  uint128 합계는 해당되는 경우 검사합니다.
- `AuditEnvelopeV2`는 버전 2, Suite 2, 논스, 임시 공개키, 정규 암호문 필드와 태그 형식을
  검사합니다. `AuditAuthorizationV2`는 키 ID, 양수 uint64 에포크, 봉투를 담습니다.
  형식 검사는 인증이나 증명 검증이 아닙니다.

신뢰하는 `AuditEncryptionProvider`와 `AuditDecryptionProvider` 구현을 제공하세요. 시도마다 새
스칼라와 논스를 쓰며 이미 만든 암호화 결과를 다른 거래 문맥에 쓸 수 없습니다.
`AuditEncryption.fromProvider`를 사용하는 구현이 스칼라를 검증해야 합니다. 공개 루트 검사로는
증명을 검증하지 않습니다. `AuditFieldCipher.developmentJvm()`의 실행 시간은 입력에 따라
달라지므로 운영 환경에서는 검토한 상수 시간 구현을 쓰세요.

## Storage 계약

`AUDIT_V2` 노트는 `StoredNoteRecordCodec`으로 저장합니다. **행 버전 3**은 바이너리
페이로드 버전 2와 별개입니다. 먼저 전용 저장 영역을 연결합니다.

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

신뢰할 수 있는 `genesisNonce`를 사용하세요. 각 행은 체인·풀·소유자·네트워크 다이제스트·
페이로드 버전에 묶입니다. 불러올 때 커밋먼트, 널리파이어(있는 경우), 자산과 소유권을 다시
검사하며 알 수 없는 필드는 거부합니다. 코덱 출력은 평문이므로 암호화해 저장하고 로그에 남기지 마세요.

다시 불러오면 `VERIFIED_UNSPENT`는 `UNVERIFIED`로 바뀌고 `SPENT`와 `UNKNOWN`은 유지됩니다.
머클 경로는 저장하지 않습니다. 노트를 소비하기 전에 널리파이어를 다시 확인하고 현재 루트의 경로를 조회하세요.
자체 저장소는 [스캔 저장 규칙](V2_RUNTIME_AND_SCAN_KR.md#스캔과-저장)을 따릅니다.

구형 행은 `STORAGE_MIGRATION_REQUIRED`, 저장 영역이 맞지 않으면 `STORAGE_SCOPE_MISMATCH`입니다.
V1 행과 커서를 V2로 이름만 바꾸지 마세요. [이전](WALLET_RECOVERY_KR.md)할 때 결과가 미확인인
예약과 제출 기록은 보존하세요. SDK는 프로토콜 간 자금 변환을 제공하지 않습니다.
