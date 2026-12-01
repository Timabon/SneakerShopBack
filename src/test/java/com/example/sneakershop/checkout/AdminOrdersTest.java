package com.example.sneakershop.checkout;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.sneakershop.checkout.AdminOrdersController.ShippingDetails;
import com.example.sneakershop.security.jwt.JwtService;
import com.example.sneakershop.user.User;
import com.example.sneakershop.user.UserRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "checkout.admin.google-email=order-owner@example.test")
@AutoConfigureMockMvc
@Transactional
class AdminOrdersTest {
    private static final String BASE = "/api/v1/admin/orders";
    private static final String OWNER = "order-owner@example.test";

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository users;
    @Autowired private JdbcClient jdbc;
    @MockBean private CheckoutService checkout;

    @Test
    void requiresTheApprovedGoogleAccountForReadsAndWrites() throws Exception {
        User passwordOwner = user(OWNER, null);
        User shopper = user("shopper@example.test", "shopper-google");
        long paid = order("paid");

        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/" + paid)).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE).header(HttpHeaders.AUTHORIZATION, authorization(passwordOwner)))
                .andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/" + paid).header(HttpHeaders.AUTHORIZATION, authorization(shopper)))
                .andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/" + paid + "/shipment").header(HttpHeaders.AUTHORIZATION, authorization(shopper))
                .contentType(MediaType.APPLICATION_JSON).content("{\"trackingNumber\":\"TEST-134\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(options(BASE + "/" + paid + "/shipment")
                .header(HttpHeaders.ORIGIN, "http://localhost:3000")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type"))
                .andExpect(status().isOk());
    }

    @Test
    void exposesDeliveryAndRecordsAnIdempotentShipmentForPaidOrders() throws Exception {
        String admin = authorization(user(OWNER, "owner-google"));
        long paid = order("paid");
        long pending = order("pending");
        when(checkout.shippingForOrder(argThat(order -> order.id() == paid))).thenReturn(
                new ShippingDetails("Test Shopper", null, null, "Test Street 1", null, "1010", "Vienna", null, "AT"));

        mvc.perform(get(BASE).header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.orders[*].orderId", contains((int) paid)));
        mvc.perform(get(BASE).param("view", "ALL").header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.orders.length()").value(2));
        mvc.perform(get(BASE).param("beforeId", String.valueOf(paid)).header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.orders.length()").value(0));
        mvc.perform(get(BASE + "/" + paid).header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.shipping.postalCode").value("1010"))
                .andExpect(jsonPath("$.items[0].size").value(41));

        shipment(pending, admin, "TEST-134").andExpect(status().isConflict());
        shipment(paid, admin, "   ").andExpect(status().isBadRequest());
        shipment(paid, admin, "TEST-134").andExpect(status().isOk())
                .andExpect(jsonPath("$.trackingNumber").value("TEST-134"))
                .andExpect(jsonPath("$.shippedAt", notNullValue()));
        shipment(paid, admin, "TEST-134").andExpect(status().isOk());
        shipment(paid, admin, "OTHER-999").andExpect(status().isConflict());
        mvc.perform(get(BASE).header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.orders.length()").value(0));
        mvc.perform(get(BASE).param("view", "SHIPPED").header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.orders[0].trackingNumber").value("TEST-134"));
    }

    private ResultActions shipment(long order, String auth, String tracking) throws Exception {
        return mvc.perform(post(BASE + "/" + order + "/shipment").header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON).content("{\"trackingNumber\":\"" + tracking + "\"}"));
    }

    private User user(String email, String googleSubject) {
        User account = new User("Test shopper");
        account.setEmail(email);
        account.setGoogleSubject(googleSubject);
        if (googleSubject == null) account.setPassword("test-password-hash");
        return users.saveAndFlush(account);
    }

    private long order(String status) {
        return jdbc.sql("""
                INSERT INTO checkout_orders (request_scope, request_hash, stripe_request_key, frontend_url,
                    line_items, total_cents, status)
                VALUES ('guest', :hash, :key, 'http://localhost:3000',
                    '[{"item":{"productId":1,"size":41,"quantity":1},"name":"Test Sneaker","unitCents":12000}]',
                    12000, :status)
                RETURNING order_id
                """)
                .param("hash", UUID.randomUUID().toString()).param("key", UUID.randomUUID())
                .param("status", status).query(Long.class).single();
    }

    private static String authorization(User user) {
        return "Bearer " + JwtService.generateToken(user.getEmail());
    }
}
