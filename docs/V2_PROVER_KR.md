# V2 Audit-Field 증명 준비와 Prover

## 범위와 상태

기준은 Clairveil `v0.6.1`, commit `fad307abddd0daa1c880f2e423668f5c58a0e578`입니다.
`core.proof.v2`는 공개 증명 계약을 구성하고 `prover.v2`는 witness 직렬화, artifact 검증,
신뢰할 Prover 통신과 필수 로컬 검증 경계를 담당합니다. Cosmos/EVM, DB, 지갑 UI나 특정 endpoint에
의존하지 않습니다.

구현 범위는 네 회로 식별 정보, 로컬 PI23·owner intent 생성, 전체 gnark witness 규격, 개발용
노트 기반 witness 조립기, V2 HTTP, 응답 바인딩, 로컬 VK·manifest 검증과 일회성 증명 lifecycle입니다.
기본 [지갑 API](WALLET_API_KR.md)가 계층을 조립하며 V1 client·Prover route·codec은 제거했습니다.
회로 네 종류, PI23/소유자 intent, full witness framing, 신뢰 V2 HTTP, 응답 결합과 artifact 신뢰 기준을 구현했습니다.
지갑 경로는 [내장 Groth16 검증기](NATIVE_PROOF_VERIFICATION_KR.md)를 필수 사용합니다.
저수준 proof session의 고급 검증기 port는 유지하지만 실제 지갑에 테스트 stub을 주입하면 안 됩니다.

[거래](V2_TRANSACTIONS_KR.md)는 공통 선택·예약·proving과 한 거래씩 명시적 승인을 제공합니다.
Cosmos V2 인코더와 downstream EVM V2 adapter port를 제공합니다.
[로컬 Cosmos HTTP E2E](COSMOS_V2_LOCAL_E2E_KR.md)로 실제 증명 생성·체인 실행을 검증합니다.
운영용 native 비밀 연산 backend, 배포별 실제 EVM ABI와 실기기 검증은 별도입니다.

## 규격

모든 종류는 `POST /v2/prover/audit-field`를 사용하며 JSON `version`은 여전히 `v1`입니다.
Circuit set은 `privacy-note-v1-u128-audit-field-v1`입니다.

| 기능 | Circuit ID | 비공개 gnark 필드 수 |
| --- | --- | ---: |
| Deposit | `deposit-audit-field-u128-v1` | 8 |
| Withdraw | `spend-audit-field-u128-v1` | 75 |
| Transfer | `joinsplit-2x2-audit-field-u128-v1` | 167 |
| Batch | `batch-joinsplit-16x32-audit-field-u128-v1` | 1418 |

Witness는 공개 필드 23개 뒤에 해당 태그 Go 회로 순서대로 비공개 필드를 넣습니다. 바이너리 header는
public 수·secret 수·전체 vector 길이인 uint32 BE 세 개입니다. 각 필드는 정규 32바이트 BN254 Fr입니다.
필드 수·길이·후행 바이트·범위를 검사하고 큰 값을 field로 임의 축소하지 않습니다. 공개 부분은 로컬
PI23과 정확히 같아야 하며 비공개 첫 두 필드는 이번 준비의 감사 암호화 scalar·nonce와 같아야 합니다.

요청 필드는 정확히 `version`, `circuit_set_id`, `circuit_id`, `artifact_hash`, `public_inputs`,
`witness`입니다. 바이너리는 hex가 아닌 base64입니다. 응답은 다른 바인딩 필드를 반복하고 witness 대신
정규 164바이트 Groth16 `proof`를 줍니다. 중복·알 수 없는 키, 후행 JSON, 과도한 중첩, 잘못된
base64·field·응답 바인딩을 거부합니다. 정규 proof 바이트 검사와 Groth16 pairing 검증은 다릅니다.

## 공개 입력과 소유자 서명

`AuditProofIntent`는 nullifier, Merkle root, 정확한 출력 effect, 만료 시각 및 필요한 공개 금액·자산·주소
바이트를 보관합니다. 새 노트를 하나 더 만들거나 출력을 다시 암호화하지 않습니다. 한 번 만든 동일
effect를 준비와 witness에 사용합니다. Deposit의 principal은 creator, withdraw는 recipient이며,
relayer·수수료 지불자·별도 funder로 덮어쓰면 안 됩니다. 체인 어댑터가 실제 주소 결합을 강제해야 합니다.

`AuditPublicInputs.context`는 네트워크·키 limb, epoch, 감사 키, 만료, root·입출력 수,
nullifier·commitment·disclosure root, 공개 금액·자산·주소 digest와 Aux인 PI0..20을 로컬에서 만듭니다.
단일·2x2 vector와 batch의 16/32 padding을 구분합니다. 감사 암호화가 정한 cipher root 두 필드를 붙여
최종 PI23을 만듭니다. Prover가 제공한 public witness를 신뢰하지 않습니다.

Withdraw/transfer/batch는 실제 nonce와 cipher root까지 포함한 최종 `clairveil.audit.field.owner.v1`
intent를 서명합니다. `AuditOwnerSigner`는 프라이버시 EdDSA 서명용이며 일반 EVM/Cosmos 거래 서명이나
이전 legacy intent 서명과 다릅니다. Deposit에는 이 owner-intent 서명이 필요 없습니다.
키 보관과 승인 UI는 앱 책임입니다.

`JvmAuditWitnessBuilder`는 선택한 노트·경로와 출력·disclosure blinding을 재사용하고 노트·자산·금액·root
결합을 확인한 뒤 네 회로 순서로 조립합니다. Merkle depth는 32이며 방향과 leaf index가 같아야 합니다.
비활성 batch 슬롯은 Go의 0 값·owner 공개키 padding을 따릅니다. 개발용 구현이며 private JVM 숫자는
확실히 지울 수 없습니다. 모든 회로 제약을 클라이언트가 미리 검사하는 것은 아니고 잘못된 relation이
proof로 인정돼서는 안 됩니다. 운영에는 검토된 `AuditWitnessProvider`를 주입합니다. 완성된 witness도
`GnarkAuditWitness.fromEncoded`로 검사·복사할 수 있으며 JSON 영속 저장 모델은 제공하지 않습니다.

## Artifact와 준비 상태

`AuditVerifierArtifacts.load`는 정확한 로컬 manifest 바이트, 별도로 인증한 circuit identity와 네 개의
로컬 VK를 받습니다. 순서가 고정된 descriptor 12개, VK SHA-256, 공개 입력 schema hash 4개와
identity 일치를 확인합니다. Artifact hash는 JSON을 재정렬한 해시나 임의 이름이 아닌 **manifest 원본
바이트의 SHA-256**입니다. 지갑 검증에는 큰 R1CS·proving key가 필요 없으며 Prover가 이를 검사합니다.

태그의 audit-field set은 개발 전용이므로 `development_only` 표시와 명시적인
`allowDevelopmentArtifacts = true`가 모두 필요합니다. 표시를 지워 개발 bundle을 운영으로 승격할 수
없습니다. 이 검사는 setup 무결성 감사나 운영 사용 승인이 아닙니다.

해당 태그의 consensus `circuit_config`는 circuit identity만 제공하며 `manifest_available=false`입니다.
이 값으로 별도 로컬 artifact의 사용을 막으면 안 됩니다. 준비·신선도 검사는 halt를 확인하고, 로컬
artifact와 Prover 준비 상태는 따로 검사합니다. `HttpAuditFieldProver`는 전송 전 `/readyz`에서 `ready`,
V2 route와 `audit-field-v1`을 확인합니다. 준비 응답만으로 원격 artifact 일치를 증명할 수 없으므로
실제 proof는 반드시 로컬 VK로 검증합니다.

## Lifecycle과 연동

```kotlin
val artifacts = AuditVerifierArtifacts.load(
    manifestBytes, trustedCircuitIdentity, localVerifyingKeys,
    allowDevelopmentArtifacts = true
)
val snapshots = AuditProofSnapshotSource { artifacts.snapshot(runtimeSource.load()) }
val prepared = AuditPlaintext.fromNotes(kind, inputNotes, outputNotes).use { plaintext ->
    AuditProofPreparation.prepare(snapshots.load(), intent, plaintext, reviewedAuditEncryption)
}
val session = AuditFieldProofSession(
    prover = HttpAuditFieldProver(trustedProverOrigin),
    witnesses = reviewedWitnessProvider,
    snapshots = snapshots,
    artifacts = artifacts
)
val verified = session.prove(prepared)
verified.requireFresh(snapshots.load()) // 실제 체인 제출 직전에도 필요합니다.
```

검증기는 선택한 회로, 체크섬을 검증한 VK 바이트, SDK가 만든 gnark public witness와 정규 proof를
받습니다. 기본 `GnarkAuditProofVerifier`가 실제 로컬 Groth16 검증을 수행하고 교체 port도 유지합니다.
원격 검증 fallback이나 형식 검사만의 성공은 없습니다.
`UnverifiedAuditProof`와 `VerifiedAuditProof`를 구분하며 후자는 검증 session만 생성합니다.
저수준 request·HTTP API를 직접 쓰는 호출자는 `close()`/`use`, 신선도·재시도 정책을 직접 관리해야 하며
검증 전 응답을 검증 완료 결과처럼 취급하면 안 됩니다.

Session은 witness 생성 전, Prover 전송 직전, 응답 후, 로컬 검증 후에 namespace·만료를 확인합니다.
네트워크, 키·epoch, 정확한 manifest와 circuit identity가 같아야 하며 높이는 준비 때보다 뒤로 가면
안 됩니다. Halt·만료도 거부합니다. 두 번째 시도가 진행 중인 첫 번째 시도의 비밀을 지우지 못하게 하고,
소유한 시도는 성공·실패·취소 모두 준비 객체·요청·full witness를 정리합니다. 다시 증명하려면 새 준비가
필요합니다. 선택적인 신뢰 `beforeWitness` hook도 확보한 시도 안에서 실행하고 이후 신선도를 재검사합니다.
공통 V2 operation preparer는 이 hook으로 witness 생성 전 입력 전체를 예약하고 예약 rollback을 관리합니다.

성공 결과는 공개 effect·proof일 뿐 서명·방송·영수증이 아닙니다. 후속 체인 어댑터는 제출 전 신선도를
재검사하고 동일 effect만 인코딩해야 하며 legacy 인코더를 쓰면 안 됩니다. 동일 거래 바이트 재전송·복구는
제출 계층의 문제이지 이전 준비 객체로 다시 증명해도 된다는 뜻이 아닙니다.

## 민감한 전송

Full witness에는 거래 비밀이 있으므로 명시적으로 신뢰하는 로컬·통제 가능한 Prover만 사용합니다.
정확한 loopback 개발 환경 외에는 HTTPS가 필요하며 URL 사용자 정보·query·fragment·경로 덮어쓰기를
거부합니다. Redirect·자동 retry·다른 Prover 전환은 없습니다. 기본 proof timeout은 120초이고 JavaNet
블로킹 I/O는 호출자 스레드 밖에서 실행합니다. 취소는 협력적이며 이미 블로킹 중인 소켓은 timeout까지
기다릴 수 있습니다.

비밀 본문을 JVM 문자열로 만들지 않고 소유한 바이트로 인코딩해 요청 후 정리합니다. Custom transport도
문자열 변환·로그 없이 `postJsonBytes`를 구현해야 하며 기본 메서드는 String 전송으로 대체하지 않습니다.
서버가 witness를 오류 메시지에 넣을 수 있어 임의 메시지는 가리고 status·code·재시도 가능 여부는
유지합니다. Export 복사본, framework/provider 버퍼, BigInteger와 JIT/GC 복사본 전체를 지울 수는 없습니다.

## 검증

`privacy_prover_v2_go_v0_6_1.json`은 해당 태그 Go API로 PI23, owner intent, schema hash,
비공개 필드 순서·개수, gnark 바이너리와 HTTP JSON을 대조합니다. 이 파일의 proof는 **정규 프레임일 뿐
유효한 감사 proof가 아니며**, VK도 체크섬 검사 전용 테스트 데이터입니다. 검증기 stub도 테스트 전용입니다.
기존 shape-only mock을 유효한 증명 근거로 재사용하지 않습니다.

```sh
bash tools/generate-prover-v2-fixture.sh /path/to/clairveil
```

일반 노트 witness 테스트는 합성 테스트 요청을 `clairveil/build/v2-witness-checks`에 출력합니다.
같은 태그 helper로 실제 Go 회로 네 개의 assignment에 복원하여 제약 관계를 검사할 수 있습니다.
이 검사는 setup·증명 생성·pairing이나 노드 E2E가 아닙니다.

```sh
bash tools/generate-prover-v2-fixture.sh /path/to/clairveil /absolute/path/to/clairveil-android/clairveil/build/v2-witness-checks
```

Helper는 upstream checkout을 수정하지 않습니다. AAR 소비자에게 Go는 필요 없지만 SDK 자체의 native
검증기 빌드와 로컬 테스트에는 Go/NDK가 필요합니다. 실제 proof fixture, toolchain과 남은 운영용 비밀
backend·배포 검증은 [native 검증 문서](NATIVE_PROOF_VERIFICATION_KR.md)를 참고하세요.

고정 prover fixture를 교체하면 `tools/generate-cosmos-v2-fixture.sh`로 의존하는 Cosmos wire 기준값도
다시 생성해야 합니다. 동일한 공개 effect/envelope를 의도적으로 재사용합니다.
