package dev.sagaorders.order.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RequestFingerprintTest {

    @Test
    void itemOrderDoesNotMatter() {
        var a = new OrderDraft("INR", "tok_ok", List.of(new OrderLine("A", 1), new OrderLine("B", 2)));
        var b = new OrderDraft("INR", "tok_ok", List.of(new OrderLine("B", 2), new OrderLine("A", 1)));
        assertThat(RequestFingerprint.of(a)).isEqualTo(RequestFingerprint.of(b));
    }

    @Test
    void anyMeaningfulChangeAltersTheFingerprint() {
        var base = new OrderDraft("INR", "tok_ok", List.of(new OrderLine("A", 1)));
        assertThat(RequestFingerprint.of(base))
                .isNotEqualTo(RequestFingerprint.of(new OrderDraft("USD", "tok_ok", base.lines())))
                .isNotEqualTo(RequestFingerprint.of(new OrderDraft("INR", "tok_decline", base.lines())))
                .isNotEqualTo(RequestFingerprint.of(new OrderDraft("INR", "tok_ok", List.of(new OrderLine("A", 2)))))
                .hasSize(64);
    }
}
