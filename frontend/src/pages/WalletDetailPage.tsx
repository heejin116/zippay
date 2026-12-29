import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { isApiError } from '../api/client'
import {
  useCharge,
  useTransfer,
  useWallet,
  useWalletEntries,
  type LedgerTransactionType,
  type Wallet,
} from '../api/wallets'
import { Button, Card, ErrorMessage, Field, Spinner } from '../components/ui'
import { CURRENCY_NAME, formatMoney } from '../lib/money'

export function WalletDetailPage() {
  const walletId = Number(useParams().walletId)
  const wallet = useWallet(walletId)

  if (!Number.isInteger(walletId) || walletId <= 0 || isApiError(wallet.error, 404)) {
    // 남의 지갑도 서버가 404로 응답한다 (존재 여부 비노출)
    return <NotFound />
  }
  if (wallet.isPending) return <Spinner />
  if (wallet.isError) return <ErrorMessage error={wallet.error} />

  const w = wallet.data

  return (
    <div className="space-y-6">
      <Link to="/wallets" className="text-sm text-neutral-500 hover:text-neutral-900">
        ← 지갑 목록
      </Link>

      <Card>
        <div className="text-sm text-neutral-500">
          {w.currency} · {CURRENCY_NAME[w.currency]} 지갑
        </div>
        <div className="mt-2 text-4xl font-semibold tabular-nums">{formatMoney(w.balance, w.currency)}</div>
      </Card>

      <ChargeForm wallet={w} />

      <TransferForm wallet={w} />

      <EntryHistory wallet={w} />
    </div>
  )
}

/**
 * Idempotency-Key는 "충전하려는 의도 1번"당 1개.
 * - 금액을 바꾸면 새 의도 → 새 키
 * - 성공하면 다음 충전을 위해 새 키
 * - 실패(네트워크 오류 등) 후 같은 금액으로 다시 누르면 같은 키 → 서버가 이미 처리했다면 중복 반영 없이 원래 결과를 돌려준다
 * 버튼을 누를 때마다 새 키를 만들면 이중 클릭·재시도에서 멱등성이 의미를 잃는다.
 */
function ChargeForm({ wallet }: { wallet: Wallet }) {
  const [amount, setAmount] = useState('')
  const [idempotencyKey, setIdempotencyKey] = useState(() => crypto.randomUUID())
  const charge = useCharge(wallet.id)

  return (
    <Card>
      <h3 className="mb-3 text-sm font-semibold">충전</h3>
      <form
        className="flex items-end gap-2"
        onSubmit={(e) => {
          e.preventDefault()
          charge.mutate(
            { amount: amount.trim(), idempotencyKey },
            {
              onSuccess: () => {
                setAmount('')
                setIdempotencyKey(crypto.randomUUID())
              },
            },
          )
        }}
      >
        <div className="flex-1">
          <Field
            id="charge-amount"
            label={`금액 (${wallet.currency})`}
            inputMode="decimal"
            autoComplete="off"
            placeholder={wallet.currency === 'USD' ? '10.00' : '10000'}
            value={amount}
            onChange={(e) => {
              setAmount(e.target.value)
              setIdempotencyKey(crypto.randomUUID())
              charge.reset()
            }}
          />
        </div>
        <Button type="submit" disabled={charge.isPending || amount.trim() === ''}>
          {charge.isPending ? '충전 중…' : '충전'}
        </Button>
      </form>
      <div className="mt-3 space-y-2">
        <ErrorMessage error={charge.error} />
        {charge.data && (
          <p className="rounded-md border border-green-200 bg-green-50 px-3 py-2 text-sm text-green-800">
            {formatMoney(charge.data.amount, charge.data.currency)} 충전 완료 · 거래 후 잔액{' '}
            {formatMoney(charge.data.balanceAfter, charge.data.currency)}
            {charge.data.replayed && ' (이미 처리된 요청이라 원래 결과를 표시합니다)'}
          </p>
        )}
      </div>
    </Card>
  )
}

/**
 * Idempotency-Key 규칙은 ChargeForm과 같다. 받는 사람이나 금액이 바뀌면 새 의도이므로 새 키를 쓴다.
 * 결과를 알 수 없는 실패(연결 끊김·5xx) 뒤에 키를 유지하는 것이 특히 중요하다 — 새 키로 다시 보내면 두 번 송금될 수 있다.
 */
function TransferForm({ wallet }: { wallet: Wallet }) {
  const [recipientEmail, setRecipientEmail] = useState('')
  const [amount, setAmount] = useState('')
  const [idempotencyKey, setIdempotencyKey] = useState(() => crypto.randomUUID())
  const transfer = useTransfer(wallet.id)
  // 0 = 응답을 받지 못함. 4xx와 WALLET_BUSY는 돈이 움직이지 않은 것이 확실하므로 제외한다
  const outcomeUnknown =
    isApiError(transfer.error) &&
    transfer.error.code !== 'WALLET_BUSY' &&
    (transfer.error.status === 0 || transfer.error.status >= 500)

  const startNewIntent = () => {
    setIdempotencyKey(crypto.randomUUID())
    transfer.reset()
  }

  return (
    <Card>
      <h3 className="mb-3 text-sm font-semibold">송금</h3>
      <form
        className="space-y-3"
        onSubmit={(e) => {
          e.preventDefault()
          transfer.mutate(
            { recipientEmail: recipientEmail.trim(), amount: amount.trim(), idempotencyKey },
            {
              onSuccess: () => {
                setRecipientEmail('')
                setAmount('')
                setIdempotencyKey(crypto.randomUUID())
              },
            },
          )
        }}
      >
        <Field
          id="transfer-recipient"
          label="받는 사람 이메일"
          type="email"
          autoComplete="off"
          disabled={transfer.isPending}
          value={recipientEmail}
          onChange={(e) => {
            setRecipientEmail(e.target.value)
            startNewIntent()
          }}
        />
        <div className="flex items-end gap-2">
          <div className="flex-1">
            <Field
              id="transfer-amount"
              label={`금액 (${wallet.currency})`}
              inputMode="decimal"
              autoComplete="off"
              placeholder={wallet.currency === 'USD' ? '10.00' : '10000'}
              disabled={transfer.isPending}
              value={amount}
              onChange={(e) => {
                setAmount(e.target.value)
                startNewIntent()
              }}
            />
          </div>
          <Button type="submit" disabled={transfer.isPending || recipientEmail.trim() === '' || amount.trim() === ''}>
            {transfer.isPending ? '송금 중…' : '송금'}
          </Button>
        </div>
      </form>
      <div className="mt-3 space-y-2">
        <ErrorMessage error={transfer.error} />
        {outcomeUnknown && (
          <p className="text-sm text-neutral-600">
            송금이 처리됐는지 확인되지 않았습니다. 내용을 바꾸지 말고 다시 누르세요. 이미 처리됐다면 두 번 보내지지 않습니다.
          </p>
        )}
        {transfer.data && (
          <p className="rounded-md border border-green-200 bg-green-50 px-3 py-2 text-sm text-green-800">
            {transfer.data.recipientEmail}님에게 {formatMoney(transfer.data.amount, transfer.data.currency)} 송금 완료 · 거래 후
            잔액 {formatMoney(transfer.data.balanceAfter, transfer.data.currency)}
            {transfer.data.replayed && ' (이미 처리된 요청이라 원래 결과를 표시합니다)'}
          </p>
        )}
      </div>
    </Card>
  )
}

const TYPE_LABEL: Record<LedgerTransactionType, string> = { CHARGE: '충전', TRANSFER: '송금' }

const dateTime = new Intl.DateTimeFormat('ko-KR', { dateStyle: 'short', timeStyle: 'medium' })

/** 원장(지갑 분개)을 그대로 보여 준다. 잔액 열은 재계산이 아니라 분개의 balance_after */
function EntryHistory({ wallet }: { wallet: Wallet }) {
  const entries = useWalletEntries(wallet.id)

  return (
    <section>
      <h3 className="mb-3 text-sm font-semibold">거래 내역</h3>
      {entries.isPending ? (
        <Spinner />
      ) : entries.isError ? (
        <ErrorMessage error={entries.error} />
      ) : entries.data.pages[0].items.length === 0 ? (
        <Card className="text-center text-sm text-neutral-500">거래 내역이 없습니다.</Card>
      ) : (
        <Card className="p-0">
          <table className="w-full text-sm">
            <thead className="border-b border-neutral-200 text-left text-neutral-500">
              <tr>
                <th className="px-5 py-3 font-medium">일시</th>
                <th className="px-5 py-3 font-medium">유형</th>
                <th className="px-5 py-3 text-right font-medium">금액</th>
                <th className="px-5 py-3 text-right font-medium">거래 후 잔액</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-neutral-100">
              {entries.data.pages.flatMap((page) =>
                page.items.map((e) => (
                  <tr key={e.entryId}>
                    <td className="px-5 py-3 text-neutral-500 tabular-nums">{dateTime.format(new Date(e.createdAt))}</td>
                    <td className="px-5 py-3">
                      {TYPE_LABEL[e.type]}
                      {e.counterparty && (
                        <div className="text-xs text-neutral-500">
                          {e.amount.startsWith('-') ? '받는 분' : '보낸 분'} {e.counterparty}
                        </div>
                      )}
                    </td>
                    <td
                      className={`px-5 py-3 text-right tabular-nums ${e.amount.startsWith('-') ? 'text-red-600' : 'text-green-700'}`}
                    >
                      {e.amount.startsWith('-') ? '' : '+'}
                      {formatMoney(e.amount, e.currency)}
                    </td>
                    <td className="px-5 py-3 text-right tabular-nums">{formatMoney(e.balanceAfter, e.currency)}</td>
                  </tr>
                )),
              )}
            </tbody>
          </table>
          {entries.hasNextPage && (
            <div className="border-t border-neutral-200 p-3 text-center">
              <button
                type="button"
                className="text-sm font-medium text-neutral-600 hover:text-neutral-900 disabled:opacity-50"
                disabled={entries.isFetchingNextPage}
                onClick={() => entries.fetchNextPage()}
              >
                {entries.isFetchingNextPage ? '불러오는 중…' : '더 보기'}
              </button>
            </div>
          )}
        </Card>
      )}
    </section>
  )
}

function NotFound() {
  return (
    <Card className="text-center">
      <p className="text-sm text-neutral-500">지갑을 찾을 수 없습니다.</p>
      <Link to="/wallets" className="mt-3 inline-block text-sm font-medium underline underline-offset-4">
        지갑 목록으로
      </Link>
    </Card>
  )
}
