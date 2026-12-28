import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type { Currency } from '../lib/money'
import { api, apiRaw } from './client'

export type Wallet = {
  id: number
  currency: Currency
  /** 문자열 그대로 다룬다. Number로 바꾸면 큰 금액·소수에서 정밀도를 잃는다. */
  balance: string
}

export type Charge = {
  transactionId: number
  walletId: number
  currency: Currency
  amount: string
  /** 그 거래 직후 잔액. 재요청(replayed)이면 현재 잔액이 아니라 원래 거래 시점의 잔액이다. */
  balanceAfter: string
  createdAt: string
}

export type ChargeResult = Charge & { replayed: boolean }

/** 송금 결과. walletId·balanceAfter는 보낸 지갑 기준이다 (받는 사람의 잔액은 서버가 주지 않는다) */
export type Transfer = {
  transactionId: number
  walletId: number
  recipientEmail: string
  currency: Currency
  amount: string
  balanceAfter: string
  createdAt: string
}

export type TransferResult = Transfer & { replayed: boolean }

export type LedgerTransactionType = 'CHARGE' | 'TRANSFER'

/** 지갑 거래내역 1줄 = 지갑 분개 1줄 */
export type WalletEntry = {
  entryId: number
  transactionId: number
  type: LedgerTransactionType
  currency: Currency
  /** 부호 있는 금액 (+입금 / −출금) */
  amount: string
  /** 이 분개 직후 잔액 */
  balanceAfter: string
  /** 송금 상대의 가린 이메일 (he***@gmail.com). 충전이면 null */
  counterparty: string | null
  createdAt: string
}

export type WalletEntryPage = {
  items: WalletEntry[]
  /** 다음 요청의 before. null이면 마지막 페이지 */
  nextCursor: number | null
}

export const walletKeys = {
  all: ['wallets'] as const,
  detail: (id: number) => ['wallets', id] as const,
  // ['wallets'] 접두사 아래에 둔다 → 충전·송금 후 지갑 쿼리 무효화에 거래내역도 함께 갱신된다
  entries: (id: number) => ['wallets', id, 'entries'] as const,
}

const ENTRY_PAGE_SIZE = 20

export const walletApi = {
  list: () => api<Wallet[]>('/wallets'),
  get: (id: number) => api<Wallet>(`/wallets/${id}`),
  open: (currency: Currency) => api<Wallet>('/wallets', { method: 'POST', body: { currency } }),
  entries: (walletId: number, before?: number) => {
    const params = new URLSearchParams({ size: String(ENTRY_PAGE_SIZE) })
    if (before !== undefined) params.set('before', String(before))
    return api<WalletEntryPage>(`/wallets/${walletId}/entries?${params}`)
  },
  /** amount는 문자열 그대로 보낸다 (Number 변환 시 정밀도 손실) */
  charge: async (walletId: number, amount: string, idempotencyKey: string): Promise<ChargeResult> => {
    const res = await apiRaw<Charge>(`/wallets/${walletId}/charges`, {
      method: 'POST',
      body: { amount },
      headers: { 'Idempotency-Key': idempotencyKey },
    })
    return { ...res.data, replayed: res.headers.get('Idempotent-Replayed') === 'true' }
  },
  /** 통화는 보내는 지갑에서 정해지므로 보내지 않는다 */
  transfer: async (
    walletId: number,
    recipientEmail: string,
    amount: string,
    idempotencyKey: string,
  ): Promise<TransferResult> => {
    const res = await apiRaw<Transfer>(`/wallets/${walletId}/transfers`, {
      method: 'POST',
      body: { recipientEmail, amount },
      headers: { 'Idempotency-Key': idempotencyKey },
    })
    return { ...res.data, replayed: res.headers.get('Idempotent-Replayed') === 'true' }
  },
}

export function useWallets() {
  return useQuery({ queryKey: walletKeys.all, queryFn: walletApi.list })
}

export function useWallet(id: number) {
  return useQuery({
    queryKey: walletKeys.detail(id),
    queryFn: () => walletApi.get(id),
    enabled: Number.isInteger(id) && id > 0,
  })
}

/** 최신순 거래내역. 다음 페이지는 서버가 준 커서(분개 id)로 이어 받는다 */
export function useWalletEntries(walletId: number) {
  return useInfiniteQuery({
    queryKey: walletKeys.entries(walletId),
    queryFn: ({ pageParam }) => walletApi.entries(walletId, pageParam),
    initialPageParam: undefined as number | undefined,
    getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
    enabled: Number.isInteger(walletId) && walletId > 0,
  })
}

export function useOpenWallet() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: walletApi.open,
    // 잔액을 바꾸는 요청(충전·송금)도 같은 방식으로 지갑 쿼리를 무효화하면 화면이 갱신된다
    onSuccess: () => queryClient.invalidateQueries({ queryKey: walletKeys.all }),
  })
}

export function useCharge(walletId: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ amount, idempotencyKey }: { amount: string; idempotencyKey: string }) =>
      walletApi.charge(walletId, amount, idempotencyKey),
    // ['wallets'] 접두사 무효화 → 목록과 상세가 함께 갱신된다
    onSuccess: () => queryClient.invalidateQueries({ queryKey: walletKeys.all }),
  })
}

export function useTransfer(walletId: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (v: { recipientEmail: string; amount: string; idempotencyKey: string }) =>
      walletApi.transfer(walletId, v.recipientEmail, v.amount, v.idempotencyKey),
    // 실패해도 갱신한다: 응답만 끊기고 서버에서는 송금이 끝났을 수 있다
    onSettled: () => queryClient.invalidateQueries({ queryKey: walletKeys.all }),
  })
}
