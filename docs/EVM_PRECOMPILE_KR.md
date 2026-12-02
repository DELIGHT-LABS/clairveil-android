# EVM 프리컴파일 연동

[English](EVM_PRECOMPILE.md) · [지갑 연동](WALLET_API_KR.md)

`ClairveilEvmClient(deployment, rpc, signer, abi, queries)`를 사용합니다. 프라이버시 프리컴파일은 체인이 특정 주소에서 제공하는 계약입니다. 주소·ABI·네트워크 식별값은 배포 운영자에게 확인하세요. 빈 주소로 보낸 거래가 성공했거나 REST가 응답했다는 사실만으로 프라이버시 기능이 동작한다고 판단할 수 없습니다.

## 필요한 구성 요소

| 구성 요소 | 제공할 내용 |
| --- | --- |
| `deployment`, `abi` | EVM·프라이버시 체인 ID, 프리컴파일 주소, 네이티브 자산과 ABI 식별값을 고정합니다. 신뢰할 수 있는 `EvmV2AbiAdapter`가 `VerifiedAuditProof`에 고정된 거래 내용을 인코딩하고, 시뮬레이션 반환값과 영수증 이벤트를 검사합니다. 거래 요청이 전달한 ABI를 사용하지 마세요. |
| `rpc`, `signer` | 지갑의 체인 서명기를 연결합니다. nonce와 가스 정책은 지갑이 결정합니다. SDK는 RPC와 서명기의 체인 ID, 송신자를 확인하고 실제 송신자·목적지·금액·호출 데이터로 시뮬레이션한 뒤 서명을 요청합니다. |
| `queries` | 감사 설정, 노트, 널리파이어, 머클 경로를 같은 확정 높이에서 조회할 수 있어야 합니다. 노트를 읽을 때는 프리컴파일 서명기가 필요 없습니다. |

## 금액과 확정 조건

네이티브 입금의 `value`는 증명의 금액과 같아야 합니다. 자산은 배포 설정과 일치해야 하고, 입금액을 내는 계정이 송신자여야 합니다. 다른 프라이버시 호출의 `value`는 0입니다. 노트를 준비하거나 합치는 수수료는 사용자가 내고, 최종 출금만 릴레이어에게 맡길 수 있습니다. 수신자는 증명에 고정됩니다.

영수증 조회 전에 서명 바이트의 Keccak-256 해시와 노드의 접수를 기록합니다. 성공 영수증의 송신자와 목적지가 일치하고, **해당 ABI가 정의한 이벤트까지** 거래 내용과 일치해야 확정입니다. 그전에는 잔액을 늘리거나 입력 노트 예약을 해제하지 마세요.

### IPrivacy V2

`@maroo-chain/contracts@0.1.0/IPrivacy`와 같은 ABI를 쓰는 체인에서는 SDK에 포함된 어댑터로 입금·송금·배치 송금·출금을 호출합니다.

```kotlin
val abi = IPrivacyV2Abi(evmChainId, privacyChainId, precompileAddress, AssetId(nativeDenom))
val client = ClairveilEvmClient(abi.deployment, rpc, signer, abi, queries)
```

직접 제출하기 전에 `abi.expectedEvent(verifiedProof, payer)`를 위변조를 막을 수 있는 제출 기록에 저장합니다. 제출 직후에는 `abi.recoverDirectSubmission(signedHash, payer, expectedEvent, result, lookupReceipt)`를 사용하고, 재시작 후에는 `result = null`로 호출하세요. SDK는 원래 서명한 거래 해시를 조회하며 재전송하지 않습니다.

| 영수증 판정 | 지갑에서 할 일 |
| --- | --- |
| `CONFIRMED` | 실제 수수료 납부자·프리컴파일·이벤트가 일치합니다. 노트와 잔액은 스캔으로 갱신합니다. |
| `REVERTED` | 체인에서 실행에 실패했습니다. 직접 제출이었다면 [입력 노트 복구 절차](WALLET_RECOVERY_KR.md#앱을-다시-열었을-때)를 거쳐야 노트를 다시 쓸 수 있습니다. |
| `INCLUDED_UNVERIFIED` 또는 일치하는 영수증 없음 | 결제를 확정하거나 예약을 풀지 않습니다. 추후 다시 조회할 수 있게 제출 기록을 유지합니다. |

대납 출금은 인계 전에 `abi.withdrawalCallDigest(proof, payer)`도 저장합니다. 릴레이어가 알려 준 **같은 해시**로 노드에서 영수증과 호출 데이터를 조회해 `abi.inspectRelayedWithdrawalReceipt`에 전달하세요. 릴레이 응답이나 금액 일치만으로는 확정할 수 없습니다. 거래 내역 검색용 `abi.decodeHistoryHints(calldata)`는 커밋먼트와 널리파이어만 읽으며, 소유권·체인 확정·노트 사용 여부를 증명하지 않습니다. 이 API는 IPrivacy V2 전용입니다. ABI가 다른 배포에는 별도 어댑터를 연결하세요.

[마루 샘플](../app/README_KR.md#마루-테스트넷-입금-확인)에서는 서명 없이 입금을 시뮬레이션합니다. [거래 처리 순서](V2_TRANSACTIONS_KR.md)
