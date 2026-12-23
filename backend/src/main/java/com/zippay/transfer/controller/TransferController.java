package com.zippay.transfer.controller;

import com.zippay.common.idempotency.IdempotencyKey;
import com.zippay.transfer.dto.TransferRequest;
import com.zippay.transfer.dto.TransferResponse;
import com.zippay.transfer.service.TransferResult;
import com.zippay.transfer.service.TransferService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/wallets/{walletId}/transfers")
public class TransferController {

    private final TransferService transferService;

    public TransferController(TransferService transferService) {
        this.transferService = transferService;
    }

    /** 송금. walletId는 보내는 지갑. 멱등성 규약(필수 헤더, 재요청은 201 + Idempotent-Replayed)은 충전과 같다. */
    @PostMapping
    public ResponseEntity<TransferResponse> transfer(@AuthenticationPrincipal Jwt jwt,
                                                     @PathVariable Long walletId,
                                                     @RequestHeader(IdempotencyKey.HEADER) String idempotencyKey,
                                                     @Valid @RequestBody TransferRequest request) {
        TransferResult result = transferService.transfer(
                Long.valueOf(jwt.getSubject()), walletId, idempotencyKey, request.recipientEmail(), request.amount());

        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.CREATED);
        if (result.replayed()) {
            response.header(IdempotencyKey.REPLAYED_HEADER, "true");
        }
        return response.body(result.response());
    }
}
