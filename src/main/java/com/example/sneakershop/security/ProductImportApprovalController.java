package com.example.sneakershop.security;

import com.example.sneakershop.user.User;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ProductImportApprovalController {
    private final ProductImportGrants grants;

    ProductImportApprovalController(ProductImportGrants grants) {
        this.grants = grants;
    }

    @PostMapping("/api/v1/admin/product-import/approve")
    ResponseEntity<Map<String, Boolean>> approve(@AuthenticationPrincipal User user,
                                                  @Valid @RequestBody Approval approval) {
        grants.approve(approval.challenge(), approval.pairingCode(), approval.deadline(), user.getId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("approved", true));
    }

    record Approval(@NotNull @Pattern(regexp = "[0-9a-f]{64}") String challenge,
                    @NotNull @Pattern(regexp = "[0-9A-F]{8}") String pairingCode,
                    @Positive long deadline) {}
}
