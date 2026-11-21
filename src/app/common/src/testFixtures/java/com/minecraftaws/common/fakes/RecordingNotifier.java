package com.minecraftaws.common.fakes;

import com.minecraftaws.common.aws.Notifier;
import java.util.ArrayList;
import java.util.List;

public final class RecordingNotifier implements Notifier {

    public record Message(String subject, String body) {}

    public final List<Message> messages = new ArrayList<>();

    @Override
    public synchronized void notify(String subject, String message) {
        messages.add(new Message(subject, message));
    }
}
