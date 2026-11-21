package com.minecraftaws.common.rcon;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * One Source-RCON frame as used by Minecraft.
 *
 * <pre>
 * int32 LE  length      (bytes after this field: 4 + 4 + payload + 2)
 * int32 LE  requestId
 * int32 LE  type        (3 = login, 2 = command, 0 = response)
 * byte[]    payload     ISO-8859-1 (Minecraft may send the § colour byte 0xA7)
 * byte      0x00        payload terminator
 * byte      0x00        pad
 * </pre>
 *
 * @see <a href="https://minecraft.wiki/w/RCON">minecraft.wiki/w/RCON</a>
 */
public record RconPacket(int requestId, int type, String payload) {

    public static final int TYPE_RESPONSE = 0;
    public static final int TYPE_COMMAND = 2;
    public static final int TYPE_LOGIN = 3;
    /** Request id the server returns when login fails. */
    public static final int AUTH_FAILED_ID = -1;
    /** Maximum client→server payload Minecraft accepts. */
    public static final int MAX_COMMAND_BYTES = 1446;
    /** Largest frame we will accept from the server (4096-byte payload chunks plus header). */
    static final int MAX_FRAME_LENGTH = 4096 + 10;

    private static final int HEADER_BYTES = 4 + 4; // requestId + type
    private static final int TRAILER_BYTES = 2;    // two NULs

    public RconPacket {
        if (payload == null) {
            throw new IllegalArgumentException("payload must not be null");
        }
    }

    /** Encodes this packet, including the leading length field. */
    public byte[] encode() {
        byte[] body = payload.getBytes(StandardCharsets.ISO_8859_1);
        if (type != TYPE_RESPONSE && body.length > MAX_COMMAND_BYTES) {
            throw new IllegalArgumentException("RCON payload exceeds " + MAX_COMMAND_BYTES + " bytes: " + body.length);
        }
        int length = HEADER_BYTES + body.length + TRAILER_BYTES;
        return ByteBuffer.allocate(4 + length)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(length)
                .putInt(requestId)
                .putInt(type)
                .put(body)
                .put((byte) 0)
                .put((byte) 0)
                .array();
    }

    /** Reads exactly one packet from the stream. */
    public static RconPacket read(InputStream in) throws IOException {
        DataInputStream data = new DataInputStream(in);
        byte[] lengthBytes = new byte[4];
        try {
            data.readFully(lengthBytes);
        } catch (EOFException e) {
            throw new EOFException("RCON connection closed by server");
        }
        int length = ByteBuffer.wrap(lengthBytes).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (length < HEADER_BYTES + TRAILER_BYTES || length > MAX_FRAME_LENGTH) {
            throw new IOException("Invalid RCON frame length: " + length);
        }
        byte[] frame = new byte[length];
        data.readFully(frame);
        ByteBuffer buf = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        int requestId = buf.getInt();
        int type = buf.getInt();
        int payloadLength = length - HEADER_BYTES - TRAILER_BYTES;
        String payload = new String(frame, HEADER_BYTES, payloadLength, StandardCharsets.ISO_8859_1);
        return new RconPacket(requestId, type, payload);
    }
}
