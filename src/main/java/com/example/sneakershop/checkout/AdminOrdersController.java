package com.example.sneakershop.checkout;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/orders")
public class AdminOrdersController {
    private static final int PAGE_SIZE = 25;

    private final CheckoutOrderStore orders;
    private final CheckoutService checkout;

    AdminOrdersController(CheckoutOrderStore orders, CheckoutService checkout) {
        this.orders = orders;
        this.checkout = checkout;
    }

    @GetMapping
    public ResponseEntity<OrderPage> list(@RequestParam(defaultValue = "READY") OrderView view,
                                          @RequestParam(required = false) Long beforeId) {
        List<OrderSummary> results = orders.listOrders(view, beforeId, PAGE_SIZE + 1);
        boolean hasNext = results.size() > PAGE_SIZE;
        List<OrderSummary> page = hasNext ? results.subList(0, PAGE_SIZE) : results;
        Long nextBeforeId = hasNext ? page.getLast().orderId() : null;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new OrderPage(page, nextBeforeId));
    }

    @GetMapping("/{orderId}")
    public ResponseEntity<OrderDetails> details(@PathVariable long orderId) {
        var saved = orders.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var items = saved.items().stream().map(line -> new OrderItem(line.name(), line.item().size(),
                line.item().quantity(), line.unitCents())).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new OrderDetails(saved.summary(), items, checkout.shippingForOrder(saved)));
    }

    @PostMapping("/{orderId}/shipment")
    public ResponseEntity<OrderSummary> markShipped(@PathVariable long orderId,
                                                     @Valid @RequestBody ShipmentRequest request) {
        String tracking = request.trackingNumber().strip();
        if (tracking.codePoints().anyMatch(Character::isISOControl)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid tracking number");
        }

        var updated = orders.markShipped(orderId, tracking).orElseGet(() -> {
            var saved = orders.findById(orderId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            if (!tracking.equals(saved.trackingNumber())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Order is unpaid or already shipped with different tracking");
            }
            return saved.summary();
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(updated);
    }

    public enum OrderView { READY, SHIPPED, ALL }

    public record ShipmentRequest(@NotBlank @Size(max = 120) String trackingNumber) {}

    public record OrderPage(List<OrderSummary> orders, Long nextBeforeId) {}

    public record OrderSummary(long orderId, String status, long totalCents, Instant createdAt,
                               Instant shippedAt, String trackingNumber) {}

    public record OrderDetails(OrderSummary order, List<OrderItem> items, ShippingDetails shipping) {}

    public record OrderItem(String name, int size, int quantity, long unitCents) {}

    public record ShippingDetails(String name, String email, String phone, String line1, String line2,
                                  String postalCode, String city, String state, String country) {}
}
