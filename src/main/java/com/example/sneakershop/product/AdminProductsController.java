package com.example.sneakershop.product;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/admin/products")
class AdminProductsController {
    private final AdminProductPublisher publisher;

    AdminProductsController(AdminProductPublisher publisher) {
        this.publisher = publisher;
    }

    @GetMapping("/catalogs")
    ResponseEntity<List<CatalogOption>> catalogs() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(publisher.catalogOptions());
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<PublishedProduct> create(@Valid @RequestPart("product") ProductRequest product,
                                             @RequestPart("images") List<MultipartFile> images) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(publisher.publish(product, images));
    }

    record ProductRequest(@NotNull UUID requestId, @NotBlank @Size(max = 255) String name,
                          @NotBlank @Size(max = 255) String description,
                          @NotNull @DecimalMin("10.00") @Digits(integer = 6, fraction = 2) BigDecimal price,
                          @NotNull @Size(min = 1, max = 20) List<@NotNull @Positive Long> catalogIds) {}

    record CatalogOption(long catalogId, String name) {}

    record PublishedProduct(long productId, String name) {}
}
