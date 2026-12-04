# 증명 서버는 무엇을 받고 지갑은 무엇을 검증하나요?

[English](V2_PROVER.md) · [지갑 연동](WALLET_API_KR.md)

지갑은 증명을 요청하기 전에 거래에서 공개할 내용을 확정합니다. **비공개 입력(witness)**은 그 거래가 유효함을 증명하는 데 필요한 데이터입니다.
증명을 준비하기 전에 어느 서버로 비공개 입력을 보낼지 알리고 사용자 동의를 받으세요.
지갑은 [내장 검증기](NATIVE_PROOF_VERIFICATION_KR.md)와 독립적으로 확보해 고정한 검증키로 증명을 확인합니다. 체인 거래 서명은 검증을 마친 뒤 따로 승인받습니다.

## 통신 규격

모든 거래는 `POST /v2/prover/audit-field`를 사용합니다. JSON 요청과 응답의 `version`은 `"v1"`, 회로 집합 ID는 `privacy-note-v1-u128-audit-field-v1`입니다.

| 거래 | 회로 ID | 비공개 gnark 필드 수 |
| --- | --- | ---: |
| 입금 | `deposit-audit-field-u128-v1` | 8 |
| 출금 | `spend-audit-field-u128-v1` | 75 |
| 송금 | `joinsplit-2x2-audit-field-u128-v1` | 167 |
| 일괄 송금 | `batch-joinsplit-16x32-audit-field-u128-v1` | 1418 |

바이너리 witness 헤더는 공개 필드 수, 비공개 필드 수, 전체 필드 수를 각각 빅엔디언 uint32로 담습니다.
그 뒤에 공개 필드 23개와 회로 순서에 따른 비공개 필드가 옵니다. 각 필드는 정규 형식의 32바이트 BN254 Fr 원소입니다.
SDK는 개수나 길이가 잘못되거나, 뒤에 바이트가 더 있거나, 범위를 벗어난 값이 있으면 거부합니다. 범위 밖의 값을 임의로 줄여 쓰지 않습니다.
공개 필드는 지갑이 계산한 PI23과 일치해야 합니다. 처음 두 비공개 필드에는 이번 준비에 사용한 감사 암호화 스칼라와 nonce가 들어가야 합니다.

요청 필드는 `version`, `circuit_set_id`, `circuit_id`, `artifact_hash`, `public_inputs`, `witness`입니다.
바이너리 값은 16진수가 아닌 정규 base64로 인코딩합니다. 응답은 나머지 필드를 그대로 돌려주고
`witness` 대신 정규 형식의 164바이트 Groth16 `proof`를 넣습니다.
중복 또는 알 수 없는 키, JSON 뒤의 데이터, 과도한 중첩, 정규 형식을 벗어난 값, 요청과 다른 값은 거부합니다.
형식이 맞더라도 증명이 유효하다는 뜻은 아닙니다.

## 공개 입력과 소유자 서명

`AuditProofIntent`는 nullifier, Merkle 루트, 정확한 거래 출력, 만료 시각과 필요한 공개 금액·자산·주소를 확정합니다. 출력은 한 번 만들고 준비와 witness 구성에 그대로 사용하세요. 입금의 `principal`은 거래 생성자 주소의 정규 바이트이고, 출금은 받는 사람 주소의 정규 바이트입니다. 체인 어댑터가 이 관계를 검증해야 합니다. 릴레이 운영자, 수수료 지불자나 별도 자금 제공자의 주소로 바꾸면 안 됩니다.

`AuditPublicInputs.context`는 네트워크와 감사 키 ID의 limb, epoch, 감사 키, 만료 시각, Merkle 루트와 입출력 수, nullifier·commitment·공개 정보의 루트, 공개 금액·자산·주소 다이제스트, Aux를 PI0–20으로 계산합니다. 단일 거래와 2×2 송금은 정해진 크기를 사용하고, 일괄 송금은 입력 16개·출력 32개까지 빈 자리를 채웁니다. `AuditPublicInputs.finalize`가 감사 암호화 루트 두 필드(PI21–22)를 더해 PI23을 완성합니다. 증명 서버가 제시한 공개 입력을 그대로 사용하지 않습니다.

출금·송금·일괄 송금에서는 `AuditOwnerSigner`가 감사 데이터와 실제 nonce·암호화 루트를 포함한 `clairveil.audit.field.owner.v1`에 서명합니다. 노트 소유자의 EdDSA 서명이며 EVM이나 Cosmos의 거래 서명과는 별개입니다. 입금에는 이 서명이 필요 없습니다. 키 보관과 사용자 승인은 앱이 담당합니다.

`JvmAuditWitnessBuilder`는 개발용입니다. 선택한 노트와 경로, 출력, 공개 정보의 블라인딩 값을 재사용하면서 노트·자산·금액·루트가 일치하는지 확인합니다. Merkle 경로는 정확히 32단계이고 경로 방향은 잎 인덱스와 일치해야 합니다. 일괄 송금에서 쓰지 않는 자리는 0과 소유자 키로 채웁니다. JVM에서 비공개 숫자 값을 확실히 지울 수 없고, 클라이언트가 모든 회로 제약을 미리 검사하지는 않습니다. 로컬 개발 외에는 검토한 `AuditWitnessProvider`를 연결하세요. `GnarkAuditWitness.fromEncoded`는 완성된 바이너리 witness를 검사하고 복사하는 API이며, 저장에는 사용하지 마세요.

## 검증 파일과 서버 준비 상태

`AuditVerifierArtifacts.load`에 로컬 manifest 원본 바이트, 별도로 인증한 회로 식별 정보, 로컬 검증키 네 개를 전달합니다. 정해진 순서의 항목 12개, 검증키의 SHA-256, PI23 스키마 해시 네 개와 회로 식별 정보가 일치하는지 검사합니다. 아티팩트 해시는 JSON을 다시 정렬한 값이 아니라 **manifest 원본 바이트의 SHA-256**입니다. R1CS와 증명키는 증명 서버가 검사하며, 지갑의 증명 검증에는 필요하지 않습니다.

v0.6.1의 이 회로 집합은 개발용입니다. Manifest의 `development_only` 표시와 앱의 `allowDevelopmentArtifacts = true` 설정이 모두 필요합니다. 표시를 지워도 운영용으로 바뀌지 않습니다. 이 검사나 유효한 증명만으로 초기 키 생성 절차(trusted setup)가 안전했다고 판단할 수 없습니다.

v0.6.1의 합의 조회 `circuit_config`는 회로 식별 정보를 제공하고 `manifest_available=false`를 반환합니다. 이 값이 false여도 별도로 검증한 로컬 파일을 사용할 수 있지만, 체인의 중지(halt) 상태는 따라야 합니다. `HttpAuditFieldProver`는 비공개 입력을 보내기 전에 `/readyz` 응답이 `ready`이고 V2 경로를 제공하는지 확인합니다. 이 응답이 증명 서버의 파일을 인증하거나 지갑의 증명 검증을 대신하지는 않습니다.

## 지갑에 연결하기

다음 저수준 예제에서 앱이 신뢰한 서버 주소, 런타임 조회, 검토한 암호화·witness 구현을 제공합니다. 비공개 입력을 해당 서버로 보내는 데 사용자가 동의한 뒤 실행하세요.

```kotlin
val artifacts = AuditVerifierArtifacts.load(
    manifestBytes, trustedCircuitIdentity, localVerifyingKeys,
    allowDevelopmentArtifacts = true
)
val snapshots = AuditProofSnapshotSource { artifacts.snapshot(runtimeSource.load()) }
val session = AuditFieldProofSession(
    prover = HttpAuditFieldProver(trustedProverOrigin),
    witnesses = reviewedWitnessProvider,
    snapshots = snapshots,
    artifacts = artifacts
)
val prepared = AuditPlaintext.fromNotes(kind, inputNotes, outputNotes).use { plaintext ->
    AuditProofPreparation.prepare(snapshots.load(), intent, plaintext, reviewedAuditEncryption)
}
val verified = session.prove(prepared)
verified.requireFresh(snapshots.load()) // 실제 체인 제출 직전에 다시 호출합니다.
```

세션은 고정해 둔 검증키와 지갑이 계산한 공개 입력으로 증명을 확인한 뒤에만 `VerifiedAuditProof`를 반환합니다. 저수준 HTTP API는 `UnverifiedAuditProof`만 반환하므로 직접 호출한다면 검증, 민감 데이터 정리, 재시도는 앱이 처리해야 합니다.

세션은 witness 생성 전, 전송 직전, 응답을 받은 뒤, 증명 검증 뒤에 거래를 계속 진행할 수 있는지 확인합니다.
네트워크, 감사 키와 epoch, manifest, 회로 식별 정보가 같아야 하고 체인 높이는 준비 시점보다 낮아지면 안 됩니다.
체인이 중지됐거나 만료 시각을 넘겼으면 거부합니다. 앱에서 `beforeWitness`를 지정하면 witness를 만들기 전에 입력 노트를 예약할 수 있습니다.
세션은 이 작업이 끝난 뒤 상태를 다시 확인합니다. 이 단계에서 비공개 데이터를 저장하지 마세요.

한 번의 증명 시도가 준비 객체, 요청과 전체 witness를 소유하고 성공·실패·취소 때 정리합니다. 다른 호출이 처리 중인 데이터를 가져가거나 지울 수 없습니다. 다시 증명할 때는 처음부터 새로 준비하고 이전 스칼라나 nonce를 재사용하지 마세요.

검증된 증명에는 공개 거래 내용과 증명 바이트가 들어 있지만 거래 서명이나 영수증은 아닙니다.
**한 번에 한 단계만** 확인하고 승인하세요. 제출 직전 상태를 다시 확인한 뒤, 체인 어댑터가 승인한 내용을 그대로 인코딩해야 합니다.
전송 응답이 끊기면 입력 노트는 예약 상태로 두고 원래 거래 해시로 결과를 확인하세요. 결과를 모르는 동안에는 다시 서명하거나 전송하지 마세요.
[단계별 제출과 준비 거래 이어가기](WALLET_REFRESH_KR.md#한-번에-한-거래만-승인하기)를 참고하세요.

## 비공개 입력 전송

비공개 입력은 직접 운영하거나 개인정보 처리를 맡길 수 있는 서버에만 보내세요. 지갑의 검증기가 신뢰할 수 없는 수신자를 안전하게 바꾸지는 못합니다. 정확한 개발용 루프백 주소(`localhost`, `127.0.0.1`, `::1`) 외에는 HTTPS를 사용하세요. 서버 주소에 사용자 정보, 쿼리, 프래그먼트 또는 별도 경로를 넣지 마세요. SDK는 리디렉션, 자동 재시도, 다른 서버로의 전환을 하지 않습니다. 기본 증명 요청 제한 시간은 120초입니다. JavaNet의 블로킹 입출력은 호출자 스레드 밖에서 실행되며, 취소하더라도 이미 대기 중인 소켓은 제한 시간까지 기다릴 수 있습니다.

비공개 입력을 기록하거나 저장하지 마세요. SDK는 요청 본문을 바이트로 만들고 전송 시도가 끝나면 지웁니다. 직접 구현한 전송 계층도 문자열 변환이나 로그 기록 없이 `postJsonBytes`를 구현해야 합니다. 기본 메서드는 문자열 전송으로 대체하지 않고 실패합니다. 서버가 응답한 오류 메시지 원문은 가리되 상태, 코드, 재시도 가능 여부는 제공합니다. 외부로 복사한 값, 구현체 버퍼, `BigInteger` 값, JVM이 만든 복사본은 완전히 지울 수 없습니다.
