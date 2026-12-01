package dev.sagaorders.order.domain;

import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * Opaque keyset cursor for listing orders: the id of the last order on the previous page.
 * UUIDv7 ids sort by creation time, so "id &lt; cursor" pages newest-first without OFFSET.
 */
public final class PageCursor {

    private PageCursor() {
    }

    public static String encode(UUID lastId) {
        ByteBuffer buf = ByteBuffer.allocate(16);
        buf.putLong(lastId.getMostSignificantBits()).putLong(lastId.getLeastSignificantBits());
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf.array());
    }

    /** Empty for a malformed cursor; the caller turns that into a 400. */
    public static Optional<UUID> decode(String cursor) {
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(cursor);
            if (bytes.length != 16) {
                return Optional.empty();
            }
            ByteBuffer buf = ByteBuffer.wrap(bytes);
            return Optional.of(new UUID(buf.getLong(), buf.getLong()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
