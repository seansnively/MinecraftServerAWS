package com.minecraftaws.common.fakes;

import com.minecraftaws.common.rcon.Rcon;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Records commands and answers like a vanilla 26.x server. */
public final class FakeRcon implements Rcon {

    public final List<String> commands = new ArrayList<>();
    public int playersOnline = 0;
    public String failOn;
    public Runnable onSaveAllFlush = () -> {};
    public boolean closed;
    public Function<String, String> extra = c -> "";

    @Override
    public synchronized String command(String command) throws IOException {
        commands.add(command);
        if (failOn != null && command.startsWith(failOn)) {
            throw new IOException("simulated RCON failure on " + command);
        }
        if (command.equals("save-off")) {
            return "Automatic saving is now disabled";
        }
        if (command.equals("save-on")) {
            return "Automatic saving is now enabled";
        }
        if (command.equals("save-all flush")) {
            onSaveAllFlush.run();
            return "Saving the game (this may take a moment!)Saved the game";
        }
        if (command.equals("list")) {
            return "There are " + playersOnline + " of a max of 10 players online: " + (playersOnline > 0 ? "Alice" : "");
        }
        if (command.equals("tick query")) {
            return "The game is running normally\nAverage time per tick: 12.3ms (Target: 50.0ms)";
        }
        return extra.apply(command);
    }

    @Override
    public void close() {
        closed = true;
    }
}
