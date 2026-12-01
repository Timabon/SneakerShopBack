package com.example.sneakershop.product;

import com.example.sneakershop.catalog.Catalog;
import com.example.sneakershop.catalog.CatalogRepository;
import com.example.sneakershop.product.AdminProductsController.CatalogOption;
import com.example.sneakershop.product.AdminProductsController.ProductRequest;
import com.example.sneakershop.product.AdminProductsController.PublishedProduct;
import com.example.sneakershop.s3.S3Service;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
class AdminProductPublisher {
    private static final Logger log = LoggerFactory.getLogger(AdminProductPublisher.class);
    private static final int MAX_IMAGES = 5;
    private static final long MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final long MAX_PIXELS = 16_000_000;

    private final IProductService products;
    private final CatalogRepository catalogs;
    private final S3Service s3;
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;

    AdminProductPublisher(IProductService products, CatalogRepository catalogs, S3Service s3, JdbcClient jdbc,
                          ObjectMapper json, PlatformTransactionManager transactionManager) {
        this.products = products;
        this.catalogs = catalogs;
        this.s3 = s3;
        this.jdbc = jdbc;
        this.json = json;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    List<CatalogOption> catalogOptions() {
        return catalogs.findAll(Sort.by("catalogName", "catalogId")).stream()
                .map(catalog -> new CatalogOption(catalog.getCatalogId(), catalog.getCatalogName())).toList();
    }

    PublishedProduct publish(ProductRequest request, List<MultipartFile> files) {
        if (files.isEmpty() || files.size() > MAX_IMAGES) throw invalidPhotos();
        List<Photo> photos = files.stream().map(AdminProductPublisher::readPhoto).toList();
        var details = new PublicationDetails(request.name().strip(), request.description().strip(),
                request.price().setScale(2), request.catalogIds().stream().distinct().sorted().toList(),
                photos.stream().map(photo -> hash(photo.bytes())).toList());
        String fingerprint = fingerprint(details);

        var existing = findPublication(request.requestId());
        if (existing.isPresent()) return samePublication(existing.get(), fingerprint);
        if (catalogs.findAllById(details.catalogIds()).size() != details.catalogIds().size()) throw missingCatalog();

        var stagedNames = new ArrayList<String>();
        var imageUrls = new ArrayList<String>();
        try {
            for (Photo photo : photos) {
                String name = UUID.randomUUID() + "." + photo.extension();
                stagedNames.add(name);
                imageUrls.add(s3.uploadFile(name, photo.bytes(), photo.contentType()));
            }
        } catch (RuntimeException ex) {
            discardImages(stagedNames);
            log.warn("Photo upload failed for publication {} ({})", request.requestId(), ex.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Couldn’t upload product photos", ex);
        }

        try {
            return transaction.execute(status -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int outcome) {
                        if (outcome == STATUS_ROLLED_BACK) discardImages(stagedNames);
                    }
                });
                return saveProduct(request.requestId(), details, fingerprint, imageUrls);
            });
        } catch (DataIntegrityViolationException ex) {
            // A concurrent retry may have published while these uploads were in progress.
            return findPublication(request.requestId()).map(saved -> samePublication(saved, fingerprint))
                    .orElseThrow(() -> ex);
        } catch (CannotCreateTransactionException ex) {
            discardImages(stagedNames);
            throw ex;
        }
    }

    private PublishedProduct saveProduct(UUID requestId, PublicationDetails details, String fingerprint,
                                         List<String> imageUrls) {
        List<Catalog> selected = catalogs.lockAllByIds(details.catalogIds());
        if (selected.size() != details.catalogIds().size()) throw missingCatalog();

        Product product = new Product();
        product.setProductName(details.name());
        product.setProductDescription(details.description());
        product.setProductPrice(details.price());
        product.setImageUrls(imageUrls);
        Product saved = products.createProduct(product);
        jdbc.sql("""
                INSERT INTO product_publications (request_id, fingerprint, product_id)
                VALUES (:request, :fingerprint, :product)
                """)
                .param("request", requestId).param("fingerprint", fingerprint).param("product", saved.getProductId())
                .update();
        selected.forEach(catalog -> catalog.addProduct(saved));
        return new PublishedProduct(saved.getProductId(), saved.getProductName());
    }

    private Optional<Publication> findPublication(UUID requestId) {
        return jdbc.sql("""
                SELECT p.product_id, p.product_name, publication.fingerprint
                FROM product_publications publication JOIN product p USING (product_id)
                WHERE publication.request_id = :request
                """).param("request", requestId)
                .query((row, number) -> new Publication(new PublishedProduct(row.getLong("product_id"),
                        row.getString("product_name")), row.getString("fingerprint"))).optional();
    }

    private static PublishedProduct samePublication(Publication saved, String fingerprint) {
        if (!fingerprint.equals(saved.fingerprint())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This publish attempt used different product details");
        }
        return saved.product();
    }

    private String fingerprint(PublicationDetails details) {
        try {
            return hash(json.writeValueAsBytes(details));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Couldn’t fingerprint product publication", ex);
        }
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Photo readPhoto(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > MAX_IMAGE_BYTES) throw invalidPhotos();
        try {
            byte[] bytes = file.getBytes();
            try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(stream);
                if (!readers.hasNext()) throw invalidPhotos();
                var reader = readers.next();
                try {
                    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                    if (!"jpeg".equals(format) && !"png".equals(format)) throw invalidPhotos();
                    reader.setInput(stream);
                    int width = reader.getWidth(0);
                    int height = reader.getHeight(0);
                    if (width > 6_000 || height > 6_000 || (long) width * height > MAX_PIXELS) throw invalidPhotos();
                    reader.read(0).flush();
                    return new Photo(bytes, "image/" + format, "jpeg".equals(format) ? "jpg" : "png");
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException ex) {
            throw invalidPhotos();
        }
    }

    private void discardImages(List<String> names) {
        for (String name : names) {
            try {
                s3.deleteProductImage(name);
            } catch (RuntimeException ex) {
                log.warn("Couldn’t clean up an unused product photo {} ({})", name, ex.getClass().getSimpleName());
            }
        }
    }

    private static ResponseStatusException invalidPhotos() {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "Select one to five JPEG or PNG photos, each up to 5 MB and 16 megapixels");
    }

    private static ResponseStatusException missingCatalog() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "A selected catalog is no longer available");
    }

    private record Photo(byte[] bytes, String contentType, String extension) {}

    private record Publication(PublishedProduct product, String fingerprint) {}

    private record PublicationDetails(String name, String description, BigDecimal price, List<Long> catalogIds,
                                      List<String> imageHashes) {}
}
