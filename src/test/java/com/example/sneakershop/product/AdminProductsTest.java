package com.example.sneakershop.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sneakershop.catalog.Catalog;
import com.example.sneakershop.catalog.CatalogRepository;
import com.example.sneakershop.s3.S3Service;
import com.example.sneakershop.security.jwt.JwtService;
import com.example.sneakershop.user.User;
import com.example.sneakershop.user.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "checkout.admin.google-email=product-owner@example.test")
@AutoConfigureMockMvc
@Transactional
class AdminProductsTest {
    private static final String BASE = "/api/v1/admin/products";
    private static final String OWNER = "product-owner@example.test";
    private static final String PHOTO_URL = "https://sneakershopimages1.s3.amazonaws.com/products/fixture.png";

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository users;
    @Autowired private CatalogRepository catalogs;
    @Autowired private JdbcClient jdbc;
    @Autowired private EntityManager entityManager;
    @Autowired private ObjectMapper json;
    @MockBean private S3Service s3;

    @BeforeEach
    void clearPhotoCleanupFromPreviousRollback() {
        clearInvocations(s3);
    }

    @Test
    void onlyTheApprovedGoogleAccountCanCreateProducts() throws Exception {
        String shopper = authorization("product-shopper@example.test");
        mvc.perform(get("/api/v1/admin/access")).andExpect(status().isUnauthorized());
        mvc.perform(multipart(BASE)).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/catalogs").header(HttpHeaders.AUTHORIZATION, shopper)).andExpect(status().isForbidden());
        mvc.perform(multipart(BASE).header(HttpHeaders.AUTHORIZATION, shopper)).andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/admin/access").header(HttpHeaders.AUTHORIZATION, authorization(OWNER)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allowed").value(true))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        verifyNoInteractions(s3);
    }

    @Test
    void publishesProductWithPhotosAndCatalogAndReusesTheProductOnRetry() throws Exception {
        String admin = authorization(OWNER);
        long catalogId = catalog();
        UUID requestId = UUID.randomUUID();
        MockMultipartFile photo = png();
        when(s3.uploadFile(anyString(), any(byte[].class), eq("image/png"))).thenReturn(PHOTO_URL);

        mvc.perform(get(BASE + "/catalogs").header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].catalogId", hasItem((int) catalogId)));
        var first = mvc.perform(product(admin, catalogId, requestId, "Fixture Sneaker").file(photo))
                .andExpect(status().isCreated()).andReturn();
        long id = json.readTree(first.getResponse().getContentAsString()).path("productId").asLong();
        mvc.perform(product(admin, catalogId, requestId, "Fixture Sneaker").file(photo))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.productId").value(id));
        mvc.perform(product(admin, catalogId, requestId, "Different Sneaker").file(photo))
                .andExpect(status().isConflict());
        verify(s3, times(1)).uploadFile(anyString(), any(byte[].class), eq("image/png"));

        entityManager.flush();
        entityManager.clear();
        mvc.perform(get("/api/v1/products/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.productName").value("Fixture Sneaker"))
                .andExpect(jsonPath("$.productPrice").value(129.95))
                .andExpect(jsonPath("$.imageUrls[0]").value(PHOTO_URL));
        assertThat(catalogs.findById(catalogId).orElseThrow().getProducts())
                .extracting(Product::getProductId).contains(id);
    }

    @Test
    void approvedImportCanPublishButCannotAccessOrdersOrApproveAndExpires() throws Exception {
        String admin = authorization(OWNER);
        String shopper = authorization("import-shopper@example.test");
        long deadline = System.currentTimeMillis() + 120_000L;
        String bearer = "product-import." + deadline + "." + "a".repeat(43);
        String challenge = sha256(bearer);
        String code = sha256("sneakershop-import-code:" + challenge).substring(0, 8).toUpperCase(Locale.ROOT);
        String approval = json.writeValueAsString(java.util.Map.of(
                "challenge", challenge, "deadline", deadline, "pairingCode", code));
        String cli = "Bearer " + bearer;
        String path = "/api/v1/admin/product-import/approve";
        long catalogId = catalog();
        UUID requestId = UUID.randomUUID();

        mvc.perform(get(BASE + "/catalogs").header(HttpHeaders.AUTHORIZATION, cli))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(approval))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, shopper)
                        .contentType(MediaType.APPLICATION_JSON).content(approval))
                .andExpect(status().isForbidden());
        mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON).content(approval.replace(code,
                                "00000000".equals(code) ? "FFFFFFFF" : "00000000")))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON).content(approval.replace(Long.toString(deadline), "1")))
                .andExpect(status().isGone());
        mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON).content(approval))
                .andExpect(status().isOk()).andExpect(jsonPath("$.approved").value(true));
        mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON).content(approval))
                .andExpect(status().isOk());

        mvc.perform(get(BASE + "/catalogs").header(HttpHeaders.AUTHORIZATION, cli))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].catalogId", hasItem((int) catalogId)));
        mvc.perform(get("/api/v1/admin/orders").header(HttpHeaders.AUTHORIZATION, cli))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/admin/access").header(HttpHeaders.AUTHORIZATION, cli))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, cli)
                        .contentType(MediaType.APPLICATION_JSON).content(approval))
                .andExpect(status().isUnauthorized());

        when(s3.uploadFile(anyString(), any(byte[].class), eq("image/png"))).thenReturn(PHOTO_URL);
        var result = mvc.perform(product(cli, catalogId, requestId, "Imported sneaker").file(png()))
                .andExpect(status().isCreated()).andReturn();
        long productId = json.readTree(result.getResponse().getContentAsString()).path("productId").asLong();
        mvc.perform(product(cli, catalogId, requestId, "Imported sneaker").file(png()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.productId").value(productId));
        verify(s3, times(1)).uploadFile(anyString(), any(byte[].class), eq("image/png"));
        mvc.perform(get("/api/v1/products/" + productId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.productName").value("Imported sneaker"));

        jdbc.sql("UPDATE product_import_grants SET expires_at = now() WHERE challenge = :challenge")
                .param("challenge", challenge).update();
        mvc.perform(get(BASE + "/catalogs").header(HttpHeaders.AUTHORIZATION, cli))
                .andExpect(status().isUnauthorized());
        mvc.perform(product(cli, catalogId, requestId, "Imported sneaker").file(png()))
                .andExpect(status().isUnauthorized());
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void validatesPhotosAndLeavesNoProductWhenAnUploadFails() throws Exception {
        String admin = authorization(OWNER);
        long catalogId = catalog();
        UUID requestId = UUID.randomUUID();
        var invalid = new MockMultipartFile("images", "test.jpg", "image/jpeg", new byte[] {1, 2, 3});
        mvc.perform(product(admin, catalogId, requestId, "Unpublished fixture").file(invalid))
                .andExpect(status().isUnprocessableEntity());
        verifyNoInteractions(s3);

        when(s3.uploadFile(anyString(), any(byte[].class), eq("image/png")))
                .thenReturn(PHOTO_URL).thenThrow(new IllegalStateException("Fixture upload failed"));
        mvc.perform(product(admin, catalogId, requestId, "Unpublished fixture").file(png()).file(png()))
                .andExpect(status().isBadGateway());
        assertThat(jdbc.sql("SELECT count(*) FROM product_publications WHERE request_id = :request")
                .param("request", requestId).query(Long.class).single()).isZero();
        assertThat(catalogs.findById(catalogId).orElseThrow().getProducts()).isEmpty();
        verify(s3, times(2)).deleteProductImage(anyString());
    }

    private MockMultipartHttpServletRequestBuilder product(String admin, long catalog, UUID requestId, String name) {
        var metadata = new MockMultipartFile("product", "product.json", "application/json", """
                {"requestId":"%s","name":"%s","description":"Test publication","price":"129.95","catalogIds":[%d]}
                """.formatted(requestId, name, catalog).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var request = multipart(BASE).file(metadata);
        request.header(HttpHeaders.AUTHORIZATION, admin);
        return request;
    }

    private static MockMultipartFile png() throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return new MockMultipartFile("images", "shoe.png", "image/png", bytes.toByteArray());
    }

    private String authorization(String email) {
        var user = new User("Product test user");
        user.setEmail(email);
        user.setGoogleSubject(UUID.randomUUID().toString());
        users.saveAndFlush(user);
        return "Bearer " + JwtService.generateToken(email);
    }

    private long catalog() {
        return catalogs.saveAndFlush(new Catalog(null, "Fixture Catalog", new ArrayList<>())).getCatalogId();
    }
}
