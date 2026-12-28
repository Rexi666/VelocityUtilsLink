package org.rexi.velocityUtilsLink;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

// Only accessed on the server thread. Never use received text as local input.
final class PendingChat {
    private static final int MAX_PENDING = 16;
    private final List<Request> requests = new ArrayList<>();

    static final class Request {
        final String channel;
        final String text;

        Request(String channel, String text) {
            this.channel = channel;
            this.text = text;
        }
    }

    static boolean isChatText(String text) {
        return !text.isBlank() && !text.stripLeading().startsWith("/")
                && text.chars().noneMatch(Character::isISOControl);
    }

    Request add(String channel, String text) {
        if (requests.size() >= MAX_PENDING || !isChatText(text)) return null;
        Request request = new Request(channel, text);
        requests.add(request);
        return request;
    }

    void expire(Request request) {
        requests.remove(request);
    }

    boolean isEmpty() {
        return requests.isEmpty();
    }

    String take(UUID sender, UUID claimed, String channel, String echo) {
        if (!sender.equals(claimed)) return null;
        for (int i = 0; i < requests.size(); i++) {
            Request request = requests.get(i);
            if (request.channel.equals(channel) && request.text.equals(echo)) {
                return requests.remove(i).text;
            }
        }
        return null;
    }
}
