package com.minecraftaws.common.rcon;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Minimal Minecraft RCON client (one TCP connection, one command at a time; thread-safe via a lock).
 *
 * <p>Multi-packet replies: the server splits long replies into 4096-byte payloads. A payload shorter than that
 * ends the reply; after a full-size payload the client waits briefly ({@link #CONTINUATION_WAIT}) for more.
 *
 * <p>The older trick of sending an invalid-type "sentinel" packet right after each command does <b>not</b> work
 * on Minecraft 26.x: two packets arriving together make the server close the connection (verified by
 * {@code RealServerIT}). So exactly one request is in flight at a time.
 */
public final class RconClient implements Rcon {

    /** Largest payload per response packet; a shorter one is the last of a reply. */
    static final int MAX_RESPONSE_PAYLOAD = 4096;
    /** How long to wait for a continuation after a full-size payload. */
    static final Duration CONTINUATION_WAIT = Duration.ofMillis(300);

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final AtomicInteger ids = new AtomicInteger(1);
    private final ReentrantLock lock = new ReentrantLock();
    private int readTimeoutMillis;

    private RconClient(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new BufferedInputStream(socket.getInputStream());
        this.out = socket.getOutputStream();
    }

    /**
     * Connects and logs in.
     *
     * @param readTimeout how long to wait for a reply. Keep it generous (≥ 60 s): {@code save-all flush}
     *                    freezes the server's main thread while it writes every chunk.
     */
    public static RconClient connect(String host, int port, String password, Duration connectTimeout, Duration readTimeout)
            throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), (int) connectTimeout.toMillis());
            socket.setSoTimeout((int) readTimeout.toMillis());
            socket.setTcpNoDelay(true);
            RconClient client = new RconClient(socket);
            client.readTimeoutMillis = (int) readTimeout.toMillis();
            client.login(password);
            return client;
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    private void login(String password) throws IOException {
        int id = ids.getAndIncrement();
        send(new RconPacket(id, RconPacket.TYPE_LOGIN, password));
        // Some servers send an empty RESPONSE_VALUE before the auth reply; skip until the auth reply (type 2).
        while (true) {
            RconPacket reply = RconPacket.read(in);
            if (reply.requestId() == RconPacket.AUTH_FAILED_ID) {
                throw new IOException("RCON login failed (wrong password)");
            }
            if (reply.requestId() == id && reply.type() == RconPacket.TYPE_COMMAND) {
                return;
            }
        }
    }

    @Override
    public String command(String command) throws IOException {
        lock.lock();
        try {
            int id = ids.getAndIncrement();
            send(new RconPacket(id, RconPacket.TYPE_COMMAND, command));
            StringBuilder reply = new StringBuilder();
            RconPacket p = readReplyPacket(id, command);
            while (true) {
                reply.append(p.payload());
                if (p.payload().length() < MAX_RESPONSE_PAYLOAD) {
                    return reply.toString();
                }
                // Full-size payload: more may follow. Wait briefly; silence means the reply is complete.
                socket.setSoTimeout((int) CONTINUATION_WAIT.toMillis());
                try {
                    p = readReplyPacket(id, command);
                } catch (SocketTimeoutException e) {
                    return reply.toString();
                } finally {
                    socket.setSoTimeout(readTimeoutMillis);
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /** Next packet answering {@code id}; packets for other ids (late replies) are skipped. */
    private RconPacket readReplyPacket(int id, String command) throws IOException {
        while (true) {
            RconPacket p;
            try {
                p = RconPacket.read(in);
            } catch (SocketTimeoutException e) {
                if (socket.getSoTimeout() == readTimeoutMillis) {
                    throw new SocketTimeoutException("No RCON reply to '" + command + "' within timeout");
                }
                throw e;
            }
            if (p.requestId() == id) {
                return p;
            }
        }
    }

    private void send(RconPacket packet) throws IOException {
        out.write(packet.encode());
        out.flush();
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }
}
