package dev.sagaorders.order.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;

/**
 * SHA-256 of a canonical form of the request body, stored with an idempotency key so a reused
 * key with a different body can be detected (422). Lines are sorted by SKU so that JSON
 * formatting and item order do not change the fingerprint.
 */
public final class RequestFingerprint {

    private RequestFingerprint() {
    }

    public static String of(OrderDraft draft) {
        StringBuilder canonical = new StringBuilder()
                .append("currency=").append(draft.currency())
                .append("\npaymentToken=").append(draft.paymentToken());
        draft.lines().stream()
                .sorted(Comparator.comparing(OrderLine::sku).thenComparingInt(OrderLine::quantity))
                .forEach(l -> canonical.append("\nitem=").append(l.sku()).append('*').append(l.quantity()));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
