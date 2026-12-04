# EVM 프리컴파일 연동

[English](EVM_PRECOMPILE.md) · [지갑 연동](WALLET_API_KR.md)

프리컴파일 주소, ABI, 네트워크 식별값은 배포 운영자에게 확인하세요. AAR에는 특정 체인의
ABI가 포함되지 않습니다. 호출 성공만으로 프리컴파일이 배포됐는지 판단할 수 없습니다.

## 필요한 구성 요소

| 구성 요소 | 제공할 내용 |
| --- | --- |
| `deployment`, `abi` | EVM·프라이버시 체인 ID, 프리컴파일 주소, 네이티브 자산과 ABI 식별값을 고정합니다. 신뢰할 수 있는 `EvmV2AbiAdapter`가 `VerifiedAuditProof`의 거래 내용을 그대로 인코딩하고 시뮬레이션 결과와 영수증 이벤트를 확인합니다. 거래 요청에서 받은 ABI를 쓰지 마세요. |
| `rpc`, `signer` | 논스와 가스 정책은 지갑이 결정합니다. SDK는 체인 ID와 송신자를 확인하고 실제 송신자·목적지·금액·호출 데이터로 시뮬레이션한 뒤 서명을 요청합니다. |
| `queries` | [높이를 고정한 프라이버시 조회](V2_RUNTIME_AND_SCAN_KR.md)를 제공합니다. 노트 조회에는 서명기가 필요 없습니다. |

```kotlin
val client = ClairveilEvmClient(deployment, rpc, signer, abi, queries)
```

## 금액과 확정 조건

네이티브 입금의 `value`는 증명의 금액과 같아야 합니다. 자산은 배포 설정과 일치해야 하고,
입금액을 내는 계정이 송신자여야 합니다. 다른 프라이버시 호출의 `value`는 0입니다.

전송 전에 서명한 바이트의 Keccak-256 해시를, 영수증 조회 전에 노드의 접수를 기록하세요.
성공 영수증의 송신자와 목적지가 일치하고 **ABI가 정의한 이벤트**도 맞아야 확정입니다.
그전에는 출력 노트를 반영하거나 입력 예약을 풀지 마세요.

### 재시작 후 영수증 복구

직접 제출하거나 릴레이에 맡긴 거래를 확인하려면 `RecoverableEvmV2AbiAdapter`를 사용하세요.
직접 제출 전에 `abi.expectedEvent(verifiedProof, payer)`를 위변조를 막을 수 있는 제출 기록에
저장합니다. `abi.recoverDirectSubmission(signedHash, payer, expectedEvent, result, lookupReceipt)`는
원래 해시로 조회하며 재전송하지 않습니다. 재시작 후에는 `result = null`을 전달하세요.

| 영수증 판정 | 지갑에서 할 일 |
| --- | --- |
| `CONFIRMED` | 실제 수수료 납부자·프리컴파일·이벤트가 일치합니다. 노트와 잔액은 스캔으로 갱신합니다. |
| `REVERTED` | 체인에서 실행에 실패했습니다. 직접 제출이었다면 [입력 노트 복구 절차](WALLET_RECOVERY_KR.md#앱을-다시-열었을-때)를 거쳐야 노트를 다시 쓸 수 있습니다. |
| `INCLUDED_UNVERIFIED` 또는 일치하는 영수증 없음 | 결제를 확정하거나 예약을 풀지 않습니다. 추후 다시 조회할 수 있게 제출 기록을 유지합니다. |

최종 출금만 릴레이어에게 맡길 수 있습니다. 인계 전에 `abi.withdrawalCallDigest(proof, payer)`를
저장하세요. **같은 해시**의 영수증과 호출 데이터를 노드에서 조회해
`abi.inspectRelayedWithdrawalReceipt`에 전달합니다. 릴레이 응답, 일치하는 금액이나 호출 데이터의
식별자만으로는 거래 포함 여부를 확인할 수 없습니다.

[마루 샘플](../app/README_KR.md#마루-테스트넷-입금-확인)에서는 서명 없이 입금을 시뮬레이션합니다. [거래 처리 순서](V2_TRANSACTIONS_KR.md)
