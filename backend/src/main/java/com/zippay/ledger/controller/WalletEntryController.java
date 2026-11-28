package com.zippay.ledger.controller;

import com.zippay.ledger.dto.WalletEntryPage;
import com.zippay.ledger.service.LedgerQueryService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/** 지갑 거래내역. URL은 지갑 하위 리소스지만 데이터의 주인은 원장이라 ledger 도메인에 둔다. */
@RestController
@RequestMapping("/api/wallets/{walletId}/entries")
public class WalletEntryController {

    private final LedgerQueryService ledgerQueryService;

    public WalletEntryController(LedgerQueryService ledgerQueryService) {
        this.ledgerQueryService = ledgerQueryService;
    }

    /** GET /api/wallets/{walletId}/entries?before={entryId}&size={1~100} — 최신순 */
    @GetMapping
    public ResponseEntity<WalletEntryPage> list(@AuthenticationPrincipal Jwt jwt,
                                                @PathVariable Long walletId,
                                                @RequestParam(required = false) Long before,
                                                @RequestParam(required = false) Integer size) {
        return ResponseEntity.ok(
                ledgerQueryService.walletHistory(Long.valueOf(jwt.getSubject()), walletId, before, size));
    }
}
