package dev.sagaorders.order.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PageCursorTest {

    @Test
    void roundTrips() {
        var id = Ids.newId();
        assertThat(PageCursor.decode(PageCursor.encode(id))).contains(id);
    }

    @Test
    void malformedCursorsDecodeToEmpty() {
        assertThat(PageCursor.decode("not base64!")).isEmpty();
        assertThat(PageCursor.decode("AAAA")).isEmpty();
    }

    @Test
    void idsAreTimeOrdered() {
        var first = Ids.newId();
        var second = Ids.newId();
        assertThat(first.version()).isEqualTo(7);
        assertThat(second.toString()).isGreaterThan(first.toString());
    }
}
