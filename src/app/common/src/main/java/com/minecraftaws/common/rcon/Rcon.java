package com.minecraftaws.common.rcon;

import java.io.IOException;

/** Sends console commands to the running Minecraft server. */
public interface Rcon extends AutoCloseable {

    /** Runs one command and returns the server's full reply (may be empty). */
    String command(String command) throws IOException;

    @Override
    void close();
}
