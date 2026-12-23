package com.zippay.transfer.service;

import com.zippay.transfer.dto.TransferResponse;

/** @param replayed true면 이미 처리된 요청의 원래 결과 (응답에 Idempotent-Replayed: true) */
public record TransferResult(TransferResponse response, boolean replayed) {
}
