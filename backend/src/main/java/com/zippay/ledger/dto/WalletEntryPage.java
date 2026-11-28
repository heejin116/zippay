package com.zippay.ledger.dto;

import java.util.List;

/**
 * 거래내역 한 페이지. nextCursor를 다음 요청의 before로 넘기면 이어서 조회된다. null이면 마지막 페이지.
 * 전체 건수는 주지 않는다 — COUNT는 내역이 쌓일수록 비싸지고, 무한 스크롤·더보기에는 필요 없다.
 */
public record WalletEntryPage(List<WalletEntryResponse> items, Long nextCursor) {
}
